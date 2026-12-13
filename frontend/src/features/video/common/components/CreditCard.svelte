<script>
  // One card for a FOREIGN title marked against the library: the person
  // page's filmography (D-027) and the trending / popular lists (D-034) —
  // the app's poster card, the Watchlist and Upcoming cards' shell, for a
  // title that may or may not have a local row. The library marks are the
  // whole reason it is not a SimilarRow card: a title the catalog holds links
  // by its local id and wears the Android search card's mark tabs — one per
  // state that holds, same glyphs, labels and colours: watched, dropped, on
  // the watchlist, in the favorites. One departure: a show started but not
  // finished wears its watched tab in yellow. A held title none of them is true of
  // (only rated, say) wears none. The kind chip sits bottom-left, where the
  // Android card keeps it, because a combined list holds movies and shows
  // side by side. `character` and `episodes` are the person page's alone;
  // `because` is the For you list's (D-046).

  import { route } from '@mateothegreat/svelte5-router'
  import { GRID_POSTER_SIZES, assetUrl, posterSrcset } from '../../../../lib/images.js'
  import { hueFor, initialsFor } from '../posterPlaceholder.js'

  /**
   * @type {{
   *   credit: import('../api.js').PersonCredit | import('../api.js').TrendingEntry
   *     | import('../api.js').ForYouEntry,
   * }}
   */
  let { credit } = $props()

  const view = $derived.by(() => {
    const page = credit.media_type === 'movie' ? 'movie-details' : 'show-details'
    // Local id when the library holds it (the watchlist card's address), else
    // TMDB's (the search card's) — the server says which by nulling `id`.
    const href =
      credit.id != null
        ? `/video/${page}?id=${credit.id}`
        : `/video/${page}?tmdb_id=${credit.tmdb_id}`
    const character = 'character' in credit ? credit.character : null
    const episodes = 'episodes' in credit ? credit.episodes : null
    // "For you" (D-046) names the user's own titles that put this one there.
    const because = 'because' in credit && credit.because.length > 0 ? credit.because : null
    const sub = [credit.year, character].filter(Boolean).join(' · ')
    // The Android card's tabs, in its order. Its "watched" is the looser one:
    // a movie with any watch, a show with any episode watched — unless the
    // show was dropped, which then shows alone. A show started but not
    // finished (`watched` is the server's "completed") wears it in yellow.
    const started = credit.media_type === 'show' && !credit.watched
    const marks = [
      credit.in_history &&
        !credit.dropped && {
          key: started ? 'watched started' : 'watched',
          label: started ? 'Partly watched' : 'Watched',
          d: MARK_PATHS.watched,
        },
      credit.dropped && { key: 'dropped', label: 'Dropped', d: MARK_PATHS.dropped },
      credit.watchlisted && {
        key: 'watchlist',
        label: 'On your watchlist',
        d: MARK_PATHS.watchlist,
      },
      credit.favorited && { key: 'favorite', label: 'In your favorites', d: MARK_PATHS.favorite },
    ].filter((m) => !!m)
    return {
      href,
      marks,
      sub,
      episodes,
      because,
      kind: credit.media_type === 'movie' ? 'Movie' : 'Show',
      tooltip: credit.year ? `${credit.title} (${credit.year})` : credit.title,
    }
  })

  // The Android app's glyphs (DetailIcons: CheckBold, Dropped, Bookmark,
  // Heart), 24-unit viewBox.
  const MARK_PATHS = {
    watched: 'M9.5 15.38 5.56 11.44 3.44 13.56 9.5 19.62 20.56 8.56 18.44 6.44z',
    dropped:
      'M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zM4 12c0-4.42 3.58-8 8-8 1.85 0 3.55.63 4.9 1.69L5.69 16.9C4.63 15.55 4 13.85 4 12zm8 8c-1.85 0-3.55-.63-4.9-1.69L18.31 7.1C19.37 8.45 20 10.15 20 12c0 4.42-3.58 8-8 8z',
    watchlist: 'M17 3H7c-1.1 0-2 .9-2 2v16l7-3 7 3V5c0-1.1-.9-2-2-2z',
    favorite:
      'M12 21.35l-1.45-1.32C5.4 15.36 2 12.28 2 8.5 2 5.42 4.42 3 7.5 3c1.74 0 3.41.81 4.5 2.09C13.09 3.81 14.76 3 16.5 3 19.58 3 22 5.42 22 8.5c0 3.78-3.4 6.86-8.55 11.54L12 21.35z',
  }

  /** @param {number} n */
  function episodesLabel(n) {
    return `${n} episode${n === 1 ? '' : 's'}`
  }
</script>

<!-- .credit, not .card: this grid lives inside a .detail page, whose shared
     stylesheet dresses .card as a padded surface box. -->
<article class="credit">
  <a class="card-link" href={view.href} use:route>
    <div class="poster">
      {#if credit.poster}
        <img
          src={assetUrl(credit.poster)}
          srcset={posterSrcset(credit.poster, credit.poster_full)}
          sizes={GRID_POSTER_SIZES}
          alt=""
          loading="lazy"
        />
      {:else}
        <div class="placeholder" style="--poster-hue: {hueFor(credit.title)}">
          <span>{initialsFor(credit.title)}</span>
        </div>
      {/if}
      {#if view.marks.length > 0}
        <!-- One tab per library state that holds: a white glyph on the
             state's own colour, named for screen readers and on hover. -->
        <span class="marks">
          {#each view.marks as mark (mark.key)}
            <span class="mark {mark.key}" role="img" aria-label={mark.label} title={mark.label}>
              <svg viewBox="0 0 24 24" width="16" height="16" aria-hidden="true">
                <path fill="currentColor" d={mark.d} />
              </svg>
            </span>
          {/each}
        </span>
      {/if}
      {#if credit.rating != null}
        <span class="rating"><span class="heart">♥</span> {credit.rating.toFixed(1)}</span>
      {/if}
      <span class="kind">{view.kind}</span>
    </div>

    <div class="meta">
      <h3 class="title" title={view.tooltip}>{credit.title}</h3>
      {#if view.sub}
        <p class="sub" title={view.sub}>{view.sub}</p>
      {/if}
      {#if view.episodes != null}
        <p class="sub episodes">{episodesLabel(view.episodes)}</p>
      {/if}
      {#if view.because}
        <p class="sub" title="Recommended by {view.because.join(', ')}">
          Like {view.because[0]}
        </p>
      {/if}
    </div>
  </a>
</article>

<style>
  .credit {
    display: flex;
    flex-direction: column;
    min-width: 0;
  }

  /* The anchor must not change the card's layout or typography — it exists
     only to make the whole card one click target. */
  .card-link {
    display: flex;
    flex-direction: column;
    gap: 0.5rem;
    min-width: 0;
    color: inherit;
    text-decoration: none;
  }

  /* The poster is the card's body, so the keyboard ring sits on it. */
  .card-link:focus-visible {
    outline: none;
  }

  .card-link:focus-visible .poster {
    outline: 2px solid var(--accent);
    outline-offset: 2px;
  }

  .poster {
    position: relative;
    aspect-ratio: 2 / 3;
    border-radius: var(--radius-md);
    overflow: hidden;
    background: var(--surface);
    border: 1px solid var(--border);
    box-shadow: var(--shadow-card);
    transition:
      transform var(--ease-lift),
      box-shadow var(--ease-lift),
      border-color var(--ease-lift);
  }

  .poster img,
  .placeholder {
    position: absolute;
    inset: 0;
    width: 100%;
    height: 100%;
    object-fit: cover;
    transition: transform var(--ease-lift);
  }

  /* Lift the shell, zoom only the artwork: the corner badges are absolute
     children of .poster, so they ride the lift untouched. */
  .credit:hover .poster {
    transform: translateY(-3px);
    box-shadow: var(--shadow-lift);
  }

  .credit:hover .poster img,
  .credit:hover .placeholder {
    transform: scale(1.04);
  }

  /* No sticky lift after taps on touch devices. */
  @media (hover: none) {
    .credit:hover .poster {
      transform: none;
      box-shadow: var(--shadow-card);
    }

    .credit:hover .poster img,
    .credit:hover .placeholder {
      transform: none;
    }
  }

  .placeholder {
    display: flex;
    align-items: center;
    justify-content: center;
    background: linear-gradient(
      160deg,
      hsl(var(--poster-hue) 40% 32%),
      hsl(var(--poster-hue) 45% 14%)
    );
  }

  .placeholder span {
    font-size: 2.2rem;
    font-weight: 700;
    color: rgb(255 255 255 / 0.55);
    letter-spacing: 0.05em;
  }

  @media (max-width: 767px) {
    .placeholder span {
      font-size: 1.6rem;
    }
  }

  /* The Android card's mark tabs: a row flush in the top-left corner, clipped
     as one piece so only the row's inner corner is rounded. */
  .marks {
    position: absolute;
    top: 0;
    left: 0;
    display: flex;
    overflow: hidden;
    border-radius: 0 0 0.4rem 0;
  }

  .mark {
    display: flex;
    align-items: center;
    padding: 0.25rem 0.5rem;
    color: #fff;
  }

  /* The Android app's four colours: --accent, a neutral glass (dropped is a
     state, not an alarm), --cta, and the heart's red. */
  .mark.watched {
    background: var(--accent);
  }

  /* A show started but not finished: the same check on the app's yellow,
     with a dark glyph — white on yellow does not read. */
  .mark.watched.started {
    background: var(--warn);
    color: #1b1b1f;
  }

  .mark.dropped {
    background: rgb(0 0 0 / 0.6);
  }

  .mark.watchlist {
    background: var(--cta);
  }

  .mark.favorite {
    background: #f2555a;
  }

  .rating {
    position: absolute;
    right: 0;
    bottom: 0;
    display: flex;
    align-items: center;
    gap: 0.3rem;
    padding: 0.25rem 0.5rem;
    border-radius: 0.4rem 0 0 0;
    background: rgb(0 0 0 / 0.35);
    backdrop-filter: blur(4px);
    color: #fff;
    font-size: 0.85rem;
    font-weight: 600;
    text-shadow: 0 1px 3px rgb(0 0 0 / 0.85);
  }

  .heart {
    color: #f2555a;
    font-size: 0.95rem;
    line-height: 1;
  }

  /* Bottom-left, the Android card's place for the kind: the mark tabs own the
     top-left and the score the bottom-right. It wears the score's glass, its
     twin in the opposite corner. */
  .kind {
    position: absolute;
    left: 0;
    bottom: 0;
    padding: 0.25rem 0.5rem;
    border-radius: 0 0.4rem 0 0;
    background: rgb(0 0 0 / 0.35);
    backdrop-filter: blur(4px);
    color: #fff;
    font-size: 0.7rem;
    font-weight: 600;
    line-height: 1.3;
    white-space: nowrap;
    text-shadow: 0 1px 3px rgb(0 0 0 / 0.85);
  }

  .meta {
    min-width: 0;
    text-align: center;
  }

  .title {
    margin: 0;
    font-size: 0.9rem;
    font-weight: 600;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }

  .sub {
    margin: 0.15rem 0 0;
    color: var(--text-dim);
    font-size: 0.75rem;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }

  .sub.episodes {
    font-size: 0.7rem;
    opacity: 0.8;
  }
</style>
