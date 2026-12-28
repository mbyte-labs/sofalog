package devicesync

import (
	"cmp"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"slices"

	"mbyte.ro/sofalog/db"
	"mbyte.ro/sofalog/features/video/common"
)

// Snapshot is one user's whole video state (D-040): what a linked device
// replaces its own with. User state only — no catalog data, no artwork, no
// settings and nothing derived; the device rebuilds each show's status from
// the log with its own single writer. Movies and Shows are the backup file's
// title groups and Lists its custom lists (D-048); all three are always lists.
type Snapshot struct {
	// Revision is a hash of Movies, Shows and Lists, opaque to the device: it
	// sends back the one it last finished applying and gets no body when
	// nothing changed.
	Revision string               `json:"revision"`
	Movies   []common.BackupMovie `json:"movies"`
	Shows    []common.BackupShow  `json:"shows"`
	Lists    []common.BackupList  `json:"lists"`
}

// jellyfinKind is the copy kind the library scan owns while a server is
// configured (D-033).
const jellyfinKind = "jellyfin"

// Snapshot builds the user's snapshot and returns nil when have is already
// its revision. A pure local read: it never calls a provider.
//
// The whole state is read and hashed on every call, match or not. A stored
// per-user counter would be one point read instead, but every writer of user
// state, present and future, would have to bump it, and one forgotten bump is
// a phone that silently stops updating.
func (s *Service) Snapshot(ctx context.Context, userID int64, have string) (*Snapshot, error) {
	movies, shows, lists, err := s.titleGroups(ctx, userID)
	if err != nil {
		return nil, err
	}
	revision, err := snapshotRevision(movies, shows, lists)
	if err != nil {
		return nil, err
	}
	if have == revision {
		return nil, nil
	}
	return &Snapshot{Revision: revision, Movies: movies, Shows: shows, Lists: lists}, nil
}

// titleGroups reads the user's whole state and folds it into the document's
// lists — the snapshot's and the backup file's (D-043) alike.
func (s *Service) titleGroups(ctx context.Context, userID int64) ([]common.BackupMovie, []common.BackupShow, []common.BackupList, error) {
	var rows snapshotRows
	err := s.DB.ReadTx(ctx, func(tx db.Tx) error {
		var err error
		rows, err = readSnapshotRows(ctx, tx, userID)
		return err
	})
	if err != nil {
		return nil, nil, nil, err
	}

	// While the scan owns the jellyfin kind, a hand-set row of it is one every
	// details view ignores (common.MergeJellyfin), so the device is not told
	// about it either. The scan's own answer never travels: it is a fact about
	// the server, not user state.
	if s.JellyfinSynced() {
		rows.MovieCopies = slices.DeleteFunc(rows.MovieCopies, func(c movieCopyRow) bool { return c.Kind == jellyfinKind })
		rows.SeasonCopies = slices.DeleteFunc(rows.SeasonCopies, func(c seasonCopyRow) bool { return c.Kind == jellyfinKind })
	}

	movies, shows, lists := foldSnapshot(rows)
	return movies, shows, lists, nil
}

// snapshotRevision hashes the three lists as they are served. foldSnapshot
// fixes every order, so the same state always hashes the same.
func snapshotRevision(movies []common.BackupMovie, shows []common.BackupShow, lists []common.BackupList) (string, error) {
	body, err := json.Marshal(struct {
		Movies []common.BackupMovie `json:"movies"`
		Shows  []common.BackupShow  `json:"shows"`
		Lists  []common.BackupList  `json:"lists"`
	}{movies, shows, lists})
	if err != nil {
		return "", err
	}
	sum := sha256.Sum256(body)
	return hex.EncodeToString(sum[:]), nil
}

// foldSnapshot groups the flat rows per title. Only a title with some state
// appears, and only an episode with a watch or a rating. The order is fixed —
// titles by TMDB id, episodes by position, watches oldest first, copies by
// kind, a title's custom lists by the list's id, the lists themselves by
// creation date then id — so the same rows always fold to the same document.
// A list item whose list is not among the rows is dropped: it names a list
// the document does not carry.
//
// It is the Kotlin writer's fold (buildBackup in the app's domain/Backup.kt);
// fixtures/video-rules/backup-document.json holds the two together.
func foldSnapshot(rows snapshotRows) ([]common.BackupMovie, []common.BackupShow, []common.BackupList) {
	type position struct{ season, episode int }
	type showDraft struct {
		show     common.BackupShow
		episodes map[position]*common.BackupEpisode
	}

	movies := map[int64]*common.BackupMovie{}
	shows := map[int64]*showDraft{}
	movie := func(id int64, title string) *common.BackupMovie {
		m, ok := movies[id]
		if !ok {
			m = &common.BackupMovie{TMDBID: id, Title: title}
			movies[id] = m
		}
		return m
	}
	show := func(id int64, title string) *showDraft {
		s, ok := shows[id]
		if !ok {
			s = &showDraft{show: common.BackupShow{TMDBID: id, Title: title}, episodes: map[position]*common.BackupEpisode{}}
			shows[id] = s
		}
		return s
	}
	// An episode keeps the first TMDB id any of its rows carries.
	episode := func(s *showDraft, season, number int, tmdbID *int64) *common.BackupEpisode {
		at := position{season, number}
		e, ok := s.episodes[at]
		if !ok {
			e = &common.BackupEpisode{Season: season, Episode: number}
			s.episodes[at] = e
		}
		if e.TMDBID == nil {
			e.TMDBID = tmdbID
		}
		return e
	}

	for _, r := range rows.MovieWatches {
		m := movie(r.TMDBID, r.Title)
		m.Watches = append(m.Watches, r.WatchedAt)
	}
	for _, r := range rows.EpisodeWatches {
		e := episode(show(r.ShowTMDBID, r.ShowTitle), r.Season, r.Episode, r.EpisodeTMDBID)
		e.Watches = append(e.Watches, r.WatchedAt)
	}
	for _, r := range rows.Ratings {
		rating := &common.BackupRating{Value: r.Rating, At: r.At}
		if r.Type == "movie" {
			movie(r.TMDBID, r.Title).Rating = rating
		} else {
			show(r.TMDBID, r.Title).show.Rating = rating
		}
	}
	for _, r := range rows.EpisodeRatings {
		episode(show(r.ShowTMDBID, r.ShowTitle), r.Season, r.Episode, r.EpisodeTMDBID).Rating =
			&common.BackupRating{Value: r.Rating, At: r.At}
	}
	for _, r := range rows.Watchlist {
		if r.Type == "movie" {
			movie(r.TMDBID, r.Title).WatchlistAt = r.At
		} else {
			show(r.TMDBID, r.Title).show.WatchlistAt = r.At
		}
	}
	for _, r := range rows.Favorites {
		if r.Type == "movie" {
			movie(r.TMDBID, r.Title).FavoriteAt = r.At
		} else {
			show(r.TMDBID, r.Title).show.FavoriteAt = r.At
		}
	}
	for _, r := range rows.Dropped {
		show(r.TMDBID, r.Title).show.DroppedAt = r.At
	}
	for _, r := range rows.MovieCopies {
		m := movie(r.TMDBID, r.Title)
		m.Copies = append(m.Copies, common.BackupCopy{Kind: r.Kind, AddedAt: r.At})
	}
	for _, r := range rows.SeasonCopies {
		s := show(r.ShowTMDBID, r.ShowTitle)
		s.show.SeasonCopies = append(s.show.SeasonCopies, common.BackupSeasonCopy{Season: r.Season, Kind: r.Kind, AddedAt: r.At})
	}

	outLists := make([]common.BackupList, 0, len(rows.Lists))
	known := make(map[string]bool, len(rows.Lists))
	for _, r := range rows.Lists {
		known[r.ID] = true
		outLists = append(outLists, common.BackupList{
			ID: r.ID, Name: r.Name, Description: r.Description, OrderBy: r.OrderBy, Order: r.Order, CreatedAt: r.CreatedAt,
		})
	}
	slices.SortFunc(outLists, func(a, b common.BackupList) int {
		return cmp.Or(cmp.Compare(a.CreatedAt, b.CreatedAt), cmp.Compare(a.ID, b.ID))
	})
	for _, r := range rows.ListItems {
		if !known[r.List] {
			continue
		}
		item := common.BackupListItem{ID: r.List, AddedAt: r.AddedAt, Position: r.Position}
		if r.Type == "movie" {
			m := movie(r.TMDBID, r.Title)
			m.Lists = append(m.Lists, item)
		} else {
			s := show(r.TMDBID, r.Title)
			s.show.Lists = append(s.show.Lists, item)
		}
	}
	byList := func(a, b common.BackupListItem) int { return cmp.Compare(a.ID, b.ID) }

	outMovies := make([]common.BackupMovie, 0, len(movies))
	for _, m := range movies {
		slices.SortStableFunc(m.Lists, byList)
		slices.Sort(m.Watches)
		slices.SortStableFunc(m.Copies, func(a, b common.BackupCopy) int { return cmp.Compare(a.Kind, b.Kind) })
		outMovies = append(outMovies, *m)
	}
	slices.SortFunc(outMovies, func(a, b common.BackupMovie) int { return cmp.Compare(a.TMDBID, b.TMDBID) })

	outShows := make([]common.BackupShow, 0, len(shows))
	for _, s := range shows {
		for _, e := range s.episodes {
			slices.Sort(e.Watches)
			s.show.Episodes = append(s.show.Episodes, *e)
		}
		slices.SortFunc(s.show.Episodes, func(a, b common.BackupEpisode) int {
			return cmp.Or(cmp.Compare(a.Season, b.Season), cmp.Compare(a.Episode, b.Episode))
		})
		slices.SortStableFunc(s.show.SeasonCopies, func(a, b common.BackupSeasonCopy) int {
			return cmp.Or(cmp.Compare(a.Season, b.Season), cmp.Compare(a.Kind, b.Kind))
		})
		slices.SortStableFunc(s.show.Lists, byList)
		outShows = append(outShows, s.show)
	}
	slices.SortFunc(outShows, func(a, b common.BackupShow) int { return cmp.Compare(a.TMDBID, b.TMDBID) })

	return outMovies, outShows, outLists
}
