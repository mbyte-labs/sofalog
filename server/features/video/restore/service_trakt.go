package restore

import (
	"archive/zip"
	"bytes"
	"context"
	"fmt"
	"io"
	"log/slog"
	"path"

	"mbyte.ro/sofalog/db"
	"mbyte.ro/sofalog/features/video/common"
	"mbyte.ro/sofalog/httpx"
)

// Restoring a Trakt account (D-045): the user hands over the zip Trakt's own
// export gave them, and the library is made to match it. sofalog reads the
// FILE — nothing here calls Trakt, and it gains no provider.
//
// It is the backup importer's run (service_backup.go): every title the export
// names is one exact group, written as a diff, so the same export twice writes
// nothing. Two things are the Trakt restore's own — the archive, and the mode
// the user picks before it starts:
//
//   - merge: the titles the export names are made to match it; every other
//     title in the library is left exactly as it is.
//   - overwrite: the whole library is deleted first — what "Delete movies and
//     shows" removes (D-044) — so afterwards it holds what Trakt has and
//     nothing else.

const (
	TraktModeMerge = "merge"

	TraktModeOverwrite = "overwrite"

	// traktMaxEntries bounds how many entries an archive may list. A real
	// export is about a hundred files; this only stops a hostile directory.
	traktMaxEntries = 5000

	// traktMaxUnzippedBytes bounds what the recognised files may inflate to,
	// together. A fifteen-year account with ten thousand watches is under
	// 8 MiB; the upload itself is already capped by the handler.
	traktMaxUnzippedBytes = 256 << 20
)

// TraktPreview is what an export would do, read without doing it: the page
// shows it before the user picks a mode and confirms.
type TraktPreview struct {
	// Username is the Trakt account the export is of, when it says.
	Username *string `json:"username"`
	// Movies and Shows are the titles the import would touch.
	Movies    int `json:"movies"`
	Shows     int `json:"shows"`
	Watches   int `json:"watches"`
	Ratings   int `json:"ratings"`
	Watchlist int `json:"watchlist"`
	Favorites int `json:"favorites"`
	Dropped   int `json:"dropped"`
	// Skipped counts the entries sofalog cannot take, whatever happens later.
	Skipped int `json:"skipped"`
}

// openTraktArchive unzips the files the import reads out of an export and
// hands them to readTraktExport. A file is matched by its bare name, so an
// export that was unzipped and zipped again inside a folder still reads; what
// is not recognised is never inflated.
func openTraktArchive(archive []byte) (TraktExport, error) {
	return openTraktArchiveWithin(archive, traktMaxUnzippedBytes)
}

// openTraktArchiveWithin is openTraktArchive with the unzipped budget stated,
// so a test can reach the limit with a small file.
func openTraktArchiveWithin(archive []byte, budget int64) (TraktExport, error) {
	zr, err := zip.NewReader(bytes.NewReader(archive), int64(len(archive)))
	if err != nil {
		return TraktExport{}, refuseBackup(traktRefusedNotZip,
			"this is not a zip file — choose the zip Trakt gave you, without unzipping it")
	}
	if len(zr.File) > traktMaxEntries {
		return TraktExport{}, refuseBackup(traktRefusedTooLarge, "this archive holds too many files to be a Trakt export")
	}

	files := map[string][]byte{}
	var total int64
	for _, f := range zr.File {
		if f.FileInfo().IsDir() {
			continue
		}
		name := path.Base(f.Name)
		if !traktRecognised(name) {
			continue
		}
		// The first file of a name wins; a second copy elsewhere in the
		// archive is not read.
		if _, seen := files[name]; seen {
			continue
		}
		rc, err := f.Open()
		if err != nil {
			return TraktExport{}, refuseBackup(traktRefusedUnreadable,
				"%s in this export could not be read — export from Trakt again", name)
		}
		// One byte past the budget is enough to know it was exceeded.
		data, err := io.ReadAll(io.LimitReader(rc, budget-total+1))
		rc.Close()
		if err != nil {
			return TraktExport{}, refuseBackup(traktRefusedUnreadable,
				"%s in this export could not be read — export from Trakt again", name)
		}
		total += int64(len(data))
		if total > budget {
			return TraktExport{}, refuseBackup(traktRefusedTooLarge, "this export is too large once unzipped")
		}
		files[name] = data
	}
	return readTraktExport(files)
}

// PreviewTraktExport reads an export and says what restoring it would bring,
// writing nothing: a pure read of the upload, so it runs beside a running job.
func (s *Service) PreviewTraktExport(archive []byte) (TraktPreview, error) {
	export, err := openTraktArchive(archive)
	if err != nil {
		return TraktPreview{}, err
	}
	plan, skips := ValidateTraktExport(export, s.Now().UTC())

	out := TraktPreview{
		Username: export.Username,
		Movies:   len(plan.movies),
		Shows:    len(plan.shows),
		Skipped:  len(skips),
	}
	for _, g := range plan.movies {
		out.Watches += len(g.watches)
		if g.rating != nil {
			out.Ratings++
		}
		if g.watchlistAt != nil {
			out.Watchlist++
		}
		if g.favoriteAt != nil {
			out.Favorites++
		}
	}
	for _, g := range plan.shows {
		out.Watches += len(g.watches)
		out.Ratings += len(g.episodeRatings)
		if g.showRating != nil {
			out.Ratings++
		}
		if g.watchlistAt != nil {
			out.Watchlist++
		}
		if g.favoriteAt != nil {
			out.Favorites++
		}
		if g.droppedAt != nil {
			out.Dropped++
		}
	}
	return out, nil
}

// StartTraktRestore validates the export synchronously — an archive that is
// not a Trakt export, or an unknown mode, is this request's 422 — then runs
// the restore as a job and returns its first snapshot. One job per user at a
// time across all three kinds of file.
//
// An overwrite deletes the library before it imports, so it is refused where
// that would be wrong: for an export naming no title at all (it would only
// delete), and while a TMDB setup pull is still writing the user's titles
// (D-036), as the library delete itself is (D-044).
func (s *Service) StartTraktRestore(ctx context.Context, userID int64, archive []byte, mode string) (RestoreJob, error) {
	if mode != TraktModeMerge && mode != TraktModeOverwrite {
		return RestoreJob{}, fmt.Errorf("%w: mode must be %s or %s", httpx.ErrValidation, TraktModeMerge, TraktModeOverwrite)
	}
	export, err := openTraktArchive(archive)
	if err != nil {
		return RestoreJob{}, err
	}
	now := s.Now().UTC()
	plan, skips := ValidateTraktExport(export, now)

	overwrite := mode == TraktModeOverwrite
	if overwrite {
		if len(plan.movies)+len(plan.shows) == 0 {
			return RestoreJob{}, fmt.Errorf(
				"%w: this export names no movie or show sofalog can import, so overwriting would only delete your library",
				httpx.ErrValidation)
		}
		if s.pulls != nil && s.pulls.PullRunning(userID) {
			return RestoreJob{}, fmt.Errorf("%w: a TMDB import is running for this account", httpx.ErrConflict)
		}
	}

	job := newJob(restoreKindTrakt, now, plan, skips)
	return s.launch(ctx, userID, job, func(jobCtx context.Context) {
		s.RunTraktRestore(jobCtx, userID, plan, overwrite, job)
	})
}

// TraktRestoreStatus is the poll target: this user's running Trakt restore, or
// the last one's report. ErrNotFound when the user has started none since boot.
func (s *Service) TraktRestoreStatus(userID int64) (RestoreJob, error) {
	job, ok := s.restore.get(userID, restoreKindTrakt)
	if !ok {
		return RestoreJob{}, fmt.Errorf("%w: no Trakt restore has been started", httpx.ErrNotFound)
	}
	return job.Snapshot(), nil
}

// RunTraktRestore does the work and never returns an error — the two other
// runs' contract. Synchronous so a test can drive it without the runner.
//
// The overwrite's delete is its own transaction, ahead of the first group: a
// file import commits one title at a time and this one is no different. A run
// cut short after it leaves the library partly restored; running the same
// export again finishes it, in either mode.
func (s *Service) RunTraktRestore(ctx context.Context, userID int64, plan restorePlan, overwrite bool, job *restoreJob) {
	if overwrite {
		err := s.DB.InTx(ctx, func(tx db.Tx) error {
			return common.DeleteLibrary(ctx, tx, userID)
		})
		if err != nil {
			jobErr := &RestoreError{Code: restoreErrInternal, Message: restoreInternalErrMessage}
			if ctx.Err() != nil {
				jobErr = &RestoreError{Code: restoreErrCancelled, Message: restoreCancelledErrMessage}
			} else {
				slog.Error("restore: deleting the library before a Trakt overwrite", "user_id", userID, "err", err)
			}
			job.finish(restoreStateFailed, s.Now().UTC(), jobErr)
			return
		}
	}
	s.runPlan(ctx, userID, plan, job, s.exactWriters(userID, job))
}
