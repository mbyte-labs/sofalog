package restore

import (
	"bytes"
	"cmp"
	"encoding/json"
	"errors"
	"fmt"
	"slices"
	"time"

	"mbyte.ro/sofalog/features/video/common"
	"mbyte.ro/sofalog/httpx"
)

// The Android app's own backup file (D-040), read on the server: the Go twin
// of the app's domain/Backup.kt. One JSON document holding a user's state and
// nothing else, grouped per title and TMDB-addressed. The two readers are held
// together by fixtures/video-rules/backup-restore.json — change a rule here,
// change the fixture and the Kotlin side.

const (
	sofalogBackupFormat = common.BackupFormat
)

const (
	sofalogBackupVersion = common.BackupSchemaVersion
)

// The reasons a file is refused before anything is read out of it. They are
// the app's own codes, so one fixture can name a refusal for both readers.
const (
	backupRefusedNotJSON = "not_json"
)

const (
	backupRefusedFormat = "format"
)

const (
	backupRefusedVersion = "version"
)

const (
	backupRefusedShape = "shape"
)

// backupRefusal is a file the importer will not read, with the code that says
// which way it is wrong. It is a validation error to every caller — the
// request's 422 — and the code is there for the tests and the shared fixture.
type backupRefusal struct {
	code    string
	message string
}

func (e *backupRefusal) Error() string { return httpx.ErrValidation.Error() + ": " + e.message }

func (e *backupRefusal) Unwrap() error { return httpx.ErrValidation }

func refuseBackup(code, format string, args ...any) error {
	return &backupRefusal{code: code, message: fmt.Sprintf(format, args...)}
}

// SofalogBackup is the file as the READER sees it, which is not how the
// snapshot writes it (common.BackupMovie and friends): every entry field is a
// pointer here, so one a file leaves out is nil — a skipped entry — and never
// a zero, which for a season or an episode number would be a real position.
// The envelope's four fields are declared, read or not, because the strict
// decode refuses anything undeclared.
type SofalogBackup struct {
	Format        string               `json:"format"`
	SchemaVersion int                  `json:"schemaVersion"`
	ExportedAt    *string              `json:"exportedAt"`
	AppVersion    *string              `json:"appVersion"`
	Movies        []SofalogBackupMovie `json:"movies"`
	Shows         []SofalogBackupShow  `json:"shows"`
}

type SofalogBackupRating struct {
	Value *int    `json:"value"`
	At    *string `json:"at"`
}

type SofalogBackupCopy struct {
	Kind    *string `json:"kind"`
	AddedAt *string `json:"addedAt"`
}

type SofalogBackupSeasonCopy struct {
	Season  *int    `json:"season"`
	Kind    *string `json:"kind"`
	AddedAt *string `json:"addedAt"`
}

// Title is for whoever opens the file; the import never resolves by it, and
// uses it only to name a skipped entry before the catalog can.
type SofalogBackupMovie struct {
	TMDBID      *int64               `json:"tmdbId"`
	Title       *string              `json:"title"`
	Watches     []string             `json:"watches"`
	Rating      *SofalogBackupRating `json:"rating"`
	WatchlistAt *string              `json:"watchlistAt"`
	FavoriteAt  *string              `json:"favoriteAt"`
	Copies      []SofalogBackupCopy  `json:"copies"`
}

// An episode by its own TMDB id and by its position; the import tries the id
// first.
type SofalogBackupEpisode struct {
	TMDBID  *int64               `json:"tmdbId"`
	Season  *int                 `json:"season"`
	Episode *int                 `json:"episode"`
	Watches []string             `json:"watches"`
	Rating  *SofalogBackupRating `json:"rating"`
}

type SofalogBackupShow struct {
	TMDBID       *int64                    `json:"tmdbId"`
	Title        *string                   `json:"title"`
	Rating       *SofalogBackupRating      `json:"rating"`
	WatchlistAt  *string                   `json:"watchlistAt"`
	FavoriteAt   *string                   `json:"favoriteAt"`
	DroppedAt    *string                   `json:"droppedAt"`
	Episodes     []SofalogBackupEpisode    `json:"episodes"`
	SeasonCopies []SofalogBackupSeasonCopy `json:"seasonCopies"`
}

// parseSofalogBackup reads the file in two passes, as parseTicketBoxDump does
// and for its reason. The lenient probe answers "what is this file" in a
// sentence — another app's export, or a newer sofalog's — before the strict
// decode refuses a field this version does not define, by name.
//
// The probe reads the two fields as raw JSON because their TYPE is part of the
// answer: a format that is not a string is not this format, and a version
// written as "1" is not version 1.
func parseSofalogBackup(raw json.RawMessage) (SofalogBackup, error) {
	var probe struct {
		Format        json.RawMessage `json:"format"`
		SchemaVersion json.RawMessage `json:"schemaVersion"`
	}
	if err := json.Unmarshal(raw, &probe); err != nil {
		return SofalogBackup{}, refuseBackup(backupRefusedNotJSON, "the body must be one JSON object")
	}

	var format *string
	if json.Unmarshal(probe.Format, &format) != nil || format == nil || *format != sofalogBackupFormat {
		return SofalogBackup{}, refuseBackup(backupRefusedFormat,
			"this is not a sofalog backup — a Ticket Box export is restored through its own route")
	}

	var version *int
	if json.Unmarshal(probe.SchemaVersion, &version) != nil {
		version = nil
	}
	switch {
	case version == nil:
		return SofalogBackup{}, refuseBackup(backupRefusedVersion,
			"this backup's format version is not one this server can read")
	case *version > sofalogBackupVersion:
		return SofalogBackup{}, refuseBackup(backupRefusedVersion,
			"this backup was written by a newer sofalog (format version %d) — update the server, then upload it again",
			*version)
	case *version != sofalogBackupVersion:
		return SofalogBackup{}, refuseBackup(backupRefusedVersion,
			"this backup's format version (%d) is not one this server can read", *version)
	}

	var doc SofalogBackup
	dec := json.NewDecoder(bytes.NewReader(raw))
	dec.DisallowUnknownFields()
	if err := dec.Decode(&doc); err != nil {
		return SofalogBackup{}, refuseBackup(backupRefusedShape, "this file is not a valid sofalog backup: %v", err)
	}
	return doc, nil
}

// backupValidator walks the file once. now is the latest instant an entry may
// carry; the caller decides how far past the real clock that is.
type backupValidator struct {
	now       time.Time
	copyKinds []string
	skips     []RestoreSkip
}

// instant normalises one of the file's timestamps, or names the skip reason.
// An absent one is unparsable, like an empty one.
func (v *backupValidator) instant(raw *string) (string, string) {
	if raw == nil {
		return "", skipInvalidTimestamp
	}
	at, err := common.NormaliseInstant(*raw, v.now)
	switch {
	case err == nil:
		return at, ""
	case errors.Is(err, common.ErrInstantFuture):
		return "", skipFutureTimestamp
	default:
		return "", skipInvalidTimestamp
	}
}

// rating is one rating entry: the value is checked before its date, so a
// rating of 11 is out of range whatever its instant says.
func (v *backupValidator) rating(r *SofalogBackupRating, skip func(reason string)) *plannedRating {
	if r == nil {
		return nil
	}
	if r.Value == nil || common.AssertRatingInRange(*r.Value) != nil {
		skip(skipRatingOutOfRange)
		return nil
	}
	at, reason := v.instant(r.At)
	if reason != "" {
		skip(reason)
		return nil
	}
	return &plannedRating{value: *r.Value, at: at}
}

// listed is a watchlistAt or favoriteAt: absent means not listed, and a bad
// instant is a skipped entry — which, in an exact group, reads as not listed.
func (v *backupValidator) listed(raw *string, skip func(reason string)) *string {
	if raw == nil {
		return nil
	}
	at, reason := v.instant(raw)
	if reason != "" {
		skip(reason)
		return nil
	}
	return &at
}

// titleID is a movie's or show's own TMDB id, positive or absent.
func titleID(id *int64) (int64, bool) {
	if id == nil || *id < 1 {
		return 0, false
	}
	return *id, true
}

// ValidateSofalogBackup turns the file into a plan and the list of entries
// that can never be taken — the app's validateSofalogBackup, rule for rule,
// and pure like ValidateTicketBoxDump. Per entry the first failing check names
// the reason.
//
// Every title becomes one group that states the title's WHOLE state: the run
// replaces what the server holds for it and leaves every title the file does
// not name alone. A title whose every entry was refused yields no group, so a
// file that describes nothing of a title cannot wipe it; a title named twice
// is its last group with any entry.
func ValidateSofalogBackup(doc SofalogBackup, now time.Time, copyKinds []string) (restorePlan, []RestoreSkip) {
	v := &backupValidator{now: now, copyKinds: copyKinds}

	movies := map[int64]*movieGroup{}
	for _, m := range doc.Movies {
		skip := func(kind, reason string) {
			v.skips = append(v.skips, RestoreSkip{Kind: kind, Type: "movie", TMDBID: m.TMDBID, Reason: reason, Title: m.Title})
		}
		id, ok := titleID(m.TMDBID)
		if !ok {
			skip(restoreKindTitle, skipMissingTMDBID)
			continue
		}
		g := &movieGroup{tmdbID: id, title: m.Title}
		for i := range m.Watches {
			at, reason := v.instant(&m.Watches[i])
			if reason != "" {
				skip(restoreKindHistory, reason)
				continue
			}
			g.watches = append(g.watches, plannedWatch{at: at, watchType: backupWatchType})
		}
		g.rating = v.rating(m.Rating, func(reason string) { skip(restoreKindRating, reason) })
		g.watchlistAt = v.listed(m.WatchlistAt, func(reason string) { skip(restoreKindWatchlist, reason) })
		g.favoriteAt = v.listed(m.FavoriteAt, func(reason string) { skip(restoreKindFavorite, reason) })
		for _, c := range m.Copies {
			if c.Kind == nil || !slices.Contains(v.copyKinds, *c.Kind) {
				skip(restoreKindCopy, skipUnknownCopyKind)
				continue
			}
			at, reason := v.instant(c.AddedAt)
			if reason != "" {
				skip(restoreKindCopy, reason)
				continue
			}
			// The first entry of a kind wins; a repeat is dropped without a
			// skip, since the title holds the kind either way.
			if !slices.ContainsFunc(g.copies, func(have plannedCopy) bool { return have.kind == *c.Kind }) {
				g.copies = append(g.copies, plannedCopy{kind: *c.Kind, at: at})
			}
		}
		if len(g.skips("")) > 0 {
			movies[id] = g
		}
	}

	shows := map[int64]*showGroup{}
	for _, s := range doc.Shows {
		id, ok := titleID(s.TMDBID)
		if !ok {
			v.skips = append(v.skips, RestoreSkip{Kind: restoreKindTitle, Type: "show", TMDBID: s.TMDBID,
				Reason: skipMissingTMDBID, Title: s.Title})
			continue
		}
		// A show-level entry names the show by its own id; a season or an
		// episode names it as the owner, beside its position.
		skip := func(kind, entryType, reason string, season, episode *int) {
			sk := RestoreSkip{Kind: kind, Type: entryType, Season: season, Episode: episode, Reason: reason, Title: s.Title}
			showID := id
			if entryType == "show" {
				sk.TMDBID = &showID
			} else {
				sk.ShowTMDBID = &showID
			}
			v.skips = append(v.skips, sk)
		}
		showSkip := func(kind string) func(string) {
			return func(reason string) { skip(kind, "show", reason, nil, nil) }
		}

		g := &showGroup{tmdbID: id, title: s.Title}
		ratings := map[episodeKey]plannedEpisodeRating{}
		for _, e := range s.Episodes {
			// Season 0 is Specials and a pilot may be episode 0, so only
			// negatives are refused.
			if e.Season == nil || e.Episode == nil || *e.Season < 0 || *e.Episode < 0 {
				kind := restoreKindHistory
				if len(e.Watches) == 0 {
					kind = restoreKindRating
				}
				skip(kind, "episode", skipMissingPosition, e.Season, e.Episode)
				continue
			}
			season, episode := *e.Season, *e.Episode
			for i := range e.Watches {
				at, reason := v.instant(&e.Watches[i])
				if reason != "" {
					skip(restoreKindHistory, "episode", reason, &season, &episode)
					continue
				}
				g.watches = append(g.watches, plannedEpisodeWatch{
					season: season, episode: episode, tmdbID: e.TMDBID, at: at, watchType: backupWatchType,
				})
			}
			r := v.rating(e.Rating, func(reason string) { skip(restoreKindRating, "episode", reason, &season, &episode) })
			if r != nil {
				// A later entry at the same position wins, as the upsert would.
				ratings[episodeKey{season, episode}] = plannedEpisodeRating{
					season: season, episode: episode, tmdbID: e.TMDBID, rating: *r,
				}
			}
		}
		for _, r := range ratings {
			g.episodeRatings = append(g.episodeRatings, r)
		}
		slices.SortFunc(g.episodeRatings, func(x, y plannedEpisodeRating) int {
			if x.season != y.season {
				return x.season - y.season
			}
			return x.episode - y.episode
		})

		g.showRating = v.rating(s.Rating, showSkip(restoreKindRating))
		g.watchlistAt = v.listed(s.WatchlistAt, showSkip(restoreKindWatchlist))
		g.favoriteAt = v.listed(s.FavoriteAt, showSkip(restoreKindFavorite))
		for _, c := range s.SeasonCopies {
			if c.Season == nil || *c.Season < 0 {
				skip(restoreKindCopy, "season", skipMissingPosition, c.Season, nil)
				continue
			}
			season := *c.Season
			if c.Kind == nil || !slices.Contains(v.copyKinds, *c.Kind) {
				skip(restoreKindCopy, "season", skipUnknownCopyKind, &season, nil)
				continue
			}
			at, reason := v.instant(c.AddedAt)
			if reason != "" {
				skip(restoreKindCopy, "season", reason, &season, nil)
				continue
			}
			if !slices.ContainsFunc(g.seasonCopies, func(have plannedSeasonCopy) bool {
				return have.season == season && have.kind == *c.Kind
			}) {
				g.seasonCopies = append(g.seasonCopies, plannedSeasonCopy{season: season, kind: *c.Kind, at: at})
			}
		}
		g.droppedAt = v.listed(s.DroppedAt, showSkip(restoreKindDropped))

		if len(g.skips("")) > 0 {
			shows[id] = g
		}
	}

	plan := restorePlan{
		movies: make([]*movieGroup, 0, len(movies)),
		shows:  make([]*showGroup, 0, len(shows)),
	}
	for _, g := range movies {
		plan.movies = append(plan.movies, g)
	}
	for _, g := range shows {
		plan.shows = append(plan.shows, g)
	}
	slices.SortFunc(plan.movies, func(x, y *movieGroup) int { return cmp.Compare(x.tmdbID, y.tmdbID) })
	slices.SortFunc(plan.shows, func(x, y *showGroup) int { return cmp.Compare(x.tmdbID, y.tmdbID) })
	return plan, v.skips
}

// withoutManagedCopies takes the `jellyfin` copies out of a plan, for a server
// whose library scan owns that kind (D-033): what the household's Jellyfin
// holds is the scan's to say, and a file — which the snapshot never showed
// that kind to — cannot speak for it. Each one becomes a skipped entry, and a
// group left with nothing is dropped like any group with no entry.
func withoutManagedCopies(plan restorePlan) (restorePlan, []RestoreSkip) {
	var skips []RestoreSkip
	out := restorePlan{}
	for _, g := range plan.movies {
		kept := g.copies[:0:0]
		for _, c := range g.copies {
			if c.kind != common.JellyfinCopyKind {
				kept = append(kept, c)
				continue
			}
			id := g.tmdbID
			skips = append(skips, RestoreSkip{Kind: restoreKindCopy, Type: "movie", TMDBID: &id,
				Reason: skipCopyKindManaged, Title: g.title})
		}
		g.copies = kept
		if len(g.skips("")) > 0 {
			out.movies = append(out.movies, g)
		}
	}
	for _, g := range plan.shows {
		kept := g.seasonCopies[:0:0]
		for _, c := range g.seasonCopies {
			if c.kind != common.JellyfinCopyKind {
				kept = append(kept, c)
				continue
			}
			id, season := g.tmdbID, c.season
			skips = append(skips, RestoreSkip{Kind: restoreKindCopy, Type: "season", ShowTMDBID: &id, Season: &season,
				Reason: skipCopyKindManaged, Title: g.title})
		}
		g.seasonCopies = kept
		if len(g.skips("")) > 0 {
			out.shows = append(out.shows, g)
		}
	}
	return out, skips
}
