<script>
  import { route } from '@mateothegreat/svelte5-router'
  import { ApiError } from '../../lib/api/client.js'
  import { formatInstant } from '../../lib/time.js'
  import { GITHUB_PATH, TMDB_PATH } from '../../lib/brandMarks.js'
  import {
    backupDownloadUrl,
    getBackupImport,
    getTicketBoxRestore,
    getTraktRestore,
    previewTraktExport,
    startBackupImport,
    startTicketBoxRestore,
    startTraktRestore,
    readableMessage,
    skipReasonLabel,
    skipReasonExplanation,
  } from './api.js'

  /** @typedef {import('./api.js').RestoreJob} RestoreJob */
  /** @typedef {import('./api.js').RestoreSkip} RestoreSkip */

  /** @typedef {import('./api.js').TraktMode} TraktMode */

  /** @typedef {'none' | 'running' | 'elsewhere'} Conflict */

  /**
   * The parsed file, as far as the client looks at it. Everything else in it
   * is the server's to validate — the body goes up verbatim.
   * @typedef {Record<string, any>} Dump
   */

  /** @typedef {{ label: string, value: string | number }} Row */

  /**
   * A picked file, read as far as the page shows it.
   * @typedef {Object} Loaded
   * @property {any} payload what goes up when the import starts: the parsed
   *   JSON, or a Trakt archive as the file it is
   * @property {Row[]} rows the card's rows, after the file's name
   * @property {number} skipped entries already known not to import
   */

  // One page restores all three kinds of file: a Ticket Box dump (D-023),
  // sofalog's own backup file (D-043) and a Trakt export archive (D-045).
  // They share the whole flow — pick, preview, confirm, poll, report — and
  // differ in the routes, how the file is read, the preview's counts and the
  // explanation before the pick. The Trakt export adds one question the
  // others do not ask: what happens to the rest of the library.
  /** @type {{ source: 'ticket-box' | 'sofalog' | 'trakt' }} */
  let { source } = $props()

  const TICKET_BOX_URL = 'https://github.com/mbyte-labs/ticket-box'
  const TRAKT_DATA_URL = 'https://trakt.tv/settings/data'

  /** Why a picked file was not taken, in words for the page. */
  class Refusal extends Error {}

  /** @param {unknown} value */
  const count = (value) => (Array.isArray(value) ? value.length : 0)
  /** @param {unknown} value */
  const list = (value) => (Array.isArray(value) ? value : [])
  /** @param {any[]} items @param {(item: any) => boolean} test */
  const countWhere = (items, test) => items.filter((x) => x && test(x)).length

  /**
   * The sofalog backup's counts, the Android app's own summary: titles,
   * watches, ratings, both lists, drops and copies.
   * @param {Dump} f
   */
  function backupRows(f) {
    const movies = list(f.movies)
    const shows = list(f.shows)
    const episodes = shows.flatMap((s) => list(s?.episodes))
    const titles = [...movies, ...shows]
    return [
      { label: 'Movies', value: movies.length },
      { label: 'Shows', value: shows.length },
      {
        label: 'Watches',
        value: [...movies, ...episodes].reduce((n, x) => n + count(x?.watches), 0),
      },
      { label: 'Ratings', value: countWhere([...titles, ...episodes], (x) => x.rating != null) },
      { label: 'Watchlist', value: countWhere(titles, (x) => x.watchlistAt != null) },
      { label: 'Favorites', value: countWhere(titles, (x) => x.favoriteAt != null) },
      { label: 'Dropped', value: countWhere(shows, (x) => x.droppedAt != null) },
      {
        label: 'Copies',
        value:
          movies.reduce((n, m) => n + count(m?.copies), 0) +
          shows.reduce((n, s) => n + count(s?.seasonCopies), 0),
      },
    ]
  }

  /**
   * A JSON backup: parsed here, pre-checked for what the client can explain
   * better than the server, and counted from the file itself.
   * @param {File} file
   * @param {(f: Dump) => string | null} check
   * @param {(f: Dump) => Row[]} rows
   * @returns {Promise<Loaded>}
   */
  async function loadJson(file, check, rows) {
    let text
    try {
      text = await file.text()
    } catch {
      throw new Refusal("That file couldn't be read.")
    }

    let parsed
    try {
      parsed = JSON.parse(text)
    } catch {
      throw new Refusal("That isn't a JSON file.")
    }

    const isObject = parsed !== null && typeof parsed === 'object' && !Array.isArray(parsed)
    /** @type {Dump} */
    const dump = isObject ? parsed : {}
    const problem = check(dump)
    if (problem) throw new Refusal(problem)

    return {
      payload: parsed,
      rows: [{ label: 'Exported', value: formatExportedAt(dump.exportedAt) }, ...rows(dump)],
      skipped: 0,
    }
  }

  /**
   * A Trakt export: a zip the browser does not open. The first two bytes say
   * whether it is one at all; the server reads the rest and counts it, by the
   * rules the restore itself applies — so the card cannot promise what the
   * import will not do.
   * @param {File} file
   * @returns {Promise<Loaded>}
   */
  async function loadTrakt(file) {
    let head
    try {
      head = new Uint8Array(await file.slice(0, 2).arrayBuffer())
    } catch {
      throw new Refusal("That file couldn't be read.")
    }
    if (head[0] !== 0x50 || head[1] !== 0x4b)
      throw new Refusal(
        "That isn't a zip file. Choose the zip Trakt gave you, as it is — don't unzip it first.",
      )

    let preview
    try {
      preview = await previewTraktExport(file)
    } catch (err) {
      if (err instanceof ApiError && err.code === 'validation')
        throw new Refusal(sentence(readableMessage(err.message)))
      throw new Refusal('Could not read the export. Try again.')
    }

    return {
      payload: file,
      rows: [
        { label: 'Trakt account', value: preview.username ?? 'unknown' },
        { label: 'Movies', value: preview.movies },
        { label: 'Shows', value: preview.shows },
        { label: 'Watches', value: preview.watches },
        { label: 'Ratings', value: preview.ratings },
        { label: 'Watchlist', value: preview.watchlist },
        { label: 'Favorites', value: preview.favorites },
        { label: 'Dropped', value: preview.dropped },
      ],
      skipped: preview.skipped,
    }
  }

  /** The server writes its refusals mid-sentence. @param {string} text */
  const sentence = (text) => (text ? text[0].toUpperCase() + text.slice(1) + '.' : text)

  /** @param {Dump} f */
  const ticketBoxCheck = (f) =>
    f.schemaVersion === 5
      ? null
      : `This file is Ticket Box schema version ${f.schemaVersion ?? 'unknown'}; sofalog imports version 5 only. Update Ticket Box and export again.`

  /** @param {Dump} f */
  const ticketBoxRows = (f) => [
    { label: 'Watches', value: count(f.history) },
    { label: 'Ratings', value: count(f.ratings) },
    { label: 'Watchlist', value: count(f.watchlist) },
    { label: 'Favorites', value: count(f.favorites) },
  ]

  // The app's own refusals (domain/Backup.kt), in its words. The server
  // reads the file strictly and says what else is wrong with it.
  /** @param {Dump} f */
  const backupCheck = (f) => {
    if (f.format !== 'sofalog-backup')
      return "That isn't a sofalog backup. A Ticket Box or Trakt export is restored from its own page."
    const v = f.schemaVersion
    if (v === 1) return null
    return typeof v === 'number' && v > 1
      ? `This backup was written by a newer sofalog (format version ${v}). Update the server, then restore it.`
      : `This backup's format version (${v ?? 'unknown'}) isn't one sofalog can read.`
  }

  /**
   * The two answers to the Trakt restore's one question. `merge` is the
   * default: it is the one that cannot lose anything Trakt does not know.
   * @type {{ value: TraktMode, title: string, blurb: string, danger: boolean }[]}
   */
  const MODES = [
    {
      value: 'merge',
      title: 'Only what is in Trakt',
      blurb:
        'Every movie and show in the export is made to match Trakt: its watches, ratings, watchlist and favorite. Everything else in your sofalog library stays exactly as it is.',
      danger: false,
    },
    {
      value: 'overwrite',
      title: 'Replace my whole library',
      blurb:
        'Your sofalog library is deleted first — watch history, ratings, watchlist, favorites, dropped shows and owned copies — and then rebuilt from the export. Anything Trakt does not have is gone.',
      danger: true,
    },
  ]

  /**
   * @typedef {Object} Source
   * @property {string} title
   * @property {() => Promise<RestoreJob>} get
   * @property {(payload: any, mode: TraktMode) => Promise<RestoreJob>} start
   * @property {(file: File) => Promise<Loaded>} load
   * @property {string} pick the file button's label
   * @property {string} accept the file input's filter
   * @property {string} reading shown while the file is being read
   * @property {boolean} modes whether the page asks what happens to the rest of the library
   * @property {string} noun what the page calls the file
   * @property {string} go the button that opens the confirmation
   * @property {(mode: TraktMode) => string} confirm the confirmation's question
   * @property {(mode: TraktMode) => string} yes the button that answers it
   */

  /** @type {Record<'ticket-box' | 'sofalog' | 'trakt', Source>} */
  const SOURCES = {
    'ticket-box': {
      title: 'Restore a Ticket Box backup',
      get: getTicketBoxRestore,
      start: (payload) => startTicketBoxRestore(payload),
      load: (file) => loadJson(file, ticketBoxCheck, ticketBoxRows),
      pick: 'Choose a Ticket Box export…',
      accept: 'application/json,.json',
      reading: 'Reading the file…',
      modes: false,
      noun: 'backup',
      go: 'Import',
      confirm: () => 'Replace matching history with this file?',
      yes: () => 'Yes, import',
    },
    sofalog: {
      title: 'Restore a sofalog backup',
      get: getBackupImport,
      start: (payload) => startBackupImport(payload),
      load: (file) => loadJson(file, backupCheck, backupRows),
      pick: 'Choose a sofalog backup…',
      accept: 'application/json,.json',
      reading: 'Reading the file…',
      modes: false,
      noun: 'backup',
      go: 'Import',
      confirm: () => 'Make every title in this file match it?',
      yes: () => 'Yes, import',
    },
    trakt: {
      title: 'Restore a Trakt account',
      get: getTraktRestore,
      start: (payload, mode) => startTraktRestore(payload, mode),
      load: loadTrakt,
      pick: 'Choose your Trakt export…',
      accept: 'application/zip,.zip',
      reading: 'Reading the export…',
      modes: true,
      noun: 'export',
      go: 'Restore',
      confirm: (mode) =>
        mode === 'overwrite'
          ? 'Delete your whole sofalog library and rebuild it from this export? This cannot be undone.'
          : 'Make every movie and show in this export match Trakt? The rest of your library stays as it is.',
      yes: (mode) => (mode === 'overwrite' ? 'Yes, delete and restore' : 'Yes, restore'),
    },
  }

  const src = $derived(SOURCES[source])

  // Files larger than this are refused before being read: the server caps the
  // body at the same size, and a real dump is a few hundred KB at most.
  const MAX_BYTES = 32 * 1024 * 1024

  /**
   * One view at a time. `probing` is the mount-time read of the last job;
   * `pick` waits for a file (notice: why the last one was refused); `ready`
   * shows the parsed file and the two-step confirm; `starting` is the POST in
   * flight; `job` shows a running or finished import (`lost` marks a failed
   * poll, the snapshot kept); `error` is an unreachable server on the probe.
   * `reading` is the picked file being read — a moment for a JSON file, a
   * round trip for a Trakt export, which the server counts. `mode` is the
   * Trakt restore's answer and rides along unused for the other two.
   * `conflict` is what the page knows about a refused start: `running` is the
   * 409 itself (some import runs, the page offers to look for it), `elsewhere`
   * is that look having found no running import of this page's kind.
   *
   * @type {{ state: 'probing' }
   *   | { state: 'pick', notice: string }
   *   | { state: 'reading', fileName: string }
   *   | { state: 'ready', loaded: Loaded, fileName: string, mode: TraktMode, notice: string, conflict: Conflict, confirming: boolean }
   *   | { state: 'starting', loaded: Loaded, fileName: string, mode: TraktMode }
   *   | { state: 'job', job: RestoreJob, lost: boolean }
   *   | { state: 'error' }}
   */
  let view = $state({ state: 'probing' })

  // Bumped whenever the page moves to something new (a file is picked, an
  // import starts, the user asks for another file), so a response from the
  // phase before — a slow probe, a poll already in flight — cannot overwrite
  // the newer view.
  let seq = 0

  async function probe() {
    const id = ++seq
    view = { state: 'probing' }
    try {
      const job = await src.get()
      if (id === seq) view = { state: 'job', job, lost: false }
    } catch (err) {
      if (id !== seq) return
      if (err instanceof ApiError && err.code === 'not_found') view = { state: 'pick', notice: '' }
      else view = { state: 'error' }
    }
  }

  $effect(() => {
    probe()
  })

  // Only this boolean drives the polling effect — reading `view.job` inside
  // it would re-run (and reset) the interval on every snapshot.
  // $derived.by, not $derived: the callback's scope resets narrowing, so
  // `view` keeps its declared union here instead of collapsing to its initial
  // value.
  const polling = $derived.by(() => view.state === 'job' && view.job.state === 'running')

  $effect(() => {
    if (!polling) return
    const id = seq
    const timer = setInterval(async () => {
      try {
        const job = await src.get()
        if (id === seq) view = { state: 'job', job, lost: false }
      } catch (err) {
        if (id !== seq) return
        if (err instanceof ApiError && err.code === 'not_found') {
          // The job lives in server memory: a restart between two polls
          // forgets it. Re-running is safe — the import replaces per item.
          view = {
            state: 'pick',
            notice:
              'The server restarted and lost track of the import. Pick the file again to re-run it — that is safe, the import replaces what it already wrote.',
          }
        } else if (view.state === 'job') {
          view.lost = true
        }
      }
    }, 2000)
    return () => clearInterval(timer)
  })

  /** @param {Event & { currentTarget: HTMLInputElement }} e */
  async function onPick(e) {
    const input = e.currentTarget
    const file = input.files?.[0]
    // Reset so picking the same file again (after a fix) fires change.
    input.value = ''
    if (!file) return
    const id = ++seq

    /** @param {string} notice */
    const refuse = (notice) => {
      if (id === seq) view = { state: 'pick', notice }
    }

    if (file.size > MAX_BYTES) return refuse('That file is too large (32 MB limit).')

    view = { state: 'reading', fileName: file.name }

    let loaded
    try {
      loaded = await src.load(file)
    } catch (err) {
      return refuse(err instanceof Refusal ? err.message : "That file couldn't be read.")
    }

    if (id === seq)
      view = {
        state: 'ready',
        loaded,
        fileName: file.name,
        mode: 'merge',
        notice: '',
        conflict: 'none',
        confirming: false,
      }
  }

  async function submit() {
    if (view.state !== 'ready') return
    const { loaded, fileName, mode } = view
    const id = ++seq
    view = { state: 'starting', loaded, fileName, mode }
    try {
      const job = await src.start(loaded.payload, mode)
      if (id === seq) view = { state: 'job', job, lost: false }
    } catch (err) {
      if (id !== seq) return
      let notice = 'Could not start the import. Try again.'
      /** @type {Conflict} */
      let conflict = 'none'
      if (err instanceof ApiError) {
        if (err.code === 'conflict') {
          notice = ANOTHER_IMPORT
          conflict = 'running'
        } else if (err.code === 'validation') {
          // The Trakt restore's refusals are the ones its preview shows too.
          const text = readableMessage(err.message)
          notice = src.modes ? sentence(text) : text
        }
      }
      // Back to ready, not pick: the file is fine to keep around.
      view = { state: 'ready', loaded, fileName, mode, notice, conflict, confirming: false }
    }
  }

  const ANOTHER_IMPORT =
    'Another import is already running — a restore from a file, or the TMDB account setup. Wait for it to finish.'

  // The 409 does not say WHICH import is running, and this page can show only
  // its own kind's job. So the look keeps the picked file and the chosen mode
  // unless it finds exactly that: an import of this kind, running now. Another
  // kind's restore and the TMDB setup pull have their own pages, and a job of
  // this kind that already finished is not the one that refused the start.
  async function showProgress() {
    if (view.state !== 'ready') return
    const { loaded, fileName, mode } = view
    const id = ++seq
    /** @type {RestoreJob | null} */
    let job = null
    let reached = true
    try {
      job = await src.get()
    } catch (err) {
      reached = err instanceof ApiError && err.code === 'not_found'
    }
    if (id !== seq) return
    if (job?.state === 'running') {
      view = { state: 'job', job, lost: false }
      return
    }
    view = {
      state: 'ready',
      loaded,
      fileName,
      mode,
      notice: reached
        ? 'No restore of this kind is running, so the import in the way is another one. Wait for it to finish, then try again.'
        : 'Could not reach the server. Try again.',
      conflict: reached ? 'elsewhere' : 'running',
      confirming: false,
    }
  }

  // Changing the answer withdraws a confirmation that was asked about the
  // other one.
  /** @param {TraktMode} mode */
  function setMode(mode) {
    if (view.state !== 'ready') return
    view.mode = mode
    view.confirming = false
  }

  // A function, not an inline closure in the markup: narrowing does not
  // survive into a closure, so `view.confirming = …` there fails the check.
  /** @param {boolean} on */
  function setConfirming(on) {
    if (view.state === 'ready') view.confirming = on
  }

  function pickAnother() {
    ++seq
    view = { state: 'pick', notice: '' }
  }

  /** @param {unknown} value */
  function formatExportedAt(value) {
    if (typeof value !== 'string' || !value) return 'unknown'
    return formatInstant(value) || value
  }

  /** @param {RestoreJob} job */
  function progressLine(job) {
    const { groups_done, groups_total, current } = job.progress
    if (!current) return 'Preparing…'
    const n = Math.min(groups_done + 1, groups_total)
    return `Importing ${current.type} ${n} of ${groups_total} — ${current.title ?? 'Fetching…'}`
  }

  /** @param {RestoreJob} job */
  function percent(job) {
    const { groups_done, groups_total } = job.progress
    return groups_total > 0 ? Math.round((groups_done / groups_total) * 100) : 0
  }

  /** @type {Record<string, string>} */
  const KIND_LABELS = {
    history: 'Watch',
    rating: 'Rating',
    watchlist: 'Watchlist',
    favorite: 'Favorite',
    copy: 'Copy',
    dropped: 'Dropped',
    list: 'List',
    title: 'Title',
  }

  /**
   * What a skip row names: the movie or show (its title when the catalog
   * holds it), then for a season or episode entry the season, then the
   * episode. Links go by TMDB id, which every page accepts whether or not the
   * item is tracked — except when TMDB itself has no such item, where the
   * page would only say so.
   * @param {RestoreSkip} s
   */
  function skipTarget(s) {
    const linkable = s.reason !== 'movie_not_found' && s.reason !== 'show_not_found'
    if (s.type === 'movie') {
      return {
        name: s.title ?? `Movie ${s.tmdb_id ?? '?'}`,
        href: linkable && s.tmdb_id != null ? `/video/movie-details?tmdb_id=${s.tmdb_id}` : null,
        season: null,
        episode: null,
      }
    }
    // A season or episode entry's own tmdb_id is not the show's.
    const showId = s.type === 'show' ? (s.tmdb_id ?? s.show_tmdb_id) : s.show_tmdb_id
    const inSeason = (s.type === 'season' || s.type === 'episode') && s.season != null
    return {
      name:
        s.title ??
        (showId != null ? `Show ${showId}` : s.type === 'list' ? 'A list' : s.type || 'Unknown'),
      href: linkable && showId != null ? `/video/show-details?tmdb_id=${showId}` : null,
      season: inSeason
        ? {
            label: s.season === 0 ? 'Specials' : `Season ${s.season}`,
            href:
              linkable && showId != null
                ? `/video/season-details?tmdb_id=${showId}&season=${s.season}`
                : null,
          }
        : null,
      episode: s.type === 'episode' && s.episode != null ? `Episode ${s.episode}` : null,
    }
  }

  /**
   * The finished-job counters, in display order. `tone` picks the number's
   * colour: what landed is green, what was skipped is red — only when there
   * is something to colour, a zero of either stays plain.
   * @param {RestoreJob} job
   */
  function counters(job) {
    const r = job.report
    return [
      { label: 'Watches added', value: r.history_inserted, tone: 'ok' },
      { label: 'Ratings set', value: r.ratings_upserted, tone: 'ok' },
      { label: 'Watchlist entries added', value: r.watchlist_inserted, tone: 'ok' },
      { label: 'Favorites added', value: r.favorites_inserted, tone: 'ok' },
      // A Ticket Box dump carries neither, so its report never shows them;
      // a Trakt export carries the drops and no copies.
      ...(job.kind === 'sofalog_backup'
        ? [
            { label: 'Copies added', value: r.copies_inserted, tone: 'ok' },
            // Your own lists (D-048) travel in a sofalog backup only.
            { label: 'Lists restored', value: r.lists_upserted ?? 0, tone: 'ok' },
            { label: 'List entries added', value: r.list_items_inserted ?? 0, tone: 'ok' },
          ]
        : []),
      ...(job.kind !== 'ticket_box'
        ? [{ label: 'Shows dropped', value: r.shows_dropped, tone: 'ok' }]
        : []),
      { label: 'Skipped', value: r.skipped_total, tone: 'err' },
      {
        label: 'Movies added to the library',
        value: r.movies_materialised,
        sub: `of ${r.movies_total} in the file`,
        tone: 'ok',
      },
      {
        label: 'Shows added to the library',
        value: r.shows_materialised,
        sub: `of ${r.shows_total} in the file`,
        tone: 'ok',
      },
    ]
  }
</script>

<section>
  <div class="page-head">
    <h1>{src.title}</h1>
  </div>

  {#if view.state === 'probing'}
    <div class="skeleton" aria-hidden="true"></div>
  {:else if view.state === 'error'}
    <p class="status error">Could not reach the server.</p>
    <button type="button" class="ghost" onclick={probe}>Retry</button>
  {:else if view.state === 'pick' || view.state === 'reading' || view.state === 'ready' || view.state === 'starting'}
    <!-- The TMDB mark's own paint server: every page that draws the mark owns
         its gradient id, so two live <defs> never collide. -->
    <svg width="0" height="0" class="svg-defs" aria-hidden="true">
      <defs>
        <linearGradient id="tmdb-grad-restore" x1="0" y1="0" x2="1" y2="0">
          <stop offset="0" stop-color="#90cea1" />
          <stop offset="1" stop-color="#01b4e4" />
        </linearGradient>
      </defs>
    </svg>

    <div class="about">
      {#if source === 'sofalog'}
        <div class="panel story">
          <div class="marks" aria-hidden="true">
            <span class="disc"><img class="sofa" src="./icons/logo-mark.svg" alt="" /></span>
          </div>
          <h2>Your sofalog backup</h2>
          <p>
            A backup file made by sofalog — downloaded from Backup &amp; restore here, or created in
            the Android app. A file from either one restores on the other.
          </p>
        </div>

        <div class="panel">
          <h3>What gets restored</h3>
          <p>
            Watch history, ratings, watchlist, favorites, dropped shows and owned copies. Every
            movie and show in the file is made to match it — including removing what the file
            doesn't have for that title. Movies and shows that aren't in the file are not touched.
          </p>
        </div>
      {:else if source === 'trakt'}
        <div class="panel story">
          <div class="marks" aria-hidden="true">
            <span class="disc"><img src="./icons/trakt.svg" alt="" /></span>
            <span class="arrow">›</span>
            <span class="disc"><img class="sofa" src="./icons/logo-mark.svg" alt="" /></span>
          </div>
          <h2>From Trakt to Sofalog</h2>
          <p>
            Trakt lets you download everything it holds about your account as one zip file. sofalog
            reads that file and rebuilds your watch history, ratings, watchlist and favorites from
            it. sofalog never connects to Trakt and never asks for your Trakt password — the file is
            all it reads.
          </p>
        </div>

        <div class="panel">
          <h3>How to restore your Trakt account</h3>
          <ol class="steps">
            <li>
              <span>
                <strong>Open your data page on Trakt.</strong> Sign in on trakt.tv and go to
                Settings → Data:
                <a href={TRAKT_DATA_URL} target="_blank" rel="noreferrer noopener">
                  trakt.tv/settings/data
                </a>.
              </span>
            </li>
            <li>
              <span>
                <strong>Export your data.</strong> Ask Trakt for an export and wait until it is ready.
              </span>
            </li>
            <li>
              <span>
                <strong>Download the zip file.</strong> Keep it as it is — do not unzip it.
              </span>
            </li>
            <li>
              <span>
                <strong>Choose the file below.</strong> sofalog shows what it found in it. Nothing changes
                yet.
              </span>
            </li>
            <li>
              <span>
                <strong>Pick how to restore.</strong> Only the movies and shows that are in Trakt, or
                replace your whole sofalog library with the export.
              </span>
            </li>
            <li>
              <span>
                <strong>Start the restore.</strong> Each movie and show is fetched from TMDB, so a large
                account takes several minutes. You can leave this page and come back to it.
              </span>
            </li>
            <li>
              <span>
                <strong>Read the report.</strong> It counts what was added and lists everything that was
                skipped, with the reason.
              </span>
            </li>
          </ol>
        </div>

        <div class="panel">
          <h3>What gets imported</h3>
          <p>
            Your watch history with every rewatch and its date, your ratings of movies, shows and
            episodes, your watchlist and your favorites. A show you hid from your progress on Trakt
            becomes a dropped show here, if you had started it.
          </p>
          <h3 class="second">What stays behind</h3>
          <p>
            Season ratings, seasons and episodes on the watchlist, your personal lists, comments,
            notes, your collection and playback progress — sofalog has no place for them. Entries
            Trakt holds without a TMDB id cannot be matched and are listed in the report.
          </p>
        </div>
      {:else}
        <div class="panel story">
          <div class="marks" aria-hidden="true">
            <span class="disc"><img src="./icons/ticket-box.svg" alt="" /></span>
            <span class="arrow">›</span>
            <span class="disc"><img class="sofa" src="./icons/logo-mark.svg" alt="" /></span>
          </div>
          <h2>From Ticket Box to Sofalog</h2>
          <p>
            Ticket Box was where this started: the first app I built to keep track of what I watch.
            I have since moved on to Sofalog, and this is the app I work on now. If you used Ticket
            Box, you do not have to start over — export a backup there and bring your watch history,
            ratings, watchlist and favorites with you.
          </p>
        </div>

        <a class="panel link" href={TICKET_BOX_URL} target="_blank" rel="noreferrer noopener">
          <svg class="github" viewBox="0 0 24 24" aria-hidden="true">
            <path d={GITHUB_PATH} />
          </svg>
          <span class="text">
            <span class="title">Ticket Box on GitHub</span>
            <span class="blurb">The source code of the app this backup comes from.</span>
          </span>
          <span class="chevron" aria-hidden="true">›</span>
        </a>

        <div class="panel">
          <h3>What gets imported</h3>
          <p>
            Watch history, ratings, watchlist and favorites from the file are imported into your
            library. For every movie or show that has watches in the file, your existing sofalog
            watches for it are replaced by the file's. Ratings, watchlist entries and favorites are
            added or updated. Nothing else is touched.
          </p>
        </div>
      {/if}

      <div class="panel provider">
        <svg class="tmdb" viewBox="0 0 24 24" role="img" aria-label="TMDB">
          <path d={TMDB_PATH} fill="url(#tmdb-grad-restore)" />
        </svg>
        <div>
          <h3>Titles come from TMDB</h3>
          <p>
            The {src.noun} names movies and shows by their TMDB id and holds nothing else about them.
            For each one not yet in your library, sofalog asks The Movie Database for its details, seasons,
            episodes and artwork, and stores them here — so a large file takes a while. Your watch history
            is never sent to TMDB.
          </p>
          <a class="more" href="/settings/data-sources" use:route>About TMDB and your data</a>
        </div>
      </div>
    </div>

    {#if view.state === 'pick'}
      <!-- The input is visually hidden but still in the tab order; the label
           is what looks like the button. -->
      <label class="file-button">
        <input type="file" accept={src.accept} class="sr-only" onchange={onPick} />
        {src.pick}
      </label>
      {#if view.notice}
        <p class="status error" role="alert">{view.notice}</p>
      {/if}
    {:else if view.state === 'reading'}
      <p class="status reading" role="status">{src.reading}</p>
    {:else}
      {@const danger = src.modes && view.mode === 'overwrite'}
      <div class="file-card">
        <dl>
          <div>
            <dt>File</dt>
            <dd class="file-name">{view.fileName}</dd>
          </div>
          {#each view.loaded.rows as row (row.label)}
            <div>
              <dt>{row.label}</dt>
              <dd>{row.value}</dd>
            </div>
          {/each}
        </dl>

        {#if view.loaded.skipped > 0}
          <p class="skip-note">
            {view.loaded.skipped}
            {view.loaded.skipped === 1 ? 'entry' : 'entries'} in this {src.noun} cannot be imported. The
            report after the restore lists each one and why.
          </p>
        {/if}

        {#if src.modes}
          <fieldset class="modes" disabled={view.state === 'starting'}>
            <legend>What should happen to the rest of your library?</legend>
            {#each MODES as m (m.value)}
              <label class="mode" class:selected={view.mode === m.value} class:danger={m.danger}>
                <input
                  type="radio"
                  name="restore-mode"
                  value={m.value}
                  checked={view.mode === m.value}
                  onchange={() => setMode(m.value)}
                />
                <span class="mode-text">
                  <span class="mode-title">{m.title}</span>
                  <span class="mode-blurb">{m.blurb}</span>
                </span>
              </label>
            {/each}
          </fieldset>
          {#if danger}
            <p class="warn">
              This cannot be undone.
              <a href={backupDownloadUrl()} download>Download a backup first</a>
            </p>
          {/if}
        {/if}

        <div class="actions">
          {#if view.state === 'starting'}
            <button type="button" class="cta" disabled>Starting…</button>
          {:else if view.confirming}
            <span class="confirm-text">{src.confirm(view.mode)}</span>
            <button type="button" class="cta" class:danger onclick={submit}>
              {src.yes(view.mode)}
            </button>
            <button type="button" class="ghost" onclick={() => setConfirming(false)}>
              Cancel
            </button>
          {:else}
            <button type="button" class="cta" onclick={() => setConfirming(true)}>{src.go}</button>
            <button type="button" class="ghost" onclick={pickAnother}>Pick a different file</button>
          {/if}
        </div>

        {#if view.state === 'ready' && view.notice}
          <p class="status error" role="alert">
            {view.notice}
            {#if view.conflict === 'running'}
              <button type="button" class="ghost inline" onclick={showProgress}>
                Show its progress
              </button>
            {:else if view.conflict === 'elsewhere'}
              Its progress is under
              <a href="/settings/restore" use:route>Backup &amp; restore</a>
              or on the
              <a href="/settings/tmdb" use:route>TMDB account</a> page.
            {/if}
          </p>
        {/if}
      </div>
    {/if}
  {:else if view.job.state === 'running'}
    {@const job = view.job}
    {@const pct = percent(job)}
    <div class="job">
      <p class="live" aria-live="polite">{progressLine(job)}</p>
      <div
        class="bar"
        role="progressbar"
        aria-valuemin="0"
        aria-valuemax={job.progress.groups_total}
        aria-valuenow={job.progress.groups_done}
        aria-label="Import progress"
      >
        <div class="fill" style="width: {pct}%"></div>
      </div>
      <p class="bar-caption">
        {job.progress.groups_done} of {job.progress.groups_total} movies and shows · {pct}%
      </p>

      {#if view.lost}
        <p class="status error">Connection lost, retrying…</p>
      {/if}

      <dl class="counters live-counters">
        {#each counters(job) as c (c.label)}
          <div>
            <dt>{c.label}</dt>
            <dd>{c.value}</dd>
          </div>
        {/each}
        <div>
          <dt>Existing watches replaced</dt>
          <dd>{job.report.history_replaced}</dd>
        </div>
      </dl>
    </div>
  {:else}
    {@const job = view.job}
    {@const skipped = job.report.skipped ?? []}
    <div class="job">
      {#if job.state === 'failed'}
        <h2 class="outcome failed">Import failed</h2>
        {#if job.error}
          <p class="status error">{job.error.message}</p>
        {/if}
      {:else}
        <h2 class="outcome">Import finished</h2>
      {/if}

      {#if job.finished_at}
        <p class="finished-at">Finished {formatExportedAt(job.finished_at)}</p>
      {/if}

      <dl class="counters">
        {#each counters(job) as c (c.label)}
          <div>
            <dt>{c.label}</dt>
            <dd
              class:ok={c.tone === 'ok' && c.value > 0}
              class:err={c.tone === 'err' && c.value > 0}
            >
              {c.value}
              {#if c.sub}<span class="sub">{c.sub}</span>{/if}
            </dd>
          </div>
        {/each}
      </dl>

      <p class="replaced">
        Replaced {job.report.history_replaced} existing
        {job.report.history_replaced === 1 ? 'watch' : 'watches'}
      </p>

      <h3>Skipped</h3>
      {#if job.report.skipped_total === 0}
        <p class="nothing">Nothing was skipped.</p>
      {:else}
        <div class="table-wrap">
          <table>
            <thead>
              <tr>
                <th scope="col">Kind</th>
                <th scope="col">Item</th>
                <th scope="col">Reason</th>
              </tr>
            </thead>
            <tbody>
              {#each skipped as s, i (i)}
                {@const target = skipTarget(s)}
                {@const why = skipReasonExplanation(s)}
                <tr>
                  <td data-label="Kind">{KIND_LABELS[s.kind] ?? s.kind}</td>
                  <td data-label="Item" class="item">
                    {#if target.href}
                      <a href={target.href} use:route>{target.name}</a>
                    {:else}
                      {target.name}
                    {/if}
                    {#if target.season}
                      <span class="sep" aria-hidden="true">·</span>
                      {#if target.season.href}
                        <a href={target.season.href} use:route>{target.season.label}</a>
                      {:else}
                        {target.season.label}
                      {/if}
                    {/if}
                    {#if target.episode}
                      <span class="sep" aria-hidden="true">·</span>
                      {target.episode}
                    {/if}
                  </td>
                  <td data-label="Reason">
                    {skipReasonLabel(s.reason)}
                    {#if why}<span class="why">{why}</span>{/if}
                  </td>
                </tr>
              {/each}
            </tbody>
            {#if job.report.skipped_total > skipped.length}
              <tfoot>
                <tr>
                  <td colspan="3">and {job.report.skipped_total - skipped.length} more</td>
                </tr>
              </tfoot>
            {/if}
          </table>
        </div>
      {/if}

      <div class="actions">
        <button type="button" class="cta" onclick={pickAnother}>Import another file</button>
      </div>
    </div>
  {/if}
</section>

<style>
  .page-head {
    margin-bottom: 1rem;
  }

  /* The explanation before the file is picked: four stacked panels, the
     settings cards' own surface. */
  .about {
    display: flex;
    flex-direction: column;
    gap: 0.6rem;
    max-width: 44rem;
    margin-bottom: 1.25rem;
  }

  .svg-defs {
    position: absolute;
  }

  .panel {
    padding: 1rem 1.1rem;
    background: var(--surface);
    border: 1px solid var(--border);
    border-radius: var(--radius-md);
  }

  .panel h2,
  .panel h3 {
    margin: 0 0 0.35rem;
    color: var(--text);
    font-size: 0.95rem;
    font-weight: 600;
    text-transform: none;
    letter-spacing: normal;
  }

  .panel p {
    margin: 0;
    color: var(--text-dim);
    font-size: 0.9rem;
    line-height: 1.5;
  }

  .story {
    padding: 1.4rem 1.1rem 1.2rem;
    text-align: center;
  }

  .story h2 {
    margin-bottom: 0.5rem;
    font-size: 1.1rem;
  }

  .story p {
    max-width: 36rem;
    margin: 0 auto;
    color: var(--text);
  }

  .marks {
    display: flex;
    align-items: center;
    justify-content: center;
    gap: 0.9rem;
    margin-bottom: 0.9rem;
  }

  .disc {
    display: grid;
    place-items: center;
    width: 3.5rem;
    height: 3.5rem;
    border-radius: 50%;
    background: var(--accent-tint);
  }

  .disc img {
    width: 2.4rem;
    height: 2.4rem;
  }

  /* The sofa mark carries more empty space around its shape than the ticket. */
  .disc img.sofa {
    width: 2.9rem;
    height: 2.9rem;
  }

  .arrow,
  .chevron {
    color: var(--text-dim);
    font-size: 1.5rem;
    line-height: 1;
  }

  a.link {
    display: flex;
    align-items: center;
    gap: 0.9rem;
    text-decoration: none;
    transition:
      border-color var(--ease-lift),
      transform var(--ease-lift);
  }

  a.link:hover {
    border-color: var(--accent);
    transform: translateY(-1px);
  }

  .github {
    width: 2.5rem;
    height: 2.5rem;
    flex-shrink: 0;
    fill: var(--text);
  }

  .text {
    display: flex;
    flex-direction: column;
    gap: 0.2rem;
    flex: 1;
    min-width: 0;
  }

  .title {
    color: var(--text);
    font-weight: 600;
  }

  .blurb {
    color: var(--text-dim);
    font-size: 0.85rem;
    line-height: 1.4;
  }

  .provider {
    display: flex;
    align-items: flex-start;
    gap: 1rem;
  }

  .tmdb {
    width: 2.5rem;
    height: 2.5rem;
    flex-shrink: 0;
  }

  .more {
    display: inline-block;
    margin-top: 0.6rem;
    color: var(--accent-soft);
    font-size: 0.9rem;
    font-weight: 600;
  }

  .skeleton {
    max-width: 44rem;
    height: 6rem;
    background: var(--surface);
    border-radius: var(--radius-md);
    animation: skeleton-pulse 1.4s ease-in-out infinite;
  }

  .status {
    margin: 0.75rem 0 0;
    font-size: 0.9rem;
    line-height: 1.4;
  }

  .status.error {
    color: var(--err);
  }

  .status.error a {
    color: var(--text);
    font-weight: 600;
  }

  .status.reading {
    color: var(--text-dim);
  }

  /* The Trakt restore's steps: the list's own counter, drawn as a disc so the
     numbers line up with the text beside them whatever its length. */
  .steps {
    display: flex;
    flex-direction: column;
    gap: 0.7rem;
    margin: 0.75rem 0 0;
    padding: 0;
    list-style: none;
    counter-reset: step;
  }

  .steps li {
    display: flex;
    align-items: flex-start;
    gap: 0.75rem;
    color: var(--text-dim);
    font-size: 0.9rem;
    line-height: 1.5;
    counter-increment: step;
  }

  .steps li::before {
    content: counter(step);
    display: grid;
    place-items: center;
    flex-shrink: 0;
    width: 1.5rem;
    height: 1.5rem;
    border-radius: 50%;
    background: var(--accent-tint);
    color: var(--accent-soft);
    font-size: 0.8rem;
    font-weight: 600;
    font-variant-numeric: tabular-nums;
  }

  .steps strong {
    color: var(--text);
    font-weight: 600;
  }

  .steps a {
    color: var(--accent-soft);
    overflow-wrap: anywhere;
  }

  .panel h3.second {
    margin-top: 0.9rem;
  }

  .skip-note {
    margin: 1rem 0 0;
    color: var(--text-dim);
    font-size: 0.85rem;
    line-height: 1.45;
  }

  /* The Trakt restore's one question: two radio cards, the destructive one
     painted as such only once it is the answer. */
  .modes {
    display: flex;
    flex-direction: column;
    gap: 0.5rem;
    min-width: 0;
    margin: 1.25rem 0 0;
    padding: 0;
    border: none;
  }

  .modes legend {
    margin-bottom: 0.6rem;
    padding: 0;
    color: var(--text);
    font-size: 0.9rem;
    font-weight: 600;
  }

  .mode {
    display: flex;
    align-items: flex-start;
    gap: 0.7rem;
    padding: 0.75rem 0.85rem;
    background: var(--bg);
    border: 1px solid var(--border);
    border-radius: var(--radius-md);
    cursor: pointer;
    transition:
      background var(--ease-lift),
      border-color var(--ease-lift);
  }

  .mode:hover {
    border-color: var(--accent);
  }

  .mode.selected {
    background: var(--accent-tint);
    border-color: var(--accent);
  }

  .mode.danger:hover {
    border-color: var(--err);
  }

  .mode.danger.selected {
    background: var(--err-tint);
    border-color: var(--err);
  }

  .mode input {
    flex-shrink: 0;
    margin: 0.25rem 0 0;
    accent-color: var(--accent);
  }

  .mode.danger input {
    accent-color: var(--err);
  }

  .modes:disabled .mode {
    opacity: 0.6;
    cursor: default;
  }

  .mode-text {
    display: flex;
    flex-direction: column;
    gap: 0.2rem;
    min-width: 0;
  }

  .mode-title {
    color: var(--text);
    font-size: 0.95rem;
    font-weight: 600;
  }

  .mode-blurb {
    color: var(--text-dim);
    font-size: 0.85rem;
    line-height: 1.45;
  }

  .warn {
    margin: 0.6rem 0 0;
    color: var(--err);
    font-size: 0.85rem;
    line-height: 1.45;
  }

  .warn a {
    color: var(--text);
    font-weight: 600;
  }

  /* Present to keyboard and screen reader, absent on screen. The label wrapping
     it is the visible control, so :focus-within paints the ring there. */
  .sr-only {
    position: absolute;
    width: 1px;
    height: 1px;
    overflow: hidden;
    clip-path: inset(50%);
    white-space: nowrap;
  }

  .file-button,
  button {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    gap: 0.5rem;
    padding: 0.55rem 1rem;
    border: none;
    border-radius: var(--radius-md);
    font-size: 0.95rem;
    font-weight: 600;
    cursor: pointer;
    transition:
      background var(--ease-lift),
      border-color var(--ease-lift);
  }

  .file-button {
    position: relative;
    background: var(--surface);
    border: 1px solid var(--border);
    color: var(--text);
  }

  .file-button:hover,
  .file-button:focus-within {
    border-color: var(--accent);
  }

  .file-button:focus-within {
    outline: 2px solid var(--accent);
    outline-offset: 2px;
  }

  button.cta {
    background: var(--cta);
    color: #fff;
  }

  button.cta:hover:not(:disabled) {
    background: var(--cta-strong);
  }

  button.cta.danger,
  button.cta.danger:hover:not(:disabled) {
    background: var(--err);
  }

  button:disabled {
    opacity: 0.6;
    cursor: default;
  }

  button.ghost {
    padding: 0.5rem 0.8rem;
    background: none;
    border: 1px solid var(--border);
    color: var(--text-dim);
    font-size: 0.85rem;
    font-weight: 500;
  }

  button.ghost:hover:not(:disabled) {
    background: rgb(255 255 255 / 0.05);
    color: var(--text);
  }

  button.ghost.inline {
    margin-left: 0.5rem;
    padding: 0.2rem 0.55rem;
    font-size: 0.8rem;
  }

  .file-card,
  .job {
    max-width: 44rem;
    padding: 1rem 1.1rem;
    background: var(--surface);
    border: 1px solid var(--border);
    border-radius: var(--radius-md);
  }

  dl {
    margin: 0;
  }

  .file-card dl {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(8rem, 1fr));
    gap: 0.75rem 1rem;
  }

  .file-card dl > div:first-child {
    grid-column: 1 / -1;
  }

  dt {
    color: var(--text-dim);
    font-size: 0.7rem;
    font-weight: 600;
    text-transform: uppercase;
    letter-spacing: 0.08em;
  }

  dd {
    margin: 0.1rem 0 0;
    font-variant-numeric: tabular-nums;
  }

  .file-name {
    overflow-wrap: anywhere;
  }

  .actions {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 0.5rem;
    margin-top: 1.25rem;
  }

  .confirm-text {
    flex-basis: 100%;
    color: var(--text);
    font-size: 0.9rem;
  }

  .live {
    margin: 0 0 0.75rem;
    font-weight: 600;
    overflow-wrap: anywhere;
  }

  .bar {
    height: 0.6rem;
    background: var(--bg);
    border: 1px solid var(--border);
    border-radius: 999px;
    overflow: hidden;
  }

  .fill {
    height: 100%;
    background: var(--accent);
    border-radius: inherit;
    transition: width 0.4s ease;
  }

  .bar-caption {
    margin: 0.4rem 0 0;
    color: var(--text-dim);
    font-size: 0.85rem;
    font-variant-numeric: tabular-nums;
  }

  .counters {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(11rem, 1fr));
    gap: 0.9rem 1rem;
    margin-top: 1.25rem;
  }

  .counters dd {
    font-size: 1.35rem;
    font-weight: 600;
    line-height: 1.2;
  }

  .live-counters dd {
    font-size: 1.1rem;
  }

  .counters dd.ok {
    color: var(--ok);
  }

  .counters dd.err {
    color: var(--err);
  }

  .sub {
    display: block;
    color: var(--text-dim);
    font-size: 0.75rem;
    font-weight: 400;
  }

  .outcome {
    margin: 0;
    font-size: 1.15rem;
  }

  .outcome.failed {
    color: var(--err);
  }

  .finished-at {
    margin: 0.25rem 0 0;
    color: var(--text-dim);
    font-size: 0.85rem;
  }

  .replaced {
    margin: 1rem 0 0;
    color: var(--text-dim);
    font-size: 0.9rem;
  }

  h3 {
    margin: 1.25rem 0 0.5rem;
    color: var(--text-dim);
    font-size: 0.7rem;
    font-weight: 600;
    text-transform: uppercase;
    letter-spacing: 0.08em;
  }

  .nothing {
    margin: 0;
    color: var(--text-dim);
    font-size: 0.9rem;
  }

  .table-wrap {
    overflow-x: auto;
  }

  table {
    width: 100%;
    border-collapse: collapse;
    font-size: 0.85rem;
  }

  th,
  td {
    padding: 0.4rem 0.6rem 0.4rem 0;
    text-align: left;
    vertical-align: top;
    border-bottom: 1px solid var(--border);
  }

  th {
    color: var(--text-dim);
    font-size: 0.7rem;
    font-weight: 600;
    text-transform: uppercase;
    letter-spacing: 0.08em;
  }

  .item a {
    color: var(--accent-soft);
  }

  .sep {
    margin: 0 0.25rem;
    color: var(--text-dim);
  }

  .why {
    display: block;
    margin-top: 0.15rem;
    color: var(--text-dim);
    font-size: 0.8rem;
  }

  tfoot td {
    border-bottom: none;
    color: var(--text-dim);
    font-style: italic;
  }

  /* Phone: each row stacks into a labelled card, the header row goes away. */
  @media (max-width: 599px) {
    thead {
      display: none;
    }

    tr,
    td {
      display: block;
    }

    tr {
      padding: 0.5rem 0;
      border-bottom: 1px solid var(--border);
    }

    td {
      padding: 0.15rem 0;
      border-bottom: none;
    }

    /* Under the value, not under the row's label column. */
    .why {
      padding-left: 4.5rem;
    }

    tbody td::before {
      content: attr(data-label);
      display: inline-block;
      width: 4.5rem;
      color: var(--text-dim);
      font-size: 0.7rem;
      font-weight: 600;
      text-transform: uppercase;
      letter-spacing: 0.08em;
    }

    .actions > button,
    .file-button {
      width: 100%;
    }
  }

  @media (hover: none) {
    a.link:hover {
      transform: none;
    }

    .file-button,
    button {
      min-height: 2.75rem;
    }

    button.ghost.inline {
      min-height: 2.75rem;
      margin-left: 0;
      margin-top: 0.5rem;
      display: flex;
    }
  }
</style>
