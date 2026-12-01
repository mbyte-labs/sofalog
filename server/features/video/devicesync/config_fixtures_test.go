package devicesync

import (
	"encoding/json"
	"net/http"
	"os"
	"reflect"
	"testing"

	"mbyte.ro/sofalog/features/video/common"
	"mbyte.ro/sofalog/features/video/videotest"
	"mbyte.ro/sofalog/provider"
)

// The configuration read is written here and parsed by the Android app.
// fixtures/video-rules/sync-config.json holds the document as served for each
// state a link can be in; the app's parser runs the same file, so a field
// renamed on one side fails the other. The cases are served through the
// route, as a paired device would receive them.
func TestConfigFixtures(t *testing.T) {
	raw, err := os.ReadFile("../../../../fixtures/video-rules/sync-config.json")
	if err != nil {
		t.Fatalf("reading the fixture: %v", err)
	}
	var file struct {
		Cases []struct {
			Name    string `json:"name"`
			Zone    string `json:"zone"`
			OMDbKey string `json:"omdbKey"`
			// Jellyfin: the server has a Jellyfin server configured, so its
			// library scan owns the jellyfin copy kind (D-033).
			Jellyfin bool `json:"jellyfin"`
			Link     *struct {
				Username  string `json:"username"`
				Broken    bool   `json:"broken"`
				SetupDone bool   `json:"setupDone"`
				Ratings   bool   `json:"ratings"`
				Watchlist bool   `json:"watchlist"`
				Favorites bool   `json:"favorites"`
			} `json:"link"`
			Document json.RawMessage `json:"document"`
		} `json:"cases"`
	}
	if err := json.Unmarshal(raw, &file); err != nil {
		t.Fatalf("decoding the fixture: %v", err)
	}
	if len(file.Cases) == 0 {
		t.Fatal("the fixture holds no cases")
	}

	for _, tc := range file.Cases {
		t.Run(tc.Name, func(t *testing.T) {
			svc := syncService(t)
			svc.OMDb = provider.NewOMDb(tc.OMDbKey)
			if tc.Jellyfin {
				withJellyfin(svc)
			}
			user := videotest.SeedUser(t, svc.DB, "a@example.com")
			videotest.SetUserTimezone(t, svc.DB, user, tc.Zone)
			if tc.Link != nil {
				videotest.SeedTMDBLink(t, svc.DB, user, videotest.TMDBLink{
					Username: tc.Link.Username, SessionID: testSessionID,
					Broken: tc.Link.Broken, SetupDone: tc.Link.SetupDone,
					Sync: common.TMDBSyncKinds{Ratings: tc.Link.Ratings, Watchlist: tc.Link.Watchlist, Favorites: tc.Link.Favorites},
				})
			}

			rec := doConfig(t, configMux(svc), user, testTokenID)
			if rec.Code != http.StatusOK {
				t.Fatalf("status = %d, want 200; body %s", rec.Code, rec.Body)
			}
			var got, want any
			if err := json.Unmarshal(rec.Body.Bytes(), &got); err != nil {
				t.Fatalf("decoding the response: %v", err)
			}
			if err := json.Unmarshal(tc.Document, &want); err != nil {
				t.Fatalf("decoding the case's document: %v", err)
			}
			if !reflect.DeepEqual(got, want) {
				t.Errorf("served\n %s\nwant\n %s", rec.Body, tc.Document)
			}
		})
	}
}
