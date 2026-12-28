// Package devicesync is the server side of a linked Android app (D-040): the
// routes a paired device calls to stay in step with the server, which remains
// the source of truth. It holds the snapshot — the user's whole video state,
// which the device replaces its own with — the command batch, the device's
// queued writes replayed in order, and the configuration read and the OMDb
// key read: the server's settings the device follows, and the two routes that
// answer a device token only. It imports only video/common; the writes the
// batch replays belong to other features and reach it as the interfaces below,
// handed in by the wiring (video.go).
//
// The package is not named sync: that would shadow the standard library's.
package devicesync

import (
	"context"
	"time"

	"mbyte.ro/sofalog/features/video/common"
)

// The writes a command replays. Each interface is the slice of one feature's
// Service the batch needs, stated in common's types, so this package names no
// sibling (D-037) and a command still goes through the very function the web
// calls — its tracking gate, its 422s, its recompute, its TMDB mirror. video.go
// passes the four feature services in; a test passes the same four built on its
// own Core.
type WatchWriter interface {
	MarkWatched(ctx context.Context, userID int64, p common.WatchParams, opts ...common.WriteOption) (common.TrackResult, error)
	DeleteWatchAt(ctx context.Context, userID int64, targetType string, targetID int64, watchedAt string, opts ...common.WriteOption) (bool, error)
	DropShow(ctx context.Context, userID int64, showID string, opts ...common.WriteOption) (common.DropResult, error)
	UndropShow(ctx context.Context, userID int64, showID string, opts ...common.WriteOption) (common.DropResult, error)
}

type RatingWriter interface {
	Rate(ctx context.Context, userID int64, p common.RateParams, opts ...common.WriteOption) (common.RatingResult, error)
	RatingRemove(ctx context.Context, userID int64, targetType, targetID string, opts ...common.WriteOption) error
}

type ListWriter interface {
	WatchlistAdd(ctx context.Context, userID int64, p common.TrackParams, opts ...common.WriteOption) (common.TrackResult, error)
	WatchlistRemove(ctx context.Context, userID int64, targetType, targetID string, opts ...common.WriteOption) error
	FavoriteAdd(ctx context.Context, userID int64, p common.TrackParams, opts ...common.WriteOption) (common.TrackResult, error)
	FavoriteRemove(ctx context.Context, userID int64, targetType, targetID string, opts ...common.WriteOption) error
	// Custom lists (D-048). listID is the local id, as the web's routes take
	// it: the batch resolves the device's own id for the list first.
	CustomListCreate(ctx context.Context, userID int64, p common.CustomListParams, opts ...common.WriteOption) (common.CustomList, bool, error)
	CustomListUpdate(ctx context.Context, userID int64, listID string, p common.CustomListParams, opts ...common.WriteOption) (common.CustomList, error)
	CustomListDelete(ctx context.Context, userID int64, listID string, opts ...common.WriteOption) error
	CustomListAdd(ctx context.Context, userID int64, listID string, p common.CustomListItemParams, opts ...common.WriteOption) (common.TrackResult, error)
	CustomListRemove(ctx context.Context, userID int64, listID, targetType, targetID string, opts ...common.WriteOption) error
	CustomListReorder(ctx context.Context, userID int64, listID string, items []common.CustomListItemRef, opts ...common.WriteOption) error
}

type CopyWriter interface {
	CopyAdd(ctx context.Context, userID int64, p common.CopyParams, opts ...common.WriteOption) (common.CopyResult, error)
	CopyRemove(ctx context.Context, userID int64, targetType, targetID, kind string, opts ...common.WriteOption) error
}

// Writers is the set of them. The snapshot needs none, which is why a Service
// built without any still serves it.
type Writers struct {
	Watches WatchWriter
	Ratings RatingWriter
	Lists   ListWriter
	Copies  CopyWriter
}

// ImportGate says whether a file import — a Ticket Box restore or the app's
// own backup file — is running for a user. It is the restore feature's
// Service, handed in by video.go like the writers.
//
// The batch asks it before applying a command. An import makes a title's state
// the file's when it reaches that title, and the file was written before the
// command: applied to a title the job has not reached yet, the command's row
// would be removed by it — and, the command having been acknowledged, the next
// snapshot would take it off the phone too. So while a job runs every command
// waits in the app's queue (retry, import_running).
type ImportGate interface {
	ImportRunning(userID int64) bool
}

type Service struct {
	*common.Core
	writers Writers
	// imports is nil for a Service built without the restore feature (a test
	// of the snapshot or the configuration read); nil means no import runs.
	imports ImportGate
	// fetchBudget overrides commandFetchBudget; zero means the default. A test
	// sets it negative to stand at the far side of the budget.
	fetchBudget time.Duration
}

func NewService(c *common.Core, w Writers, imports ImportGate) *Service {
	return &Service{Core: c, writers: w, imports: imports}
}

// importRunning is the nil-safe reading of the gate.
func (s *Service) importRunning(userID int64) bool {
	return s.imports != nil && s.imports.ImportRunning(userID)
}
