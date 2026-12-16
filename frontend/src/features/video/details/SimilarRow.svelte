<script>
  // The "Similar" rail both detail pages render: TMDB's recommendations for
  // the item, read off its own snapshot (D-024) — so a tracked title keeps its
  // rail with TMDB down, exactly like its cast. One component, because the two
  // pages would otherwise render identical markup, like CastRow.
  //
  // Every entry is a foreign title as far as the snapshot goes, so its poster
  // is the cache proxy's — the search card's contract, not the asset tree's.
  // The server marks each one against the library per request: a title the
  // library holds links by its local id and wears the grid card's mark tabs
  // (watched, dropped, watchlist, favorites) and the user's own rating. The
  // list is the same kind as the page it hangs off (a show's recommendations
  // are shows), which is why `kind` picks the route rather than each entry
  // carrying a media type.
  //
  // No "+N more" expander: TMDB sends one page of at most 20, which is one
  // rail — the cast rail's page size — so there is never anything to hide.

  import { route } from '@mateothegreat/svelte5-router'
  import { RAIL_POSTER_SIZES, assetUrl, posterSrcset } from '../../../lib/images.js'
  import { libraryMarks } from '../common/libraryMarks.js'
  import { hueFor, initialsFor } from '../common/posterPlaceholder.js'

  /**
   * @type {{
   *   items: import('../common/api.js').SimilarTitle[],
   *   kind: 'movie' | 'show',
   *   emptyNote: string,
   * }}
   */
  let { items, kind, emptyNote } = $props()

  const label = $derived(kind === 'movie' ? 'Similar movies' : 'Similar shows')
</script>

{#if items.length > 0}
  <div class="scroll-row" aria-label={label}>
    {#each items as item (item.tmdb_id)}
      {@const marks = libraryMarks(item, kind === 'show')}
      <!-- The whole card is the link, as on the search results and the season
           grid. Hue seeded from the entry's own title, so a poster-less card
           gets the same tint here as it would on the search page. -->
      <a
        class="similar-card"
        href={item.id != null
          ? `/video/${kind}-details?id=${item.id}`
          : `/video/${kind}-details?tmdb_id=${item.tmdb_id}`}
        use:route
        style="--poster-hue: {hueFor(item.title)}"
      >
        <div class="similar-poster">
          {#if item.poster}
            <img
              src={assetUrl(item.poster)}
              srcset={posterSrcset(item.poster, item.poster_full)}
              sizes={RAIL_POSTER_SIZES}
              alt=""
              loading="lazy"
            />
          {:else}
            <span class="similar-initials">{initialsFor(item.title)}</span>
          {/if}
          {#if marks.length > 0}
            <span class="similar-marks">
              {#each marks as mark (mark.key)}
                <span class="mark {mark.key}" role="img" aria-label={mark.label} title={mark.label}>
                  <svg viewBox="0 0 24 24" width="13" height="13" aria-hidden="true">
                    <path fill="currentColor" d={mark.d} />
                  </svg>
                </span>
              {/each}
            </span>
          {/if}
          {#if item.user_rating != null}
            <span
              class="similar-user-rating"
              role="img"
              aria-label="Your rating: {item.user_rating} out of 10"
              title="Your rating"
            >
              {item.user_rating}
            </span>
          {/if}
          {#if item.rating != null}
            <!-- TMDB's community score; the user's own is the top-right pill. -->
            <span class="similar-rating">
              <span class="heart">♥</span>
              {item.rating.toFixed(1)}
            </span>
          {/if}
        </div>
        <p class="similar-name" title={item.title}>{item.title}</p>
        {#if item.year}
          <p class="similar-meta">{item.year}</p>
        {/if}
      </a>
    {/each}
  </div>
{:else}
  <p class="row-note pending">{emptyNote}</p>
{/if}
