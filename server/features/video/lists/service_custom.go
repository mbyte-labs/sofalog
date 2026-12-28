package lists

import (
	"context"
	"fmt"
	"strconv"
	"time"

	"mbyte.ro/sofalog/db"
	"mbyte.ro/sofalog/features/video/common"
	"mbyte.ro/sofalog/httpx"
)

// Custom lists (D-048): lists the user makes and names, shown under the three
// built-in ones. Four rules hold them:
//
//   - A list stores its own order (title, the user's own rating, date added or
//     a hand-made order; ascending or descending). The items route takes no
//     order parameter: the order is part of what the list is, and the same on
//     the web and on a linked device.
//   - Adding a title is a TRACKING ACTION and a D-008 reference, exactly as
//     watchlisting is: an untracked tmdb_id materialises the movie or the whole
//     show and syncs its asset set, and a title that is only on a custom list
//     is kept.
//   - Nothing here reaches TMDB's account API — a custom list is never
//     mirrored (D-029 covers ratings, the watchlist and favorites only) — and a
//     list item does not put its title on the active refresh cadence.
//   - The page shares the watchlist's card and projection, not a copy of them.
//
// Every write takes opts, empty for every caller but the device command batch
// (D-040), which replays a phone's list changes through these functions.

// CustomListEntry is one card on a custom list's page: the watchlist card's
// shape exactly, with AddedAt the instant the title joined the list.
type CustomListEntry = WatchlistEntry

// CustomListSummary is a custom list with what the Lists page shows of it:
// its counts and a few backdrops, like a built-in list's card.
type CustomListSummary struct {
	common.CustomList
	Movies int `json:"movies"`
	Shows  int `json:"shows"`
	// Grid-sized (w300) and full-size (w1280) backdrops of the most recently
	// added items, parallel arrays of at most listArtMax. Never null.
	Backdrops     []string `json:"backdrops"`
	BackdropsFull []string `json:"backdrops_full"`
	// Whether the list holds the target the request asked about
	// (target_type + target_id); false when it asked about none.
	Contains bool `json:"contains"`
}

// CustomListsParams carries GET /video/custom-lists' query as received.
type CustomListsParams struct {
	TargetType string // "" | movie | show — with TargetID, the title to mark lists for
	TargetID   string
}

// CustomListItemsParams carries GET /video/custom-lists/{id}/items' query.
type CustomListItemsParams struct {
	Type   string // "" | all | movie | show
	Limit  string // positive integer; "" = unlimited
	Offset string // non-negative integer; "" = 0
}

// parseListID reads a list id out of a path.
func parseListID(raw string) (int64, error) {
	id, err := strconv.ParseInt(raw, 10, 64)
	if err != nil || id < 1 {
		return 0, fmt.Errorf("%w: the list id must be a positive integer", httpx.ErrValidation)
	}
	return id, nil
}

// CustomLists is GET /video/custom-lists: every list of this user, oldest
// first, each with its counts and backdrops. Naming a target marks the lists
// that hold it. A pure local read — never a provider call.
func (s *Service) CustomLists(ctx context.Context, userID int64, p CustomListsParams) ([]CustomListSummary, error) {
	holding := map[int64]bool{}
	if p.TargetType != "" || p.TargetID != "" {
		targetID, err := common.ParsePathTarget(p.TargetType, p.TargetID, common.CustomListTargets)
		if err != nil {
			return nil, err
		}
		if holding, err = customListsHolding(ctx, s.DB, userID, p.TargetType, targetID); err != nil {
			return nil, err
		}
	}

	rows, err := common.ListCustomLists(ctx, s.DB, userID)
	if err != nil {
		return nil, err
	}
	counts, err := countCustomListTargets(ctx, s.DB, userID)
	if err != nil {
		return nil, err
	}

	// The empty literal keeps the contract a bare array — never encode null.
	out := make([]CustomListSummary, 0, len(rows))
	for _, row := range rows {
		sum, err := s.customListSummary(ctx, row, counts)
		if err != nil {
			return nil, err
		}
		sum.Contains = holding[row.ID]
		out = append(out, sum)
	}
	return out, nil
}

// customListSummary projects one list with its counts and its newest items'
// backdrops — "most recently added" whatever the list's own order, like the
// built-in cards.
func (s *Service) customListSummary(ctx context.Context, row common.CustomListRow, counts []customListCount) (CustomListSummary, error) {
	sum := CustomListSummary{CustomList: common.CustomListFromRow(row)}
	for _, c := range counts {
		if c.ListID != row.ID {
			continue
		}
		if c.TargetType == "show" {
			sum.Shows = c.N
		} else {
			sum.Movies = c.N
		}
	}
	newest, err := listCustomListTargets(ctx, s.DB, customListFilter{
		UserID: row.UserID, ListID: row.ID, OrderBy: "added", Desc: true, Type: "all", Limit: listArtScan,
	})
	if err != nil {
		return CustomListSummary{}, err
	}
	sum.Backdrops, sum.BackdropsFull, err = s.listBackdrops(ctx, newest)
	return sum, err
}

// CustomList is GET /video/custom-lists/{id}: one list, as the Lists page
// states it. Another user's list is a 404.
func (s *Service) CustomList(ctx context.Context, userID int64, listID string) (CustomListSummary, error) {
	id, err := parseListID(listID)
	if err != nil {
		return CustomListSummary{}, err
	}
	row, err := common.GetCustomList(ctx, s.DB, userID, id)
	if err != nil {
		return CustomListSummary{}, err
	}
	counts, err := countCustomListTargets(ctx, s.DB, userID)
	if err != nil {
		return CustomListSummary{}, err
	}
	return s.customListSummary(ctx, row, counts)
}

// CustomListItems is GET /video/custom-lists/{id}/items: the list's titles in
// the list's own order, projected the way the watchlist projects its cards.
func (s *Service) CustomListItems(ctx context.Context, userID int64, listID string, p CustomListItemsParams) ([]CustomListEntry, error) {
	id, err := parseListID(listID)
	if err != nil {
		return nil, err
	}
	// order_by and order are the list's: parseListPage is asked only about the
	// kind filter and the slice.
	page, err := parseListPage("", "", p.Type, p.Limit, p.Offset)
	if err != nil {
		return nil, err
	}
	row, err := common.GetCustomList(ctx, s.DB, userID, id)
	if err != nil {
		return nil, err
	}
	targets, err := listCustomListTargets(ctx, s.DB, customListFilter{
		UserID:  userID,
		ListID:  row.ID,
		OrderBy: row.OrderBy,
		Desc:    row.OrderDir == "desc",
		Type:    page.Type,
		Limit:   page.Limit,
		Offset:  page.Offset,
	})
	if err != nil {
		return nil, err
	}
	return s.projectListEntries(ctx, userID, targets)
}

// CustomListCreate makes a list. The second result is false when the list
// already existed — only possible for the device command batch, which names
// the list by the phone's own id and may send it twice.
func (s *Service) CustomListCreate(ctx context.Context, userID int64, p common.CustomListParams, opts ...common.WriteOption) (common.CustomList, bool, error) {
	o := common.ResolveWriteOptions(opts)
	p, err := common.NormaliseCustomList(p)
	if err != nil {
		return common.CustomList{}, false, err
	}
	uid := p.UID
	if uid == "" {
		if uid, err = common.NewCustomListUID(); err != nil {
			return common.CustomList{}, false, err
		}
	}
	if !common.ValidCustomListUID(uid) {
		return common.CustomList{}, false, fmt.Errorf("%w: the list id is 1 to %d characters", httpx.ErrValidation, common.CustomListUIDMax)
	}

	now := s.Now().UTC().Format(time.RFC3339)
	var row common.CustomListRow
	var created bool
	err = s.DB.InTx(ctx, func(tx db.Tx) error {
		if err := o.Begin(ctx, tx); err != nil {
			return err
		}
		var err error
		row, created, err = common.InsertCustomList(ctx, tx, common.CustomListRow{
			UserID: userID, UID: uid, Name: p.Name, Description: p.Description,
			OrderBy: p.OrderBy, OrderDir: p.Order, CreatedAt: o.Stamp(now), UpdatedAt: now,
		})
		return err
	})
	if err != nil {
		return common.CustomList{}, false, err
	}
	return common.CustomListFromRow(row), created, nil
}

// CustomListUpdate rewrites a list's name, description and order. All four
// are stated: an empty description clears it. The items are untouched, and so
// are their positions — a list switched away from the custom order and back
// finds it as it was.
func (s *Service) CustomListUpdate(ctx context.Context, userID int64, listID string, p common.CustomListParams, opts ...common.WriteOption) (common.CustomList, error) {
	o := common.ResolveWriteOptions(opts)
	id, err := parseListID(listID)
	if err != nil {
		return common.CustomList{}, err
	}
	if p, err = common.NormaliseCustomList(p); err != nil {
		return common.CustomList{}, err
	}

	now := s.Now().UTC().Format(time.RFC3339)
	var row common.CustomListRow
	err = s.DB.InTx(ctx, func(tx db.Tx) error {
		if err := o.Begin(ctx, tx); err != nil {
			return err
		}
		found, err := common.UpdateCustomList(ctx, tx, userID, id, p.Name, p.Description, p.OrderBy, p.Order, now)
		if err != nil {
			return err
		}
		if !found {
			return fmt.Errorf("%w: no such list", httpx.ErrNotFound)
		}
		row, err = common.GetCustomListTx(ctx, tx, userID, id)
		return err
	})
	if err != nil {
		return common.CustomList{}, err
	}
	return common.CustomListFromRow(row), nil
}

// CustomListDelete removes a list and its items. The titles stay in the
// catalog: untracking never hard-deletes (D-008). A list that is not there is
// a 404 — it names one row, like a watch delete.
func (s *Service) CustomListDelete(ctx context.Context, userID int64, listID string, opts ...common.WriteOption) error {
	o := common.ResolveWriteOptions(opts)
	id, err := parseListID(listID)
	if err != nil {
		return err
	}
	return s.DB.InTx(ctx, func(tx db.Tx) error {
		if err := o.Begin(ctx, tx); err != nil {
			return err
		}
		found, err := common.DeleteCustomList(ctx, tx, userID, id)
		if err != nil {
			return err
		}
		if !found {
			return fmt.Errorf("%w: no such list", httpx.ErrNotFound)
		}
		return nil
	})
}

// CustomListAdd puts a movie or show on a list. Adding a title already on it
// is a no-op reported as created=false. The list is looked up BEFORE the
// target is resolved: resolving an untracked title fetches it and writes its
// catalog rows, and a call refused only afterwards would leave a title nothing
// references.
func (s *Service) CustomListAdd(ctx context.Context, userID int64, listID string, p common.CustomListItemParams, opts ...common.WriteOption) (common.TrackResult, error) {
	o := common.ResolveWriteOptions(opts)
	id, err := parseListID(listID)
	if err != nil {
		return common.TrackResult{}, err
	}
	if p.Position != nil && *p.Position < 1 {
		return common.TrackResult{}, fmt.Errorf("%w: position must be a positive integer", httpx.ErrValidation)
	}
	if _, err := common.GetCustomList(ctx, s.DB, userID, id); err != nil {
		return common.TrackResult{}, err
	}
	target, err := s.ResolveTrackedTarget(ctx, p.TrackParams, common.CustomListTargets)
	if err != nil {
		return common.TrackResult{}, err
	}

	now := s.Now().UTC().Format(time.RFC3339)
	var created bool
	err = s.DB.InTx(ctx, func(tx db.Tx) error {
		if err := o.Begin(ctx, tx); err != nil {
			return err
		}
		// Again, inside the transaction: the list may have gone since the
		// lookup above, and the insert must not answer that with a foreign-key
		// failure.
		if _, err := common.GetCustomListTx(ctx, tx, userID, id); err != nil {
			return err
		}
		var err error
		created, err = common.InsertCustomListItem(ctx, tx, userID, id, target.TargetType, target.TargetID, o.Stamp(now), p.Position)
		return err
	})
	if err != nil {
		return common.TrackResult{}, err
	}
	if !o.DeferAssets {
		s.SyncTargetAssets(ctx, target)
	}
	return common.TrackResult{Created: created, TargetType: target.TargetType, TargetID: target.TargetID}, nil
}

// CustomListRemove takes a title off a list. Idempotent on the title —
// removing what is not on the list is a success — and a 404 only for a list
// that is not there. Never a provider call; the catalog row stays (D-008).
func (s *Service) CustomListRemove(ctx context.Context, userID int64, listID, targetType, targetID string, opts ...common.WriteOption) error {
	o := common.ResolveWriteOptions(opts)
	id, err := parseListID(listID)
	if err != nil {
		return err
	}
	target, err := common.ParsePathTarget(targetType, targetID, common.CustomListTargets)
	if err != nil {
		return err
	}
	return s.DB.InTx(ctx, func(tx db.Tx) error {
		if err := o.Begin(ctx, tx); err != nil {
			return err
		}
		if _, err := common.GetCustomListTx(ctx, tx, userID, id); err != nil {
			return err
		}
		_, err := common.DeleteCustomListItem(ctx, tx, userID, id, targetType, target)
		return err
	})
}

// maxReorderItems bounds one reorder's body. A list longer than this is
// reordered in the same call all the same: the items it does not name keep
// their order after the named ones.
const maxReorderItems = 5000

// CustomListReorder sets a list's hand-made order: the named items come first,
// in the order given, and any item not named keeps its place after them
// (common.ReorderCustomListItems). An item that is not on the list is passed
// over, so a reorder sent from a stale page still applies. The positions are
// stored whatever the list's order is; they show once it is "custom".
func (s *Service) CustomListReorder(ctx context.Context, userID int64, listID string, items []common.CustomListItemRef, opts ...common.WriteOption) error {
	o := common.ResolveWriteOptions(opts)
	id, err := parseListID(listID)
	if err != nil {
		return err
	}
	if len(items) > maxReorderItems {
		return fmt.Errorf("%w: a reorder names at most %d items", httpx.ErrValidation, maxReorderItems)
	}
	seen := make(map[common.CustomListItemRef]bool, len(items))
	for _, it := range items {
		if it.TargetType != "movie" && it.TargetType != "show" {
			return fmt.Errorf("%w: target_type must be one of movie, show", httpx.ErrValidation)
		}
		if it.TargetID < 1 {
			return fmt.Errorf("%w: target_id must be a positive integer", httpx.ErrValidation)
		}
		if seen[it] {
			return fmt.Errorf("%w: %s %d is named twice", httpx.ErrValidation, it.TargetType, it.TargetID)
		}
		seen[it] = true
	}
	return s.DB.InTx(ctx, func(tx db.Tx) error {
		if err := o.Begin(ctx, tx); err != nil {
			return err
		}
		if _, err := common.GetCustomListTx(ctx, tx, userID, id); err != nil {
			return err
		}
		return common.ReorderCustomListItems(ctx, tx, userID, id, items)
	})
}
