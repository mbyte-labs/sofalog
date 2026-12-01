package devicesync

import (
	"context"
	"fmt"

	"mbyte.ro/sofalog/httpx"
)

// ProtocolVersion is the version of the linked protocol this server speaks
// (D-040). It is raised when a command type or a snapshot field is added, so a
// newer app can say "the server needs updating" before the user queues a week
// of commands the server would answer unsupported.
const ProtocolVersion = 1

// Config is GET /video/sync/config: the server's settings a linked device
// follows. They are settings, not log, which is why they are not in the
// snapshot. camelCase like the rest of the linked protocol; every field is
// always present, and null says "none".
type Config struct {
	ProtocolVersion int `json:"protocolVersion"`
	// Timezone is the IANA zone the server measures this user's day in
	// (D-038) — their own, else DEFAULT_TIMEZONE. A linked device measures its
	// day in it and cannot edit it.
	Timezone string `json:"timezone"`
	// ServerTime is this server's clock at the moment of the answer, RFC3339
	// UTC. The device compares it with its own: a command stamped ahead of this
	// clock waits instead of applying (clock_ahead), and a backup file's entry
	// stamped ahead of it is skipped — so the app warns about the difference
	// before either happens, whichever side is wrong.
	ServerTime string `json:"serverTime"`
	// WatchRegion is TMDB_WATCH_REGION (D-022), likewise read-only on the
	// device while linked.
	WatchRegion string `json:"watchRegion"`
	// OMDbAPIKey is the server's OMDb key (D-042), null when it has none: the
	// one key a client is ever handed, and the reason this route answers a
	// device token only.
	OMDbAPIKey *string `json:"omdbApiKey"`
	// JellyfinSynced says the server's library scan owns the `jellyfin` copy
	// kind (D-033). While it does, the snapshot carries no copy of that kind
	// and a copyAdd or copyRemove of it is refused — so the device shows the
	// kind as not the user's to set, rather than offer a tap that undoes
	// itself at the next sync.
	JellyfinSynced bool           `json:"jellyfinSynced"`
	TMDBLink       ConfigTMDBLink `json:"tmdbLink"`
}

// ConfigTMDBLink is the server's TMDB account link for this user — the fields
// GET /video/tmdb/link answers, out of the same reading (common.TMDBLinkState).
// It is what the app's TMDB screen shows while linked.
type ConfigTMDBLink struct {
	Linked    bool            `json:"linked"`
	Broken    bool            `json:"broken"`
	Username  *string         `json:"username"`
	SetupDone bool            `json:"setupDone"`
	Sync      ConfigSyncKinds `json:"sync"`
}

// ConfigSyncKinds is the three "keep in sync" switches (D-036).
type ConfigSyncKinds struct {
	Ratings   bool `json:"ratings"`
	Watchlist bool `json:"watchlist"`
	Favorites bool `json:"favorites"`
}

// Config answers a paired device and nobody else. viaToken is whether the
// request presented an API token: a session is refused BEFORE anything is
// read, so the OMDb key can never reach a browser. A pure local read — never a
// provider call, never a 503.
func (s *Service) Config(ctx context.Context, userID int64, viaToken bool) (Config, error) {
	if !viaToken {
		return Config{}, fmt.Errorf("%w: this route answers a device token only", httpx.ErrForbidden)
	}
	clock, err := s.ClockFor(ctx, userID)
	if err != nil {
		return Config{}, err
	}
	link, err := s.TMDBLinkState(ctx, userID)
	if err != nil {
		return Config{}, err
	}
	out := Config{
		ProtocolVersion: ProtocolVersion,
		Timezone:        clock.Zone.String(),
		ServerTime:      clock.Now,
		WatchRegion:     s.WatchRegion,
		JellyfinSynced:  s.JellyfinSynced(),
		TMDBLink: ConfigTMDBLink{
			Linked:    link.Linked,
			Broken:    link.Broken,
			Username:  link.Username,
			SetupDone: link.SetupDone,
			Sync: ConfigSyncKinds{
				Ratings:   link.Sync.Ratings,
				Watchlist: link.Sync.Watchlist,
				Favorites: link.Sync.Favorites,
			},
		},
	}
	if key := s.OMDb.APIKey(); key != "" {
		out.OMDbAPIKey = &key
	}
	return out, nil
}
