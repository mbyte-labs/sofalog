package lists

import (
	"context"
	"errors"
	"fmt"
	"strings"
	"testing"

	"mbyte.ro/sofalog/features/video/common"
	"mbyte.ro/sofalog/features/video/videotest"
	"mbyte.ro/sofalog/httpx"
)

// Custom lists (D-048).

func newList(t *testing.T, svc *Service, userID int64, name, orderBy, order string) common.CustomList {
	t.Helper()
	list, created, err := svc.CustomListCreate(context.Background(), userID,
		common.CustomListParams{Name: name, OrderBy: orderBy, Order: order})
	if err != nil || !created {
		t.Fatalf("CustomListCreate(%q) = %+v, %v, %v", name, list, created, err)
	}
	return list
}

// listTitles renders a list's page as "Title, Title, …" in the order served.
func listTitles(t *testing.T, svc *Service, userID, listID int64, p CustomListItemsParams) string {
	t.Helper()
	entries, err := svc.CustomListItems(context.Background(), userID, fmt.Sprint(listID), p)
	if err != nil {
		t.Fatalf("CustomListItems: %v", err)
	}
	titles := make([]string, 0, len(entries))
	for _, e := range entries {
		if e.Movie != nil {
			titles = append(titles, e.Movie.Title)
		} else {
			titles = append(titles, e.Show.Name)
		}
	}
	return strings.Join(titles, ", ")
}

func TestCustomListCreateValidates(t *testing.T) {
	t.Parallel()
	svc, _ := detailsService(t, &videotest.ProviderStub{})
	user := videotest.SeedUser(t, svc.DB, "alice")
	ctx := context.Background()

	for name, p := range map[string]common.CustomListParams{
		"no name":          {Name: "   ", OrderBy: "title", Order: "asc"},
		"a long name":      {Name: strings.Repeat("n", 101), OrderBy: "title", Order: "asc"},
		"a long text":      {Name: "ok", Description: strings.Repeat("d", 1001), OrderBy: "title", Order: "asc"},
		"an unknown order": {Name: "ok", OrderBy: "release_date", Order: "asc"},
		"no order":         {Name: "ok", Order: "asc"},
		"a direction":      {Name: "ok", OrderBy: "title", Order: "up"},
	} {
		if _, _, err := svc.CustomListCreate(ctx, user, p); !errors.Is(err, httpx.ErrValidation) {
			t.Errorf("%s: err = %v, want ErrValidation", name, err)
		}
	}

	// Trimmed, and the limit counts characters, not bytes.
	list, _, err := svc.CustomListCreate(ctx, user, common.CustomListParams{
		Name: "  " + strings.Repeat("é", 100) + " ", Description: " kept ", OrderBy: "custom", Order: "desc"})
	if err != nil {
		t.Fatalf("a 100-character name: %v", err)
	}
	if list.Name != strings.Repeat("é", 100) || list.Description != "kept" || list.OrderBy != "custom" || list.Order != "desc" {
		t.Errorf("list = %+v", list)
	}
}

func TestCustomListAddIsATrackingAction(t *testing.T) {
	t.Parallel()
	ctx := context.Background()
	stub := &videotest.ProviderStub{Bodies: map[string]string{"/3/movie/603": videotest.MatrixDetailsBody}}
	svc, _ := detailsService(t, stub)
	user := videotest.SeedUser(t, svc.DB, "alice")
	list := newList(t, svc, user, "Heists", "added", "desc")
	id := fmt.Sprint(list.ID)
	add := common.CustomListItemParams{TrackParams: common.TrackParams{TargetType: "movie", TMDBID: videotest.PtrInt64(603)}}

	// A list that is not there is refused BEFORE the title is fetched.
	if _, err := svc.CustomListAdd(ctx, user, "999", add); !errors.Is(err, httpx.ErrNotFound) {
		t.Fatalf("an unknown list: err = %v, want ErrNotFound", err)
	}
	if n := videotest.CountRows(t, svc.DB, `SELECT COUNT(*) FROM movies`); n != 0 {
		t.Fatalf("a refused add left %d movies in the catalog", n)
	}

	res, err := svc.CustomListAdd(ctx, user, id, add)
	if err != nil || !res.Created || res.TargetType != "movie" {
		t.Fatalf("CustomListAdd = %+v, %v", res, err)
	}
	again, err := svc.CustomListAdd(ctx, user, id, add)
	if err != nil || again.Created {
		t.Fatalf("the second add = %+v, %v — want created=false", again, err)
	}
	// A place on a list alone is a D-008 reference, and nothing else: no
	// watchlist row, no state, nothing queued for TMDB.
	if ref, err := common.MovieReferenced(ctx, svc.DB, res.TargetID); err != nil || !ref {
		t.Errorf("MovieReferenced = %v, %v — want true on a list item alone", ref, err)
	}
	for _, table := range []string{"user_video_watchlist", "user_video_favorites", "user_movie_states", "user_tmdb_sync"} {
		if n := videotest.CountRows(t, svc.DB, `SELECT COUNT(*) FROM `+table); n != 0 {
			t.Errorf("%s holds %d rows, want 0", table, n)
		}
	}

	// A season or an episode is not a list item.
	_, err = svc.CustomListAdd(ctx, user, id, common.CustomListItemParams{
		TrackParams: common.TrackParams{TargetType: "episode", TMDBID: videotest.PtrInt64(1), Season: videotest.PtrInt(1), Episode: videotest.PtrInt(1)}})
	if !errors.Is(err, httpx.ErrValidation) {
		t.Errorf("an episode: err = %v, want ErrValidation", err)
	}

	movieID := fmt.Sprint(res.TargetID)
	for i := 0; i < 2; i++ { // twice: removing an absent item is a success
		if err := svc.CustomListRemove(ctx, user, id, "movie", movieID); err != nil {
			t.Fatalf("CustomListRemove #%d: %v", i+1, err)
		}
	}
	if err := svc.CustomListRemove(ctx, user, "999", "movie", movieID); !errors.Is(err, httpx.ErrNotFound) {
		t.Errorf("removing from an unknown list: err = %v, want ErrNotFound", err)
	}
	if n := videotest.CountRows(t, svc.DB, `SELECT COUNT(*) FROM movies`); n != 1 {
		t.Errorf("movies = %d: removing the item must keep the catalog row", n)
	}
}

// orderFixture is three movies and a show on one list, added in the order
// Charlie, alpha, Bravo, Delta (a show), with Charlie rated 6, Bravo 9 and
// Delta 6.
func orderFixture(t *testing.T, orderBy, order string) (*Service, int64, int64, map[string]common.CustomListItemRef) {
	t.Helper()
	svc, _ := detailsService(t, &videotest.ProviderStub{})
	user := videotest.SeedUser(t, svc.DB, "alice")
	list := videotest.SeedCustomList(t, svc.DB, user, "Order", orderBy, order)
	refs := map[string]common.CustomListItemRef{}
	for i, title := range []string{"Charlie", "alpha", "Bravo"} {
		id := videotest.SeedMovie(t, svc.DB, int64(100+i), title, nil, nil, `{}`).ID
		refs[title] = common.CustomListItemRef{TargetType: "movie", TargetID: id}
		videotest.SeedCustomListItem(t, svc.DB, user, list, "movie", id, fmt.Sprintf("2026-01-0%dT10:00:00Z", i+1), i+1)
	}
	show := videotest.SeedShow(t, svc.DB, 200, "Delta")
	refs["Delta"] = common.CustomListItemRef{TargetType: "show", TargetID: show}
	videotest.SeedCustomListItem(t, svc.DB, user, list, "show", show, "2026-01-04T10:00:00Z", 4)
	videotest.SeedRating(t, svc.DB, user, "movie", refs["Charlie"].TargetID, 6)
	videotest.SeedRating(t, svc.DB, user, "movie", refs["Bravo"].TargetID, 9)
	videotest.SeedRating(t, svc.DB, user, "show", show, 6)
	return svc, user, list, refs
}

func TestCustomListItemsFollowTheListsOwnOrder(t *testing.T) {
	t.Parallel()
	for _, tc := range []struct{ orderBy, order, want string }{
		{"title", "asc", "alpha, Bravo, Charlie, Delta"},
		{"title", "desc", "Delta, Charlie, Bravo, alpha"},
		{"added", "asc", "Charlie, alpha, Bravo, Delta"},
		{"added", "desc", "Delta, Bravo, alpha, Charlie"},
		{"custom", "asc", "Charlie, alpha, Bravo, Delta"},
		{"custom", "desc", "Delta, Bravo, alpha, Charlie"},
		// The user's own rating; equal ratings by title; the unrated one last
		// in BOTH directions.
		{"rating", "asc", "Charlie, Delta, Bravo, alpha"},
		{"rating", "desc", "Bravo, Charlie, Delta, alpha"},
	} {
		t.Run(tc.orderBy+" "+tc.order, func(t *testing.T) {
			t.Parallel()
			svc, user, list, _ := orderFixture(t, tc.orderBy, tc.order)
			if got := listTitles(t, svc, user, list, CustomListItemsParams{}); got != tc.want {
				t.Errorf("order = %s\n   want %s", got, tc.want)
			}
		})
	}

	t.Run("the kind filter and the slice apply after the order", func(t *testing.T) {
		t.Parallel()
		svc, user, list, _ := orderFixture(t, "title", "asc")
		if got := listTitles(t, svc, user, list, CustomListItemsParams{Type: "show"}); got != "Delta" {
			t.Errorf("type=show = %q", got)
		}
		if got := listTitles(t, svc, user, list, CustomListItemsParams{Limit: "2", Offset: "1"}); got != "Bravo, Charlie" {
			t.Errorf("limit 2 offset 1 = %q", got)
		}
		if _, err := svc.CustomListItems(context.Background(), user, fmt.Sprint(list), CustomListItemsParams{Type: "episode"}); !errors.Is(err, httpx.ErrValidation) {
			t.Errorf("type=episode: err = %v, want ErrValidation", err)
		}
	})

	t.Run("another rating of the same title does not reorder or repeat it", func(t *testing.T) {
		t.Parallel()
		svc, user, list, refs := orderFixture(t, "rating", "desc")
		bob := videotest.SeedUser(t, svc.DB, "bob")
		videotest.SeedRating(t, svc.DB, bob, "movie", refs["alpha"].TargetID, 10)
		// Episode 1 shares an id with a movie: its rating must not be read as
		// the movie's (D-013).
		ep := videotest.SeedEpisode(t, svc.DB, refs["Delta"].TargetID, 1, 1, nil)
		videotest.SeedRating(t, svc.DB, user, "episode", ep, 1)
		if got := listTitles(t, svc, user, list, CustomListItemsParams{}); got != "Bravo, Charlie, Delta, alpha" {
			t.Errorf("order = %s", got)
		}
	})
}

func TestCustomListReorder(t *testing.T) {
	t.Parallel()
	ctx := context.Background()
	svc, user, list, refs := orderFixture(t, "custom", "asc")
	id := fmt.Sprint(list)

	// Two of the four are named: they come first, and the other two keep
	// their order after them.
	err := svc.CustomListReorder(ctx, user, id, []common.CustomListItemRef{refs["Delta"], refs["alpha"]})
	if err != nil {
		t.Fatalf("CustomListReorder: %v", err)
	}
	if got := listTitles(t, svc, user, list, CustomListItemsParams{}); got != "Delta, alpha, Charlie, Bravo" {
		t.Errorf("after the reorder = %s", got)
	}
	// The rule a linked device repeats: named 1..n, unnamed n + old position.
	for title, want := range map[string]int{"Delta": 1, "alpha": 2, "Charlie": 3, "Bravo": 5} {
		got := videotest.CountRows(t, svc.DB,
			`SELECT position FROM user_video_list_items WHERE list_id = ? AND target_type = ? AND target_id = ?`,
			list, refs[title].TargetType, refs[title].TargetID)
		if got != want {
			t.Errorf("%s: position = %d, want %d", title, got, want)
		}
	}

	// A title that is not on the list is passed over; one named twice, or a
	// target that is no title, refuses the whole call.
	stranger := common.CustomListItemRef{TargetType: "movie", TargetID: 9999}
	if err := svc.CustomListReorder(ctx, user, id, []common.CustomListItemRef{stranger, refs["Bravo"]}); err != nil {
		t.Fatalf("a reorder naming a stranger: %v", err)
	}
	if got := listTitles(t, svc, user, list, CustomListItemsParams{}); got != "Bravo, Delta, alpha, Charlie" {
		t.Errorf("after the second reorder = %s", got)
	}
	for name, items := range map[string][]common.CustomListItemRef{
		"named twice": {refs["Bravo"], refs["Bravo"]},
		"an episode":  {{TargetType: "episode", TargetID: 1}},
		"no id":       {{TargetType: "movie"}},
	} {
		if err := svc.CustomListReorder(ctx, user, id, items); !errors.Is(err, httpx.ErrValidation) {
			t.Errorf("%s: err = %v, want ErrValidation", name, err)
		}
	}
	if err := svc.CustomListReorder(ctx, user, "999", nil); !errors.Is(err, httpx.ErrNotFound) {
		t.Errorf("an unknown list: err = %v, want ErrNotFound", err)
	}

	// A new item goes last.
	echo := videotest.SeedMovie(t, svc.DB, 300, "Echo", nil, nil, `{}`).ID
	if _, err := svc.CustomListAdd(ctx, user, id, common.CustomListItemParams{
		TrackParams: common.TrackParams{TargetType: "movie", TargetID: &echo}}); err != nil {
		t.Fatalf("CustomListAdd: %v", err)
	}
	if got := listTitles(t, svc, user, list, CustomListItemsParams{}); got != "Bravo, Delta, alpha, Charlie, Echo" {
		t.Errorf("after an add = %s", got)
	}
}

func TestCustomListsSummariseAndStayPrivate(t *testing.T) {
	t.Parallel()
	ctx := context.Background()
	svc, alice, list, refs := orderFixture(t, "title", "asc")
	bob := videotest.SeedUser(t, svc.DB, "bob")
	bobs := videotest.SeedCustomList(t, svc.DB, bob, "Bob's", "title", "asc")
	videotest.SeedCustomListItem(t, svc.DB, bob, bobs, "movie", refs["alpha"].TargetID, "2026-01-01T10:00:00Z", 1)
	empty := newList(t, svc, alice, "Empty", "added", "desc")
	// An item pointing at no catalog row is not an item.
	videotest.SeedCustomListItem(t, svc.DB, alice, list, "movie", 9999, "2026-01-09T10:00:00Z", 9)

	got, err := svc.CustomLists(ctx, alice, CustomListsParams{TargetType: "show", TargetID: fmt.Sprint(refs["Delta"].TargetID)})
	if err != nil {
		t.Fatalf("CustomLists: %v", err)
	}
	if len(got) != 2 || got[0].ID != list || got[1].ID != empty.ID {
		t.Fatalf("lists = %+v, want Alice's two, oldest first", got)
	}
	if got[0].Movies != 3 || got[0].Shows != 1 || !got[0].Contains || got[0].Backdrops == nil {
		t.Errorf("the full list = %+v", got[0])
	}
	if got[1].Movies != 0 || got[1].Shows != 0 || got[1].Contains || got[1].Backdrops == nil || got[1].BackdropsFull == nil {
		t.Errorf("the empty list = %+v", got[1])
	}
	if _, err := svc.CustomLists(ctx, alice, CustomListsParams{TargetType: "episode", TargetID: "1"}); !errors.Is(err, httpx.ErrValidation) {
		t.Errorf("an episode target: err = %v, want ErrValidation", err)
	}

	// Bob's list is not Alice's to read, change or fill — and not a 403: its
	// existence is not hers to learn.
	bobsID := fmt.Sprint(bobs)
	ok := common.CustomListParams{Name: "Mine now", OrderBy: "title", Order: "asc"}
	checks := map[string]error{}
	_, checks["get"] = svc.CustomList(ctx, alice, bobsID)
	_, checks["items"] = svc.CustomListItems(ctx, alice, bobsID, CustomListItemsParams{})
	_, checks["update"] = svc.CustomListUpdate(ctx, alice, bobsID, ok)
	checks["delete"] = svc.CustomListDelete(ctx, alice, bobsID)
	_, checks["add"] = svc.CustomListAdd(ctx, alice, bobsID, common.CustomListItemParams{
		TrackParams: common.TrackParams{TargetType: "movie", TargetID: videotest.PtrInt64(refs["alpha"].TargetID)}})
	checks["remove"] = svc.CustomListRemove(ctx, alice, bobsID, "movie", fmt.Sprint(refs["alpha"].TargetID))
	checks["reorder"] = svc.CustomListReorder(ctx, alice, bobsID, nil)
	for name, err := range checks {
		if !errors.Is(err, httpx.ErrNotFound) {
			t.Errorf("%s on another user's list: err = %v, want ErrNotFound", name, err)
		}
	}
	if n := videotest.CountRows(t, svc.DB, `SELECT COUNT(*) FROM user_video_list_items WHERE list_id = ?`, bobs); n != 1 {
		t.Errorf("Bob's list holds %d items, want his 1", n)
	}
}

func TestCustomListUpdateAndDelete(t *testing.T) {
	t.Parallel()
	ctx := context.Background()
	svc, user, list, _ := orderFixture(t, "custom", "asc")
	id := fmt.Sprint(list)

	updated, err := svc.CustomListUpdate(ctx, user, id, common.CustomListParams{Name: " Renamed ", OrderBy: "title", Order: "desc"})
	if err != nil {
		t.Fatalf("CustomListUpdate: %v", err)
	}
	if updated.Name != "Renamed" || updated.Description != "" || updated.OrderBy != "title" || updated.Order != "desc" {
		t.Errorf("updated = %+v", updated)
	}
	if got := listTitles(t, svc, user, list, CustomListItemsParams{}); got != "Delta, Charlie, Bravo, alpha" {
		t.Errorf("the page after the update = %s", got)
	}
	// Positions survive a change of order: back to custom finds it as it was.
	if _, err := svc.CustomListUpdate(ctx, user, id, common.CustomListParams{Name: "Renamed", OrderBy: "custom", Order: "asc"}); err != nil {
		t.Fatalf("back to custom: %v", err)
	}
	if got := listTitles(t, svc, user, list, CustomListItemsParams{}); got != "Charlie, alpha, Bravo, Delta" {
		t.Errorf("back to custom = %s", got)
	}
	if _, err := svc.CustomListUpdate(ctx, user, id, common.CustomListParams{Name: "", OrderBy: "custom", Order: "asc"}); !errors.Is(err, httpx.ErrValidation) {
		t.Errorf("an empty name: err = %v, want ErrValidation", err)
	}

	if err := svc.CustomListDelete(ctx, user, id); err != nil {
		t.Fatalf("CustomListDelete: %v", err)
	}
	if err := svc.CustomListDelete(ctx, user, id); !errors.Is(err, httpx.ErrNotFound) {
		t.Errorf("deleting it again: err = %v, want ErrNotFound", err)
	}
	if n := videotest.CountRows(t, svc.DB, `SELECT COUNT(*) FROM user_video_list_items`); n != 0 {
		t.Errorf("%d items outlived their list", n)
	}
	// The titles stay: untracking never hard-deletes (D-008).
	if n := videotest.CountRows(t, svc.DB, `SELECT COUNT(*) FROM movies`); n != 3 {
		t.Errorf("movies = %d, want 3", n)
	}
}
