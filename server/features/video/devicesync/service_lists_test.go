package devicesync

import (
	"encoding/json"
	"testing"

	"mbyte.ro/sofalog/features/video/videotest"
)

// Custom lists over the linked protocol (D-048): the six command types, the
// snapshot's `lists`, and the hold a list command places.

const listA = `"listId":"list-a"`

// listsJSON renders the snapshot's custom lists as they are served.
func listsJSON(t *testing.T, s *Snapshot) string {
	t.Helper()
	body, err := json.Marshal(s.Lists)
	if err != nil {
		t.Fatalf("encoding the lists: %v", err)
	}
	return string(body)
}

func TestCommandsCustomListLifecycle(t *testing.T) {
	svc, _ := commandService(t, bothTitles())
	user := videotest.SeedUser(t, svc.DB, "alice")

	results := apply(t, svc, user,
		cmd("l1", "listCreate", listA+`,"name":" Heists ","description":"In order","orderBy":"custom","order":"asc","at":"2026-08-08T10:00:00Z"`),
		// Neither title is in the library: the add brings each in.
		cmd("l2", "listAdd", listA+`,`+movie603+`,"position":1,"at":"2026-08-08T10:05:00Z"`),
		cmd("l3", "listAdd", listA+`,`+show1396+`,"position":2,"at":"2026-08-08T10:06:00Z"`),
		cmd("l4", "listReorder", listA+`,"items":[{"target":"show","tmdbId":1396},{"target":"movie","tmdbId":603}]`),
		// A second create of the same id is one list.
		cmd("l5", "listCreate", listA+`,"name":"Other","orderBy":"title","order":"asc","at":"2026-08-09T10:00:00Z"`),
	)
	wantStatuses(t, results, "l1:applied l2:applied l3:applied l4:applied l5:alreadyApplied")

	snap := snapshotFor(t, svc, user)
	const wantLists = `[{"id":"list-a","name":"Heists","description":"In order","orderBy":"custom","order":"asc","createdAt":"2026-08-08T10:00:00Z"}]`
	if got := listsJSON(t, snap); got != wantLists {
		t.Errorf("lists:\n got %s\nwant %s", got, wantLists)
	}
	// The instants and the positions are the device's own, so the snapshot it
	// pulls next is the state it already holds.
	const wantTitles = `{"movies":[{"tmdbId":603,"title":"The Matrix","lists":[{"id":"list-a","addedAt":"2026-08-08T10:05:00Z","position":2}]}],` +
		`"shows":[{"tmdbId":1396,"title":"Breaking Bad","lists":[{"id":"list-a","addedAt":"2026-08-08T10:06:00Z","position":1}]}]}`
	if got := titlesJSON(t, snap); got != wantTitles {
		t.Errorf("titles:\n got %s\nwant %s", got, wantTitles)
	}
	if again, err := svc.Snapshot(t.Context(), user, snap.Revision); err != nil || again != nil {
		t.Errorf("the same revision: %v, %v — want no body", again, err)
	}

	results = apply(t, svc, user,
		cmd("l6", "listUpdate", listA+`,"name":"Capers","orderBy":"rating","order":"desc"`),
		cmd("l7", "listRemove", listA+`,`+movie603),
		cmd("l8", "listRemove", listA+`,`+movie603),
		// A reorder naming a title the list no longer holds, and one the
		// server has never seen, passes them over.
		cmd("l9", "listReorder", listA+`,"items":[{"target":"movie","tmdbId":603},{"target":"movie","tmdbId":999},{"target":"show","tmdbId":1396}]`),
	)
	wantStatuses(t, results, "l6:applied l7:applied l8:applied l9:applied")
	after := snapshotFor(t, svc, user)
	if after.Revision == snap.Revision {
		t.Error("the revision did not move with a list's name")
	}
	if got, want := listsJSON(t, after), `[{"id":"list-a","name":"Capers","orderBy":"rating","order":"desc","createdAt":"2026-08-08T10:00:00Z"}]`; got != want {
		t.Errorf("lists after the update:\n got %s\nwant %s", got, want)
	}
	if len(after.Movies) != 0 {
		t.Errorf("the movie still has state: %+v", after.Movies)
	}

	results = apply(t, svc, user,
		cmd("l10", "listDelete", listA),
		cmd("l11", "listDelete", listA),
		cmd("l12", "listRemove", listA+`,`+show1396),
	)
	wantStatuses(t, results, "l10:applied l11:alreadyApplied l12:alreadyApplied")
	gone := snapshotFor(t, svc, user)
	if got := listsJSON(t, gone); got != `[]` {
		t.Errorf("lists after the delete = %s, want []", got)
	}
	if len(gone.Shows) != 0 {
		t.Errorf("the show kept its place on a deleted list: %+v", gone.Shows)
	}
	// The titles stay in the catalog (D-008).
	if n := videotest.CountRows(t, svc.DB, `SELECT COUNT(*) FROM movies`); n != 1 {
		t.Errorf("movies = %d, want 1", n)
	}
}

func TestCommandsUnknownListIsRefusedBeforeItsTitleIsFetched(t *testing.T) {
	stub := bothTitles()
	svc, _ := commandService(t, stub)
	user := videotest.SeedUser(t, svc.DB, "alice")

	results := apply(t, svc, user,
		cmd("l1", "listAdd", listA+`,`+movie603+`,"at":"2026-08-08T10:05:00Z"`),
		cmd("l2", "listUpdate", listA+`,"name":"Capers","orderBy":"rating","order":"desc"`),
		cmd("l3", "listReorder", listA+`,"items":[]`),
	)
	wantStatuses(t, results, "l1:refused/not_found l2:refused/not_found l3:refused/not_found")
	if n := stub.CallCount("/3/movie/603"); n != 0 {
		t.Errorf("TMDB was asked %d times for a title whose list does not exist", n)
	}
	if n := videotest.CountRows(t, svc.DB, `SELECT COUNT(*) FROM movies`); n != 0 {
		t.Errorf("a refused listAdd left %d movies in the catalog", n)
	}

	// Another user's list is not this user's: the same id is unknown to them.
	bob := videotest.SeedUser(t, svc.DB, "bob")
	wantStatuses(t, apply(t, svc, bob,
		cmd("b1", "listCreate", listA+`,"name":"Bob's","orderBy":"title","order":"asc","at":"2026-08-08T10:00:00Z"`)), "b1:applied")
	wantStatuses(t, apply(t, svc, user,
		cmd("l4", "listUpdate", listA+`,"name":"Mine","orderBy":"title","order":"asc"`),
		cmd("l5", "listDelete", listA)), "l4:refused/not_found l5:alreadyApplied")
	if n := videotest.CountRows(t, svc.DB, `SELECT COUNT(*) FROM user_video_lists WHERE name = 'Bob''s'`); n != 1 {
		t.Errorf("Bob's list was touched: %d rows", n)
	}
}

func TestCommandsARetryHoldsItsList(t *testing.T) {
	svc, clock := commandService(t, bothTitles())
	user := videotest.SeedUser(t, svc.DB, "alice")

	// The create is stamped an hour ahead of the server: it waits, and so does
	// everything queued behind it on that list — but not a command on another
	// list, nor one on the same title that names no list.
	results := apply(t, svc, user,
		cmd("l1", "listCreate", listA+`,"name":"Heists","orderBy":"title","order":"asc","at":"2026-08-19T13:00:00Z"`),
		cmd("l2", "listAdd", listA+`,`+movie603+`,"at":"2026-08-19T11:00:00Z"`),
		cmd("l3", "listCreate", `"listId":"list-b","name":"Other","orderBy":"title","order":"asc","at":"2026-08-19T11:00:00Z"`),
		cmd("l4", "listReorder", listA+`,"items":[]`),
		cmd("l5", "watchlistAdd", show1396+`,"at":"2026-08-19T11:00:00Z"`),
	)
	wantStatuses(t, results, "l1:retry/clock_ahead l2:retry/held_back l3:applied l4:retry/held_back l5:applied")

	// The listAdd held its title too: a later command on the movie waits.
	wantStatuses(t, apply(t, svc, user,
		cmd("l1", "listCreate", listA+`,"name":"Heists","orderBy":"title","order":"asc","at":"2026-08-19T13:00:00Z"`),
		cmd("l2", "listAdd", listA+`,`+movie603+`,"at":"2026-08-19T11:00:00Z"`),
		cmd("l6", "watchlistAdd", movie603+`,"at":"2026-08-19T11:00:00Z"`),
	), "l1:retry/clock_ahead l2:retry/held_back l6:retry/held_back")

	// Once the server's clock has passed the instant, the queue drains in order.
	*clock = clock.Add(2 * 60 * 60 * 1e9)
	wantStatuses(t, apply(t, svc, user,
		cmd("l1", "listCreate", listA+`,"name":"Heists","orderBy":"title","order":"asc","at":"2026-08-19T13:00:00Z"`),
		cmd("l2", "listAdd", listA+`,`+movie603+`,"at":"2026-08-19T11:00:00Z"`),
		cmd("l4", "listReorder", listA+`,"items":[]`),
		cmd("l6", "watchlistAdd", movie603+`,"at":"2026-08-19T11:00:00Z"`),
	), "l1:applied l2:applied l4:applied l6:applied")
	// With no position sent, the item goes last: 1 on an empty list.
	if got := videotest.CountRows(t, svc.DB, `SELECT position FROM user_video_list_items`); got != 1 {
		t.Errorf("position = %d, want 1", got)
	}
}

func TestCommandsCustomListEnvelope(t *testing.T) {
	svc, _ := commandService(t, bothTitles())
	user := videotest.SeedUser(t, svc.DB, "alice")
	wantStatuses(t, apply(t, svc, user,
		cmd("l0", "listCreate", listA+`,"name":"Heists","orderBy":"title","order":"asc","at":"2026-08-08T10:00:00Z"`),
		cmd("l1", "listAdd", movie603+`,"at":"2026-08-08T10:05:00Z"`),
		cmd("l2", "listAdd", listA+`,`+movie603+`,"position":0,"at":"2026-08-08T10:05:00Z"`),
		cmd("l3", "listAdd", listA+`,`+s1e1+`,"at":"2026-08-08T10:05:00Z"`),
		cmd("l4", "listUpdate", listA+`,"name":"","orderBy":"title","order":"asc"`),
		cmd("l5", "listReorder", listA+`,"items":[{"target":"movie","tmdbId":603},{"target":"movie","tmdbId":603}]`),
	), "l0:applied l1:refused/validation l2:refused/validation l3:refused/validation l4:refused/validation l5:refused/validation")
	if n := videotest.CountRows(t, svc.DB, `SELECT COUNT(*) FROM movies`); n != 0 {
		t.Errorf("a refused command left %d movies in the catalog", n)
	}
}
