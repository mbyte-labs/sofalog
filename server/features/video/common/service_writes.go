package common

import (
	"context"
	"time"

	"mbyte.ro/sofalog/db"
)

// The request and result shapes of the user-state writes, and the options a
// write accepts. They live here rather than beside the functions that take
// them because two features name them: the feature that owns each write, and
// devicesync, which replays a linked Android app's commands through those same
// functions (D-040) and may not import a sibling (D-037). Each owning package
// keeps an alias, so its code reads as it did.

// WriteOptions is what a write does differently when it replays a device's
// command. The zero value is every other caller: the server's clock, no
// tolerance, nothing extra in the transaction, artwork reconciled by the write.
type WriteOptions struct {
	// At, when set, is the instant the device stamped — already normalised to
	// RFC3339 UTC by the batch. It replaces the server's clock on the ROW'S OWN
	// timestamp and nowhere else: a rating's updated_at, a listing's or a copy's
	// added_at, the drop's instant. The recompute's today and now, and the TMDB
	// outbox row, keep the real clock — exactly as a backdated watch does
	// (D-009). A watch carries its instant in its own params, not here.
	At string
	// FutureTolerance widens the "watched_at cannot be in the future" check: a
	// phone a few seconds ahead of the server must not have a fresh mark
	// refused. The instant is stored as sent, never clamped.
	FutureTolerance time.Duration
	// InTx runs first inside the write's own transaction. The batch records the
	// command id there, so the id and the effect land together; an error from
	// it rolls the whole write back.
	InTx func(ctx context.Context, tx db.Tx) error
	// DeferAssets leaves the title's artwork reconcile (SyncTargetAssets) to
	// the caller. The batch sets it and reconciles each title it touched once,
	// at the end of the request: a bulk mark arrives as one command per
	// episode, and a reconcile per command would walk the same show's whole
	// asset tree a hundred times over.
	DeferAssets bool
}

// WriteOption sets one field of WriteOptions. Variadic on every write, so the
// handlers — which pass none — are untouched.
type WriteOption func(*WriteOptions)

func WriteAt(at string) WriteOption { return func(o *WriteOptions) { o.At = at } }

func WriteFutureTolerance(d time.Duration) WriteOption {
	return func(o *WriteOptions) { o.FutureTolerance = d }
}

func WriteInTx(fn func(ctx context.Context, tx db.Tx) error) WriteOption {
	return func(o *WriteOptions) { o.InTx = fn }
}

func WriteDeferAssets() WriteOption { return func(o *WriteOptions) { o.DeferAssets = true } }

// ResolveWriteOptions folds a write's options into one value.
func ResolveWriteOptions(opts []WriteOption) WriteOptions {
	var o WriteOptions
	for _, opt := range opts {
		opt(&o)
	}
	return o
}

// Stamp is the timestamp a dated row gets: the device's instant when the batch
// passed one, the server's now otherwise.
func (o WriteOptions) Stamp(now string) string {
	if o.At != "" {
		return o.At
	}
	return now
}

// Begin runs the InTx hook, if any. Every write calls it as the first
// statement of its transaction.
func (o WriteOptions) Begin(ctx context.Context, tx db.Tx) error {
	if o.InTx == nil {
		return nil
	}
	return o.InTx(ctx, tx)
}

// WatchParams is the body of POST /video/watches. TrackParams is shared with
// the watchlist and rating writes, so the two fields only a watch can carry sit
// here instead — the BulkWatchParams arrangement. The embedded fields flatten
// in JSON, so the body stays
// {target_type, tmdb_id|target_id, season?, episode?, watched_at?, rating?}.
type WatchParams struct {
	TrackParams
	// The instant the watch happened, RFC3339. Omitting it means "now" and
	// keeps the idempotent first-mark behaviour an optimistic retry or a plain
	// API client needs. Supplying it makes the call an explicit watch
	// LOG: the row is always written, even when the target already has watches
	// — D-009's deliberate rewatch, which is a new dated row by design. A value
	// in the future is a 422; there is no lower bound, because a watch really
	// can predate the library.
	WatchedAt *string `json:"watched_at"`
	// Optional 1-10, stored in the same transaction as the watch row so a
	// confirmed "I watched it and thought this" cannot half-succeed. Omitting
	// it leaves any existing rating alone — this is never a clear; that is
	// DELETE /video/ratings.
	Rating *int `json:"rating"`
}

// BulkWatchParams is the body of POST /video/watches/bulk. Scope is what let
// "mark whole season watched" land as an additive widening rather than a new
// route. The scope names the target's type: scope show takes a show target,
// scope season a season target.
//
// The device command batch does not replay this one (D-040): a linked app
// sends a bulk mark as one watch command per episode it marked. The shape sits
// here only to be beside the other writes'.
//
// Rewatch and WatchedAtMode are two independent axes, which is why they are two
// fields rather than one enum: a remaining-only mark can be backdated, and a
// full rewatch can happen "now". The zero values reproduce the original
// behaviour exactly, so a body that predates them still means what it did.
type BulkWatchParams struct {
	TrackParams
	Scope string `json:"scope"` // show
	// True drops the not-yet-watched guard: every eligible episode gets a NEW
	// watch row, watched ones included — D-009's deliberate rewatch, set-wise.
	// Like the single dated log it is NOT idempotent; the client's pending
	// state is the double-tap guard.
	Rewatch bool `json:"rewatch"`
	// Where each row's watched_at comes from: "now" (default) and "fixed" share
	// one instant; "episode_air" takes each episode's own air date and
	// "season_air" its season's premiere, both as midnight in the user's zone
	// (D-038), stored in UTC. Eligibility
	// guarantees an episode air date; a season premiere can be missing or
	// unaired, which is what WatchedAt covers there.
	WatchedAtMode string `json:"watched_at_mode"`
	// The instant for "fixed" (required), or the fallback for "season_air"
	// episodes whose season has no usable premiere date. Same rules as the
	// single log's field: RFC3339, future is a 422, no lower bound. Rejected
	// with the other two modes, where a value means the client misunderstood.
	WatchedAt *string `json:"watched_at"`
}

// BulkWatchResult is deliberately its own shape rather than a TrackResult:
// a bulk mark's honest answer to "what did you do" is a COUNT, and TrackResult
// reports a boolean. Overloading it would have meant either lying or breaking a
// published response shape.
//
// Status and Progress are always the OWNING SHOW's, whatever the scope: a
// season has no status of its own (D-010's one label is per show), and marking
// one season can complete the show.
type BulkWatchResult struct {
	TargetType string             `json:"target_type"`
	TargetID   int64              `json:"target_id"`
	Created    int64              `json:"created"` // watch rows actually written
	Status     *string            `json:"status"`
	Progress   ShowProgressCounts `json:"progress"`
}

// DropResult is the answer to a drop or an un-drop. Changed says whether the
// stored status actually moved, so a repeat of either operation is honest about
// having done nothing — the WatchlistAdd created=false shape.
//
// Show carries the state AFTER the write, and it is the reason the un-drop
// answers with a body at all: releasing a drop recomputes from the log, and
// whether that lands on 'watched', 'watching' or no row at all is not something
// the client can derive (D-010 — the label is the server's to state).
type DropResult struct {
	Changed bool      `json:"changed"`
	Show    TrackShow `json:"show"`
}

// RateParams is the body of PUT /video/ratings. It embeds TrackParams so the
// target-resolution rules — the allowed target types, exactly one of tmdb_id
// and target_id — are stated once and cannot drift from the other tracking
// calls.
// The embedded fields flatten in JSON, so the body stays
// {target_type, tmdb_id|target_id, rating}.
type RateParams struct {
	TrackParams
	// A pointer so an omitted rating is a validation error rather than a
	// silent 0, which the column's CHECK would reject anyway.
	Rating *int `json:"rating"`
}

// RatingResult reports the rating now stored. There is no created flag: a
// re-rating overwrites (D-009), so "already existed" is not a distinction the
// caller can act on. TargetID is the local catalog id — for a movie rated from
// a live details view, the id its freshly materialised row received.
type RatingResult struct {
	TargetType string `json:"target_type"`
	TargetID   int64  `json:"target_id"`
	Rating     int    `json:"rating"`
}

// CopyParams is a TrackParams plus which kind of copy — embedding flattens the
// JSON, so the body is the tracking envelope with one extra field.
type CopyParams struct {
	TrackParams
	Kind string `json:"kind"`
}

// CopyResult reports what a copies write did. Created is a COUNT, not
// TrackResult's bool, because the show scope fans out: 0 or 1 for a movie or
// season target, 0..N seasons for a show — the BulkWatchResult precedent.
// TargetID is the local catalog id, which a page navigated by tmdb_id adopts.
type CopyResult struct {
	TargetType string `json:"target_type"`
	TargetID   int64  `json:"target_id"`
	Kind       string `json:"kind"`
	Created    int64  `json:"created"`
}
