package copies

import (
	"context"
	"time"

	"mbyte.ro/sofalog/db"
	"mbyte.ro/sofalog/features/video/common"
)

// The copies target policy, beside its siblings in service_tracking.go for the
// same reason: stated once so the add and remove paths cannot drift.
//
// 'show' is a bulk fan-out SCOPE, never a stored target: a show is not itself
// "owned on DVD" — its seasons are, so a show-scoped call writes or removes one
// row per non-special season (D-021). 'episode' is absent on purpose — a copy
// is a disc or a library entry, and nobody shelves one episode.
var copyTargets = []string{"movie", "show", "season"}

// CopyParams and CopyResult are POST /video/copies' body and answer; the types
// live in common because devicesync replays commands through CopyAdd (D-040).
type (
	CopyParams = common.CopyParams
	CopyResult = common.CopyResult
)

// CopyAdd records that the user holds a copy of the target — an independent
// axis like the watchlist (D-011), never a status. A copy is a tracking action:
// an untracked target addressed by tmdb_id is materialised (D-015), and the
// row is a D-008 reference that keeps the item and its artwork alive on its
// own. Adding a kind the target already has is a no-op reported as created=0.
//
// opts is empty for every caller but the device command batch (D-040), whose
// instant becomes added_at — the row's own timestamp and nothing else.
func (s *Service) CopyAdd(ctx context.Context, userID int64, p CopyParams, opts ...common.WriteOption) (CopyResult, error) {
	o := common.ResolveWriteOptions(opts)
	if err := s.AssertAllowedCopyKind(p.Kind); err != nil {
		return CopyResult{}, err
	}
	target, err := s.ResolveTrackedTarget(ctx, p.TrackParams, copyTargets)
	if err != nil {
		return CopyResult{}, err
	}

	now := s.Now().UTC().Format(time.RFC3339)
	var created int64
	at := o.Stamp(now)
	err = s.DB.InTx(ctx, func(tx db.Tx) error {
		if txErr := o.Begin(ctx, tx); txErr != nil {
			return txErr
		}
		if target.TargetType == "show" {
			var txErr error
			created, txErr = insertSeasonCopiesForShow(ctx, tx, userID, target.TargetID, p.Kind, at)
			return txErr
		}
		one, txErr := common.InsertCopy(ctx, tx, userID, target.TargetType, target.TargetID, p.Kind, at)
		if one {
			created = 1
		}
		return txErr
	})
	if err != nil {
		return CopyResult{}, err
	}
	if !o.DeferAssets {
		s.SyncTargetAssets(ctx, target)
	}
	return CopyResult{
		TargetType: target.TargetType,
		TargetID:   target.TargetID,
		Kind:       p.Kind,
		Created:    created,
	}, nil
}

// CopyRemove takes one kind off the user's copies of the target — for the show
// scope, off every non-special season, mirroring the fan-out add. Idempotent:
// removing what is not held is a success, and it never touches TMDB. The
// catalog row and its assets stay even when this was the last reference:
// untracking never hard-deletes (D-008); the deferred sweep collects
// unreferenced rows once it lands. Nothing is queued here, matching the
// watchlist and rating removals.
//
// opts is empty for every caller but the device command batch (D-040).
func (s *Service) CopyRemove(ctx context.Context, userID int64, targetType, targetID, kind string, opts ...common.WriteOption) error {
	o := common.ResolveWriteOptions(opts)
	id, err := common.ParsePathTarget(targetType, targetID, copyTargets)
	if err != nil {
		return err
	}
	if err := s.AssertAllowedCopyKind(kind); err != nil {
		return err
	}
	return s.DB.InTx(ctx, func(tx db.Tx) error {
		if err := o.Begin(ctx, tx); err != nil {
			return err
		}
		if targetType == "show" {
			return deleteSeasonCopiesForShow(ctx, tx, userID, id, kind)
		}
		return common.DeleteCopy(ctx, tx, userID, targetType, id, kind)
	})
}
