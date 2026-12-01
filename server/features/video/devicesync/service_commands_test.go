package devicesync

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"strings"
	"testing"
	"time"

	"mbyte.ro/sofalog/assets"
	"mbyte.ro/sofalog/features/video/common"
	"mbyte.ro/sofalog/features/video/copies"
	"mbyte.ro/sofalog/features/video/lists"
	"mbyte.ro/sofalog/features/video/ratings"
	"mbyte.ro/sofalog/features/video/videotest"
	"mbyte.ro/sofalog/features/video/watches"
	"mbyte.ro/sofalog/httpx"
	"mbyte.ro/sofalog/provider"
)

// commandNow is the server's clock in these tests. Every instant a command
// carries is written relative to it.
var commandNow = time.Date(2026, 8, 19, 12, 0, 0, 0, time.UTC)

// commandService is a Service wired the way video.go wires it: one Core, the
// four feature services built on it handed in as the writers, and TMDB
// answered by the stub. The returned clock can be moved.
func commandService(t *testing.T, stub *videotest.ProviderStub) (*Service, *time.Time) {
	t.Helper()
	if stub.Bodies == nil {
		stub.Bodies = map[string]string{}
	}
	return commandServiceOn(t, stub)
}

// commandServiceOn is commandService with TMDB answered by any Doer — a stub
// wrapped in one of videotest's fault injectors.
func commandServiceOn(t *testing.T, doer provider.Doer) (*Service, *time.Time) {
	t.Helper()
	tmdb := provider.NewTMDB(provider.TMDBCredentials{APIKeyV3: "test-key"}, provider.WithHTTPDoer(doer))
	youtube := provider.NewYouTube(provider.WithYouTubeHTTPDoer(doer))
	database, dataDir := videotest.DB(t), t.TempDir()
	cache, tree := assets.NewCache(dataDir), assets.NewTree(dataDir)
	core := common.NewCore(database, tmdb, cache, youtube,
		tree, assets.NewQueue(database, tree, cache, nil), videotest.WatchRegion, 0, 0, videotest.LinkRedirectURI,
		provider.NewJellyfin("", ""), 0)
	clock := commandNow
	core.Now = func() time.Time { return clock }
	svc := NewService(core, Writers{
		Watches: watches.NewService(core),
		Ratings: ratings.NewService(core),
		Lists:   lists.NewService(core),
		Copies:  copies.NewService(core),
	}, nil)
	return svc, &clock
}

// bothTitles scripts the two titles the tests use: the movie 603 and the show
// 1396 with its two seasons.
func bothTitles() *videotest.ProviderStub {
	return &videotest.ProviderStub{Bodies: map[string]string{
		"/3/movie/603": videotest.MatrixDetailsBody,
		"/3/tv/1396":   videotest.ShowWithSeasonBody,
	}}
}

// apply sends one batch and returns its results, failing on a request-level
// error. Each command is a JSON object, as the app would send it.
func apply(t *testing.T, svc *Service, userID int64, commands ...string) []CommandResult {
	t.Helper()
	raw := make([]json.RawMessage, len(commands))
	for i, c := range commands {
		raw[i] = json.RawMessage(c)
	}
	out, err := svc.ApplyCommands(context.Background(), userID, raw)
	if err != nil {
		t.Fatalf("ApplyCommands: %v", err)
	}
	if len(out.Results) != len(commands) {
		t.Fatalf("%d results for %d commands", len(out.Results), len(commands))
	}
	return out.Results
}

// statuses renders the results as "id:status" or "id:status/reason", in order.
func statuses(results []CommandResult) string {
	parts := make([]string, len(results))
	for i, r := range results {
		parts[i] = r.ID + ":" + r.Status
		if r.Reason != "" {
			parts[i] += "/" + r.Reason
		}
	}
	return strings.Join(parts, " ")
}

func wantStatuses(t *testing.T, results []CommandResult, want string) {
	t.Helper()
	if got := statuses(results); got != want {
		t.Errorf("results = %s\n        want %s", got, want)
	}
}

const (
	movie603 = `"target":"movie","tmdbId":603`
	show1396 = `"target":"show","tmdbId":1396`
	s1e1     = `"target":"episode","tmdbId":1396,"season":1,"episode":1`
)

// s2e addresses an episode of the show's second season.
func s2e(episode int) string {
	return fmt.Sprintf(`"target":"episode","tmdbId":1396,"season":2,"episode":%d`, episode)
}

// cmd writes one command: its id, its type, and the rest of its fields.
func cmd(id, typ, rest string) string {
	return fmt.Sprintf(`{"id":%q,"type":%q,%s}`, id, typ, rest)
}

func TestCommandsApplyEveryType(t *testing.T) {
	svc, _ := commandService(t, bothTitles())
	user := videotest.SeedUser(t, svc.DB, "alice")

	// Neither title is in the library: the first command on each brings it in.
	results := apply(t, svc, user,
		cmd("c1", "watch", movie603+`,"at":"2026-08-01T20:00:00Z"`),
		cmd("c2", "rate", movie603+`,"rating":8,"at":"2026-08-02T09:00:00Z"`),
		cmd("c3", "watchlistAdd", movie603+`,"at":"2026-07-01T08:00:00Z"`),
		cmd("c4", "favoriteAdd", movie603+`,"at":"2026-07-02T08:00:00Z"`),
		cmd("c5", "copyAdd", movie603+`,"kind":"dvd","at":"2026-07-03T08:00:00Z"`),
		cmd("c6", "watch", s1e1+`,"at":"2026-08-03T21:00:00Z"`),
		cmd("c7", "rate", s1e1+`,"rating":9,"at":"2026-08-03T22:00:00Z"`),
		cmd("c8", "rate", show1396+`,"rating":10,"at":"2026-08-04T10:00:00Z"`),
		cmd("c9", "copyAdd", `"target":"season","tmdbId":1396,"season":2,"kind":"bluray","at":"2026-08-05T10:00:00Z"`),
		// A bulk mark, as the app sends one: a watch per episode it marked.
		cmd("c10", "watch", s2e(1)+`,"at":"2026-08-06T10:00:00Z"`),
		cmd("c11", "watch", s2e(3)+`,"at":"2026-08-06T10:00:00Z"`),
		cmd("c12", "watch", s2e(4)+`,"at":"2026-08-06T10:00:00Z"`),
		cmd("c13", "drop", show1396+`,"at":"2026-08-07T10:00:00Z"`),
	)
	wantStatuses(t, results, "c1:applied c2:applied c3:applied c4:applied c5:applied "+
		"c6:applied c7:applied c8:applied c9:applied c10:applied c11:applied c12:applied c13:applied")

	// Every dated row carries the DEVICE's instant, so the snapshot the app
	// pulls next is the state it already holds.
	const wantFirst = `{"movies":[{"tmdbId":603,"title":"The Matrix","watches":["2026-08-01T20:00:00Z"],` +
		`"rating":{"value":8,"at":"2026-08-02T09:00:00Z"},"watchlistAt":"2026-07-01T08:00:00Z",` +
		`"favoriteAt":"2026-07-02T08:00:00Z","copies":[{"kind":"dvd","addedAt":"2026-07-03T08:00:00Z"}]}],` +
		`"shows":[{"tmdbId":1396,"title":"Breaking Bad","rating":{"value":10,"at":"2026-08-04T10:00:00Z"},` +
		`"droppedAt":"2026-08-07T10:00:00Z","episodes":[` +
		`{"season":1,"episode":1,"watches":["2026-08-03T21:00:00Z"],"rating":{"value":9,"at":"2026-08-03T22:00:00Z"}},` +
		`{"season":2,"episode":1,"watches":["2026-08-06T10:00:00Z"]},` +
		`{"season":2,"episode":3,"watches":["2026-08-06T10:00:00Z"]},` +
		`{"season":2,"episode":4,"watches":["2026-08-06T10:00:00Z"]}],` +
		`"seasonCopies":[{"season":2,"kind":"bluray","addedAt":"2026-08-05T10:00:00Z"}]}]}`
	if got := titlesJSON(t, snapshotFor(t, svc, user)); got != wantFirst {
		t.Fatalf("after the adds:\n got %s\nwant %s", got, wantFirst)
	}

	// And every one of them can be taken back.
	results = apply(t, svc, user,
		cmd("d1", "watchDelete", movie603+`,"at":"2026-08-01T20:00:00Z"`),
		cmd("d2", "unrate", movie603),
		cmd("d3", "watchlistRemove", movie603),
		cmd("d4", "favoriteRemove", movie603),
		cmd("d5", "copyRemove", movie603+`,"kind":"dvd"`),
		cmd("d6", "undrop", show1396),
		cmd("d7", "unrate", show1396),
		cmd("d8", "unrate", s1e1),
		cmd("d9", "copyRemove", `"target":"season","tmdbId":1396,"season":2,"kind":"bluray"`),
		cmd("d10", "watchDelete", s1e1+`,"at":"2026-08-03T21:00:00Z"`),
	)
	wantStatuses(t, results, "d1:applied d2:applied d3:applied d4:applied d5:applied "+
		"d6:applied d7:applied d8:applied d9:applied d10:applied")

	const wantSecond = `{"movies":[],"shows":[{"tmdbId":1396,"title":"Breaking Bad","episodes":[` +
		`{"season":2,"episode":1,"watches":["2026-08-06T10:00:00Z"]},` +
		`{"season":2,"episode":3,"watches":["2026-08-06T10:00:00Z"]},` +
		`{"season":2,"episode":4,"watches":["2026-08-06T10:00:00Z"]}]}]}`
	if got := titlesJSON(t, snapshotFor(t, svc, user)); got != wantSecond {
		t.Fatalf("after the removals:\n got %s\nwant %s", got, wantSecond)
	}
	// The un-drop recomputed from the log: one aired episode is now unwatched.
	if got := videotest.ShowStatus(t, svc.DB, user, showID(t, svc, 1396)); got != "watching" {
		t.Errorf("status after the un-drop = %q, want watching", got)
	}
}

func showID(t *testing.T, svc *Service, tmdbID int64) int64 {
	t.Helper()
	show, err := common.GetShowByTMDBID(context.Background(), svc.DB, tmdbID)
	if err != nil {
		t.Fatalf("show %d: %v", tmdbID, err)
	}
	return show.ID
}

func watchRows(t *testing.T, svc *Service, userID int64) int {
	t.Helper()
	return videotest.CountRows(t, svc.DB, `SELECT COUNT(*) FROM user_watch_history WHERE user_id = ?`, userID)
}

// A batch whose response was lost is sent again, whole. A dated watch always
// inserts (D-009) — a rewatch is the same command with another instant — so
// this is the case the table of settled ids exists for.
func TestCommandsReplayedBatchAppliesNothingTwice(t *testing.T) {
	svc, _ := commandService(t, bothTitles())
	user := videotest.SeedUser(t, svc.DB, "alice")
	batch := []string{
		cmd("c1", "watch", movie603+`,"at":"2026-08-01T20:00:00Z"`),
		cmd("c2", "watch", s1e1+`,"at":"2026-08-03T21:00:00Z"`),
		cmd("c3", "watch", s1e1+`,"at":"2026-08-06T10:00:00Z"`),
		cmd("c4", "rate", movie603+`,"rating":7,"at":"2026-08-02T09:00:00Z"`),
	}
	wantStatuses(t, apply(t, svc, user, batch...), "c1:applied c2:applied c3:applied c4:applied")
	before := titlesJSON(t, snapshotFor(t, svc, user))
	// 1 movie watch + the episode's first watch + its rewatch.
	if n := watchRows(t, svc, user); n != 3 {
		t.Fatalf("watch rows after the first send = %d, want 3", n)
	}

	wantStatuses(t, apply(t, svc, user, batch...),
		"c1:alreadyApplied c2:alreadyApplied c3:alreadyApplied c4:alreadyApplied")
	if n := watchRows(t, svc, user); n != 3 {
		t.Errorf("watch rows after the replay = %d, want 3 — a replay must write nothing", n)
	}
	if after := titlesJSON(t, snapshotFor(t, svc, user)); after != before {
		t.Errorf("the replay changed the state:\n before %s\n after  %s", before, after)
	}
}

// A refusal is settled like an effect. Re-judged on a replay it could come out
// differently: here the drop is refused because the show is not started, and
// the very next command starts it.
func TestCommandsRefusalIsRemembered(t *testing.T) {
	svc, _ := commandService(t, bothTitles())
	user := videotest.SeedUser(t, svc.DB, "alice")
	if _, err := svc.MaterialiseShow(context.Background(), 1396); err != nil {
		t.Fatalf("MaterialiseShow: %v", err)
	}
	batch := []string{
		cmd("c1", "drop", show1396+`,"at":"2026-08-07T10:00:00Z"`),
		cmd("c2", "watch", s1e1+`,"at":"2026-08-03T21:00:00Z"`),
	}
	first := apply(t, svc, user, batch...)
	wantStatuses(t, first, "c1:refused/validation c2:applied")
	if first[0].Message == "" {
		t.Error("a refusal carries no message for the app to show")
	}

	again := apply(t, svc, user, batch...)
	wantStatuses(t, again, "c1:refused/validation c2:alreadyApplied")
	if again[0].Message != first[0].Message {
		t.Errorf("replayed message = %q, want the first one %q", again[0].Message, first[0].Message)
	}
	if got := videotest.ShowStatus(t, svc.DB, user, showID(t, svc, 1396)); got != "watching" {
		t.Errorf("status = %q, want watching — the replay must not drop the show", got)
	}
}

// So is a command that had nothing to do: a removal of what is not there,
// followed by the add, must not take the row away when the batch comes again.
func TestCommandsNoOpIsRemembered(t *testing.T) {
	svc, _ := commandService(t, bothTitles())
	user := videotest.SeedUser(t, svc.DB, "alice")
	batch := []string{
		cmd("c1", "watchlistRemove", movie603),
		cmd("c2", "watchlistAdd", movie603+`,"at":"2026-07-01T08:00:00Z"`),
		cmd("c3", "watchlistAdd", movie603+`,"at":"2026-07-09T08:00:00Z"`),
	}
	// c1 names a movie the server does not hold; c3 finds it already listed.
	wantStatuses(t, apply(t, svc, user, batch...), "c1:alreadyApplied c2:applied c3:alreadyApplied")
	wantStatuses(t, apply(t, svc, user, batch...), "c1:alreadyApplied c2:alreadyApplied c3:alreadyApplied")

	const want = `{"movies":[{"tmdbId":603,"title":"The Matrix","watchlistAt":"2026-07-01T08:00:00Z"}],"shows":[]}`
	if got := titlesJSON(t, snapshotFor(t, svc, user)); got != want {
		t.Errorf("got %s\nwant %s", got, want)
	}
}

// An outage is a retry, and it holds back its title and nothing else: the
// later command on the same movie waits with it, the one on another title
// goes through.
func TestCommandsOutageHoldsBackItsTitleOnly(t *testing.T) {
	stub := bothTitles()
	stub.Errs = map[string]error{"/3/movie/603": errors.New("dial tcp: connection refused")}
	svc, _ := commandService(t, stub)
	user := videotest.SeedUser(t, svc.DB, "alice")
	batch := []string{
		cmd("c1", "watch", movie603+`,"at":"2026-08-01T20:00:00Z"`),
		cmd("c2", "rate", movie603+`,"rating":8,"at":"2026-08-02T09:00:00Z"`),
		cmd("c3", "watchlistAdd", show1396+`,"at":"2026-07-01T08:00:00Z"`),
	}
	wantStatuses(t, apply(t, svc, user, batch...),
		"c1:retry/provider_unavailable c2:retry/held_back c3:applied")
	if n := stub.CallCount("/3/movie/603"); n != 1 {
		t.Errorf("TMDB was asked for the movie %d times, want 1 — a held command fetches nothing", n)
	}

	// A retry is never recorded: with TMDB back, the same commands apply.
	stub.Mu.Lock()
	stub.Errs = nil
	stub.Mu.Unlock()
	wantStatuses(t, apply(t, svc, user, batch...), "c1:applied c2:applied c3:alreadyApplied")
}

// Three outages in a row and the request stops asking: the fourth untracked
// title is answered retry without a call.
func TestCommandsBreakerStopsFetching(t *testing.T) {
	down := errors.New("dial tcp: connection refused")
	stub := &videotest.ProviderStub{Errs: map[string]error{
		"/3/movie/1": down, "/3/movie/2": down, "/3/movie/3": down, "/3/movie/4": down,
	}}
	svc, _ := commandService(t, stub)
	user := videotest.SeedUser(t, svc.DB, "alice")
	var batch []string
	for i := 1; i <= 4; i++ {
		batch = append(batch, cmd(fmt.Sprintf("c%d", i), "watchlistAdd",
			fmt.Sprintf(`"target":"movie","tmdbId":%d,"at":"2026-07-01T08:00:00Z"`, i)))
	}
	wantStatuses(t, apply(t, svc, user, batch...),
		"c1:retry/provider_unavailable c2:retry/provider_unavailable "+
			"c3:retry/provider_unavailable c4:retry/provider_unavailable")
	if n := stub.CallCount("/3/movie/4"); n != 0 {
		t.Errorf("the fourth title was fetched %d times with the breaker open, want 0", n)
	}
}

// A title TMDB answers 404 for will never materialise. Refused, not retried:
// a retry with no end would hold that title's commands back for good.
func TestCommandsUnknownTitleIsRefused(t *testing.T) {
	svc, _ := commandService(t, bothTitles())
	user := videotest.SeedUser(t, svc.DB, "alice")
	results := apply(t, svc, user,
		cmd("c1", "watch", `"target":"movie","tmdbId":999,"at":"2026-08-01T20:00:00Z"`),
		cmd("c2", "rate", `"target":"movie","tmdbId":999,"rating":8,"at":"2026-08-02T09:00:00Z"`),
		cmd("c3", "drop", `"target":"show","tmdbId":4242,"at":"2026-08-02T09:00:00Z"`),
	)
	// c2 is refused on its own account, not held: a refusal holds nothing.
	// c3 is a drop of a show the server does not hold — never a TMDB call.
	wantStatuses(t, results, "c1:refused/not_found c2:refused/not_found c3:refused/not_found")
}

// The device fetches TMDB itself, so it can know an episode the server's
// season snapshot predates. The server refreshes that one season, once.
func TestCommandsUnknownEpisodeRefreshesItsSeasonOnce(t *testing.T) {
	stub := bothTitles()
	svc, _ := commandService(t, stub)
	user := videotest.SeedUser(t, svc.DB, "alice")
	show, err := svc.MaterialiseShow(context.Background(), 1396)
	if err != nil {
		t.Fatalf("MaterialiseShow: %v", err)
	}
	// As if S2E4 had aired after the server last fetched the season.
	exec(t, svc.DB, `DELETE FROM episodes WHERE show_id = ? AND season_number = 2 AND episode_number = 4`, show.ID)
	calls := stub.CallCount("/3/tv/1396")

	results := apply(t, svc, user,
		cmd("c1", "watch", `"target":"episode","tmdbId":1396,"season":2,"episode":4,"at":"2026-08-03T21:00:00Z"`),
		// Still unknown after the refresh: refused. And asked for again in the
		// same batch: refused without a second refresh.
		cmd("c2", "watch", `"target":"episode","tmdbId":1396,"season":2,"episode":9,"at":"2026-08-03T21:00:00Z"`),
		cmd("c3", "rate", `"target":"episode","tmdbId":1396,"season":2,"episode":9,"rating":7,"at":"2026-08-03T21:00:00Z"`),
	)
	wantStatuses(t, results, "c1:applied c2:refused/not_found c3:refused/not_found")
	if got := stub.CallCount("/3/tv/1396") - calls; got != 1 {
		t.Errorf("the season was fetched %d times, want exactly 1", got)
	}
}

// With TMDB down the same command is a retry — the episode may well exist.
func TestCommandsUnknownEpisodeDuringAnOutageIsARetry(t *testing.T) {
	stub := bothTitles()
	svc, _ := commandService(t, stub)
	user := videotest.SeedUser(t, svc.DB, "alice")
	if _, err := svc.MaterialiseShow(context.Background(), 1396); err != nil {
		t.Fatalf("MaterialiseShow: %v", err)
	}
	stub.Mu.Lock()
	stub.Errs = map[string]error{"/3/tv/1396": errors.New("dial tcp: connection refused")}
	stub.Mu.Unlock()

	results := apply(t, svc, user,
		cmd("c1", "watch", `"target":"episode","tmdbId":1396,"season":2,"episode":9,"at":"2026-08-03T21:00:00Z"`),
		cmd("c2", "watch", s1e1+`,"at":"2026-08-03T21:00:00Z"`),
	)
	// c2 is an episode the server holds, but it is the same show: it waits.
	wantStatuses(t, results, "c1:retry/provider_unavailable c2:retry/held_back")
}

// TMDB renumbers; the episode's own id is what survives (D-023), so it is
// tried before the position.
func TestCommandsEpisodeResolvesByItsOwnIDFirst(t *testing.T) {
	svc, _ := commandService(t, bothTitles())
	user := videotest.SeedUser(t, svc.DB, "alice")
	show, err := svc.MaterialiseShow(context.Background(), 1396)
	if err != nil {
		t.Fatalf("MaterialiseShow: %v", err)
	}
	exec(t, svc.DB, `UPDATE episodes SET tmdb_id = 62087 WHERE show_id = ? AND season_number = 2 AND episode_number = 3`, show.ID)

	// The device still calls it S2E1 — where it used to sit.
	results := apply(t, svc, user, cmd("c1", "watch",
		`"target":"episode","tmdbId":1396,"season":2,"episode":1,"episodeTmdbId":62087,"at":"2026-08-03T21:00:00Z"`))
	wantStatuses(t, results, "c1:applied")
	n := videotest.CountRows(t, svc.DB, `
SELECT COUNT(*) FROM user_watch_history h
JOIN episodes e ON e.id = h.target_id
WHERE h.user_id = ? AND h.target_type = 'episode' AND e.season_number = 2 AND e.episode_number = 3`, user)
	if n != 1 {
		t.Errorf("watches on S2E3 = %d, want 1 — the id names it, whatever position was sent", n)
	}
}

// withEpisodeID is the show's body with TMDB's own id on S2E3.
func withEpisodeID(id int64) string {
	const from = `{"episode_number": 3, "name": "Break-In",`
	body := strings.Replace(videotest.ShowWithSeasonBody, from, fmt.Sprintf(`{"id": %d, "episode_number": 3, "name": "Break-In",`, id), 1)
	if body == videotest.ShowWithSeasonBody {
		panic("the show body no longer has the S2E3 line this helper rewrites")
	}
	return body
}

func episodeTMDBID(t *testing.T, svc *Service, showID int64, season, number int) int64 {
	t.Helper()
	var id int64
	err := svc.DB.ReadRow(context.Background(),
		`SELECT COALESCE(tmdb_id, 0) FROM episodes WHERE show_id = ? AND season_number = ? AND episode_number = ?`,
		showID, season, number).Scan(&id)
	if err != nil {
		t.Fatal(err)
	}
	return id
}

// The position is only a fallback, and not one to take while a refresh could
// still settle it. Here the server's season is stale: the row at S2E3 carries
// another episode's id, and the one the phone names is nowhere. Taken by
// position, the snapshot would hand the watch back under the stale id and the
// phone would move it to a different episode. One refresh, and the id resolves.
func TestCommandsStalePositionRefreshesBeforeItIsTrusted(t *testing.T) {
	stub := &videotest.ProviderStub{Bodies: map[string]string{"/3/tv/1396": withEpisodeID(62087)}}
	svc, _ := commandService(t, stub)
	user := videotest.SeedUser(t, svc.DB, "alice")
	show, err := svc.MaterialiseShow(context.Background(), 1396)
	if err != nil {
		t.Fatalf("MaterialiseShow: %v", err)
	}
	exec(t, svc.DB, `UPDATE episodes SET tmdb_id = 555 WHERE show_id = ? AND season_number = 2 AND episode_number = 3`, show.ID)
	calls := stub.CallCount("/3/tv/1396")

	results := apply(t, svc, user,
		cmd("c1", "watch", s2e(3)+`,"episodeTmdbId":62087,"at":"2026-08-03T21:00:00Z"`),
		cmd("c2", "rate", s2e(3)+`,"episodeTmdbId":62087,"rating":8,"at":"2026-08-03T22:00:00Z"`),
	)
	wantStatuses(t, results, "c1:applied c2:applied")
	if got := stub.CallCount("/3/tv/1396") - calls; got != 1 {
		t.Errorf("the season was fetched %d times, want exactly 1", got)
	}
	if got := episodeTMDBID(t, svc, show.ID, 2, 3); got != 62087 {
		t.Errorf("S2E3's TMDB id = %d, want 62087 — the snapshot names the episode by it", got)
	}
}

// TMDB deletes and re-creates episodes under new ids, so an id the refreshed
// season still does not know must not cost the user the write: once the season
// is current, the position is accepted.
func TestCommandsUnknownEpisodeIDFallsBackToPositionOnceCurrent(t *testing.T) {
	stub := &videotest.ProviderStub{Bodies: map[string]string{"/3/tv/1396": withEpisodeID(62087)}}
	svc, _ := commandService(t, stub)
	user := videotest.SeedUser(t, svc.DB, "alice")
	show, err := svc.MaterialiseShow(context.Background(), 1396)
	if err != nil {
		t.Fatalf("MaterialiseShow: %v", err)
	}
	calls := stub.CallCount("/3/tv/1396")

	results := apply(t, svc, user,
		cmd("c1", "watch", s2e(3)+`,"episodeTmdbId":424242,"at":"2026-08-03T21:00:00Z"`))
	wantStatuses(t, results, "c1:applied")
	if got := stub.CallCount("/3/tv/1396") - calls; got != 1 {
		t.Errorf("the season was fetched %d times, want exactly 1", got)
	}
	n := videotest.CountRows(t, svc.DB, `
SELECT COUNT(*) FROM user_watch_history h
JOIN episodes e ON e.id = h.target_id
WHERE h.user_id = ? AND h.target_type = 'episode' AND e.show_id = ? AND e.season_number = 2 AND e.episode_number = 3`, user, show.ID)
	if n != 1 {
		t.Errorf("watches on S2E3 = %d, want 1", n)
	}
}

// A season TMDB does not list is asked for once per request, however many
// commands name it.
func TestCommandsUnlistedSeasonIsAskedForOnce(t *testing.T) {
	stub := bothTitles()
	svc, _ := commandService(t, stub)
	user := videotest.SeedUser(t, svc.DB, "alice")
	if _, err := svc.MaterialiseShow(context.Background(), 1396); err != nil {
		t.Fatalf("MaterialiseShow: %v", err)
	}
	calls := stub.CallCount("/3/tv/1396")

	const s9 = `"target":"episode","tmdbId":1396,"season":9,"episode":%d,"at":"2026-08-03T21:00:00Z"`
	results := apply(t, svc, user,
		cmd("c1", "watch", fmt.Sprintf(s9, 1)),
		cmd("c2", "watch", fmt.Sprintf(s9, 2)),
		cmd("c3", "watch", fmt.Sprintf(s9, 3)),
	)
	wantStatuses(t, results, "c1:refused/not_found c2:refused/not_found c3:refused/not_found")
	if got := stub.CallCount("/3/tv/1396") - calls; got != 1 {
		t.Errorf("the season was fetched %d times, want exactly 1", got)
	}
}

// Past the request's time budget no new fetch starts: a command that needs
// one waits for the next request, one that needs none still applies.
func TestCommandsSpentBudgetStartsNoFetch(t *testing.T) {
	stub := bothTitles()
	svc, _ := commandService(t, stub)
	user := videotest.SeedUser(t, svc.DB, "alice")
	if _, err := svc.MaterialiseShow(context.Background(), 1396); err != nil {
		t.Fatalf("MaterialiseShow: %v", err)
	}
	svc.fetchBudget = -time.Second // already spent

	results := apply(t, svc, user,
		cmd("c1", "watch", movie603+`,"at":"2026-08-01T20:00:00Z"`),
		cmd("c2", "watch", s1e1+`,"at":"2026-08-03T21:00:00Z"`),
		cmd("c3", "watch", `"target":"episode","tmdbId":1396,"season":2,"episode":9,"at":"2026-08-03T21:00:00Z"`),
	)
	wantStatuses(t, results, "c1:retry/time_budget c2:applied c3:retry/time_budget")
	if n := stub.CallCount("/3/movie/603"); n != 0 {
		t.Errorf("the movie was fetched %d times past the budget, want 0", n)
	}
}

// The app is usually the newer side. A type this server does not know stays
// queued — never refused, which would drop the user's write — and holds its
// title like a retry does.
func TestCommandsUnknownTypeIsUnsupported(t *testing.T) {
	svc, _ := commandService(t, bothTitles())
	user := videotest.SeedUser(t, svc.DB, "alice")
	batch := []string{
		cmd("c1", "pin", movie603+`,"slot":3,"at":"2026-08-01T20:00:00Z"`),
		cmd("c2", "rate", movie603+`,"rating":8,"at":"2026-08-02T09:00:00Z"`),
		cmd("c3", "watchlistAdd", show1396+`,"at":"2026-07-01T08:00:00Z"`),
	}
	wantStatuses(t, apply(t, svc, user, batch...), "c1:unsupported c2:retry/held_back c3:applied")
	// Not recorded: the server may know the type by the next request.
	wantStatuses(t, apply(t, svc, user, batch...), "c1:unsupported c2:retry/held_back c3:alreadyApplied")
}

// A command with a field of the wrong JSON type cannot be read, but it still
// names its title. One of a type this server does not know stays queued like
// any unsupported command, and must hold its title back like one — otherwise
// the commands the app queued after it on that title would run ahead of it.
func TestCommandsUnreadableUnsupportedCommandHoldsItsTitle(t *testing.T) {
	svc, _ := commandService(t, bothTitles())
	user := videotest.SeedUser(t, svc.DB, "alice")
	results := apply(t, svc, user,
		cmd("c1", "pin", movie603+`,"rating":"five","at":"2026-08-01T20:00:00Z"`),
		cmd("c2", "rate", movie603+`,"rating":8,"at":"2026-08-02T09:00:00Z"`),
		cmd("c3", "watchlistAdd", show1396+`,"at":"2026-07-01T08:00:00Z"`),
	)
	wantStatuses(t, results, "c1:unsupported c2:retry/held_back c3:applied")
}

// The held-title check comes before anything is validated, and that holds for
// a command that cannot be read too: it waits its turn behind the retry, and
// is refused only once it is the title's oldest command.
func TestCommandsUnreadableCommandWaitsBehindAHeldTitle(t *testing.T) {
	stub := bothTitles()
	stub.Errs = map[string]error{"/3/movie/603": errors.New("dial tcp: connection refused")}
	svc, _ := commandService(t, stub)
	user := videotest.SeedUser(t, svc.DB, "alice")
	batch := []string{
		cmd("c1", "watch", movie603+`,"at":"2026-08-01T20:00:00Z"`),
		cmd("c2", "rate", movie603+`,"rating":"high","at":"2026-08-02T09:00:00Z"`),
	}
	wantStatuses(t, apply(t, svc, user, batch...), "c1:retry/provider_unavailable c2:retry/held_back")

	stub.Mu.Lock()
	stub.Errs = nil
	stub.Mu.Unlock()
	wantStatuses(t, apply(t, svc, user, batch...), "c1:applied c2:refused/validation")
}

// A phone a few minutes ahead of the server must not have a fresh mark
// refused, and the instant is stored as sent — clamped, the delete by instant
// below would miss.
func TestCommandsFutureInstantTolerance(t *testing.T) {
	svc, _ := commandService(t, bothTitles())
	user := videotest.SeedUser(t, svc.DB, "alice")
	ahead := commandNow.Add(9 * time.Minute).Format(time.RFC3339)

	results := apply(t, svc, user,
		cmd("c1", "watch", movie603+`,"at":"`+ahead+`"`),
		cmd("c2", "watch", movie603+`,"at":"yesterday"`),
	)
	wantStatuses(t, results, "c1:applied c2:refused/validation")

	want := `{"movies":[{"tmdbId":603,"title":"The Matrix","watches":["` + ahead + `"]}],"shows":[]}`
	if got := titlesJSON(t, snapshotFor(t, svc, user)); got != want {
		t.Fatalf("got %s\nwant %s", got, want)
	}

	wantStatuses(t, apply(t, svc, user, cmd("c5", "watchDelete", movie603+`,"at":"`+ahead+`"`)), "c5:applied")
	if n := watchRows(t, svc, user); n != 0 {
		t.Errorf("watch rows = %d, want 0 — the delete names the instant as it was sent", n)
	}
}

// A phone whose clock runs fast stamps instants this server has not reached
// yet. Refusing them would drop writes the user made, and the next snapshot
// would erase them from the phone as well; so the command waits in the app's
// queue and applies, exactly as sent, once the server's clock has passed its
// instant. Only a wrong date — more than two days ahead — is refused.
func TestCommandsAheadOfTheClockWait(t *testing.T) {
	svc, clock := commandService(t, bothTitles())
	user := videotest.SeedUser(t, svc.DB, "alice")
	hourAhead := commandNow.Add(time.Hour).Format(time.RFC3339)
	wrongDate := commandNow.Add(49 * time.Hour).Format(time.RFC3339)

	batch := []string{
		cmd("c1", "watch", movie603+`,"at":"`+hourAhead+`"`),
		// The same title waits behind it, so the order the user made holds.
		cmd("c2", "rate", movie603+`,"rating":8,"at":"`+hourAhead+`"`),
		// Another title is not held, and its wrong date is refused for good.
		cmd("c3", "watchlistAdd", show1396+`,"at":"`+wrongDate+`"`),
	}
	wantStatuses(t, apply(t, svc, user, batch...), "c1:retry/clock_ahead c2:retry/held_back c3:refused/validation")
	if n := watchRows(t, svc, user); n != 0 {
		t.Errorf("watch rows = %d, want 0 while the command waits", n)
	}

	// Asked again before the instant has come: still waiting, nothing recorded.
	*clock = commandNow.Add(30 * time.Minute)
	wantStatuses(t, apply(t, svc, user, batch...), "c1:retry/clock_ahead c2:retry/held_back c3:refused/validation")

	// Within the tolerance of the instant: applied, with the instant as sent.
	*clock = commandNow.Add(55 * time.Minute)
	wantStatuses(t, apply(t, svc, user, batch...), "c1:applied c2:applied c3:refused/validation")
	want := `{"movies":[{"tmdbId":603,"title":"The Matrix","watches":["` + hourAhead + `"],` +
		`"rating":{"value":8,"at":"` + hourAhead + `"}}],"shows":[]}`
	if got := titlesJSON(t, snapshotFor(t, svc, user)); got != want {
		t.Errorf("got %s\nwant %s", got, want)
	}
}

// A watch is deleted by what it says, not by a row id the device never had.
// Two identical rows are indistinguishable: one goes per command.
func TestCommandsWatchDeleteRemovesOneMatchingRow(t *testing.T) {
	svc, _ := commandService(t, bothTitles())
	user := videotest.SeedUser(t, svc.DB, "alice")
	const at = `,"at":"2026-08-01T20:00:00Z"`
	wantStatuses(t, apply(t, svc, user,
		cmd("c1", "watch", movie603+at),
		cmd("c2", "watch", movie603+at),
		cmd("c3", "watch", movie603+`,"at":"2026-08-02T20:00:00Z"`),
	), "c1:applied c2:applied c3:applied")

	wantStatuses(t, apply(t, svc, user, cmd("d1", "watchDelete", movie603+at)), "d1:applied")
	if n := watchRows(t, svc, user); n != 2 {
		t.Fatalf("watch rows = %d, want 2 — one of the two identical rows goes", n)
	}
	// The same instant in another offset is the same instant.
	wantStatuses(t, apply(t, svc, user,
		cmd("d2", "watchDelete", movie603+`,"at":"2026-08-01T22:00:00+02:00"`),
		cmd("d3", "watchDelete", movie603+at),
	), "d2:applied d3:alreadyApplied")
	if n := watchRows(t, svc, user); n != 1 {
		t.Errorf("watch rows = %d, want 1 — the other instant's row stays", n)
	}
	movie, err := common.GetMovieByTMDBID(context.Background(), svc.DB, 603)
	if err != nil {
		t.Fatal(err)
	}
	if got := videotest.MovieStatus(t, svc.DB, user, movie.ID); got != "watched" {
		t.Errorf("movie status = %q, want watched while a watch remains", got)
	}
}

// The instant is a label on the row and nothing else: the status the mark
// implies is stamped by the server's own clock (D-009's rule for a backdate).
func TestCommandsInstantMovesOnlyTheRow(t *testing.T) {
	svc, _ := commandService(t, bothTitles())
	user := videotest.SeedUser(t, svc.DB, "alice")
	wantStatuses(t, apply(t, svc, user, cmd("c1", "watch", s1e1+`,"at":"2010-05-01T20:00:00Z"`)), "c1:applied")

	var updatedAt string
	err := svc.DB.ReadRow(context.Background(),
		`SELECT updated_at FROM user_show_states WHERE user_id = ? AND show_id = ?`,
		user, showID(t, svc, 1396)).Scan(&updatedAt)
	if err != nil {
		t.Fatal(err)
	}
	if want := commandNow.Format(time.RFC3339); updatedAt != want {
		t.Errorf("state row updated_at = %s, want the server's now %s", updatedAt, want)
	}
}

// There is no bulk command. "Every aired episode" replayed here would be judged
// by this server's catalog and this server's today, not the phone's, and the
// snapshot would then rewrite the phone to match — so the app sends the rows it
// wrote, one watch per episode with that episode's own instant, and the type a
// bulk mark would have had is simply one this server does not know.
func TestCommandsBulkMarkIsSentPerEpisode(t *testing.T) {
	svc, _ := commandService(t, bothTitles())
	user := videotest.SeedUser(t, svc.DB, "alice")
	if _, known := commandKinds["watchBulk"]; known {
		t.Fatal("watchBulk is a command type again: a bulk mark is replayed by rule, not by row")
	}

	// A season marked on its air dates, as the phone computed them. S2E2 has no
	// air date and is not in it; the server marks exactly what it was sent.
	results := apply(t, svc, user,
		cmd("c1", "watch", s2e(1)+`,"at":"2009-03-08T00:00:00Z"`),
		cmd("c2", "watch", s2e(3)+`,"at":"2009-03-22T00:00:00Z"`),
		cmd("c3", "watch", s2e(4)+`,"at":"2009-05-31T00:00:00Z"`),
	)
	wantStatuses(t, results, "c1:applied c2:applied c3:applied")

	const want = `{"movies":[],"shows":[{"tmdbId":1396,"title":"Breaking Bad","episodes":[` +
		`{"season":2,"episode":1,"watches":["2009-03-08T00:00:00Z"]},` +
		`{"season":2,"episode":3,"watches":["2009-03-22T00:00:00Z"]},` +
		`{"season":2,"episode":4,"watches":["2009-05-31T00:00:00Z"]}]}]}`
	if got := titlesJSON(t, snapshotFor(t, svc, user)); got != want {
		t.Errorf("got %s\nwant %s", got, want)
	}
}

// A tracking write reconciles its title's artwork, and the batch owes that once
// per title when it ends rather than once per command: a bulk mark is a command
// per episode, all on one show. A title the batch only removes from, or whose
// one command was refused, is owed nothing.
func TestCommandsReconcileArtworkOncePerTitle(t *testing.T) {
	svc, _ := commandService(t, bothTitles())
	user := videotest.SeedUser(t, svc.DB, "alice")
	jobs := func(mediaType string) int {
		return videotest.CountRows(t, svc.DB, `SELECT COUNT(*) FROM asset_jobs WHERE media_type = ?`, mediaType)
	}

	results := apply(t, svc, user,
		cmd("c1", "rate", movie603+`,"rating":11,"at":"2026-08-01T20:00:00Z"`),
		cmd("c2", "watchlistRemove", show1396),
	)
	wantStatuses(t, results, "c1:refused/validation c2:alreadyApplied")
	if m, s := jobs("movie"), jobs("show"); m != 0 || s != 0 {
		t.Fatalf("asset jobs = %d movie, %d show; want none — nothing was tracked", m, s)
	}

	results = apply(t, svc, user,
		cmd("c3", "watch", movie603+`,"at":"2026-08-01T20:00:00Z"`),
		cmd("c4", "rate", movie603+`,"rating":8,"at":"2026-08-01T21:00:00Z"`),
		cmd("c5", "watch", s2e(1)+`,"at":"2009-03-08T00:00:00Z"`),
		cmd("c6", "watch", s2e(3)+`,"at":"2009-03-22T00:00:00Z"`),
	)
	wantStatuses(t, results, "c3:applied c4:applied c5:applied c6:applied")
	if m, s := jobs("movie"), jobs("show"); m == 0 || s == 0 {
		t.Errorf("asset jobs = %d movie, %d show; want both titles' artwork queued", m, s)
	}

	// Once per title: a second command on a title adds nothing to the list.
	run := &batchRun{touched: map[titleKey]bool{}}
	show := common.ShowRow{ID: 7}
	for _, episode := range []int{1, 3} {
		var c Command
		if err := json.Unmarshal([]byte(cmd("x", "watch", s2e(episode))), &c); err != nil {
			t.Fatal(err)
		}
		run.touch(c, located{targetType: "episode", show: &show})
	}
	if len(run.touchedShows) != 1 || len(run.touchedMovies) != 0 {
		t.Errorf("touched = %d shows, %d movies; want the one show once", len(run.touchedShows), len(run.touchedMovies))
	}
}

// What the write itself requires stays the writer's to refuse — the same 422
// the web gets — and a command the batch cannot even read is refused too.
func TestCommandsRefusedByValidation(t *testing.T) {
	svc, _ := commandService(t, bothTitles())
	user := videotest.SeedUser(t, svc.DB, "alice")
	results := apply(t, svc, user,
		cmd("c1", "rate", movie603+`,"rating":11,"at":"2026-08-02T09:00:00Z"`),
		cmd("c2", "rate", movie603+`,"at":"2026-08-02T09:00:00Z"`),
		cmd("c3", "copyAdd", movie603+`,"kind":"betamax","at":"2026-08-02T09:00:00Z"`),
		cmd("c4", "rate", `"target":"season","tmdbId":1396,"season":1,"rating":8,"at":"2026-08-02T09:00:00Z"`),
		cmd("c5", "watch", `"target":"episode","tmdbId":1396,"at":"2026-08-02T09:00:00Z"`),
		cmd("c6", "watch", movie603),
		cmd("c7", "watch", `"target":"movie","tmdbId":"603","at":"2026-08-02T09:00:00Z"`),
		cmd("c8", "watch", `"target":"movie","tmdbId":0,"at":"2026-08-02T09:00:00Z"`),
		// A show-wide copy is a rule, like a bulk mark: the web's fan-out over
		// the seasons this server holds. The app sends one command per season.
		cmd("c9", "copyAdd", `"target":"show","tmdbId":1396,"kind":"dvd","at":"2026-08-02T09:00:00Z"`),
		cmd("c10", "copyRemove", `"target":"show","tmdbId":1396,"kind":"dvd"`),
	)
	wantStatuses(t, results, "c1:refused/validation c2:refused/validation c3:refused/validation "+
		"c4:refused/validation c5:refused/validation c6:refused/validation c7:refused/validation c8:refused/validation "+
		"c9:refused/validation c10:refused/validation")
	for _, r := range results {
		if r.Message == "" {
			t.Errorf("%s: refused with no message", r.ID)
		}
	}
	if n := watchRows(t, svc, user); n != 0 {
		t.Errorf("watch rows = %d, want 0", n)
	}
	if n := videotest.CountRows(t, svc.DB, `SELECT COUNT(*) FROM user_video_copies WHERE user_id = ?`, user); n != 0 {
		t.Errorf("copy rows = %d, want 0", n)
	}
}

// Command ids are the client's own, unique per user only: two accounts using
// the same value do not answer for each other, and neither touches the
// other's state.
func TestCommandsAreScopedToTheirUser(t *testing.T) {
	svc, _ := commandService(t, bothTitles())
	alice := videotest.SeedUser(t, svc.DB, "alice")
	bob := videotest.SeedUser(t, svc.DB, "bob")
	watch := cmd("c1", "watch", movie603+`,"at":"2026-08-01T20:00:00Z"`)

	wantStatuses(t, apply(t, svc, alice, watch), "c1:applied")
	wantStatuses(t, apply(t, svc, bob, watch), "c1:applied")
	wantStatuses(t, apply(t, svc, bob, cmd("c2", "watchDelete", movie603+`,"at":"2026-08-01T20:00:00Z"`)), "c2:applied")

	if n := watchRows(t, svc, alice); n != 1 {
		t.Errorf("alice's watch rows = %d, want 1 — bob's delete names the same title and instant", n)
	}
	if n := watchRows(t, svc, bob); n != 0 {
		t.Errorf("bob's watch rows = %d, want 0", n)
	}
	if n := videotest.CountRows(t, svc.DB, `SELECT COUNT(*) FROM user_sync_commands WHERE user_id = ?`, alice); n != 1 {
		t.Errorf("alice's settled commands = %d, want 1", n)
	}
}

// What is wrong with the request as a whole is an error, not a result: the
// app's 100-per-request cap, and an id nothing could be answered under.
func TestCommandsRequestLevelErrors(t *testing.T) {
	svc, _ := commandService(t, bothTitles())
	user := videotest.SeedUser(t, svc.DB, "alice")
	watch := func(id string) json.RawMessage {
		return json.RawMessage(cmd(id, "watch", movie603+`,"at":"2026-08-01T20:00:00Z"`))
	}
	tooMany := make([]json.RawMessage, maxBatchCommands+1)
	for i := range tooMany {
		tooMany[i] = watch(fmt.Sprintf("c%d", i))
	}
	cases := map[string][]json.RawMessage{
		"more than the cap":        tooMany,
		"a missing id":             {json.RawMessage(`{"type":"watch","target":"movie","tmdbId":603}`)},
		"a missing type":           {json.RawMessage(`{"id":"c1","target":"movie","tmdbId":603}`)},
		"an empty type":            {json.RawMessage(`{"id":"c1","type":"","target":"movie","tmdbId":603}`)},
		"an id too long":           {watch(strings.Repeat("x", maxCommandIDLength+1))},
		"an id used twice":         {watch("c1"), watch("c1")},
		"not an object":            {json.RawMessage(`"watch"`)},
		"a type of the wrong kind": {json.RawMessage(`{"id":"c1","type":7}`)},
	}
	for name, batch := range cases {
		t.Run(name, func(t *testing.T) {
			_, err := svc.ApplyCommands(context.Background(), user, batch)
			if !errors.Is(err, httpx.ErrValidation) {
				t.Fatalf("err = %v, want a validation error", err)
			}
		})
	}
	if n := watchRows(t, svc, user); n != 0 {
		t.Errorf("watch rows = %d, want 0 — a refused request applies nothing", n)
	}

	t.Run("an empty batch is fine", func(t *testing.T) {
		out, err := svc.ApplyCommands(context.Background(), user, nil)
		if err != nil || out.Results == nil || len(out.Results) != 0 {
			t.Fatalf("out = %+v, err = %v; want an empty, non-nil result list", out, err)
		}
	})
	t.Run("exactly the cap is accepted", func(t *testing.T) {
		if _, err := svc.ApplyCommands(context.Background(), user, tooMany[:maxBatchCommands]); err != nil {
			t.Fatalf("err = %v", err)
		}
	})
}

// A rate and a copyAdd are tracking actions, so locating an untracked title
// fetches it and writes its catalog rows. What the writer would refuse anyway
// is refused first: no TMDB call, and no title left in the catalog that
// nothing references.
func TestCommandsRefusedByPayloadFetchNothing(t *testing.T) {
	stub := bothTitles()
	svc, _ := commandService(t, stub)
	// The household's Jellyfin server is configured: the scan owns that kind.
	svc.Jellyfin = provider.NewJellyfin("http://jellyfin.test", "jellyfin-test-key")
	user := videotest.SeedUser(t, svc.DB, "alice")

	const season1 = `"target":"season","tmdbId":1396,"season":1`
	results := apply(t, svc, user,
		cmd("c1", "rate", movie603+`,"rating":11,"at":"2026-08-02T09:00:00Z"`),
		cmd("c2", "rate", movie603+`,"at":"2026-08-02T09:00:00Z"`),
		cmd("c3", "copyAdd", season1+`,"kind":"betamax","at":"2026-08-02T09:00:00Z"`),
		cmd("c4", "copyAdd", season1+`,"at":"2026-08-02T09:00:00Z"`),
		cmd("c5", "copyAdd", season1+`,"kind":"jellyfin","at":"2026-08-02T09:00:00Z"`),
	)
	wantStatuses(t, results, "c1:refused/validation c2:refused/validation c3:refused/validation "+
		"c4:refused/validation c5:refused/validation")
	for _, r := range results {
		if r.Message == "" {
			t.Errorf("%s: refused with no message", r.ID)
		}
	}
	for _, path := range []string{"/3/movie/603", "/3/tv/1396"} {
		if n := stub.CallCount(path); n != 0 {
			t.Errorf("TMDB was asked for %s %d times, want 0", path, n)
		}
	}
	if _, err := common.GetMovieByTMDBID(context.Background(), svc.DB, 603); !errors.Is(err, httpx.ErrNotFound) {
		t.Errorf("the movie is in the catalog after a refused rate: err = %v", err)
	}
	if _, err := common.GetShowByTMDBID(context.Background(), svc.DB, 1396); !errors.Is(err, httpx.ErrNotFound) {
		t.Errorf("the show is in the catalog after a refused copyAdd: err = %v", err)
	}
}

// failingRatings is the ratings writer with a fault nobody planned for.
type failingRatings struct {
	RatingWriter
	broken bool
}

func (f *failingRatings) Rate(ctx context.Context, userID int64, p common.RateParams, opts ...common.WriteOption) (common.RatingResult, error) {
	if f.broken {
		return common.RatingResult{}, errors.New("disk I/O error")
	}
	return f.RatingWriter.Rate(ctx, userID, p, opts...)
}

// A command that fails in a way nobody planned for is answered retry, not a
// 500 for the whole request: the app sends its queue oldest first, so a 500
// would be sent again unchanged and block every write queued behind it. The
// command's title is held back; the rest of the batch applies.
func TestCommandsUnexpectedFailureIsARetry(t *testing.T) {
	svc, _ := commandService(t, bothTitles())
	ratings := &failingRatings{RatingWriter: svc.writers.Ratings, broken: true}
	svc.writers.Ratings = ratings
	user := videotest.SeedUser(t, svc.DB, "alice")
	batch := []string{
		cmd("c1", "rate", movie603+`,"rating":8,"at":"2026-08-02T09:00:00Z"`),
		cmd("c2", "watchlistAdd", movie603+`,"at":"2026-08-02T10:00:00Z"`),
		cmd("c3", "watch", s1e1+`,"at":"2026-08-03T21:00:00Z"`),
	}
	wantStatuses(t, apply(t, svc, user, batch...), "c1:retry/internal c2:retry/held_back c3:applied")
	if n := watchRows(t, svc, user); n != 1 {
		t.Errorf("watch rows = %d, want 1 — the other title's command still applies", n)
	}

	// Never recorded: once the fault is gone the same command applies.
	ratings.broken = false
	wantStatuses(t, apply(t, svc, user, batch...), "c1:applied c2:applied c3:alreadyApplied")
}

// The caller going away is not a command's failure: nothing is left to answer.
func TestCommandsCancelledRequestIsAnError(t *testing.T) {
	svc, _ := commandService(t, bothTitles())
	user := videotest.SeedUser(t, svc.DB, "alice")
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	raw := []json.RawMessage{json.RawMessage(cmd("c1", "watch", movie603+`,"at":"2026-08-01T20:00:00Z"`))}
	if _, err := svc.ApplyCommands(ctx, user, raw); !errors.Is(err, context.Canceled) {
		t.Fatalf("err = %v, want context.Canceled", err)
	}
}

// wholeShowCalls is what fetching the show whole costs the stub: the root and
// one call per season, all on the show's own path.
func wholeShowCalls(t *testing.T) int {
	t.Helper()
	stub := bothTitles()
	svc, _ := commandService(t, stub)
	if _, err := svc.FetchWholeShow(context.Background(), 1396); err != nil {
		t.Fatalf("FetchWholeShow: %v", err)
	}
	return stub.CallCount("/3/tv/1396")
}

// A refused command leaves nothing behind. A show the server does not hold is
// fetched whole before it is written, so a command about a season or an
// episode TMDB does not list — stamped too long ago to be waited for — is
// refused with the catalog untouched: written first, the show would sit there
// with no reference to it. The fetch is kept for the request, so the next
// command on that show does not pay for it again.
func TestCommandsRefusedPartLeavesNoShowBehind(t *testing.T) {
	stub := bothTitles()
	svc, _ := commandService(t, stub)
	user := videotest.SeedUser(t, svc.DB, "alice")
	const old = `"at":"2026-08-03T21:00:00Z"`

	results := apply(t, svc, user,
		cmd("c1", "watch", s2e(99)+`,`+old),
		cmd("c2", "copyAdd", `"target":"season","tmdbId":1396,"season":9,"kind":"dvd",`+old),
	)
	wantStatuses(t, results, "c1:refused/not_found c2:refused/not_found")
	if _, err := common.GetShowByTMDBID(context.Background(), svc.DB, 1396); !errors.Is(err, httpx.ErrNotFound) {
		t.Fatalf("the show is in the catalog after two refused commands: err = %v", err)
	}
	if got, want := stub.CallCount("/3/tv/1396"), wholeShowCalls(t); got != want {
		t.Errorf("TMDB was asked %d times for the show, want %d — one whole fetch for both commands", got, want)
	}

	// A refusal holds nothing back: a command the show does have applies in
	// the same request as one it does not, off the one fetch.
	calls := stub.CallCount("/3/tv/1396")
	results = apply(t, svc, user,
		cmd("d1", "watch", s2e(98)+`,`+old),
		cmd("d2", "watch", s1e1+`,`+old),
	)
	wantStatuses(t, results, "d1:refused/not_found d2:applied")
	if got, want := stub.CallCount("/3/tv/1396")-calls, wholeShowCalls(t); got != want {
		t.Errorf("TMDB was asked %d times for the show, want %d", got, want)
	}
	if n := watchRows(t, svc, user); n != 1 {
		t.Errorf("watch rows = %d, want 1", n)
	}
}

// "Listed" is what the written show would resolve: an episode named by its own
// TMDB id is found wherever TMDB now lists it, whatever position the phone
// still calls it by.
func TestCommandsUntrackedShowListsAnEpisodeByItsID(t *testing.T) {
	stub := &videotest.ProviderStub{Bodies: map[string]string{"/3/tv/1396": withEpisodeID(62087)}}
	svc, _ := commandService(t, stub)
	user := videotest.SeedUser(t, svc.DB, "alice")

	results := apply(t, svc, user, cmd("c1", "watch",
		`"target":"episode","tmdbId":1396,"season":7,"episode":7,"episodeTmdbId":62087,"at":"2026-08-03T21:00:00Z"`))
	wantStatuses(t, results, "c1:applied")
	n := videotest.CountRows(t, svc.DB, `
SELECT COUNT(*) FROM user_watch_history h
JOIN episodes e ON e.id = h.target_id
WHERE h.user_id = ? AND h.target_type = 'episode' AND e.season_number = 2 AND e.episode_number = 3`, user)
	if n != 1 {
		t.Errorf("watches on S2E3 = %d, want 1", n)
	}
}

// A command still within its grace is waiting, not refused, so its show is
// written: the retry then costs one season's refresh, not the whole fetch.
func TestCommandsWaitingPartKeepsItsShow(t *testing.T) {
	stub := bothTitles()
	svc, _ := commandService(t, stub)
	user := videotest.SeedUser(t, svc.DB, "alice")
	watch := cmd("c1", "watch", s2e(99)+`,"at":"2026-08-19T11:00:00Z"`) // an hour before commandNow

	wantStatuses(t, apply(t, svc, user, watch), "c1:retry/not_listed_yet")
	if _, err := common.GetShowByTMDBID(context.Background(), svc.DB, 1396); err != nil {
		t.Fatalf("the show was not kept for the retry: %v", err)
	}
	calls := stub.CallCount("/3/tv/1396")
	wantStatuses(t, apply(t, svc, user, watch), "c1:retry/not_listed_yet")
	if got := stub.CallCount("/3/tv/1396") - calls; got != 1 {
		t.Errorf("the retry cost %d calls, want 1 — the one season, not the show again", got)
	}
}

// A caller that gives up while its command's title is being fetched must not
// cost the fetch. A show is written in one transaction after its last season
// arrives, so a fetch that died with its request would keep nothing — and the
// app, which sends its queue oldest first, would start the same fetch again at
// every sync and never get past that command. The fetch runs to its end
// instead: the request still ends as cancelled, and the retry needs no call.
func TestCommandsFetchOutlivesItsRequest(t *testing.T) {
	stub := bothTitles()
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	// The caller goes away as the first TMDB answer comes back.
	svc, _ := commandServiceOn(t, &videotest.CancelAfter{Inner: stub, Cancel: cancel})
	user := videotest.SeedUser(t, svc.DB, "alice")
	watch := cmd("c1", "watch", s1e1+`,"at":"2026-08-03T21:00:00Z"`)

	if _, err := svc.ApplyCommands(ctx, user, []json.RawMessage{json.RawMessage(watch)}); !errors.Is(err, context.Canceled) {
		t.Fatalf("err = %v, want context.Canceled", err)
	}
	if _, err := common.GetShowByTMDBID(context.Background(), svc.DB, 1396); err != nil {
		t.Fatalf("the show is not in the catalog after its request was cancelled mid-fetch: %v", err)
	}
	if n := watchRows(t, svc, user); n != 0 {
		t.Errorf("watch rows = %d, want 0 — nobody was left to answer, so the command did not apply", n)
	}

	calls := stub.CallCount("/3/tv/1396")
	wantStatuses(t, apply(t, svc, user, watch), "c1:applied")
	if got := stub.CallCount("/3/tv/1396") - calls; got != 0 {
		t.Errorf("the retry asked TMDB for the show %d times, want 0 — it is local now", got)
	}
}

// The movie's fetch is detached the same way: a caller gone as TMDB answers
// still leaves the movie in the catalog, and the retry needs no call.
func TestCommandsMovieFetchOutlivesItsRequest(t *testing.T) {
	stub := bothTitles()
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	svc, _ := commandServiceOn(t, &videotest.CancelAfter{Inner: stub, Cancel: cancel})
	user := videotest.SeedUser(t, svc.DB, "alice")
	watch := cmd("c1", "watch", movie603+`,"at":"2026-08-01T20:00:00Z"`)

	if _, err := svc.ApplyCommands(ctx, user, []json.RawMessage{json.RawMessage(watch)}); !errors.Is(err, context.Canceled) {
		t.Fatalf("err = %v, want context.Canceled", err)
	}
	if _, err := common.GetMovieByTMDBID(context.Background(), svc.DB, 603); err != nil {
		t.Fatalf("the movie is not in the catalog after its request was cancelled mid-fetch: %v", err)
	}
	if n := watchRows(t, svc, user); n != 0 {
		t.Errorf("watch rows = %d, want 0", n)
	}

	calls := stub.CallCount("/3/movie/603")
	wantStatuses(t, apply(t, svc, user, watch), "c1:applied")
	if got := stub.CallCount("/3/movie/603") - calls; got != 0 {
		t.Errorf("the retry asked TMDB for the movie %d times, want 0", got)
	}
}

// And so is the one season's refresh: the episode it brought arrives although
// the caller left while TMDB was answering.
func TestCommandsSeasonRefreshOutlivesItsRequest(t *testing.T) {
	stub := bothTitles()
	// Armed only once the show is in place, so the setup's own fetch does not
	// end the request before it starts.
	cancel := func() {}
	svc, _ := commandServiceOn(t, &videotest.CancelAfter{Inner: stub, Cancel: func() { cancel() }})
	user := videotest.SeedUser(t, svc.DB, "alice")
	show, err := svc.MaterialiseShow(context.Background(), 1396)
	if err != nil {
		t.Fatalf("MaterialiseShow: %v", err)
	}
	// As if S2E4 had aired after the server last fetched the season.
	exec(t, svc.DB, `DELETE FROM episodes WHERE show_id = ? AND season_number = 2 AND episode_number = 4`, show.ID)
	ctx, stop := context.WithCancel(context.Background())
	defer stop()
	cancel = stop
	watch := cmd("c1", "watch", s2e(4)+`,"at":"2026-08-03T21:00:00Z"`)

	if _, err := svc.ApplyCommands(ctx, user, []json.RawMessage{json.RawMessage(watch)}); !errors.Is(err, context.Canceled) {
		t.Fatalf("err = %v, want context.Canceled", err)
	}
	cancel = func() {}
	n := videotest.CountRows(t, svc.DB,
		`SELECT COUNT(*) FROM episodes WHERE show_id = ? AND season_number = 2 AND episode_number = 4`, show.ID)
	if n != 1 {
		t.Fatalf("S2E4 rows = %d, want 1 — the refresh was not kept", n)
	}

	calls := stub.CallCount("/3/tv/1396")
	wantStatuses(t, apply(t, svc, user, watch), "c1:applied")
	if got := stub.CallCount("/3/tv/1396") - calls; got != 0 {
		t.Errorf("the retry asked TMDB %d times, want 0 — the episode is local now", got)
	}
}

// A request that is already gone starts no fetch. The movie's lookup runs on
// the request's own context, and its failure is returned: left to the detached
// lookup behind it, a cancelled request would fetch the movie anyway — and
// past the budget check, which only a "not here" answer reaches.
func TestCommandsGoneRequestStartsNoMovieFetch(t *testing.T) {
	stub := bothTitles()
	svc, _ := commandService(t, stub)
	user := videotest.SeedUser(t, svc.DB, "alice")
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	run := &batchRun{
		userID: user, started: time.Now(), budget: commandFetchBudget,
		held: map[titleKey]bool{}, refreshed: map[seasonKey]bool{},
		unwritten: map[int64]common.FetchedShow{}, touched: map[titleKey]bool{},
	}
	c := Command{ID: "c1", Type: cmdWatch, Target: "movie", TMDBID: 603, At: "2026-08-01T20:00:00Z"}

	if _, _, err := svc.locate(ctx, run, c, commandKinds[cmdWatch], c.At); !errors.Is(err, context.Canceled) {
		t.Fatalf("err = %v, want context.Canceled", err)
	}
	if n := stub.CallCount("/3/movie/603"); n != 0 {
		t.Errorf("TMDB was asked for the movie %d times by a request that had gone, want 0", n)
	}
	if _, err := common.GetMovieByTMDBID(context.Background(), svc.DB, 603); !errors.Is(err, httpx.ErrNotFound) {
		t.Errorf("the movie was written by a request that had gone: err = %v", err)
	}
}

// importGate is a scripted ImportGate: each call takes the next answer, and
// the last one repeats.
type importGate struct{ answers []bool }

func (g *importGate) ImportRunning(int64) bool {
	running := g.answers[0]
	if len(g.answers) > 1 {
		g.answers = g.answers[1:]
	}
	return running
}

// While a file import runs for the user nothing new applies: the import makes
// each title's state the file's when it reaches it, so a command applied to a
// title it has not reached yet would be erased — and, acknowledged, would then
// vanish from the phone at the next snapshot. A settled id is still answered
// from its record, and the commands apply once the job has ended.
func TestCommandsWaitWhileAnImportRuns(t *testing.T) {
	svc, _ := commandService(t, bothTitles())
	user := videotest.SeedUser(t, svc.DB, "alice")
	settled := cmd("c0", "watchlistAdd", movie603+`,"at":"2026-07-01T08:00:00Z"`)
	wantStatuses(t, apply(t, svc, user, settled), "c0:applied")

	watch := cmd("c1", "watch", movie603+`,"at":"2026-08-01T20:00:00Z"`)
	unknown := cmd("c2", "pin", show1396+`,"at":"2026-08-01T20:00:00Z"`)
	svc.imports = &importGate{answers: []bool{true}}
	wantStatuses(t, apply(t, svc, user, settled, watch, unknown),
		"c0:alreadyApplied c1:retry/import_running c2:retry/import_running")
	if n := watchRows(t, svc, user); n != 0 {
		t.Errorf("watch rows = %d, want 0 — a command applied under a running import", n)
	}
	if _, found, err := common.GetSyncCommand(context.Background(), svc.DB, user, "c1"); err != nil || found {
		t.Errorf("a waiting command was recorded: found = %v, err = %v", found, err)
	}

	svc.imports = &importGate{answers: []bool{false}}
	wantStatuses(t, apply(t, svc, user, settled, watch), "c0:alreadyApplied c1:applied")
}

// The gate is asked per command, so a job that ends under a batch lets the
// rest of it through — but never past a command of the same title that was
// made to wait.
func TestCommandsImportEndingMidBatchKeepsTitleOrder(t *testing.T) {
	svc, _ := commandService(t, bothTitles())
	user := videotest.SeedUser(t, svc.DB, "alice")
	svc.imports = &importGate{answers: []bool{true, false}}

	results := apply(t, svc, user,
		cmd("c1", "watch", movie603+`,"at":"2026-08-01T20:00:00Z"`),
		cmd("c2", "rate", movie603+`,"rating":8,"at":"2026-08-02T09:00:00Z"`),
		cmd("c3", "watchlistAdd", show1396+`,"at":"2026-07-01T08:00:00Z"`),
	)
	wantStatuses(t, results, "c1:retry/import_running c2:retry/held_back c3:applied")
}

// A command whose target cannot be read — the wrong JSON type, or a kind of
// target a newer app added — may be about the movie of that id or the show of
// that id. It counts as both: it waits behind either, and holds both back.
func TestCommandsUnreadableTargetHoldsEitherTitle(t *testing.T) {
	svc, _ := commandService(t, bothTitles())
	user := videotest.SeedUser(t, svc.DB, "alice")

	// It waits behind a held movie of its id.
	results := apply(t, svc, user,
		cmd("c1", "pin", movie603+`,"at":"2026-08-01T20:00:00Z"`),
		cmd("c2", "rate", `"target":7,"tmdbId":603,"rating":8,"at":"2026-08-02T09:00:00Z"`),
	)
	wantStatuses(t, results, "c1:unsupported c2:retry/held_back")

	// And answered unsupported itself, it holds the movie and the show of its
	// id — but no other title.
	results = apply(t, svc, user,
		cmd("d1", "pin", `"target":"person","tmdbId":1396,"at":"2026-08-01T20:00:00Z"`),
		cmd("d2", "watchlistAdd", show1396+`,"at":"2026-07-01T08:00:00Z"`),
		cmd("d3", "watchlistAdd", `"target":"movie","tmdbId":1396,"at":"2026-07-01T08:00:00Z"`),
		cmd("d4", "watchlistAdd", movie603+`,"at":"2026-07-01T08:00:00Z"`),
	)
	wantStatuses(t, results, "d1:unsupported d2:retry/held_back d3:retry/held_back d4:applied")
}

// TMDB does not hand every caller the same copy at the same moment, so an
// episode the phone has just been shown can be absent from the season this
// server is given. A command stamped within the last day waits for it instead
// of being refused — a refusal would drop the write, and the next snapshot
// would erase it from the phone. Past the day the position is one TMDB does
// not list.
func TestCommandsRecentUnknownEpisodeWaits(t *testing.T) {
	stub := bothTitles()
	svc, clock := commandService(t, stub)
	user := videotest.SeedUser(t, svc.DB, "alice")
	if _, err := svc.MaterialiseShow(context.Background(), 1396); err != nil {
		t.Fatalf("MaterialiseShow: %v", err)
	}
	calls := stub.CallCount("/3/tv/1396")

	// An hour before commandNow.
	const recent = `"at":"2026-08-19T11:00:00Z"`
	batch := []string{
		cmd("c1", "watch", s2e(9)+`,`+recent),
		cmd("c2", "watch", s1e1+`,`+recent),
		cmd("c3", "watch", movie603+`,`+recent),
		// The same position, stamped long ago: no lag explains that one.
		cmd("c4", "rate", s2e(9)+`,"rating":7,"at":"2026-08-03T21:00:00Z"`),
	}
	wantStatuses(t, apply(t, svc, user, batch...),
		"c1:retry/not_listed_yet c2:retry/held_back c3:applied c4:retry/held_back")
	if got := stub.CallCount("/3/tv/1396") - calls; got != 1 {
		t.Errorf("the season was fetched %d times, want exactly 1", got)
	}

	// A season TMDB does not list at all is waited for the same way.
	wantStatuses(t, apply(t, svc, user,
		cmd("d1", "copyAdd", `"target":"season","tmdbId":1396,"season":9,"kind":"dvd",`+recent)),
		"d1:retry/not_listed_yet")

	// A day on, the wait is over: refused, and the title's other commands go
	// through. A retry was never recorded, so each is judged again.
	*clock = commandNow.Add(25 * time.Hour)
	wantStatuses(t, apply(t, svc, user, batch...),
		"c1:refused/not_found c2:applied c3:alreadyApplied c4:refused/not_found")
}
