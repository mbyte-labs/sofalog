package common

// The backup document's title groups (D-040): one user's video state — watch
// history, ratings, watchlist, favorites, dropped shows and owned copies —
// grouped per title and TMDB-addressed, so nothing in it is a local id. It is
// the Android app's backup file's shape (androidApp's domain/Backup.kt), which
// is why the names are camelCase unlike the rest of /api/v1: the device
// snapshot serves these, and the backup-file importer reads them.
//
// Inside a title, absent means "not there": no nulls and no empty lists. An
// instant is RFC3339 UTC, as stored. Title is there for a human reader and for
// a report; nothing ever resolves by it.

// BackupFormat and BackupSchemaVersion are the file's envelope: what the
// server's download writes (devicesync, D-043) and what the importer reads
// (restore). The Kotlin twins are BACKUP_FORMAT and BACKUP_SCHEMA_VERSION.
const (
	BackupFormat        = "sofalog-backup"
	BackupSchemaVersion = 1
)

// BackupRating is a rating and the instant it was last set.
type BackupRating struct {
	Value int    `json:"value"`
	At    string `json:"at"`
}

// BackupCopy is one owned copy of a movie.
type BackupCopy struct {
	Kind    string `json:"kind"`
	AddedAt string `json:"addedAt"`
}

// BackupSeasonCopy is one owned copy of a season, by season number — a show
// is owned per season (D-021).
type BackupSeasonCopy struct {
	Season  int    `json:"season"`
	Kind    string `json:"kind"`
	AddedAt string `json:"addedAt"`
}

// BackupMovie is one movie's whole user state.
type BackupMovie struct {
	TMDBID      int64         `json:"tmdbId"`
	Title       string        `json:"title"`
	Watches     []string      `json:"watches,omitempty"`
	Rating      *BackupRating `json:"rating,omitempty"`
	WatchlistAt string        `json:"watchlistAt,omitempty"`
	FavoriteAt  string        `json:"favoriteAt,omitempty"`
	Copies      []BackupCopy  `json:"copies,omitempty"`
}

// BackupEpisode is one episode's watches and rating. It is named twice: by
// its own TMDB id when the catalog holds one, and always by its position —
// TMDB renumbers, so a reader tries the id first (D-023). Season and Episode
// are never omitted: 0 is Specials, and a pilot can be episode 0.
type BackupEpisode struct {
	TMDBID  *int64        `json:"tmdbId,omitempty"`
	Season  int           `json:"season"`
	Episode int           `json:"episode"`
	Watches []string      `json:"watches,omitempty"`
	Rating  *BackupRating `json:"rating,omitempty"`
}

// BackupShow is one show's whole user state. DroppedAt is the one status that
// travels — every other status is rebuilt from the log (D-010).
type BackupShow struct {
	TMDBID       int64              `json:"tmdbId"`
	Title        string             `json:"title"`
	Rating       *BackupRating      `json:"rating,omitempty"`
	WatchlistAt  string             `json:"watchlistAt,omitempty"`
	FavoriteAt   string             `json:"favoriteAt,omitempty"`
	DroppedAt    string             `json:"droppedAt,omitempty"`
	Episodes     []BackupEpisode    `json:"episodes,omitempty"`
	SeasonCopies []BackupSeasonCopy `json:"seasonCopies,omitempty"`
}
