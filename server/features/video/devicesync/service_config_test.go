package devicesync

import (
	"context"
	"encoding/json"
	"errors"
	"strings"
	"testing"
	"time"

	"mbyte.ro/sofalog/features/video/common"
	"mbyte.ro/sofalog/features/video/videotest"
	"mbyte.ro/sofalog/httpx"
	"mbyte.ro/sofalog/provider"
)

func configFor(t *testing.T, svc *Service, userID int64) Config {
	t.Helper()
	config, err := svc.Config(context.Background(), userID, true)
	if err != nil {
		t.Fatalf("Config: %v", err)
	}
	return config
}

func TestConfigRefusesASession(t *testing.T) {
	svc := syncService(t)
	svc.OMDb = provider.NewOMDb("omdb-test-key")
	user := videotest.SeedUser(t, svc.DB, "a@example.com")

	config, err := svc.Config(context.Background(), user, false)
	if !errors.Is(err, httpx.ErrForbidden) {
		t.Fatalf("err = %v, want ErrForbidden", err)
	}
	if config != (Config{}) {
		t.Errorf("a refused read still returned %+v", config)
	}
}

// The zone is the one the server measures this user's day in (D-038): their
// own when they chose one, else DEFAULT_TIMEZONE — and UTC on a Core with
// neither, which is what a hand-built one is.
func TestConfigTimezone(t *testing.T) {
	bucharest, err := time.LoadLocation("Europe/Bucharest")
	if err != nil {
		t.Fatalf("loading the zone: %v", err)
	}
	for _, tc := range []struct {
		name        string
		defaultZone *time.Location
		userZone    string
		want        string
	}{
		{"no default, no choice", nil, "", "UTC"},
		{"the server default", bucharest, "", "Europe/Bucharest"},
		{"the user's own wins", bucharest, "America/New_York", "America/New_York"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			svc := syncService(t)
			svc.DefaultZone = tc.defaultZone
			user := videotest.SeedUser(t, svc.DB, "a@example.com")
			videotest.SetUserTimezone(t, svc.DB, user, tc.userZone)
			if got := configFor(t, svc, user).Timezone; got != tc.want {
				t.Errorf("timezone = %q, want %q", got, tc.want)
			}
		})
	}
}

// The link is the caller's own, and the TMDB session behind it never leaves:
// the reading the document is built from does not even select it.
func TestConfigTMDBLinkIsTheCallersAndCarriesNoSession(t *testing.T) {
	svc := syncService(t)
	linked := videotest.SeedUser(t, svc.DB, "a@example.com")
	other := videotest.SeedUser(t, svc.DB, "b@example.com")
	videotest.SeedTMDBLink(t, svc.DB, linked, videotest.TMDBLink{
		Username: "mihai", SessionID: testSessionID, SetupDone: true,
		Sync: common.TMDBSyncKinds{Ratings: true, Favorites: true},
	})

	got := configFor(t, svc, linked).TMDBLink
	if !got.Linked || got.Broken || got.Username == nil || *got.Username != "mihai" || !got.SetupDone {
		t.Errorf("the linked user's link = %+v", got)
	}
	if got.Sync != (ConfigSyncKinds{Ratings: true, Favorites: true}) {
		t.Errorf("switches = %+v, want ratings and favorites on", got.Sync)
	}
	if theirs := configFor(t, svc, other).TMDBLink; theirs != (ConfigTMDBLink{}) {
		t.Errorf("another user reads a link they do not have: %+v", theirs)
	}

	encoded, err := json.Marshal(configFor(t, svc, linked))
	if err != nil {
		t.Fatalf("encoding: %v", err)
	}
	if strings.Contains(string(encoded), testSessionID) {
		t.Errorf("the TMDB session id is in the document: %s", encoded)
	}
}

// What the configuration read says about a link is what GET /video/tmdb/link
// says: both are projections of common's one reading.
func TestConfigTMDBLinkMatchesTheSharedReading(t *testing.T) {
	svc := syncService(t)
	user := videotest.SeedUser(t, svc.DB, "a@example.com")
	videotest.SeedTMDBLink(t, svc.DB, user, videotest.TMDBLink{
		Username: "mihai", SessionID: testSessionID, Broken: true, SetupDone: true,
		Sync: common.TMDBSyncKinds{Watchlist: true},
	})

	state, err := svc.TMDBLinkState(context.Background(), user)
	if err != nil {
		t.Fatalf("TMDBLinkState: %v", err)
	}
	got := configFor(t, svc, user).TMDBLink
	if got.Linked != state.Linked || got.Broken != state.Broken || *got.Username != *state.Username || got.SetupDone != state.SetupDone {
		t.Errorf("config says %+v, the shared reading %+v", got, state)
	}
	if got.Sync != (ConfigSyncKinds{Ratings: state.Sync.Ratings, Watchlist: state.Sync.Watchlist, Favorites: state.Sync.Favorites}) {
		t.Errorf("switches %+v, the shared reading %+v", got.Sync, state.Sync)
	}
}

func TestConfigOMDbKeyAndServerSettings(t *testing.T) {
	svc := syncService(t)
	user := videotest.SeedUser(t, svc.DB, "a@example.com")

	// No client at all (a hand-built Core) and an unconfigured one both read
	// as "the server has no key", and the key route is then a 404.
	if got := configFor(t, svc, user); got.OMDbAvailable {
		t.Error("no client: omdbAvailable = true, want false")
	}
	svc.OMDb = provider.NewOMDb("")
	if got := configFor(t, svc, user); got.OMDbAvailable {
		t.Error("unconfigured client: omdbAvailable = true, want false")
	}
	if _, err := svc.OMDbKey(true); !errors.Is(err, httpx.ErrNotFound) {
		t.Errorf("no key: err = %v, want not found", err)
	}
	svc.OMDb = provider.NewOMDb("omdb-test-key")
	got := configFor(t, svc, user)
	if !got.OMDbAvailable {
		t.Error("omdbAvailable = false, want true")
	}
	// The key is asked for on its own, never carried by the configuration.
	key, err := svc.OMDbKey(true)
	if err != nil || key.APIKey != "omdb-test-key" {
		t.Errorf("OMDbKey = %+v, %v; want the server's", key, err)
	}
	if _, err := svc.OMDbKey(false); !errors.Is(err, httpx.ErrForbidden) {
		t.Errorf("a session: err = %v, want forbidden", err)
	}
	if got.WatchRegion != videotest.WatchRegion || got.ProtocolVersion != ProtocolVersion {
		t.Errorf("region %q version %d, want %q and %d", got.WatchRegion, got.ProtocolVersion, videotest.WatchRegion, ProtocolVersion)
	}
	// The server's own clock, in UTC, for the device to compare with its own.
	if want := videotest.FixedClock().Format(time.RFC3339); got.ServerTime != want {
		t.Errorf("serverTime = %q, want %q", got.ServerTime, want)
	}
}
