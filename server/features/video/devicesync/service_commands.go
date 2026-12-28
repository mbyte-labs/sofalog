package devicesync

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"strconv"
	"time"

	"mbyte.ro/sofalog/db"
	"mbyte.ro/sofalog/features/video/common"
	"mbyte.ro/sofalog/httpx"
)

// The command batch (D-040): a linked Android app writes to its own database
// first and queues each write as a command; this replays the queue, in order,
// through the functions the web's own routes call. Nothing merges — the server
// applies what it is sent and the app then replaces its state with the
// snapshot.

const (
	// The app sends at most this many commands per request and goes on with
	// the next request; a larger body is a client bug, refused whole.
	maxBatchCommands = 100
	// Once a request has run this long it starts no new TMDB fetch: a command
	// that needs one is answered retry, so a batch naming many untracked titles
	// never outlives a reverse proxy's timeout. Commands needing none still
	// apply.
	commandFetchBudget = 20 * time.Second
	// The longest one command's TMDB fetches may run once started. They are
	// detached from the request's cancellation (fetchContext), so this is what
	// bounds them instead: a show is one call per season, each with the
	// provider's own timeout.
	commandFetchTimeout = 2 * time.Minute
	// How far ahead of the server's clock a command's instant may be. The app
	// pushes seconds after a write, and a refused command is a dropped one.
	commandFutureTolerance = 10 * time.Minute
	// Past the tolerance and up to this far ahead, a command is not refused but
	// answered retry: its instant was stamped by a phone whose clock runs fast
	// (or beside a server whose clock runs slow), and a refusal would drop a
	// write the user made — the next snapshot would then erase it from the phone
	// too. Kept queued, it applies exactly as sent once this server's clock has
	// passed the instant. Two days covers any clock set by hand to the wrong
	// zone (the widest gap between two zones is 26 hours); further ahead than
	// that is a wrong date, and waiting for it would hold its title back for
	// good.
	commandClockAheadLimit = 48 * time.Hour
	// How long a command naming an episode or a season this server cannot find
	// is answered retry rather than refused, counted from the command's own
	// instant — common.NotListedGrace, the rule the backup-file importer shares.
	// Refused, the write would be dropped and the next snapshot would erase it
	// from the phone too; waiting longer than the grace would only hold the
	// title's later commands back.
	commandNotListedGrace = common.NotListedGrace
	maxCommandIDLength    = 64
)

// The five answers a command can get.
const (
	StatusApplied        = "applied"
	StatusAlreadyApplied = "alreadyApplied"
	StatusRefused        = "refused"
	StatusRetry          = "retry"
	StatusUnsupported    = "unsupported"
)

// Why a command was refused or must be retried.
const (
	ReasonValidation          = "validation"
	ReasonNotFound            = "not_found"
	ReasonConflict            = "conflict"
	ReasonProviderUnavailable = "provider_unavailable"
	ReasonTimeBudget          = "time_budget"
	ReasonHeldBack            = "held_back"
	ReasonClockAhead          = "clock_ahead"
	ReasonNotListedYet        = "not_listed_yet"
	ReasonImportRunning       = "import_running"
	ReasonInternal            = "internal"
)

// The command types this server knows. Adding one raises the protocol version
// the configuration read reports.
//
// There is deliberately no bulk mark among them. "Every aired episode of this
// show" is a rule, and replayed here it would be judged against this server's
// catalog and this server's today — neither of which is the phone's: a batch
// arriving days later would mark episodes that aired in between, and one naming
// a season the server has not fetched would mark less than the phone did. The
// snapshot would then rewrite the phone to match. So the app sends a bulk mark
// as the rows it wrote — one watch command per episode, each with its own
// instant — and both sides hold the same log.
const (
	cmdWatch           = "watch"
	cmdWatchDelete     = "watchDelete"
	cmdRate            = "rate"
	cmdUnrate          = "unrate"
	cmdWatchlistAdd    = "watchlistAdd"
	cmdWatchlistRemove = "watchlistRemove"
	cmdFavoriteAdd     = "favoriteAdd"
	cmdFavoriteRemove  = "favoriteRemove"
	cmdCopyAdd         = "copyAdd"
	cmdCopyRemove      = "copyRemove"
	cmdDrop            = "drop"
	cmdUndrop          = "undrop"
	// Custom lists (D-048). The first three and the reorder name a list and no
	// title; add and remove name both.
	cmdListCreate  = "listCreate"
	cmdListUpdate  = "listUpdate"
	cmdListDelete  = "listDelete"
	cmdListAdd     = "listAdd"
	cmdListRemove  = "listRemove"
	cmdListReorder = "listReorder"
)

// commandKind is what the batch needs to know about a type before running it.
type commandKind struct {
	// The targets the type may name. The writer checks again; stating it here
	// lets a wrong one be refused before any TMDB call is spent on it.
	targets []string
	// adds is true for a type that may bring a title into the library — a
	// tracking action (D-015), which can therefore need TMDB. The others only
	// ever touch what the server already holds.
	adds bool
	// dated is true when the command writes a dated row and so must carry `at`.
	dated bool
	// list is true for a custom-list command (D-048), which must carry listId.
	list bool
	// untargeted is true for a command that names no title — a list's own
	// create, update, delete and reorder. It is never located.
	untargeted bool
}

var commandKinds = map[string]commandKind{
	cmdWatch:           {targets: []string{"movie", "episode"}, adds: true, dated: true},
	cmdWatchDelete:     {targets: []string{"movie", "episode"}, dated: true},
	cmdRate:            {targets: []string{"movie", "show", "episode"}, adds: true, dated: true},
	cmdUnrate:          {targets: []string{"movie", "show", "episode"}},
	cmdWatchlistAdd:    {targets: []string{"movie", "show"}, adds: true, dated: true},
	cmdWatchlistRemove: {targets: []string{"movie", "show"}},
	cmdFavoriteAdd:     {targets: []string{"movie", "show"}, adds: true, dated: true},
	cmdFavoriteRemove:  {targets: []string{"movie", "show"}},
	// No `show` among the copy targets, though the web's CopyAdd takes one: that
	// scope fans out over every non-special season THIS server holds, which is
	// the bulk mark's problem again — a rule judged by the server's catalog, not
	// the phone's. The app sends a show-wide copy as the rows it wrote, one
	// command per season.
	cmdCopyAdd:    {targets: []string{"movie", "season"}, adds: true, dated: true},
	cmdCopyRemove: {targets: []string{"movie", "season"}},
	cmdDrop:       {targets: []string{"show"}, dated: true},
	cmdUndrop:     {targets: []string{"show"}},

	cmdListCreate:  {list: true, untargeted: true, dated: true},
	cmdListUpdate:  {list: true, untargeted: true},
	cmdListDelete:  {list: true, untargeted: true},
	cmdListAdd:     {targets: []string{"movie", "show"}, adds: true, dated: true, list: true},
	cmdListRemove:  {targets: []string{"movie", "show"}, list: true},
	cmdListReorder: {list: true, untargeted: true},
}

// Command is one queued write. Nothing in it is a local id (D-013): a movie and
// a show are their TMDB id, a season its number, an episode its own TMDB id
// with its position as the fallback — TMDB renumbers (D-023).
//
// Names are camelCase like the snapshot's, the shape the app already holds.
type Command struct {
	ID   string `json:"id"`   // the app's own, unique per user
	Type string `json:"type"` // one of the cmd* values
	// movie | show | season | episode — what the write is about.
	Target string `json:"target"`
	// The movie's TMDB id; for a show, season or episode target, the SHOW's.
	TMDBID        int64  `json:"tmdbId"`
	Season        *int   `json:"season"`
	Episode       *int   `json:"episode"`
	EpisodeTMDBID *int64 `json:"episodeTmdbId"`
	// The instant the device stamped, RFC3339. It becomes the row's own
	// timestamp; for watchDelete it names the watch to remove.
	At     string `json:"at"`
	Rating *int   `json:"rating"` // rate
	Kind   string `json:"kind"`   // copyAdd, copyRemove

	// Custom lists (D-048). ListID is the id the device knows the list by —
	// its own for a list made on the phone, the snapshot's otherwise.
	ListID      string        `json:"listId"`
	Name        string        `json:"name"`        // listCreate, listUpdate
	Description string        `json:"description"` // listCreate, listUpdate
	OrderBy     string        `json:"orderBy"`     // listCreate, listUpdate
	Order       string        `json:"order"`       // listCreate, listUpdate
	Position    *int          `json:"position"`    // listAdd: the place the device gave the item
	Items       []CommandItem `json:"items"`       // listReorder: the list's items in their new order
}

// CommandItem names one title inside a listReorder.
type CommandItem struct {
	Target string `json:"target"` // movie | show
	TMDBID int64  `json:"tmdbId"`
}

// CommandResult answers one command, by its id.
type CommandResult struct {
	ID     string `json:"id"`
	Status string `json:"status"`
	// Set for refused (validation | not_found | conflict) and retry
	// (provider_unavailable | time_budget | held_back | clock_ahead |
	// not_listed_yet | import_running | internal).
	Reason string `json:"reason,omitempty"`
	// What the app tells the user about a refusal.
	Message string `json:"message,omitempty"`
}

// CommandResults is the batch's answer: one result per command, in the order
// they were sent.
type CommandResults struct {
	Results []CommandResult `json:"results"`
}

// titleKey is what a retry holds back: every later command on the same title
// waits with it, so order is kept where it matters. A custom list is held the
// same way, by its id (D-048): a listAdd must not run ahead of the listCreate
// it was queued behind. A key is a title or a list, never both — a command
// about a title on a list holds two.
type titleKey struct {
	show   bool
	tmdbID int64
	list   string
}

// title is the title of a command whose target has been validated.
func (c Command) title() titleKey {
	return titleKey{show: c.Target != "movie", tmdbID: c.TMDBID}
}

// titles is every title a command may be about, for holding back — asked
// before anything is validated, so the target may be one this server cannot
// read: a newer app's, or a field of the wrong JSON type. Such a command could
// be about the movie of that id or the show of that id, and it counts as both:
// holding one title too many only delays a command, while holding one too few
// lets it run ahead of a command it was queued behind. None when there is no
// id to go by.
//
// A command that names a custom list is held by the list as well.
func (c Command) titles() []titleKey {
	var keys []titleKey
	if c.ListID != "" {
		keys = append(keys, titleKey{list: c.ListID})
	}
	if c.TMDBID < 1 {
		return keys
	}
	switch c.Target {
	case "movie":
		return append(keys, titleKey{tmdbID: c.TMDBID})
	case "show", "season", "episode":
		return append(keys, titleKey{show: true, tmdbID: c.TMDBID})
	}
	return append(keys, titleKey{tmdbID: c.TMDBID}, titleKey{show: true, tmdbID: c.TMDBID})
}

// heldBack reports whether any title the command may be about is held.
func (r *batchRun) heldBack(c Command) bool {
	for _, key := range c.titles() {
		if r.held[key] {
			return true
		}
	}
	return false
}

// batchRun is the state one request carries across its commands.
type batchRun struct {
	userID  int64
	started time.Time
	budget  time.Duration
	// One breaker for the request: three outages in a row and no further fetch
	// is attempted, every command needing one being answered retry.
	breaker common.ProviderBreaker
	held    map[titleKey]bool
	// Seasons already refreshed for an unknown episode, so twenty commands on
	// one new season cost one call.
	refreshed map[seasonKey]bool
	// Shows fetched whole and then not written, because the command that asked
	// was refused (materialiseShow). Kept for the request, so the next command
	// on that show does not pay for the same fetch again.
	unwritten map[int64]common.FetchedShow
	// recorded is set by the record hook of the command being run: its id went
	// in with the writer's own transaction. Only meaningful once that writer
	// has returned without an error — a rolled-back write took the row with it.
	recorded bool
	// The titles a tracking write went through for, in the order first touched.
	// Their artwork is reconciled once each when the request ends, instead of
	// once per command (common.WriteDeferAssets).
	touchedMovies []common.MovieRow
	touchedShows  []common.ShowRow
	touched       map[titleKey]bool
}

// touch notes that a tracking write succeeded on the command's title.
func (r *batchRun) touch(c Command, t located) {
	key := c.title()
	if r.touched[key] {
		return
	}
	switch {
	case t.movie != nil:
		r.touchedMovies = append(r.touchedMovies, *t.movie)
	case t.show != nil:
		r.touchedShows = append(r.touchedShows, *t.show)
	default:
		return
	}
	r.touched[key] = true
}

// syncTouched reconciles the artwork of every title the batch tracked
// something on — what each write would have done itself, once per title rather
// than once per command. Best-effort like every asset sync, and detached from
// the request's cancellation: the writes are committed whether or not the
// device is still listening for the answer.
func (s *Service) syncTouched(ctx context.Context, run *batchRun) {
	ctx = context.WithoutCancel(ctx)
	for _, movie := range run.touchedMovies {
		s.SyncMovieAssets(ctx, movie)
	}
	for _, show := range run.touchedShows {
		s.SyncShowAssets(ctx, show)
	}
}

type seasonKey struct {
	showID int64
	season int
}

func (r *batchRun) budgetSpent() bool { return time.Since(r.started) >= r.budget }

// errCommandSettled is what the record hook returns when the id turns out to
// be settled already — the same batch arriving twice at once. It rolls the
// write back; the command has had its effect in the other request.
var errCommandSettled = errors.New("devicesync: command already settled")

// ApplyCommands replays a batch. It returns an error only for a request that
// is wrong as a whole (too long, a command with no id, an id used twice) or
// one whose caller has gone; everything a single command can run into is that
// command's result.
//
// That includes a failure nobody planned for. The app sends its queue oldest
// first, so a batch that answered 500 for one command would be sent again
// unchanged, and a command that fails every time would keep every write
// queued behind it from ever reaching the server. Such a command is answered
// retry (internal) instead — logged here with its cause, never recorded, its
// title held back — and the rest of the batch still applies.
func (s *Service) ApplyCommands(ctx context.Context, userID int64, raw []json.RawMessage) (CommandResults, error) {
	if len(raw) > maxBatchCommands {
		return CommandResults{}, fmt.Errorf("%w: a batch holds at most %d commands", httpx.ErrValidation, maxBatchCommands)
	}

	// Each command is decoded on its own and leniently: a field this server
	// does not know belongs to a newer app, and must not fail the batch.
	type parsed struct {
		cmd      Command
		readable bool
	}
	commands := make([]parsed, len(raw))
	seen := make(map[string]bool, len(raw))
	for i, body := range raw {
		var head struct {
			ID   string `json:"id"`
			Type string `json:"type"`
		}
		// A command with no type is a client bug, not a newer app's command:
		// answered unsupported it would sit in the queue for good, telling the
		// user to update a server that is not behind.
		if err := json.Unmarshal(body, &head); err != nil || head.ID == "" || len(head.ID) > maxCommandIDLength || head.Type == "" {
			return CommandResults{}, fmt.Errorf(
				"%w: command %d needs an id of 1 to %d characters and a type", httpx.ErrValidation, i+1, maxCommandIDLength)
		}
		if seen[head.ID] {
			return CommandResults{}, fmt.Errorf("%w: command id %q appears twice", httpx.ErrValidation, head.ID)
		}
		seen[head.ID] = true

		// A field of the wrong JSON type fails the decode but leaves every
		// other field filled in, so an unreadable command still names its
		// title — which is what lets it wait behind, and hold back, the other
		// commands on that title. Nothing else of it is used.
		var full Command
		err := json.Unmarshal(body, &full)
		full.ID, full.Type = head.ID, head.Type
		commands[i] = parsed{cmd: full, readable: err == nil}
	}

	budget := s.fetchBudget
	if budget == 0 {
		budget = commandFetchBudget
	}
	run := &batchRun{
		userID:    userID,
		started:   time.Now(),
		budget:    budget,
		held:      map[titleKey]bool{},
		refreshed: map[seasonKey]bool{},
		unwritten: map[int64]common.FetchedShow{},
		touched:   map[titleKey]bool{},
	}
	// Deferred, so the commands a failing batch did commit get their artwork.
	defer s.syncTouched(ctx, run)

	out := CommandResults{Results: make([]CommandResult, 0, len(commands))}
	for _, p := range commands {
		if err := ctx.Err(); err != nil {
			return CommandResults{}, err
		}
		res, err := s.applyCommand(ctx, run, p.cmd, p.readable)
		if err != nil {
			// The request was cancelled under the command: nobody is left to
			// answer, and the failure says nothing about the command itself.
			if ctx.Err() != nil {
				return CommandResults{}, err
			}
			slog.Error("devicesync: command failed, answered retry",
				"user_id", userID, "command_id", p.cmd.ID, "type", p.cmd.Type, "err", err)
			res = retry(ReasonInternal)
		}
		res.ID = p.cmd.ID
		// A retry and an unsupported command stay in the app's queue, and
		// everything it queued after them on the same title must wait too —
		// whether or not the rest of the command could be read.
		if res.Status == StatusRetry || res.Status == StatusUnsupported {
			for _, key := range p.cmd.titles() {
				run.held[key] = true
			}
		}
		out.Results = append(out.Results, res)
	}
	return out, nil
}

func refused(reason, message string) CommandResult {
	return CommandResult{Status: StatusRefused, Reason: reason, Message: message}
}

func retry(reason string) CommandResult {
	return CommandResult{Status: StatusRetry, Reason: reason}
}

// refusal maps an error to the refusal it means, or reports that it means
// none — an outage, or a failure nobody planned for (ApplyCommands answers
// that one retry).
func refusal(err error) (CommandResult, bool) {
	switch {
	case errors.Is(err, httpx.ErrValidation):
		return refused(ReasonValidation, err.Error()), true
	case errors.Is(err, httpx.ErrNotFound):
		return refused(ReasonNotFound, err.Error()), true
	case errors.Is(err, httpx.ErrConflict):
		return refused(ReasonConflict, err.Error()), true
	}
	return CommandResult{}, false
}

// applyCommand settles one command. The order of the checks is the protocol:
// a settled id is answered from its record whatever else is true; nothing new
// applies while a file import runs for the user (ImportGate); a held title
// waits; an unknown type is unsupported, never refused — the app is usually the
// newer side, and a refusal would make it drop a write the user made.
func (s *Service) applyCommand(ctx context.Context, run *batchRun, c Command, readable bool) (CommandResult, error) {
	rec, found, err := common.GetSyncCommand(ctx, s.DB, run.userID, c.ID)
	if err != nil {
		return CommandResult{}, err
	}
	if found {
		if rec.Outcome == common.SyncCommandRefused {
			return refused(rec.Reason, rec.Message), nil
		}
		return CommandResult{Status: StatusAlreadyApplied}, nil
	}

	// Asked per command, not once per request: a job can start under a batch.
	// The retry holds the command's title like any other, so should the job end
	// under the batch instead, nothing queued behind this command on its title
	// runs ahead of it.
	if s.importRunning(run.userID) {
		return retry(ReasonImportRunning), nil
	}

	if run.heldBack(c) {
		return retry(ReasonHeldBack), nil
	}

	kind, known := commandKinds[c.Type]
	if !known {
		return CommandResult{Status: StatusUnsupported}, nil
	}

	run.recorded = false
	res, err := s.runCommand(ctx, run, c, kind, readable)
	if err != nil {
		return CommandResult{}, err
	}
	// The writer's own transaction records a command that reached it. A
	// refusal, and a command that turned out to have nothing to do, never open
	// one — and are settled here, because replayed after a lost response they
	// could come out differently once a later command of the same batch had
	// changed what they see. A retry and an unsupported command are never
	// recorded: they stay queued and must be judged again.
	switch {
	case res.Status == StatusRefused:
		err = s.settle(ctx, run.userID, c.ID, common.SyncCommandRefused, res.Reason, res.Message)
	case (res.Status == StatusApplied || res.Status == StatusAlreadyApplied) && !run.recorded:
		err = s.settle(ctx, run.userID, c.ID, common.SyncCommandApplied, "", "")
	}
	if err != nil {
		return CommandResult{}, err
	}
	return res, nil
}

// settle records an outcome the writer's transaction did not. Idempotent: the
// insert does nothing when the row is already there.
func (s *Service) settle(ctx context.Context, userID int64, commandID, outcome, reason, message string) error {
	now := s.Now().UTC().Format(time.RFC3339)
	return s.DB.InTx(ctx, func(tx db.Tx) error {
		_, err := common.RecordSyncCommand(ctx, tx, userID, commandID, outcome, reason, message, now)
		return err
	})
}

// runCommand validates the command, finds what it is about in the local
// catalog, and hands it to the writer.
func (s *Service) runCommand(ctx context.Context, run *batchRun, c Command, kind commandKind, readable bool) (CommandResult, error) {
	if !readable {
		return refused(ReasonValidation, "the command could not be read"), nil
	}
	if msg := checkEnvelope(c, kind); msg != "" {
		return refused(ReasonValidation, msg), nil
	}
	if err := s.checkPayload(c); err != nil {
		return refused(ReasonValidation, err.Error()), nil
	}

	// The instant is checked here once, with the tolerance, and travels on
	// already normalised — the string the writer stores is the string a later
	// watchDelete will look for. One further ahead than the tolerance is never
	// clamped: it waits (see commandClockAheadLimit), or past that is refused.
	at := ""
	if c.At != "" {
		var err error
		now := s.Now()
		at, err = common.NormaliseInstant(c.At, now.Add(commandFutureTolerance))
		switch {
		case errors.Is(err, common.ErrInstantFuture):
			if _, late := common.NormaliseInstant(c.At, now.Add(commandClockAheadLimit)); late == nil {
				return retry(ReasonClockAhead), nil
			}
			return refused(ReasonValidation, "at is more than two days ahead of the server's clock"), nil
		case err != nil:
			return refused(ReasonValidation, "at must be an RFC3339 timestamp"), nil
		}
	}

	// A custom-list command's list is looked up before its title is: locating
	// an untracked title fetches it and writes its catalog rows, and a listAdd
	// refused only afterwards would leave a title nothing references.
	var listID int64
	if kind.list {
		list, err := common.GetCustomListByUID(ctx, s.DB, run.userID, c.ListID)
		switch {
		case err == nil:
			listID = list.ID
		case !errors.Is(err, httpx.ErrNotFound):
			return CommandResult{}, err
		case c.Type == cmdListCreate:
			// The one type whose list is not there yet.
		case c.Type == cmdListDelete || c.Type == cmdListRemove:
			// What the server does not hold has nothing to remove.
			return CommandResult{Status: StatusAlreadyApplied}, nil
		default:
			return refused(ReasonNotFound, "the server does not hold this list"), nil
		}
	}

	var target located
	if !kind.untargeted {
		var stop *CommandResult
		var err error
		target, stop, err = s.locate(ctx, run, c, kind, at)
		if err != nil {
			return CommandResult{}, err
		}
		if stop != nil {
			return *stop, nil
		}
	}
	target.listID = listID

	changed, err := s.write(ctx, run, c, target, at)
	if err != nil {
		run.recorded = false
	}
	switch {
	case err == nil:
	case errors.Is(err, errCommandSettled):
		// The same id, settled by another request while this one ran.
		return CommandResult{Status: StatusAlreadyApplied}, nil
	case errors.Is(err, httpx.ErrProviderUnavailable):
		// A writer addressed by local id fetches nothing, so this is not
		// expected — but an outage is never the command's fault.
		return retry(ReasonProviderUnavailable), nil
	default:
		if res, ok := refusal(err); ok {
			return res, nil
		}
		return CommandResult{}, err
	}
	// A tracking write reconciles its title's artwork whether or not it changed
	// a row, as the web's does; here that is owed once, at the end of the batch.
	if kind.adds {
		run.touch(c, target)
	}
	if !changed {
		return CommandResult{Status: StatusAlreadyApplied}, nil
	}
	return CommandResult{Status: StatusApplied}, nil
}

// checkEnvelope is the part of validation only the batch can do — the fields
// that address a target by TMDB's ids. What the write itself requires is
// checkPayload's, for the types that can cost a TMDB call, and the writer's.
func checkEnvelope(c Command, kind commandKind) string {
	if kind.list && !common.ValidCustomListUID(c.ListID) {
		return fmt.Sprintf("listId must be 1 to %d characters", common.CustomListUIDMax)
	}
	if kind.untargeted {
		return checkListEnvelope(c, kind)
	}
	if c.Position != nil && *c.Position < 1 {
		return "position must be a positive integer"
	}
	allowed := false
	for _, t := range kind.targets {
		if t == c.Target {
			allowed = true
		}
	}
	switch {
	case !allowed:
		return fmt.Sprintf("a %s command cannot target %q", c.Type, c.Target)
	case c.TMDBID < 1:
		return "tmdbId must be a positive integer"
	case c.Target == "episode" && (c.Season == nil || c.Episode == nil):
		return "an episode target needs season and episode"
	case c.Target == "season" && c.Season == nil:
		return "a season target needs season"
	case c.Season != nil && *c.Season < 0, c.Episode != nil && *c.Episode < 0:
		return "season and episode cannot be negative"
	case c.EpisodeTMDBID != nil && *c.EpisodeTMDBID < 1:
		return "episodeTmdbId must be a positive integer"
	case kind.dated && c.At == "":
		return "at is required"
	}
	return ""
}

// checkListEnvelope is checkEnvelope for a command that names a custom list
// and no title (D-048). What a list may be called and ordered by is the
// writer's own rule (common.NormaliseCustomList), so the two cannot disagree.
func checkListEnvelope(c Command, kind commandKind) string {
	if kind.dated && c.At == "" {
		return "at is required"
	}
	switch c.Type {
	case cmdListCreate, cmdListUpdate:
		_, err := common.NormaliseCustomList(common.CustomListParams{
			Name: c.Name, Description: c.Description, OrderBy: c.OrderBy, Order: c.Order,
		})
		if err != nil {
			return err.Error()
		}
	case cmdListReorder:
		seen := make(map[CommandItem]bool, len(c.Items))
		for _, it := range c.Items {
			switch {
			case it.Target != "movie" && it.Target != "show":
				return "a reordered item must be a movie or a show"
			case it.TMDBID < 1:
				return "a reordered item needs a positive tmdbId"
			case seen[it]:
				return "a reorder names each item once"
			}
			seen[it] = true
		}
	}
	return ""
}

// checkPayload refuses, before the target is located, what the writer would
// refuse after — for the two types where "after" is too late. A rate and a
// copyAdd are tracking actions: locating an untracked title fetches it from
// TMDB and writes its catalog rows, and a command refused only then would
// leave a title in the catalog that nothing references. The web's own routes
// check these before they resolve the target, for the same reason.
//
// The rules are the writers' own (common.AssertRatingInRange,
// Core.AssertAllowedCopyKind), so the two cannot disagree; the writer checks
// again. The other types either carry nothing to check or never fetch.
func (s *Service) checkPayload(c Command) error {
	switch c.Type {
	case cmdRate:
		if c.Rating == nil {
			return fmt.Errorf("%w: rating is required", httpx.ErrValidation)
		}
		return common.AssertRatingInRange(*c.Rating)
	case cmdCopyAdd:
		return s.AssertAllowedCopyKind(c.Kind)
	}
	return nil
}

// located is a command's target in the local catalog.
type located struct {
	targetType string
	targetID   int64 // movies.id | shows.id | seasons.id | episodes.id
	showID     int64 // the owning show's, for show, season and episode targets
	// The title's catalog row — the movie's, or the owning show's — for the
	// artwork reconcile at the end of the batch. Set by locate for a type that
	// adds; a removal reconciles nothing.
	movie *common.MovieRow
	show  *common.ShowRow
	// The local id of the custom list a list command names (D-048); zero for
	// every other command, and for a listCreate.
	listID int64
}

// locate turns TMDB's ids into local ones, and is where every TMDB decision of
// the batch is taken — the writer is then addressed by local id and fetches
// nothing. A non-nil result means the command is settled without a write.
//
// A type that adds may materialise its title, through the ordinary tracking
// gate; one that only removes never calls TMDB, and a title the server does
// not hold simply has nothing to remove.
//
// at is the command's normalised instant, which decides how a season or an
// episode still unknown after its refresh is answered (commandNotListedGrace).
func (s *Service) locate(ctx context.Context, run *batchRun, c Command, kind commandKind, at string) (located, *CommandResult, error) {
	if !kind.adds {
		return s.locateLocal(ctx, c)
	}
	fetchCtx, done := fetchContext(ctx)
	defer done()

	if c.Target == "movie" {
		// Looked up on the request's own context first, and any failure but
		// "not here" returned: ResolveRestoreMovie repeats the lookup on the
		// detached one, where a request that is already gone would otherwise
		// go on to fetch — past the budget check below, which only this
		// branch reaches.
		if _, err := common.GetMovieByTMDBID(ctx, s.DB, c.TMDBID); err != nil {
			if !errors.Is(err, httpx.ErrNotFound) {
				return located{}, nil, err
			}
			if stop := run.mayFetch(); stop != nil {
				return located{}, stop, nil
			}
		}
		movie, _, err := s.ResolveRestoreMovie(fetchCtx, c.TMDBID, &run.breaker)
		if err != nil {
			return fetchFailure(err)
		}
		return located{targetType: "movie", targetID: movie.ID, movie: &movie}, nil, nil
	}

	show, err := common.GetShowByTMDBID(ctx, s.DB, c.TMDBID)
	materialised := false
	switch {
	case err == nil:
	case !errors.Is(err, httpx.ErrNotFound):
		return located{}, nil, err
	default:
		var stop *CommandResult
		if show, stop, err = s.materialiseShow(fetchCtx, run, c, at); err != nil || stop != nil {
			return located{}, stop, err
		}
		materialised = true
	}
	if c.Target == "show" {
		return located{targetType: "show", targetID: show.ID, showID: show.ID, show: &show}, nil, nil
	}

	// A season or an episode. The device fetches TMDB itself, so its catalog
	// can be ahead of the server's: an episode that aired this morning is on
	// the phone and not yet here, and one TMDB renumbered sits at a position
	// where the server still holds another. Refresh that one season, once, and
	// look again — unless the show was fetched whole a moment ago, in which
	// case the server already holds everything TMDB has.
	//
	// Until the season is known to be current the lookup is strict: a position
	// whose row carries a different TMDB id than the command names is not a
	// match. Taken as one, the watch would sit on the right row but the
	// snapshot would name it by the stale id, and the phone would move it to
	// another episode until this server next refreshed. Once current, the
	// position is accepted — TMDB deletes and re-creates episodes under new
	// ids, and that must not cost the user a write.
	key := seasonKey{showID: show.ID, season: *c.Season}
	current := materialised || run.refreshed[key]
	id, err := s.findPart(ctx, show, c, !current)
	if errors.Is(err, httpx.ErrNotFound) && !current {
		if stop := run.mayFetch(); stop != nil {
			return located{}, stop, nil
		}
		_, refreshErr := s.RefreshSeason(fetchCtx, show, *c.Season)
		run.breaker.Observe(refreshErr)
		// A season TMDB does not list is settled too: asked again by the next
		// command of the batch, the answer would be the same 404.
		if refreshErr != nil && !errors.Is(refreshErr, httpx.ErrNotFound) {
			return fetchFailure(refreshErr)
		}
		run.refreshed[key] = true
		id, err = s.findPart(ctx, show, c, false)
	}
	if err != nil {
		// Unknown here although TMDB was asked a moment ago (or the whole show
		// was fetched a moment ago). For a command stamped within the grace that
		// is more likely TMDB handing this server an older copy than the phone
		// saw than a position that does not exist, so it waits.
		if errors.Is(err, httpx.ErrNotFound) && s.withinNotListedGrace(at) {
			res := retry(ReasonNotListedYet)
			return located{}, &res, nil
		}
		if res, ok := refusal(err); ok {
			return located{}, &res, nil
		}
		return located{}, nil, err
	}
	return located{targetType: c.Target, targetID: id, showID: show.ID, show: &show}, nil, nil
}

// materialiseShow brings an untracked show into the catalog for a command that
// adds — unless the command is about a season or an episode TMDB does not list
// and is past its grace. That command is refused, and a refused command must
// leave nothing behind: written first, the show would sit in the catalog with
// no reference to it (D-008). So the show is fetched whole, looked at, and only
// then written.
//
// A command still within its grace is waiting, not refused: its show is
// written, so the retry costs one season's refresh instead of the whole fetch
// again.
func (s *Service) materialiseShow(ctx context.Context, run *batchRun, c Command, at string) (common.ShowRow, *CommandResult, error) {
	fetched, held := run.unwritten[c.TMDBID]
	if !held {
		if stop := run.mayFetch(); stop != nil {
			return common.ShowRow{}, stop, nil
		}
		var err error
		fetched, err = s.FetchWholeShow(ctx, c.TMDBID)
		run.breaker.Observe(err)
		if err != nil {
			_, stop, err := fetchFailure(err)
			return common.ShowRow{}, stop, err
		}
	}

	listed := true
	switch c.Target {
	case "season":
		listed = fetched.ListsSeason(*c.Season)
	case "episode":
		listed = fetched.ListsEpisode(*c.Season, *c.Episode, c.EpisodeTMDBID)
	}
	if !listed && !s.withinNotListedGrace(at) {
		run.unwritten[c.TMDBID] = fetched
		res := refused(ReasonNotFound, fmt.Sprintf("TMDB lists no such %s of this show", c.Target))
		return common.ShowRow{}, &res, nil
	}

	show, err := s.WriteFetchedShow(ctx, fetched)
	if err != nil {
		return common.ShowRow{}, nil, err
	}
	delete(run.unwritten, c.TMDBID)
	return show, nil, nil
}

// withinNotListedGrace reports whether a command's instant is recent enough
// for an unknown season or episode to be waited for rather than refused. The
// instant is the batch's own normalised string. Every type that adds is dated,
// so there always is one; an empty or unparsable value gets no grace.
func (s *Service) withinNotListedGrace(at string) bool {
	return common.WithinNotListedGrace(at, s.Now())
}

// fetchContext is what a command's TMDB fetches run under: the request's
// values without its cancellation, bounded by commandFetchTimeout instead.
//
// A show is fetched one season at a time and written in ONE transaction, so a
// fetch cancelled with its request keeps nothing. The app sends its queue
// oldest first: were the fetch to die with a caller that gave up waiting, the
// next request would start the same fetch from nothing, time out at the same
// command, and no command queued behind it would ever be reached. Run to its
// end, the fetch leaves the title in the catalog, the request then ends on its
// own cancellation, and the retry finds the title local and needs no call.
func fetchContext(ctx context.Context) (context.Context, context.CancelFunc) {
	return context.WithTimeout(context.WithoutCancel(ctx), commandFetchTimeout)
}

// mayFetch says whether the request may still start a TMDB call, and if not,
// the retry the command gets instead.
func (r *batchRun) mayFetch() *CommandResult {
	switch {
	case r.budgetSpent():
		res := retry(ReasonTimeBudget)
		return &res
	case r.breaker.Open():
		res := retry(ReasonProviderUnavailable)
		return &res
	}
	return nil
}

// fetchFailure maps a failed TMDB call: an outage is a retry, and a title TMDB
// answers 404 for is refused — it will never materialise, and a retry with no
// end would hold that title's commands back for good.
func fetchFailure(err error) (located, *CommandResult, error) {
	if errors.Is(err, httpx.ErrProviderUnavailable) {
		res := retry(ReasonProviderUnavailable)
		return located{}, &res, nil
	}
	if res, ok := refusal(err); ok {
		return located{}, &res, nil
	}
	// The breaker opening between the check and the call is an outage too.
	if _, ok := common.GroupSkipReason(err, "", ""); ok {
		res := retry(ReasonProviderUnavailable)
		return located{}, &res, nil
	}
	return located{}, nil, err
}

// findPart resolves a season or an episode of a tracked show to its local id.
// An episode is tried by its own TMDB id first, then by position. strict
// refuses a position whose row is known to be a different episode — the caller
// passes it while a refresh of the season could still settle the question.
func (s *Service) findPart(ctx context.Context, show common.ShowRow, c Command, strict bool) (int64, error) {
	if c.Target == "season" {
		season, err := common.GetSeasonByTMDBKey(ctx, s.DB, show.TMDBID, *c.Season)
		if err != nil {
			return 0, err
		}
		return season.ID, nil
	}
	if c.EpisodeTMDBID != nil {
		ep, err := common.GetEpisodeByShowTMDBID(ctx, s.DB, show.ID, *c.EpisodeTMDBID)
		if err == nil {
			return ep.ID, nil
		}
		if !errors.Is(err, httpx.ErrNotFound) {
			return 0, err
		}
	}
	ep, err := common.GetEpisodeByShowKey(ctx, s.DB, show.ID, *c.Season, *c.Episode)
	if err != nil {
		return 0, err
	}
	if strict && c.EpisodeTMDBID != nil && ep.TMDBID != nil && *ep.TMDBID != *c.EpisodeTMDBID {
		return 0, fmt.Errorf("%w: season %d episode %d of this show is a different episode here",
			httpx.ErrNotFound, *c.Season, *c.Episode)
	}
	return ep.ID, nil
}

// locateLocal is locate for a type that never adds: a pure local read. What
// the server does not hold cannot carry the row the command wants gone, so the
// command has nothing left to do — except a drop, which names a show the user
// must already have started.
func (s *Service) locateLocal(ctx context.Context, c Command) (located, *CommandResult, error) {
	missing := func(err error) (located, *CommandResult, error) {
		if !errors.Is(err, httpx.ErrNotFound) {
			return located{}, nil, err
		}
		if c.Type == cmdDrop {
			res := refused(ReasonNotFound, "the server does not hold this show")
			return located{}, &res, nil
		}
		return located{}, &CommandResult{Status: StatusAlreadyApplied}, nil
	}

	if c.Target == "movie" {
		movie, err := common.GetMovieByTMDBID(ctx, s.DB, c.TMDBID)
		if err != nil {
			return missing(err)
		}
		return located{targetType: "movie", targetID: movie.ID}, nil, nil
	}
	show, err := common.GetShowByTMDBID(ctx, s.DB, c.TMDBID)
	if err != nil {
		return missing(err)
	}
	if c.Target == "show" {
		return located{targetType: "show", targetID: show.ID, showID: show.ID}, nil, nil
	}
	// Never strict: a removal fetches nothing, so there is no refresh to wait
	// for.
	id, err := s.findPart(ctx, show, c, false)
	if err != nil {
		return missing(err)
	}
	return located{targetType: c.Target, targetID: id, showID: show.ID}, nil, nil
}

// write hands the command to the function the web's own route calls, addressed
// by local id, and reports whether it changed anything.
//
// Every writer is passed the hook that records the command id as the first
// statement of its own transaction: the id and the effect land together, or
// neither does.
func (s *Service) write(ctx context.Context, run *batchRun, c Command, t located, at string) (bool, error) {
	now := s.Now().UTC().Format(time.RFC3339)
	record := common.WriteInTx(func(ctx context.Context, tx db.Tx) error {
		inserted, err := common.RecordSyncCommand(ctx, tx, run.userID, c.ID, common.SyncCommandApplied, "", "", now)
		if err != nil {
			return err
		}
		if !inserted {
			return errCommandSettled
		}
		run.recorded = true
		return nil
	})
	stamp := common.WriteAt(at)
	tolerance := common.WriteFutureTolerance(commandFutureTolerance)
	// The artwork is reconciled once per title when the batch ends (syncTouched).
	later := common.WriteDeferAssets()

	userID := run.userID
	track := common.TrackParams{TargetType: t.targetType, TargetID: &t.targetID}
	localID := strconv.FormatInt(t.targetID, 10)
	listID := strconv.FormatInt(t.listID, 10)
	w := s.writers

	switch c.Type {
	case cmdWatch:
		res, err := w.Watches.MarkWatched(ctx, userID,
			common.WatchParams{TrackParams: track, WatchedAt: &at}, record, tolerance, later)
		return res.Created, err

	case cmdWatchDelete:
		return w.Watches.DeleteWatchAt(ctx, userID, t.targetType, t.targetID, at, record, tolerance)

	case cmdRate:
		_, err := w.Ratings.Rate(ctx, userID, common.RateParams{TrackParams: track, Rating: c.Rating}, record, stamp, later)
		return err == nil, err

	case cmdUnrate:
		err := w.Ratings.RatingRemove(ctx, userID, t.targetType, localID, record)
		return err == nil, err

	case cmdWatchlistAdd:
		res, err := w.Lists.WatchlistAdd(ctx, userID, track, record, stamp, later)
		return res.Created, err

	case cmdWatchlistRemove:
		err := w.Lists.WatchlistRemove(ctx, userID, t.targetType, localID, record)
		return err == nil, err

	case cmdFavoriteAdd:
		res, err := w.Lists.FavoriteAdd(ctx, userID, track, record, stamp, later)
		return res.Created, err

	case cmdFavoriteRemove:
		err := w.Lists.FavoriteRemove(ctx, userID, t.targetType, localID, record)
		return err == nil, err

	case cmdCopyAdd:
		res, err := w.Copies.CopyAdd(ctx, userID, common.CopyParams{TrackParams: track, Kind: c.Kind}, record, stamp, later)
		return res.Created > 0, err

	case cmdCopyRemove:
		err := w.Copies.CopyRemove(ctx, userID, t.targetType, localID, c.Kind, record)
		return err == nil, err

	case cmdDrop:
		res, err := w.Watches.DropShow(ctx, userID, localID, record, stamp)
		return res.Changed, err

	case cmdUndrop:
		res, err := w.Watches.UndropShow(ctx, userID, localID, record)
		return res.Changed, err

	case cmdListCreate:
		_, created, err := w.Lists.CustomListCreate(ctx, userID, common.CustomListParams{
			UID: c.ListID, Name: c.Name, Description: c.Description, OrderBy: c.OrderBy, Order: c.Order,
		}, record, stamp)
		return created, err

	case cmdListUpdate:
		_, err := w.Lists.CustomListUpdate(ctx, userID, listID, common.CustomListParams{
			Name: c.Name, Description: c.Description, OrderBy: c.OrderBy, Order: c.Order,
		}, record)
		return err == nil, err

	case cmdListDelete:
		err := w.Lists.CustomListDelete(ctx, userID, listID, record)
		return err == nil, err

	case cmdListAdd:
		res, err := w.Lists.CustomListAdd(ctx, userID, listID,
			common.CustomListItemParams{TrackParams: track, Position: c.Position}, record, stamp, later)
		return res.Created, err

	case cmdListRemove:
		err := w.Lists.CustomListRemove(ctx, userID, listID, t.targetType, localID, record)
		return err == nil, err

	case cmdListReorder:
		items, err := s.reorderItems(ctx, c.Items)
		if err != nil {
			return false, err
		}
		err = w.Lists.CustomListReorder(ctx, userID, listID, items, record)
		return err == nil, err
	}
	// commandKinds and this switch list the same types.
	return false, fmt.Errorf("devicesync: no writer for command type %q", c.Type)
}

// reorderItems turns a listReorder's titles into local targets, in order. A
// title the server does not hold is left out: it is on no list here, and a
// reorder never fetches. The items that follow it then number one lower than
// on the phone, which changes no order — the next snapshot states the server's
// numbers.
func (s *Service) reorderItems(ctx context.Context, items []CommandItem) ([]common.CustomListItemRef, error) {
	out := make([]common.CustomListItemRef, 0, len(items))
	for _, it := range items {
		var id int64
		var err error
		if it.Target == "movie" {
			var row common.MovieRow
			row, err = common.GetMovieByTMDBID(ctx, s.DB, it.TMDBID)
			id = row.ID
		} else {
			var row common.ShowRow
			row, err = common.GetShowByTMDBID(ctx, s.DB, it.TMDBID)
			id = row.ID
		}
		if errors.Is(err, httpx.ErrNotFound) {
			continue
		}
		if err != nil {
			return nil, err
		}
		out = append(out, common.CustomListItemRef{TargetType: it.Target, TargetID: id})
	}
	return out, nil
}
