<script>
  import UpNextCard from './UpNextCard.svelte'
  import UpNextEmpty from './UpNextEmpty.svelte'
  import { getUpNext } from '../common/api.js'
  import { ApiError } from '../../../lib/api/client.js'

  let filtersOpen = $state(false)

  // The query parameters of GET /video/up-next — sorting and filtering are
  // the server's job, not the client's.
  let orderBy = $state('last_watched')
  let orderDir = $state('desc')
  let onlyWithReleaseDate = $state(false)
  let onlyReleased = $state(false)

  /**
   * `filtered` only matters to an empty list: a filter that hid everything
   * gets a plain line, and an unfiltered empty list gets the page of ways on.
   *
   * @type {{ state: 'loading' }
   *   | { state: 'loaded', entries: import('../common/api.js').UpNextEntry[], filtered: boolean }
   *   | { state: 'error', detail: string }}
   */
  let view = $state({ state: 'loading' })

  // Guards out-of-order responses: rapid filter toggles fire overlapping
  // requests, and a slow earlier response must not overwrite a newer one.
  let seq = 0

  /**
   * Load the list. The page is read-only: a card links to its episode page,
   * which is where an episode is marked, so there is no in-place refresh here.
   *
   * The four parameters are read synchronously at the top, which is what lets
   * the $effect below track them.
   */
  function load() {
    const params = { orderBy, orderDir, onlyWithReleaseDate, onlyReleased }
    const id = ++seq
    view = { state: 'loading' }
    const filtered = onlyWithReleaseDate || onlyReleased
    getUpNext(params)
      .then((entries) => {
        if (id !== seq) return
        view = { state: 'loaded', entries, filtered }
      })
      .catch((err) => {
        if (id !== seq) return
        view = { state: 'error', detail: err instanceof ApiError ? err.code : 'unreachable' }
      })
  }

  $effect(() => {
    load()
  })
</script>

<section>
  <div class="page-head">
    <h1>Up Next To Watch</h1>
    <button
      class="filters-toggle"
      class:open={filtersOpen}
      aria-expanded={filtersOpen}
      onclick={() => (filtersOpen = !filtersOpen)}
    >
      Filters
      <span class="chevron">{filtersOpen ? '▴' : '▾'}</span>
    </button>
  </div>

  {#if filtersOpen}
    <div class="filters">
      <label class="field">
        Order by
        <select bind:value={orderBy}>
          <option value="last_watched">Last Watched</option>
          <option value="show_name">Show Name</option>
          <option value="air_date">Episode Release Date</option>
        </select>
      </label>

      <label class="field">
        Order
        <select bind:value={orderDir}>
          <option value="asc">Asc</option>
          <option value="desc">Desc</option>
        </select>
      </label>

      <label class="field check">
        <input type="checkbox" bind:checked={onlyWithReleaseDate} />
        Only episodes with release date
      </label>

      <label class="field check">
        <input type="checkbox" bind:checked={onlyReleased} />
        Only released episodes
      </label>
    </div>
  {/if}

  {#if view.state === 'loading'}
    <div class="grid" aria-hidden="true">
      {#each Array(12) as _, i (i)}
        <div class="skeleton"></div>
      {/each}
    </div>
  {:else if view.state === 'error'}
    <p class="status error">Could not load up next ({view.detail})</p>
  {:else if view.entries.length === 0 && view.filtered}
    <p class="status">Nothing up next matches these filters.</p>
  {:else if view.entries.length === 0}
    <UpNextEmpty />
  {:else}
    <div class="grid">
      <!-- Keyed by SHOW: a show is listed once, whichever episode is next. -->
      {#each view.entries as entry (entry.show.id)}
        <UpNextCard {entry} />
      {/each}
    </div>
  {/if}
</section>

<style>
  .page-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 1rem;
    flex-wrap: wrap;
    margin-bottom: 1.25rem;
  }

  .filters-toggle {
    display: inline-flex;
    align-items: center;
    gap: 0.4rem;
    padding: 0.4rem 0.9rem;
    background: var(--surface);
    color: var(--text);
    border: 1px solid var(--border);
    border-radius: var(--radius-md);
    font: inherit;
    font-size: 0.85rem;
    cursor: pointer;
  }

  .filters-toggle:hover,
  .filters-toggle.open {
    border-color: var(--accent);
  }

  .chevron {
    color: var(--text-dim);
    font-size: 0.7rem;
  }

  .filters {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 0.75rem 1.25rem;
    margin: 0 0 1.5rem;
    padding: 0.75rem 1rem;
    background: var(--surface);
    border: 1px solid var(--border);
    border-radius: var(--radius-lg);
    font-size: 0.85rem;
  }

  .field {
    display: inline-flex;
    align-items: center;
    gap: 0.45rem;
    color: var(--text-dim);
  }

  select {
    padding: 0.3rem 0.5rem;
    background: var(--bg);
    color: var(--text);
    border: 1px solid var(--border);
    border-radius: var(--radius-sm);
    font: inherit;
  }

  .check input {
    margin: 0;
    accent-color: var(--accent);
  }

  .grid {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(var(--poster-min), 1fr));
    gap: 1.25rem 1rem;
  }

  @media (max-width: 599px) {
    .filters {
      flex-direction: column;
      align-items: stretch;
      gap: 0.6rem;
    }

    .field:not(.check) {
      display: flex;
      justify-content: space-between;
    }
  }

  @media (hover: none) {
    select,
    .filters-toggle {
      min-height: 2.75rem;
    }
  }

  .skeleton {
    aspect-ratio: 2 / 3;
    border-radius: var(--radius-md);
    background: var(--surface);
    border: 1px solid var(--border);
    animation: skeleton-pulse 1.4s ease-in-out infinite;
  }

  .status {
    margin: 0;
    padding: 3rem 1rem;
    color: var(--text-dim);
    font-size: 0.9rem;
    text-align: center;
  }

  .status.error {
    color: var(--err);
  }
</style>
