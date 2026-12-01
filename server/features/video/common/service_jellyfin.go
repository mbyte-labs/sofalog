package common

import (
	"context"
	"fmt"
	"slices"
	"strings"

	"mbyte.ro/sofalog/httpx"
)

// CopyKinds is the copy kinds the UI offers, and the enforceable subset of the
// kind CHECK in user_video_copies. The web's 422 message is generated from
// this list, and the backup-file importer validates a file's copies against
// it (D-040) — one list, so the two cannot drift.
var CopyKinds = []string{"jellyfin", "dvd", "bluray", "uhd", "physical", "digital"}

// JellyfinCopyKind is the one kind a library scan can own (D-033).
const JellyfinCopyKind = "jellyfin"

// AssertAllowedCopyKind refuses an unknown kind — and, while a Jellyfin server
// is configured, the `jellyfin` kind itself: the scan owns it then (D-033), and
// a hand-set row would be overwritten by the next scan anyway, so accepting it
// would only lie for a few hours.
//
// On Core because two features apply it: the copies writes, and the device
// command batch (D-040), which asks before it spends a TMDB call on a command
// the write would refuse anyway.
func (s *Core) AssertAllowedCopyKind(kind string) error {
	if !slices.Contains(CopyKinds, kind) {
		return fmt.Errorf("%w: kind must be one of %s", httpx.ErrValidation,
			strings.Join(CopyKinds, ", "))
	}
	if kind == JellyfinCopyKind && s.JellyfinSynced() {
		return fmt.Errorf("%w: the Jellyfin copy is managed by the Jellyfin library scan", httpx.ErrValidation)
	}
	return nil
}

// JellyfinSynced reports whether the scan owns the jellyfin copy kind — true
// exactly when a server is configured. Nil-safe for a hand-built test Service.
func (s *Core) JellyfinSynced() bool {
	return s.Jellyfin != nil && s.Jellyfin.Configured()
}

// MergeJellyfin is the one rule for reading the scan into a copies list. When
// the scan owns the kind, a hand-set `jellyfin` row is ignored (it predates
// the server, or somebody wrote it around the API) and the scan's answer is
// what the list says. Keeps the store's kind order.
func MergeJellyfin(kinds []string, present bool) []string {
	out := make([]string, 0, len(kinds)+1)
	for _, k := range kinds {
		if k != "jellyfin" {
			out = append(out, k)
		}
	}
	if present {
		out = append(out, "jellyfin")
		slices.Sort(out)
	}
	return out
}

// CopiesFor is what every details projection calls for a movie's or a
// season's copies: the user's own kinds, with the jellyfin kind taken from
// the scan when a server is configured. Always a non-nil slice. The second
// value is the season's episode-file count on the server — nil when the scan
// does not own the kind or the target is not there, so a page can tell a
// complete season from a partial one; always nil for a movie.
func (s *Core) CopiesFor(ctx context.Context, userID int64, targetType string, targetID int64) ([]string, *int, error) {
	kinds, err := UserTargetCopies(ctx, s.DB, userID, targetType, targetID)
	if err != nil {
		return nil, nil, err
	}
	if !s.JellyfinSynced() {
		return kinds, nil, nil
	}
	present, episodes, err := jellyfinEntryFor(ctx, s.DB, targetType, targetID)
	if err != nil {
		return nil, nil, err
	}
	var count *int
	if present && targetType == "season" {
		count = &episodes
	}
	return MergeJellyfin(kinds, present), count, nil
}

// SeasonCopiesFor is CopiesFor for the show page's per-season map. The
// second map carries the episode-file count of every season the server holds,
// keyed by season number; empty when the scan does not own the kind.
func (s *Core) SeasonCopiesFor(ctx context.Context, userID, showTMDBID int64) (map[int][]string, map[int]int, error) {
	copies, err := seasonCopiesByShow(ctx, s.DB, userID, showTMDBID)
	if err != nil {
		return nil, nil, err
	}
	if !s.JellyfinSynced() {
		return copies, map[int]int{}, nil
	}
	present, err := jellyfinSeasonsByShow(ctx, s.DB, showTMDBID)
	if err != nil {
		return nil, nil, err
	}
	merged := make(map[int][]string, len(copies)+len(present))
	for number, kinds := range copies {
		_, ok := present[number]
		merged[number] = MergeJellyfin(kinds, ok)
	}
	for number := range present {
		if _, ok := merged[number]; !ok {
			merged[number] = []string{"jellyfin"}
		}
	}
	return merged, present, nil
}
