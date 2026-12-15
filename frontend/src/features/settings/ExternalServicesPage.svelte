<script>
  import { route } from '@mateothegreat/svelte5-router'
  import { IMDB_PATH, JELLYFIN_PATH, TMDB_PATH } from '../../lib/brandMarks.js'
  import { getIMDbStatus, getJellyfinStatus, getTMDBLink } from './api.js'

  /** @typedef {import('./api.js').TMDBLinkStatus} TMDBLinkStatus */
  /** @typedef {import('./api.js').IMDbStatus} IMDbStatus */
  /** @typedef {import('./api.js').JellyfinStatus} JellyfinStatus */

  // Settings → External services: the outside services sofalog can use beyond
  // its own data sources — the Android app's screen of the same name. The TMDB
  // account is the user's own to link, so its card opens its page. The Jellyfin
  // scan (D-033) is the household's server, configured by the administrator,
  // but its page has a "Scan now" anyone may press, so its card opens it too.
  // IMDb scores have nothing to press: the OMDb key is server-wide config
  // (D-042), so that card only says whether they are on and how the
  // administrator turns them on.

  /**
   * Each half loads on its own so one failing does not blank the other.
   * @type {{ state: 'loading' } | { state: 'ready', value: TMDBLinkStatus } | { state: 'error' }}
   */
  let tmdb = $state({ state: 'loading' })
  /** @type {{ state: 'loading' } | { state: 'ready', value: IMDbStatus } | { state: 'error' }} */
  let imdb = $state({ state: 'loading' })
  /** @type {{ state: 'loading' } | { state: 'ready', value: JellyfinStatus } | { state: 'error' }} */
  let jellyfin = $state({ state: 'loading' })

  $effect(() => {
    getTMDBLink().then(
      (value) => (tmdb = { state: 'ready', value }),
      () => (tmdb = { state: 'error' }),
    )
    getJellyfinStatus().then(
      (value) => (jellyfin = { state: 'ready', value }),
      () => (jellyfin = { state: 'error' }),
    )
    getIMDbStatus().then(
      (value) => (imdb = { state: 'ready', value }),
      () => (imdb = { state: 'error' }),
    )
  })

  /** @type {{ text: string, tone: 'ok' | 'off' | 'warn' } | null} */
  const tmdbBadge = $derived.by(() => {
    if (tmdb.state !== 'ready') return null
    const s = tmdb.value
    if (!s.configured) return { text: 'Not available on this server', tone: 'off' }
    if (s.broken) return { text: 'Link again needed', tone: 'warn' }
    if (s.linked) return { text: s.username ? `Linked as @${s.username}` : 'Linked', tone: 'ok' }
    return { text: 'Not linked', tone: 'off' }
  })

  /** @type {{ text: string, tone: 'ok' | 'off' | 'warn' } | null} */
  const jellyfinBadge = $derived.by(() => {
    if (jellyfin.state !== 'ready') return null
    const s = jellyfin.value
    if (!s.configured) return { text: 'Not configured', tone: 'off' }
    if (s.last?.error) return { text: 'Last scan failed', tone: 'warn' }
    if (s.server_name) return { text: `Connected to ${s.server_name}`, tone: 'ok' }
    return { text: 'Configured', tone: 'ok' }
  })
</script>

<section>
  <div class="page-head">
    <h1>External services</h1>
  </div>

  <p class="intro">
    Optional services sofalog can use beside its own data. Sofalog works without them. What each one
    is sent is on <a href="/settings/data-sources" use:route>Data Sources</a>.
  </p>

  <!-- The mark's own paint server; an id of its own so it never collides with
       Data Sources' or the details page's live <defs>. -->
  <svg width="0" height="0" class="svg-defs" aria-hidden="true">
    <defs>
      <linearGradient id="tmdb-grad-external" x1="0" y1="0" x2="1" y2="0">
        <stop offset="0" stop-color="#90cea1" />
        <stop offset="1" stop-color="#01b4e4" />
      </linearGradient>
      <linearGradient id="jellyfin-grad-external" x1="0" y1="0" x2="1" y2="1">
        <stop offset="0" stop-color="#aa5cc3" />
        <stop offset="1" stop-color="#00a4dc" />
      </linearGradient>
    </defs>
  </svg>

  <ul class="services">
    <li>
      <a class="card link" href="/settings/tmdb" use:route>
        <svg class="mark" viewBox="0 0 24 24" aria-hidden="true">
          <path d={TMDB_PATH} fill="url(#tmdb-grad-external)" />
        </svg>
        <span class="body">
          <span class="title">TMDB account</span>
          <span class="blurb">
            Link your own TMDB account: import what it holds once, and keep your ratings, watchlist
            and favorites in sync.
          </span>
          {#if tmdbBadge}
            <span class="badge {tmdbBadge.tone}">{tmdbBadge.text}</span>
          {:else if tmdb.state === 'error'}
            <span class="badge off">Status unavailable</span>
          {/if}
        </span>
      </a>
    </li>

    <li>
      <a class="card link" href="/settings/jellyfin" use:route>
        <svg class="mark" viewBox="0 0 24 24" aria-hidden="true">
          <path d={JELLYFIN_PATH} fill="url(#jellyfin-grad-external)" />
        </svg>
        <span class="body">
          <span class="title">Jellyfin</span>
          <span class="blurb">
            Mark what is on the household's Jellyfin server, and scan it now. Set up for the whole
            server by its administrator.
          </span>
          {#if jellyfinBadge}
            <span class="badge {jellyfinBadge.tone}">{jellyfinBadge.text}</span>
          {:else if jellyfin.state === 'error'}
            <span class="badge off">Status unavailable</span>
          {/if}
        </span>
      </a>
    </li>

    <li>
      <div class="card">
        <svg class="mark imdb" viewBox="0 0 24 24" aria-hidden="true">
          <path d={IMDB_PATH} fill="currentColor" />
        </svg>
        <div class="body">
          <h2 class="title">IMDb ratings</h2>
          <span class="blurb">
            IMDb scores beside TMDB's on movie, show and episode pages, fetched through the OMDb
            API.
          </span>
          {#if imdb.state === 'ready'}
            {#if imdb.value.enabled}
              <span class="badge ok">Active on this server</span>
            {:else}
              <span class="badge off">Not active on this server</span>
            {/if}
          {:else if imdb.state === 'error'}
            <span class="badge off">Status unavailable</span>
          {/if}

          <h3>Why there is nothing to set up here</h3>
          <p>
            IMDb ratings are set up for the whole server, not per account: one OMDb key serves
            everyone, and every score fetched is kept for everyone. Only the server's administrator
            can turn them on or off, and the key never leaves the server.
          </p>

          <h3>How to turn them on</h3>
          <ol>
            <li>
              Get a free API key at
              <a
                href="https://www.omdbapi.com/apikey.aspx"
                target="_blank"
                rel="noreferrer noopener"
              >
                omdbapi.com
              </a> — it allows 1,000 requests a day for the whole server.
            </li>
            <li>
              Set <code>OMDB_API_KEY</code> to that key in the server's environment (or its
              <code>.env</code> file).
            </li>
            <li>Restart the server. This card then reads &ldquo;Active on this server&rdquo;.</li>
          </ol>
        </div>
      </div>
    </li>
  </ul>
</section>

<style>
  .page-head {
    margin-bottom: 1rem;
  }

  .intro {
    margin: 0 0 1rem;
    max-width: 44rem;
    color: var(--text-dim);
    line-height: 1.5;
  }

  .intro a,
  .body a {
    color: var(--accent-soft);
  }

  .svg-defs {
    position: absolute;
  }

  .services {
    display: flex;
    flex-direction: column;
    gap: 0.5rem;
    max-width: 44rem;
    margin: 0;
    padding: 0;
    list-style: none;
  }

  .card {
    display: flex;
    align-items: flex-start;
    gap: 0.9rem;
    padding: 0.9rem 1rem;
    background: var(--surface);
    border: 1px solid var(--border);
    border-radius: var(--radius-md);
  }

  .card.link {
    text-decoration: none;
    transition:
      border-color var(--ease-lift),
      transform var(--ease-lift);
  }

  .card.link:hover {
    border-color: var(--accent);
    transform: translateY(-1px);
  }

  .mark {
    flex: none;
    width: 2.5rem;
    height: 2.5rem;
  }

  /* IMDb's brand yellow, as the details pages draw it beside a score. */
  .mark.imdb {
    color: #f5c518;
  }

  .body {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: 0.2rem;
    min-width: 0;
  }

  .title {
    margin: 0;
    color: var(--text);
    font-size: 1rem;
    font-weight: 600;
  }

  .blurb {
    color: var(--text-dim);
    font-size: 0.85rem;
    line-height: 1.4;
  }

  .badge {
    margin-top: 0.35rem;
    padding: 0.15rem 0.55rem;
    border-radius: 999px;
    font-size: 0.75rem;
    font-weight: 600;
  }

  .badge.ok {
    background: rgb(111 208 140 / 0.14);
    color: var(--ok);
  }

  .badge.off {
    background: rgb(255 255 255 / 0.06);
    color: var(--text-dim);
  }

  .badge.warn {
    background: var(--warn-tint);
    color: var(--warn);
  }

  h3 {
    margin: 1rem 0 0.3rem;
    color: var(--text-dim);
    font-size: 0.7rem;
    font-weight: 600;
    text-transform: uppercase;
    letter-spacing: 0.08em;
  }

  p,
  ol {
    margin: 0;
    font-size: 0.9rem;
    line-height: 1.45;
  }

  ol {
    padding-left: 1.1rem;
    display: flex;
    flex-direction: column;
    gap: 0.3rem;
  }

  code {
    font-size: 0.85em;
  }
</style>
