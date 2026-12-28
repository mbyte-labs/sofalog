package restore

import (
	"context"
	"encoding/json"
	"fmt"
	"strings"
	"testing"

	"mbyte.ro/sofalog/db"
	"mbyte.ro/sofalog/features/video/devicesync"
	"mbyte.ro/sofalog/features/video/videotest"
)

// The backup-file importer and custom lists (D-048).

// listState renders every custom list and item of the database, one line
// each, so a test can state the whole of it.
func listState(t *testing.T, database *db.DB) string {
	t.Helper()
	var out []string
	rows, err := database.Read(context.Background(), `
SELECT l.user_id, l.uid, l.name, l.description, l.order_by, l.order_dir, l.created_at
FROM user_video_lists l ORDER BY l.user_id, l.uid`)
	if err != nil {
		t.Fatalf("reading lists: %v", err)
	}
	for rows.Next() {
		var user int64
		var uid, name, desc, orderBy, dir, at string
		if err := rows.Scan(&user, &uid, &name, &desc, &orderBy, &dir, &at); err != nil {
			t.Fatalf("scanning: %v", err)
		}
		out = append(out, fmt.Sprintf("list u%d %s %q %q %s %s %s", user, uid, name, desc, orderBy, dir, at))
	}
	rows.Close()
	rows, err = database.Read(context.Background(), `
SELECT li.user_id, l.uid, li.target_type, li.target_id, li.added_at, li.position
FROM user_video_list_items li JOIN user_video_lists l ON l.id = li.list_id
ORDER BY li.user_id, l.uid, li.target_type, li.target_id`)
	if err != nil {
		t.Fatalf("reading items: %v", err)
	}
	for rows.Next() {
		var user, target int64
		var uid, kind, at string
		var position int
		if err := rows.Scan(&user, &uid, &kind, &target, &at, &position); err != nil {
			t.Fatalf("scanning: %v", err)
		}
		out = append(out, fmt.Sprintf("item u%d %s %s %d %s %d", user, uid, kind, target, at, position))
	}
	rows.Close()
	return strings.Join(out, "\n")
}

// listsDoc is a version 2 file: its custom lists, then the two title lists.
func listsDoc(lists, movies, shows string) json.RawMessage {
	return json.RawMessage(fmt.Sprintf(
		`{"format": "sofalog-backup", "schemaVersion": 2, "lists": [%s], "movies": [%s], "shows": [%s]}`, lists, movies, shows))
}

func TestBackupImportMakesATitlesListsTheFiles(t *testing.T) {
	t.Parallel()
	svc, alice := restoreService(t, &videotest.ProviderStub{})
	bob := videotest.SeedUser(t, svc.DB, "bob")
	movie := seedMatrix(t, svc)
	other := videotest.SeedMovie(t, svc.DB, 27205, "Inception", nil, nil, `{"external_ids": {}, "images": {}}`).ID
	showID, _, _ := seedBreakingBad(t, svc)

	// Alice holds a list the file renames, one it does not name, and the
	// movie on both; Bob holds a list under the very id the file uses.
	kept := videotest.SeedCustomList(t, svc.DB, alice, "kept", "title", "asc")     // uid-kept
	untold := videotest.SeedCustomList(t, svc.DB, alice, "untold", "title", "asc") // uid-untold
	bobs := videotest.SeedCustomList(t, svc.DB, bob, "kept", "added", "desc")      // Bob's uid-kept
	videotest.SeedCustomListItem(t, svc.DB, alice, kept, "movie", movie, t1, 7)    // the file moves it
	videotest.SeedCustomListItem(t, svc.DB, alice, untold, "movie", movie, t1, 1)  // the file lacks it: removed
	videotest.SeedCustomListItem(t, svc.DB, alice, untold, "movie", other, t1, 2)  // a title the file does not name
	videotest.SeedCustomListItem(t, svc.DB, bob, bobs, "movie", movie, t1, 1)      // not this user's

	file := listsDoc(
		`{"id": "uid-kept", "name": "Renamed", "description": "Now described", "orderBy": "custom", "order": "desc", "createdAt": "`+t2+`"},
		 {"id": "uid-new", "name": "New", "orderBy": "rating", "order": "asc", "createdAt": "`+t3+`"},
		 {"id": "uid-empty", "name": "Empty", "orderBy": "added", "order": "asc", "createdAt": "`+t1+`"}`,
		`{"tmdbId": 603, "title": "The Matrix", "lists": [
			{"id": "uid-kept", "addedAt": "`+t2+`", "position": 2},
			{"id": "uid-new", "addedAt": "`+t3+`", "position": 1},
			{"id": "uid-gone", "addedAt": "`+t3+`", "position": 1}]}`,
		`{"tmdbId": 1396, "title": "Breaking Bad", "lists": [{"id": "uid-new", "addedAt": "`+t3+`", "position": 2}]}`)

	job := runImport(t, svc, alice, file)
	r := job.Report
	if r.ListsUpserted != 3 || r.ListItemsInserted != 2 || r.SkippedTotal != 1 || r.SkippedByReason[skipUnknownList] != 1 {
		t.Errorf("report = %+v", r)
	}
	want := strings.Join([]string{
		`list u1 uid-empty "Empty" "" added asc ` + t1,
		`list u1 uid-kept "Renamed" "Now described" custom desc ` + t2,
		`list u1 uid-new "New" "" rating asc ` + t3,
		`list u1 uid-untold "untold" "" title asc 2026-01-01T10:00:00Z`,
		`list u2 uid-kept "kept" "" added desc 2026-01-01T10:00:00Z`,
		fmt.Sprintf(`item u1 uid-kept movie %d %s 2`, movie, t2),
		fmt.Sprintf(`item u1 uid-new movie %d %s 1`, movie, t3),
		fmt.Sprintf(`item u1 uid-new show %d %s 2`, showID, t3),
		fmt.Sprintf(`item u1 uid-untold movie %d %s 2`, other, t1),
		fmt.Sprintf(`item u2 uid-kept movie %d %s 1`, movie, t1),
	}, "\n")
	if got := listState(t, svc.DB); got != want {
		t.Errorf("lists after the import:\n%s\nwant:\n%s", got, want)
	}
	if alice != 1 || bob != 2 {
		t.Fatalf("fixture: users %d and %d must be 1 and 2", alice, bob)
	}

	// The same file again changes nothing and counts nothing.
	again := runImport(t, svc, alice, file)
	if again.Report.ListsUpserted != 0 || again.Report.ListItemsInserted != 0 {
		t.Errorf("the second run's report = %+v", again.Report)
	}
	if got := listState(t, svc.DB); got != want {
		t.Errorf("the second run changed the lists:\n%s", got)
	}

	// The server's own file restores to the state it was written from.
	sync := devicesync.NewService(svc.Core, devicesync.Writers{}, nil)
	snapshot, err := sync.Snapshot(context.Background(), alice, "")
	if err != nil || snapshot == nil {
		t.Fatalf("Snapshot = %v, %v", snapshot, err)
	}
	backup, _, err := sync.BackupFile(context.Background(), alice)
	if err != nil {
		t.Fatalf("BackupFile: %v", err)
	}
	own, err := json.Marshal(backup)
	if err != nil {
		t.Fatalf("encoding the backup file: %v", err)
	}
	if round := runImport(t, svc, alice, own); round.Report.SkippedTotal != 0 || round.Report.ListsUpserted != 0 || round.Report.ListItemsInserted != 0 {
		t.Errorf("the server's own file: report = %+v", round.Report)
	}
	if got := listState(t, svc.DB); got != want {
		t.Errorf("the server's own file changed the lists:\n%s", got)
	}
	if same, err := sync.Snapshot(context.Background(), alice, snapshot.Revision); err != nil || same != nil {
		t.Errorf("the revision moved: %v, %v", same, err)
	}
}

func TestBackupImportOfAnOlderFileLeavesCustomListsAlone(t *testing.T) {
	t.Parallel()
	svc, alice := restoreService(t, &videotest.ProviderStub{})
	movie := seedMatrix(t, svc)
	list := videotest.SeedCustomList(t, svc.DB, alice, "kept", "title", "asc")
	videotest.SeedCustomListItem(t, svc.DB, alice, list, "movie", movie, t1, 1)
	before := listState(t, svc.DB)

	// A version 1 file states the movie's whole state — except its places on
	// custom lists, which it has never heard of.
	runImport(t, svc, alice, backupDoc(`{"tmdbId": 603, "watches": ["`+t1+`"]}`, ``))
	if got := listState(t, svc.DB); got != before {
		t.Errorf("a version 1 file changed the custom lists:\n%s\nwant:\n%s", got, before)
	}

	// A version 2 file naming the movie with no lists takes it off them.
	runImport(t, svc, alice, listsDoc(``, `{"tmdbId": 603, "watches": ["`+t1+`"]}`, ``))
	if n := videotest.CountRows(t, svc.DB, `SELECT COUNT(*) FROM user_video_list_items`); n != 0 {
		t.Errorf("a version 2 file with no lists left %d items", n)
	}
	if n := videotest.CountRows(t, svc.DB, `SELECT COUNT(*) FROM user_video_lists`); n != 1 {
		t.Errorf("lists = %d: a list the file does not name stays", n)
	}
}
