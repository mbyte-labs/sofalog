package restore

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"slices"
	"time"

	"mbyte.ro/sofalog/db"
	"mbyte.ro/sofalog/features/video/common"
	"mbyte.ro/sofalog/httpx"
)

// The backup-file importer (D-040): a linked device hands the server the
// app's own backup file, and for every title the file names, the file's state
// REPLACES the server's — watches, ratings, list membership with the file's
// dates, owned copies and the drop, including the removal of what the file
// lacks. A title the file does not name is untouched.
//
// It is the Ticket Box restore's job with one difference in each group's
// write, and that difference is why it is not a run of commands: a dated watch
// always inserts (D-009), so a library both sides already hold would come out
// doubled. A file that wins per title converges instead.
//
// Every write is a DIFF against the rows read in the same transaction. A file
// the server already agrees with therefore writes nothing: no watch row
// changes its id, no rating is sent to TMDB again, no timestamp moves.

const (
	// backupFutureTolerance is how far ahead of the server's clock a file's
	// instant may be — the command batch's allowance, for its reason: the
	// instants were stamped by a phone, whose clock may run a little fast, and
	// an exact replace that refused the newest watch would then remove it.
	// Stored as sent, never clamped.
	backupFutureTolerance = 10 * time.Minute
)

const (
	// The file carries no provenance for a watch; a row the import adds is an
	// ordinary one.
	backupWatchType = "watch"
)

// StartBackupImport validates the file synchronously — a file that is not a
// backup, or not a version this server reads, is this request's 422 — then
// runs the import as a job and returns its first snapshot. One job per user at
// a time across both kinds: a second start while a Ticket Box restore runs is
// a 409 too.
func (s *Service) StartBackupImport(ctx context.Context, userID int64, raw json.RawMessage) (RestoreJob, error) {
	now := s.Now().UTC()
	plan, skips, err := s.planBackupImport(raw, now)
	if err != nil {
		return RestoreJob{}, err
	}
	job := newJob(restoreKindSofalogBackup, now, plan, skips)
	return s.launch(ctx, userID, job, func(jobCtx context.Context) {
		s.RunBackupImport(jobCtx, userID, plan, job)
	})
}

// planBackupImport is everything the import decides from the file alone: read
// it, validate it against this server's clock and copy kinds, and take out the
// copies this server's library scan answers for.
func (s *Service) planBackupImport(raw json.RawMessage, now time.Time) (restorePlan, []RestoreSkip, error) {
	doc, err := parseSofalogBackup(raw)
	if err != nil {
		return restorePlan{}, nil, err
	}
	plan, skips := ValidateSofalogBackup(doc, now.Add(backupFutureTolerance), common.CopyKinds)
	if s.JellyfinSynced() {
		var managed []RestoreSkip
		plan, managed = withoutManagedCopies(plan)
		skips = append(skips, managed...)
	}
	return plan, skips, nil
}

// BackupImportStatus is the poll target: this user's running import, or the
// last one's report. ErrNotFound when the user has started none since boot.
func (s *Service) BackupImportStatus(userID int64) (RestoreJob, error) {
	job, ok := s.restore.get(userID, restoreKindSofalogBackup)
	if !ok {
		return RestoreJob{}, fmt.Errorf("%w: no backup import has been started", httpx.ErrNotFound)
	}
	return job.Snapshot(), nil
}

// RunBackupImport does the work, group by group, and never returns an error —
// RunTicketBoxRestore's contract, and its loop. Synchronous so a test can
// drive it without the runner.
func (s *Service) RunBackupImport(ctx context.Context, userID int64, plan restorePlan, job *restoreJob) {
	// The custom lists go in first (D-048), so each title's membership finds
	// its list. A failure here ends the job as a group's would.
	if err := s.importLists(ctx, userID, plan.lists, job); err != nil {
		code, message := restoreErrInternal, restoreInternalErrMessage
		if ctx.Err() != nil {
			code, message = restoreErrCancelled, restoreCancelledErrMessage
		} else {
			slog.Error("restore: writing custom lists", "user_id", userID, "err", err)
		}
		job.finish(restoreStateFailed, s.Now().UTC(), &RestoreError{Code: code, Message: message})
		return
	}
	s.runPlan(ctx, userID, plan, job, s.exactWriters(userID, job))
}

// importLists makes each of the file's custom lists the server's, in one
// transaction: a list the user already holds under that id takes the file's
// name, description, order and creation date; one they do not is created. A
// list the file does not name is left alone, as a title it does not name is.
func (s *Service) importLists(ctx context.Context, userID int64, lists []plannedList, job *restoreJob) error {
	if len(lists) == 0 {
		return nil
	}
	now := s.Now().UTC().Format(time.RFC3339)
	written := 0
	err := s.DB.InTx(ctx, func(tx db.Tx) error {
		written = 0
		ids, err := customListIDs(ctx, tx, userID)
		if err != nil {
			return err
		}
		for _, l := range lists {
			id, held := ids[l.uid]
			if !held {
				if _, _, err := common.InsertCustomList(ctx, tx, common.CustomListRow{
					UserID: userID, UID: l.uid, Name: l.name, Description: l.description,
					OrderBy: l.orderBy, OrderDir: l.order, CreatedAt: l.createdAt, UpdatedAt: now,
				}); err != nil {
					return err
				}
				written++
				continue
			}
			have, err := common.GetCustomListTx(ctx, tx, userID, id)
			if err != nil {
				return err
			}
			if have.Name == l.name && have.Description == l.description && have.OrderBy == l.orderBy &&
				have.OrderDir == l.order && have.CreatedAt == l.createdAt {
				continue
			}
			if _, err := common.UpdateCustomList(ctx, tx, userID, id, l.name, l.description, l.orderBy, l.order, now); err != nil {
				return err
			}
			if err := setCustomListCreatedAt(ctx, tx, userID, id, l.createdAt); err != nil {
				return err
			}
			written++
		}
		return nil
	})
	if err != nil {
		return err
	}
	job.update(func(r *RestoreJob) { r.Report.ListsUpserted += written })
	return nil
}

// applyCustomLists brings one title's places on custom lists to the file's
// (D-048): a place the file lacks is removed, one it corrects is rewritten,
// and a new one is counted. A membership whose list is not there — deleted
// under the job — is passed over. Custom lists are never mirrored anywhere.
func applyCustomLists(ctx context.Context, tx db.Tx, userID int64, targetType string, targetID int64, want []plannedListItem, c *importCounts) error {
	have, err := titleListItems(ctx, tx, userID, targetType, targetID)
	if err != nil {
		return err
	}
	if len(have) == 0 && len(want) == 0 {
		return nil
	}
	held := make(map[string]heldListItem, len(have))
	for _, h := range have {
		held[h.uid] = h
	}
	wanted := make(map[string]bool, len(want))
	for _, w := range want {
		wanted[w.uid] = true
	}
	for _, h := range have {
		if !wanted[h.uid] {
			if _, err := common.DeleteCustomListItem(ctx, tx, userID, h.listID, targetType, targetID); err != nil {
				return err
			}
		}
	}
	var ids map[string]int64
	for _, w := range want {
		h, on := held[w.uid]
		if on && h.at == w.at && h.position == w.position {
			continue
		}
		listID := h.listID
		if on {
			if _, err := common.DeleteCustomListItem(ctx, tx, userID, listID, targetType, targetID); err != nil {
				return err
			}
		} else {
			if ids == nil {
				if ids, err = customListIDs(ctx, tx, userID); err != nil {
					return err
				}
			}
			var known bool
			if listID, known = ids[w.uid]; !known {
				continue
			}
			c.listItems++
		}
		position := w.position
		if _, err := common.InsertCustomListItem(ctx, tx, userID, listID, targetType, targetID, w.at, &position); err != nil {
			return err
		}
	}
	return nil
}

// exactWriters are the writers of a file whose groups state a title's whole
// state: the app's backup, and a Trakt export (D-045).
func (s *Service) exactWriters(userID int64, job *restoreJob) groupWriters {
	return groupWriters{
		movie: func(ctx context.Context, movie common.MovieRow, g *movieGroup) error {
			return s.importMovieGroup(ctx, userID, movie, g, job)
		},
		show: func(ctx context.Context, show common.ShowRow, materialised bool, g *showGroup, breaker *common.ProviderBreaker) error {
			return s.importShowGroup(ctx, userID, show, materialised, g, job, breaker)
		},
	}
}

// importCounts is what one group's transaction did, added to the report only
// once it has committed.
type importCounts struct {
	historyInserted, historyRemoved int
	ratings                         int
	watchlist, favorites            int
	copies, dropped                 int
	listItems                       int
	// queued says a row went into the TMDB outbox, which is the worker's cue.
	queued bool
}

func (c importCounts) report(job *restoreJob) {
	job.update(func(r *RestoreJob) {
		r.Report.HistoryInserted += c.historyInserted
		r.Report.HistoryReplaced += c.historyRemoved
		r.Report.RatingsUpserted += c.ratings
		r.Report.WatchlistInserted += c.watchlist
		r.Report.FavoritesInserted += c.favorites
		r.Report.CopiesInserted += c.copies
		r.Report.ShowsDropped += c.dropped
		r.Report.ListItemsInserted += c.listItems
	})
}

// watchKey is what makes two watches the same watch to the diff: the target
// and the instant.
type watchKey struct {
	targetID int64
	at       string
}

// wantedWatch is one watch the file has. watchType is the provenance label a
// row gets when the diff has to INSERT it — `watch` for the app's backup, which
// carries none, Trakt's own action for a Trakt export — and is never compared:
// a stored row at that instant is the same watch whatever its label.
type wantedWatch struct {
	watchKey
	watchType string
}

// applyWatches brings a title's log to the file's, as a multiset: a stored row
// the file also has is left exactly as it is — its id, which is what the
// History page's removal addresses, and its watch_type, which the file cannot
// carry — a surplus row is deleted, and a missing one inserted. Reports
// whether the log changed, which is the recompute's cue.
func applyWatches(ctx context.Context, tx db.Tx, userID int64, targetType string, have []watchRow, want []wantedWatch, c *importCounts) (bool, error) {
	need := make(map[watchKey]int, len(want))
	for _, w := range want {
		need[w.watchKey]++
	}
	changed := false
	for _, row := range have {
		k := watchKey{row.targetID, row.at}
		if need[k] > 0 {
			need[k]--
			continue
		}
		if _, _, _, err := common.DeleteWatchByID(ctx, tx, userID, row.id); err != nil {
			return false, err
		}
		c.historyRemoved++
		changed = true
	}
	for _, w := range want {
		if need[w.watchKey] == 0 {
			continue
		}
		need[w.watchKey]--
		if err := common.InsertWatch(ctx, tx, userID, targetType, w.targetID, w.at, w.watchType); err != nil {
			return false, err
		}
		c.historyInserted++
		changed = true
	}
	return changed, nil
}

// applyRating brings one target's rating to the file's. The row is rewritten
// when its value or its date differs, but TMDB only hears of a NEW or CHANGED
// value: it keeps no date, and re-sending a whole library the account already
// holds is what uploading on a second device would otherwise do. A rating the
// file lacks is removed here and never queued — the import adds and updates on
// TMDB, it does not take away.
func applyRating(ctx context.Context, tx db.Tx, userID int64, targetType string, targetID int64, have *storedRating, want *plannedRating, now string, c *importCounts) error {
	switch {
	case want == nil && have == nil:
		return nil
	case want == nil:
		return common.DeleteVideoRating(ctx, tx, userID, targetType, targetID)
	case have != nil && have.value == want.value && have.at == want.at:
		return nil
	}
	if err := common.UpsertVideoRating(ctx, tx, userID, targetType, targetID, want.value, want.at); err != nil {
		return err
	}
	c.ratings++
	if have != nil && have.value == want.value {
		return nil
	}
	c.queued = true
	return common.EnqueueTMDBSync(ctx, tx, userID, common.SyncKindRating, targetType, targetID, "set", &want.value, now)
}

// listAxis is one of the two list tables, which are the same shape and are
// replaced by the same rule.
type listAxis struct {
	syncKind string
	read     func(ctx context.Context, tx db.Tx, userID int64, targetType string, targetID int64) (*string, error)
	insert   func(ctx context.Context, tx db.Tx, userID int64, targetType string, targetID int64, at string) (bool, error)
	remove   func(ctx context.Context, tx db.Tx, userID int64, targetType string, targetID int64) error
}

var (
	watchlistAxis = listAxis{common.SyncKindWatchlist, watchlistAddedAt, common.InsertWatchlist, common.DeleteWatchlist}
	favoriteAxis  = listAxis{common.SyncKindFavorite, favoriteAddedAt, common.InsertFavorite, common.DeleteFavorite}
)

// applyListed brings one title's membership of a list to the file's, and
// reports whether the title is newly on it. Only a NEW row is queued for TMDB;
// a row whose date the file corrects is rewritten locally and no more, and a
// row the file lacks is removed and never queued.
func applyListed(ctx context.Context, tx db.Tx, userID int64, axis listAxis, targetType string, targetID int64, want *string, now string, c *importCounts) (bool, error) {
	have, err := axis.read(ctx, tx, userID, targetType, targetID)
	if err != nil {
		return false, err
	}
	switch {
	case want == nil && have == nil:
		return false, nil
	case want == nil:
		return false, axis.remove(ctx, tx, userID, targetType, targetID)
	case have != nil && *have == *want:
		return false, nil
	}
	if have != nil {
		if err := axis.remove(ctx, tx, userID, targetType, targetID); err != nil {
			return false, err
		}
	}
	if _, err := axis.insert(ctx, tx, userID, targetType, targetID, *want); err != nil {
		return false, err
	}
	if have != nil {
		return false, nil
	}
	c.queued = true
	return true, common.EnqueueTMDBSync(ctx, tx, userID, axis.syncKind, targetType, targetID, "set", nil, now)
}

// applyLists is both list axes for one title.
func applyLists(ctx context.Context, tx db.Tx, userID int64, targetType string, targetID int64, watchlistAt, favoriteAt *string, now string, c *importCounts) error {
	added, err := applyListed(ctx, tx, userID, watchlistAxis, targetType, targetID, watchlistAt, now, c)
	if err != nil {
		return err
	}
	if added {
		c.watchlist++
	}
	added, err = applyListed(ctx, tx, userID, favoriteAxis, targetType, targetID, favoriteAt, now, c)
	if err != nil {
		return err
	}
	if added {
		c.favorites++
	}
	return nil
}

// applyCopies brings a title's owned copies to the file's: targetType is
// `movie` with the movie's one id, or `season` with the ids of the show's
// seasons. Copies are never mirrored anywhere.
//
// While the library scan owns the `jellyfin` kind (D-033) a stored row of that
// kind is not the file's to judge and is left alone; the plan carries none
// either (withoutManagedCopies).
func (s *Service) applyCopies(ctx context.Context, tx db.Tx, userID int64, targetType string, have, want []copyRow, c *importCounts) error {
	type copyKey struct {
		targetID int64
		kind     string
	}
	wanted := make(map[copyKey]string, len(want))
	for _, w := range want {
		wanted[copyKey{w.targetID, w.kind}] = w.at
	}
	synced := s.JellyfinSynced()
	kept := map[copyKey]bool{}
	redated := map[copyKey]bool{}
	for _, h := range have {
		if synced && h.kind == common.JellyfinCopyKind {
			continue
		}
		k := copyKey{h.targetID, h.kind}
		at, ok := wanted[k]
		if ok && at == h.at {
			kept[k] = true
			continue
		}
		if err := common.DeleteCopy(ctx, tx, userID, targetType, h.targetID, h.kind); err != nil {
			return err
		}
		redated[k] = ok
	}
	for _, w := range want {
		k := copyKey{w.targetID, w.kind}
		if kept[k] {
			continue
		}
		if _, err := common.InsertCopy(ctx, tx, userID, targetType, w.targetID, w.kind, w.at); err != nil {
			return err
		}
		if !redated[k] {
			c.copies++
		}
	}
	return nil
}

// importMovieGroup makes one movie's state the file's, in one transaction.
// The status recompute runs only when the log changed: its promote stamps a
// fresh updated_at, and an unchanged log has nothing to say.
func (s *Service) importMovieGroup(ctx context.Context, userID int64, movie common.MovieRow, g *movieGroup, job *restoreJob) error {
	now := s.Now().UTC().Format(time.RFC3339)

	want := make([]wantedWatch, 0, len(g.watches))
	for _, w := range g.watches {
		want = append(want, wantedWatch{watchKey{movie.ID, w.at}, w.watchType})
	}
	copies := make([]copyRow, 0, len(g.copies))
	for _, cp := range g.copies {
		copies = append(copies, copyRow{targetID: movie.ID, kind: cp.kind, at: cp.at})
	}

	var c importCounts
	err := s.DB.InTx(ctx, func(tx db.Tx) error {
		have, err := movieWatchRows(ctx, tx, userID, movie.ID)
		if err != nil {
			return err
		}
		logChanged, err := applyWatches(ctx, tx, userID, "movie", have, want, &c)
		if err != nil {
			return err
		}
		rating, err := ratingRow(ctx, tx, userID, "movie", movie.ID)
		if err != nil {
			return err
		}
		if err := applyRating(ctx, tx, userID, "movie", movie.ID, rating, g.rating, now, &c); err != nil {
			return err
		}
		if err := applyLists(ctx, tx, userID, "movie", movie.ID, g.watchlistAt, g.favoriteAt, now, &c); err != nil {
			return err
		}
		if g.listsStated {
			if err := applyCustomLists(ctx, tx, userID, "movie", movie.ID, g.lists, &c); err != nil {
				return err
			}
		}
		if !g.keepCopies {
			held, err := movieCopyRows(ctx, tx, userID, movie.ID)
			if err != nil {
				return err
			}
			if err := s.applyCopies(ctx, tx, userID, "movie", held, copies, &c); err != nil {
				return err
			}
		}
		if logChanged {
			return common.RecomputeMovieStatus(ctx, tx, userID, movie.ID, now)
		}
		return nil
	})
	if err != nil {
		return err
	}
	c.report(job)
	if c.queued {
		s.KickTMDBSync()
	}
	return nil
}

// resolvedShow is a show group with every part addressed by local id, and the
// entries that found none.
type resolvedShow struct {
	watches []wantedWatch
	// ratings is keyed by episode id; rated keeps the file's order, so the
	// writes are the same writes on every run.
	ratings map[int64]plannedRating
	rated   []int64
	copies  []copyRow
	skips   []RestoreSkip
}

// showParts is what a show group resolves against: the episode resolver and
// the show's seasons by number.
func (s *Service) showParts(ctx context.Context, show common.ShowRow) (episodeResolver, map[int]int64, error) {
	resolver, err := s.newEpisodeResolver(ctx, show.ID)
	if err != nil {
		return episodeResolver{}, nil, err
	}
	seasons, err := common.SeasonIDsByShow(ctx, s.DB, show.TMDBID)
	if err != nil {
		return episodeResolver{}, nil, err
	}
	return resolver, seasons, nil
}

// unheldSeasons lists the season numbers of every entry the server cannot yet
// place for certain — an episode it has no row for, one whose position it
// lists under a different TMDB id than the file names, or a copy of a season
// it has not stored — ascending and without repeats.
func unheldSeasons(g *showGroup, resolver episodeResolver, seasons map[int]int64) []int {
	seen := map[int]bool{}
	for _, w := range g.watches {
		if !resolver.settled(w.tmdbID, w.season, w.episode) {
			seen[w.season] = true
		}
	}
	for _, r := range g.episodeRatings {
		if !resolver.settled(r.tmdbID, r.season, r.episode) {
			seen[r.season] = true
		}
	}
	for _, cp := range g.seasonCopies {
		if _, ok := seasons[cp.season]; !ok {
			seen[cp.season] = true
		}
	}
	out := make([]int, 0, len(seen))
	for n := range seen {
		out = append(out, n)
	}
	slices.Sort(out)
	return out
}

// resolveShowGroup addresses a show group's parts by local id.
//
// The phone fetches TMDB itself, so its catalog can be ahead of the server's:
// an episode that aired this morning is in the file and not yet here, and one
// TMDB renumbered sits where the server still lists another. Skipping the
// first would do more than lose one entry — the app pulls the snapshot after
// an import and takes it as the whole truth, so the watch would then vanish
// from the phone too; taking the second by position would have the snapshot
// name it by the stale id, and the phone move it to another episode. Each
// season with an entry not placed for certain is therefore refreshed ONCE and
// the group resolved again, as the command batch does (D-040). After that the
// position is accepted: TMDB re-creates episodes under new ids. A show
// fetched whole a moment ago already holds everything TMDB has, and a season
// TMDB does not list leaves the entry to be skipped and reported — as not
// found, or as not listed yet while the entry is recent (below).
//
// A season TMDB could not be ASKED about is a different answer, and the report
// must say so: its entries are skipped as provider_unavailable, never as not
// found. The app reads that reason as "the server did not receive everything —
// upload again later"; told "not found" it would pull the snapshot and drop a
// watch the next upload would have placed.
//
// So is an entry TMDB was asked about and did not list, when the entry is
// recent: TMDB does not hand every caller the same copy at the same moment, so
// an episode the phone was shown an hour ago can be missing from the season
// this server is given. Within common.NotListedGrace of its own instant —
// the command batch's rule, and its day — the entry is skipped as
// not_listed_yet, which the app reads the same way; past it, as not found.
func (s *Service) resolveShowGroup(ctx context.Context, show common.ShowRow, materialised bool, g *showGroup, breaker *common.ProviderBreaker) (resolvedShow, error) {
	resolver, seasons, err := s.showParts(ctx, show)
	if err != nil {
		return resolvedShow{}, err
	}
	// unreached is the seasons whose refresh failed on an outage, or was never
	// started because the run's breaker had already stopped it asking.
	unreached := map[int]bool{}
	if !materialised {
		refreshed := false
		pending := unheldSeasons(g, resolver, seasons)
		for i, number := range pending {
			if breaker.Open() {
				for _, left := range pending[i:] {
					unreached[left] = true
				}
				break
			}
			_, err := s.RefreshSeason(ctx, show, number)
			breaker.Observe(err)
			switch {
			case err == nil:
				refreshed = true
			case errors.Is(err, httpx.ErrNotFound):
			case errors.Is(err, httpx.ErrProviderUnavailable):
				unreached[number] = true
			default:
				return resolvedShow{}, err
			}
		}
		if refreshed {
			if resolver, seasons, err = s.showParts(ctx, show); err != nil {
				return resolvedShow{}, err
			}
		}
	}
	now := s.Now()
	// waiting is the reason an unplaced entry is not simply "not found": TMDB
	// could not be asked about its season, or the entry (stamped at) is recent
	// enough that TMDB may not list it for this server yet. Empty otherwise.
	waiting := func(season int, at string) string {
		switch {
		case unreached[season]:
			return common.SkipProviderUnavailable
		case common.WithinNotListedGrace(at, now):
			return skipNotListedYet
		}
		return ""
	}
	// unplaced is the skip for an episode entry that resolved to nothing.
	unplaced := func(kind string, season, episode int, at string) RestoreSkip {
		reason := waiting(season, at)
		if reason == "" {
			return resolver.notFound(show, kind, season, episode)
		}
		showID := show.TMDBID
		return RestoreSkip{Kind: kind, Type: "episode", ShowTMDBID: &showID, Season: &season, Episode: &episode,
			Reason: reason, Title: &show.Title}
	}

	out := resolvedShow{ratings: map[int64]plannedRating{}}
	for _, w := range g.watches {
		id, ok := resolver.resolve(w.tmdbID, w.season, w.episode)
		if !ok {
			out.skips = append(out.skips, unplaced(restoreKindHistory, w.season, w.episode, w.at))
			continue
		}
		out.watches = append(out.watches, wantedWatch{watchKey{id, w.at}, w.watchType})
	}
	for _, r := range g.episodeRatings {
		id, ok := resolver.resolve(r.tmdbID, r.season, r.episode)
		if !ok {
			out.skips = append(out.skips, unplaced(restoreKindRating, r.season, r.episode, r.rating.at))
			continue
		}
		// Two entries can name one episode — by its id and by a position the
		// server has since renumbered. The later one wins, as an upsert would.
		if _, dup := out.ratings[id]; !dup {
			out.rated = append(out.rated, id)
		}
		out.ratings[id] = r.rating
	}
	for _, cp := range g.seasonCopies {
		id, ok := seasons[cp.season]
		if !ok {
			showID, season := show.TMDBID, cp.season
			reason := waiting(season, cp.at)
			if reason == "" {
				reason = skipSeasonNotFound
			}
			out.skips = append(out.skips, RestoreSkip{Kind: restoreKindCopy, Type: "season",
				ShowTMDBID: &showID, Season: &season, Reason: reason, Title: &show.Title})
			continue
		}
		out.copies = append(out.copies, copyRow{targetID: id, kind: cp.kind, at: cp.at})
	}
	return out, nil
}

// importShowGroup is importMovieGroup for a show: the whole show's episode
// log, the show's and its episodes' ratings, both lists, every season's
// copies, and the drop.
//
// The status is rebuilt by the single writer and never set from the file
// (D-010): the drop is the one thing a file states about it. A show the file
// does not call dropped is released first; the recompute then runs when the
// log changed or the release moved the row; and the file's drop is stamped
// last, with its own instant, because no recompute touches a dropped row. The
// recompute's today and now stay the real clock in the user's zone (D-038) —
// the file's instants move the rows' own timestamps and nothing else.
func (s *Service) importShowGroup(ctx context.Context, userID int64, show common.ShowRow, materialised bool, g *showGroup, job *restoreJob, breaker *common.ProviderBreaker) error {
	res, err := s.resolveShowGroup(ctx, show, materialised, g, breaker)
	if err != nil {
		return err
	}
	clk, err := s.ClockFor(ctx, userID)
	if err != nil {
		return err
	}
	now, today := clk.Now, clk.Today

	var c importCounts
	err = s.DB.InTx(ctx, func(tx db.Tx) error {
		have, err := showWatchRows(ctx, tx, userID, show.ID)
		if err != nil {
			return err
		}
		logChanged, err := applyWatches(ctx, tx, userID, "episode", have, res.watches, &c)
		if err != nil {
			return err
		}

		showRating, err := ratingRow(ctx, tx, userID, "show", show.ID)
		if err != nil {
			return err
		}
		if err := applyRating(ctx, tx, userID, "show", show.ID, showRating, g.showRating, now, &c); err != nil {
			return err
		}
		stored, err := showEpisodeRatingRows(ctx, tx, userID, show.ID)
		if err != nil {
			return err
		}
		for id, r := range stored {
			if _, ok := res.ratings[id]; ok {
				continue
			}
			if err := applyRating(ctx, tx, userID, "episode", id, &r, nil, now, &c); err != nil {
				return err
			}
		}
		for _, id := range res.rated {
			want := res.ratings[id]
			var held *storedRating
			if r, ok := stored[id]; ok {
				held = &r
			}
			if err := applyRating(ctx, tx, userID, "episode", id, held, &want, now, &c); err != nil {
				return err
			}
		}

		if err := applyLists(ctx, tx, userID, "show", show.ID, g.watchlistAt, g.favoriteAt, now, &c); err != nil {
			return err
		}
		if g.listsStated {
			if err := applyCustomLists(ctx, tx, userID, "show", show.ID, g.lists, &c); err != nil {
				return err
			}
		}
		if !g.keepCopies {
			held, err := showSeasonCopyRows(ctx, tx, userID, show.ID)
			if err != nil {
				return err
			}
			if err := s.applyCopies(ctx, tx, userID, "season", held, res.copies, &c); err != nil {
				return err
			}
		}

		released := false
		if g.droppedAt == nil {
			if released, err = common.ClearShowDropped(ctx, tx, userID, show.ID, now); err != nil {
				return err
			}
		}
		if logChanged || released {
			if err := common.RecomputeShowStatus(ctx, tx, userID, show.ID, today, now); err != nil {
				return err
			}
		}
		if g.droppedAt != nil {
			stamped, err := common.StampShowDropped(ctx, tx, userID, show.ID, *g.droppedAt)
			if err != nil {
				return err
			}
			if stamped {
				c.dropped++
			}
		}
		return nil
	})
	if err != nil {
		return err
	}
	job.skipAll(res.skips)
	c.report(job)
	if c.queued {
		s.KickTMDBSync()
	}
	return nil
}
