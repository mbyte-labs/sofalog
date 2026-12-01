package watches

import (
	"context"
	"errors"
	"fmt"
	"slices"
	"strconv"
	"strings"
	"time"

	"mbyte.ro/sofalog/db"
	"mbyte.ro/sofalog/features/video/common"
	"mbyte.ro/sofalog/httpx"
)

// The per-operation target policy, stated once each so the three call sites
// cannot drift — the duplicated `!= "movie"` string compares they replace had
// already been copied three times.
var (
	// 'show' is deliberately absent: marking a show watched is a bulk
	// operation with a count for an answer, so it has its own route.
	watchableTargets = []string{"movie", "episode"}
)

// trackShowState reads back the owning show's status and derived progress for
// the response. Best-effort: a read failure loses a UI hint, never the write.
func (s *Service) trackShowState(ctx context.Context, userID int64, show common.ShowRow, today string) *common.TrackShow {
	out := &common.TrackShow{ID: show.ID}
	if st, err := common.UserShowFlags(ctx, s.DB, userID, show.ID); err == nil {
		out.Status = st.Status
	}
	if p, err := common.ShowProgress(ctx, s.DB, userID, show.ID, today); err == nil {
		out.Progress = p
	}
	return out
}

// resolveWatchedAt turns the optional request field into the instant to store
// and says which insert mode the caller asked for. The stored string is always
// re-formatted rather than passed through: SPEC §4 requires one UTC instant
// with no offset, and a client sending a local offset or the milliseconds
// Date.toISOString() emits would otherwise break the plain string ordering the
// feed relies on.
//
// tolerance is zero for every caller but the device command batch (D-040): a
// phone a few seconds ahead of the server would otherwise have a fresh mark
// refused. Within it the instant is stored AS SENT, never clamped to now — the
// device holds the same row, and deletes it by that instant.
func resolveWatchedAt(raw *string, now time.Time, tolerance time.Duration) (at string, logged bool, err error) {
	if raw == nil {
		return now.Format(time.RFC3339), false, nil
	}
	at, err = common.NormaliseInstant(*raw, now.Add(tolerance))
	switch {
	case errors.Is(err, common.ErrInstantFuture):
		return "", false, fmt.Errorf(
			"%w: watched_at cannot be in the future", httpx.ErrValidation)
	case err != nil:
		return "", false, fmt.Errorf(
			"%w: watched_at must be an RFC3339 timestamp", httpx.ErrValidation)
	}
	return at, true, nil
}

// WatchParams is the body of POST /video/watches; the type lives in common
// because devicesync replays commands through MarkWatched (D-040).
type WatchParams = common.WatchParams

// MarkWatched records a watch of a movie or an episode for this user, in one of
// two modes the request itself chooses (see WatchParams.WatchedAt):
//
//   - no watched_at — the first-watch mark. Idempotent: a target already in the
//     user's history returns created=false and writes nothing, so a double tap
//     or a retry cannot manufacture a rewatch.
//   - with watched_at — the deliberate log of one viewing at one instant
//     (D-009). Always inserts, so created is always true, and the instant may
//     be in the past.
//
// The watch row, the optional rating and the status the watch implies are one
// transaction (D-010), and the status recompute runs exactly once.
//
// Backdating moves the row's watched_at and NOTHING else: the state row's
// timestamp and D-012's aired-episode predicate both keep taking the real
// clock, or a watch logged for last year would decide which episodes had aired
// by then. The recompute reads the log, so the backdated row still counts.
//
// opts is empty for every caller but the device command batch (D-040), which
// passes the future tolerance and the hook that records its command id.
func (s *Service) MarkWatched(ctx context.Context, userID int64, p WatchParams, opts ...common.WriteOption) (common.TrackResult, error) {
	o := common.ResolveWriteOptions(opts)
	clk, err := s.ClockFor(ctx, userID)
	if err != nil {
		return common.TrackResult{}, err
	}
	at := clk.At
	watchedAt, logged, err := resolveWatchedAt(p.WatchedAt, at, o.FutureTolerance)
	if err != nil {
		return common.TrackResult{}, err
	}
	if p.Rating != nil {
		if err := common.AssertRatingInRange(*p.Rating); err != nil {
			return common.TrackResult{}, err
		}
	}

	target, err := s.ResolveTrackedTarget(ctx, p.TrackParams, watchableTargets)
	if err != nil {
		return common.TrackResult{}, err
	}

	now, today := clk.Now, clk.Today

	var created bool
	err = s.DB.InTx(ctx, func(tx db.Tx) error {
		if txErr := o.Begin(ctx, tx); txErr != nil {
			return txErr
		}
		if logged {
			if txErr := common.InsertWatch(ctx, tx, userID, target.TargetType, target.TargetID, watchedAt, "watch"); txErr != nil {
				return txErr
			}
			created = true
		} else {
			var txErr error
			created, txErr = insertWatchIfNever(ctx, tx, userID, target.TargetType, target.TargetID, watchedAt, "watch")
			if txErr != nil {
				return txErr
			}
		}
		if p.Rating != nil {
			// updated_at is the real now, not the backdated instant: a rating
			// is the current opinion, whenever the viewing was.
			if txErr := common.UpsertVideoRating(ctx, tx, userID, target.TargetType, target.TargetID, *p.Rating, now); txErr != nil {
				return txErr
			}
			if txErr := common.EnqueueTMDBSync(ctx, tx, userID, common.SyncKindRating, target.TargetType, target.TargetID, "set", p.Rating, now); txErr != nil {
				return txErr
			}
		}
		if target.TargetType == "episode" {
			return common.RecomputeShowStatus(ctx, tx, userID, target.Show.ID, today, now)
		}
		return common.RecomputeMovieStatus(ctx, tx, userID, target.TargetID, now)
	})
	if err != nil {
		return common.TrackResult{}, err
	}
	if p.Rating != nil {
		s.KickTMDBSync()
	}
	if !o.DeferAssets {
		s.SyncTargetAssets(ctx, target)
	}

	res := common.TrackResult{Created: created, TargetType: target.TargetType, TargetID: target.TargetID}
	if target.TargetType == "episode" {
		res.Show = s.trackShowState(ctx, userID, *target.Show, today)
	}
	return res, nil
}

// DeleteWatch removes one row from this user's watch log — the correction path
// for a mis-marked or duplicated watch.
//
// NOT idempotent, unlike WatchlistRemove and RatingRemove: those mean "ensure X
// is not in this set", while this addresses one specific row by its own
// identity, so a second call is a 404 rather than a quiet success. A row that
// belongs to another user is the same 404 — the store scopes on user_id, and
// ErrNotFound covers both cases by design.
//
// The delete and the status it implies are one transaction (D-010), and the
// recompute runs exactly once. Removing the last watch is what makes the
// recompute's collapse branch reachable: a movie's state row disappears (it
// becomes unwatched again), a show's falls back to 'watching' or disappears
// too, and a user-set 'dropped' survives because it is not derived.
//
// The catalog row and its stored artwork stay even when this was the last
// reference: untracking never hard-deletes (D-008); the deferred sweep collects
// unreferenced rows once it lands. Nothing is queued here, matching the two
// existing removal paths.
func (s *Service) DeleteWatch(ctx context.Context, userID int64, watchID string) error {
	// No target_type to check against an allow-list, so this parses the id
	// directly rather than bending ParsePathTarget, which exists for the
	// polymorphic pair.
	id, err := strconv.ParseInt(watchID, 10, 64)
	if err != nil || id < 1 {
		return fmt.Errorf("%w: id must be a positive integer", httpx.ErrValidation)
	}

	clk, err := s.ClockFor(ctx, userID)
	if err != nil {
		return err
	}
	now, today := clk.Now, clk.Today

	return s.DB.InTx(ctx, func(tx db.Tx) error {
		targetType, targetID, found, txErr := common.DeleteWatchByID(ctx, tx, userID, id)
		if txErr != nil {
			return txErr
		}
		if !found {
			return fmt.Errorf("%w: no such watch", httpx.ErrNotFound)
		}
		return recomputeAfterWatchRemoved(ctx, tx, userID, targetType, targetID, today, now)
	})
}

// recomputeAfterWatchRemoved is the status half of both watch deletes: the
// movie's own, or the owning show's for an episode.
func recomputeAfterWatchRemoved(ctx context.Context, tx db.Tx, userID int64, targetType string, targetID int64, today, now string) error {
	if targetType == "episode" {
		showID, err := common.ShowIDForEpisode(ctx, tx, targetID)
		if err != nil {
			return err
		}
		return common.RecomputeShowStatus(ctx, tx, userID, showID, today, now)
	}
	return common.RecomputeMovieStatus(ctx, tx, userID, targetID, now)
}

// DeleteWatchAt removes ONE watch of a target at one instant — how a linked
// Android app deletes a watch (D-040). Its ids are its own database's, so it
// cannot name the row; it names the target and the watched_at both databases
// hold. Two rows of one target at one instant are indistinguishable, so which
// one goes does not matter.
//
// Unlike DeleteWatch this is idempotent: no matching row reports false and is
// a success, because the batch that calls it may be a replay. The delete and
// the status it implies are one transaction, as there.
//
// It has no route: a browser deletes by the row id it was served.
func (s *Service) DeleteWatchAt(ctx context.Context, userID int64, targetType string, targetID int64, watchedAt string, opts ...common.WriteOption) (bool, error) {
	o := common.ResolveWriteOptions(opts)
	if !slices.Contains(watchableTargets, targetType) {
		return false, fmt.Errorf("%w: target_type must be one of %s", httpx.ErrValidation,
			strings.Join(watchableTargets, ", "))
	}
	clk, err := s.ClockFor(ctx, userID)
	if err != nil {
		return false, err
	}
	// The mark's own rule, so the string compared below is the one the mark
	// stored: same parse, same UTC re-format, same tolerance.
	at, _, err := resolveWatchedAt(&watchedAt, clk.At, o.FutureTolerance)
	if err != nil {
		return false, err
	}
	now, today := clk.Now, clk.Today

	var deleted bool
	err = s.DB.InTx(ctx, func(tx db.Tx) error {
		if txErr := o.Begin(ctx, tx); txErr != nil {
			return txErr
		}
		var txErr error
		deleted, txErr = deleteOneWatchAt(ctx, tx, userID, targetType, targetID, at)
		if txErr != nil || !deleted {
			return txErr
		}
		return recomputeAfterWatchRemoved(ctx, tx, userID, targetType, targetID, today, now)
	})
	return deleted, err
}

// BulkWatchParams and BulkWatchResult are POST /video/watches/bulk's body and
// answer; the types live in common beside the other writes' shapes.
type (
	BulkWatchParams = common.BulkWatchParams
	BulkWatchResult = common.BulkWatchResult
)

// BulkMarkWatched marks every aired, non-special episode of a show — or, with
// scope season, of one season — watched: SPEC §6's "mark whole show watched"
// and "mark whole season watched", each specified as a single API call rather
// than a loop of per-episode requests.
//
// Idempotent in the default mode: running it twice writes nothing the second
// time, because the insert carries insertWatchIfNever's rule set-wise. That
// matters more here than anywhere else in the app — a double tap would
// otherwise be two hundred duplicate rows indistinguishable from deliberate
// rewatches. Rewatch=true is the one deliberate exception (see BulkWatchParams).
//
// Backdating — fixed or air-date-derived — moves the rows' watched_at and
// NOTHING else, exactly as on the single log: today and now below keep the
// real clock, so D-012's aired predicate and the state row's timestamp never
// see the past.
//
// The status is recomputed ONCE for the whole batch, not once per episode.
//
// It takes no write options: the device command batch never calls it (D-040).
// A linked app sends a bulk mark as one watch command per episode it marked,
// because this function picks its episodes from the server's catalog and the
// server's today, and neither is the phone's.
func (s *Service) BulkMarkWatched(ctx context.Context, userID int64, p BulkWatchParams) (BulkWatchResult, error) {
	if p.Scope != "show" && p.Scope != "season" {
		return BulkWatchResult{}, fmt.Errorf("%w: scope must be show or season", httpx.ErrValidation)
	}
	mode := p.WatchedAtMode
	if mode == "" {
		mode = "now"
	}
	switch mode {
	case "now", "episode_air":
		// A value here means the client misunderstood the contract; ignoring
		// it would hide that bug behind a plausible-looking result.
		if p.WatchedAt != nil {
			return BulkWatchResult{}, fmt.Errorf(
				"%w: watched_at is only accepted with watched_at_mode fixed or season_air", httpx.ErrValidation)
		}
	case "fixed":
		if p.WatchedAt == nil {
			return BulkWatchResult{}, fmt.Errorf(
				"%w: watched_at is required when watched_at_mode is fixed", httpx.ErrValidation)
		}
	case "season_air":
		// watched_at is the optional fallback; checked against need in the tx.
	default:
		return BulkWatchResult{}, fmt.Errorf(
			"%w: watched_at_mode must be now, fixed, episode_air or season_air", httpx.ErrValidation)
	}

	clk, err := s.ClockFor(ctx, userID)
	if err != nil {
		return BulkWatchResult{}, err
	}
	at := clk.At
	// Shared instant for now/fixed, fallback for season_air; parse + future
	// check + UTC re-format are the single log's, reused. With no watched_at
	// this is just now, and the air-date modes never select it.
	watchedAt, _, err := resolveWatchedAt(p.WatchedAt, at, 0)
	if err != nil {
		return BulkWatchResult{}, err
	}

	// The scope IS the target's type: scope show marks a show target, scope
	// season a season target, so a mismatched pair 422s in the resolver.
	target, err := s.ResolveTrackedTarget(ctx, p.TrackParams, []string{p.Scope})
	if err != nil {
		return BulkWatchResult{}, err
	}
	show := *target.Show
	// nil marks the whole show; set, it narrows every statement to one season.
	var seasonNumber *int
	if target.Season != nil {
		// Specials never gate completion (D-012), so EligibleEpisode would
		// select nothing — an honest "0 created" that reads like success.
		// Refuse instead, with the reason.
		if target.Season.SeasonNumber == 0 {
			return BulkWatchResult{}, fmt.Errorf(
				"%w: specials cannot be bulk-marked; they do not count toward completion", httpx.ErrValidation)
		}
		seasonNumber = &target.Season.SeasonNumber
	}

	now, today := clk.Now, clk.Today

	var created int64
	err = s.DB.InTx(ctx, func(tx db.Tx) error {
		if mode == "season_air" && p.WatchedAt == nil {
			// Eligibility guarantees each EPISODE an air date; its season's
			// premiere can still be missing, or itself unaired (TMDB dirt).
			// Either would need the fallback, so its absence is the client's
			// error — and the tx aborts before a single row lands. Scoped to
			// one season this inspects only that season's premiere.
			n, txErr := common.CountEligibleWithoutSeasonDate(ctx, tx, show.TMDBID, show.ID, seasonNumber, today)
			if txErr != nil {
				return txErr
			}
			if n > 0 {
				return fmt.Errorf(
					"%w: one or more seasons have no premiere date; supply watched_at as a fallback", httpx.ErrValidation)
			}
		}
		var txErr error
		created, txErr = common.BulkMarkShowWatched(ctx, tx, userID, show, seasonNumber, mode, watchedAt, clk, p.Rewatch)
		if txErr != nil {
			return txErr
		}
		// Whole-show even for a season scope: status is the show's one label,
		// and marking a season can complete the show.
		return common.RecomputeShowStatus(ctx, tx, userID, show.ID, today, now)
	})
	if err != nil {
		return BulkWatchResult{}, err
	}
	s.SyncShowAssets(ctx, show)

	state := s.trackShowState(ctx, userID, show, today)
	return BulkWatchResult{
		TargetType: target.TargetType,
		TargetID:   target.TargetID,
		Created:    created,
		Status:     state.Status,
		Progress:   state.Progress,
	}, nil
}
