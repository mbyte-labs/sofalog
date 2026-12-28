<script>
  import { route as routeAction } from '@mateothegreat/svelte5-router'
  import WatchlistCard from './WatchlistCard.svelte'
  import CustomListDialog from './CustomListDialog.svelte'
  import ChoiceDialog from '../common/components/ChoiceDialog.svelte'
  import {
    deleteCustomList,
    getCustomList,
    getCustomListItems,
    removeFromCustomList,
    reorderCustomList,
    updateCustomList,
  } from '../common/api.js'
  import { orderSummary } from './customListOrder.js'
  import { ApiError } from '../../../lib/api/client.js'

  // One of the user's own lists (D-048): the favorites page's grid and card,
  // under a header that states the list's description and its order. The
  // order is the LIST's — stored, set in the edit dialog — so there is no sort
  // control here, only the kind filter. "Organize" is where titles are taken
  // off and, for a custom order, moved.

  let { route } = $props()

  // The id travels in the query string, as on the details pages.
  // svelte-ignore state_referenced_locally
  const qs =
    route?.result?.querystring?.params ??
    Object.fromEntries(new URLSearchParams(window.location.search))
  const listId = qs.id

  /**
   * @type {{ state: 'loading' }
   *   | { state: 'missing' }
   *   | { state: 'deleted' }
   *   | { state: 'error', detail: string }
   *   | { state: 'loaded', list: import('../common/api.js').CustomListSummary }}
   */
  let view = $state({ state: 'loading' })

  /**
   * @type {{ state: 'loading' }
   *   | { state: 'error', detail: string }
   *   | { state: 'loaded', entries: import('../common/api.js').WatchlistEntry[] }}
   */
  let items = $state({ state: 'loading' })

  let type = $state('all')
  let filtersOpen = $state(false)

  /** @param {unknown} err */
  function detailOf(err) {
    return err instanceof ApiError ? err.code : 'unreachable'
  }

  function loadList() {
    if (listId == null || listId === '') {
      view = { state: 'missing' }
      return Promise.resolve()
    }
    return getCustomList(listId)
      .then((list) => {
        view = { state: 'loaded', list }
      })
      .catch((err) => {
        view =
          err instanceof ApiError && (err.status === 404 || err.status === 422)
            ? { state: 'missing' }
            : { state: 'error', detail: detailOf(err) }
      })
  }

  $effect(() => {
    loadList()
  })

  // Guards out-of-order responses, as on the favorites page.
  let seq = 0

  /** @param {string} kind */
  function loadItems(kind) {
    if (listId == null || listId === '') return Promise.resolve()
    const id = ++seq
    return getCustomListItems(listId, { type: kind })
      .then((entries) => {
        if (id === seq) items = { state: 'loaded', entries }
      })
      .catch((err) => {
        if (id === seq) items = { state: 'error', detail: detailOf(err) }
      })
  }

  $effect(() => {
    const kind = type
    items = { state: 'loading' }
    loadItems(kind)
  })

  /** @param {import('../common/api.js').WatchlistEntry} entry */
  function keyOf(entry) {
    return `${entry.target_type}:${entry.movie?.id ?? entry.show?.id}`
  }

  /** @param {import('../common/api.js').WatchlistEntry} entry */
  function titleOf(entry) {
    return entry.movie?.title ?? entry.show?.name ?? ''
  }

  // ── Edit ───────────────────────────────────────────────────────────────

  let editOpen = $state(false)
  let saving = $state(false)
  /** @type {string | null} */
  let editError = $state(null)

  /** @param {import('../common/api.js').CustomListInput} input */
  async function onSave(input) {
    if (saving) return
    saving = true
    editError = null
    try {
      await updateCustomList(listId, input)
      // Refetched, never patched: a changed order re-sorts on the server.
      await Promise.all([loadList(), loadItems(type)])
      editOpen = false
    } catch (err) {
      editError =
        err instanceof ApiError && err.status === 422
          ? 'Check the name and description, then try again.'
          : 'Saving failed — try again.'
    } finally {
      saving = false
    }
  }

  // ── Delete ─────────────────────────────────────────────────────────────

  let deleteOpen = $state(false)
  let deleting = $state(false)
  /** @type {string | null} */
  let deleteError = $state(null)

  async function onDelete() {
    if (deleting) return
    deleting = true
    deleteError = null
    try {
      await deleteCustomList(listId)
      deleteOpen = false
      view = { state: 'deleted' }
    } catch {
      deleteError = 'Deleting failed — try again.'
    } finally {
      deleting = false
    }
  }

  // ── Organize: remove titles, and move them when the order is custom ────

  let organizing = $state(false)
  let working = $state(false)
  /** Whether a move happened that the server has not been told about. */
  let moved = $state(false)
  /** @type {string | null} */
  let organizeError = $state(null)

  const canMove = $derived.by(() => view.state === 'loaded' && view.list.order_by === 'custom')

  function startOrganizing() {
    // Arranging a filtered page would leave the hidden kind's places to
    // chance, so organizing always works on the whole list.
    type = 'all'
    filtersOpen = false
    moved = false
    organizeError = null
    organizing = true
  }

  /**
   * @param {number} index
   * @param {-1 | 1} step
   */
  function move(index, step) {
    if (items.state !== 'loaded') return
    const to = index + step
    if (to < 0 || to >= items.entries.length) return
    const next = [...items.entries]
    ;[next[index], next[to]] = [next[to], next[index]]
    items = { state: 'loaded', entries: next }
    moved = true
  }

  /** @param {import('../common/api.js').WatchlistEntry} entry */
  async function removeEntry(entry) {
    const id = entry.movie?.id ?? entry.show?.id
    if (working || id == null || items.state !== 'loaded') return
    working = true
    organizeError = null
    try {
      await removeFromCustomList(listId, entry.target_type, id)
      const key = keyOf(entry)
      items = { state: 'loaded', entries: items.entries.filter((e) => keyOf(e) !== key) }
      // The counts pick the empty list's text, so they follow the removal.
      if (view.state === 'loaded') {
        if (entry.target_type === 'movie') view.list.movies -= 1
        else view.list.shows -= 1
      }
    } catch {
      organizeError = 'Removing failed — try again.'
    } finally {
      working = false
    }
  }

  async function finishOrganizing() {
    if (working) return
    if (!moved || items.state !== 'loaded' || view.state !== 'loaded') {
      organizing = false
      loadList()
      return
    }
    working = true
    organizeError = null
    try {
      // Positions are stored ascending; a reversed list shows them backwards,
      // so what is on screen is un-reversed before it is sent.
      const shown = items.entries.map((e) => ({
        targetType: e.target_type,
        id: /** @type {number} */ (e.movie?.id ?? e.show?.id),
      }))
      await reorderCustomList(listId, view.list.order === 'desc' ? shown.reverse() : shown)
      organizing = false
      moved = false
      await Promise.all([loadList(), loadItems(type)])
    } catch {
      organizeError = 'Saving the order failed — try again.'
    } finally {
      working = false
    }
  }

  async function cancelOrganizing() {
    if (working) return
    organizing = false
    moved = false
    organizeError = null
    items = { state: 'loading' }
    await Promise.all([loadList(), loadItems(type)])
  }
</script>

<section>
  <p class="back-link"><a href="/video/lists" use:routeAction>← Lists</a></p>

  {#if view.state === 'loading'}
    <div class="grid" aria-hidden="true">
      {#each Array(12) as _, i (i)}
        <div class="skeleton"></div>
      {/each}
    </div>
  {:else if view.state === 'missing'}
    <p class="status">This list does not exist.</p>
  {:else if view.state === 'deleted'}
    <p class="status">
      The list was deleted. <a href="/video/lists" use:routeAction>Back to your lists</a>.
    </p>
  {:else if view.state === 'error'}
    <p class="status error">Could not load the list ({view.detail})</p>
  {:else}
    {@const list = view.list}
    <div class="page-head">
      <h1>{list.name}</h1>
      <div class="head-actions">
        {#if organizing}
          <!-- Cancel comes first so Done does not move when it appears. -->
          {#if moved}
            <button type="button" class="pill" onclick={cancelOrganizing} disabled={working}>
              Cancel
            </button>
          {/if}
          <button type="button" class="pill primary" onclick={finishOrganizing} disabled={working}>
            {working ? 'Saving…' : 'Done'}
          </button>
        {:else}
          <button
            class="pill"
            class:open={filtersOpen}
            aria-expanded={filtersOpen}
            onclick={() => (filtersOpen = !filtersOpen)}
          >
            Filters
            <span class="chevron">{filtersOpen ? '▴' : '▾'}</span>
          </button>
          <button
            type="button"
            class="pill"
            onclick={startOrganizing}
            disabled={items.state !== 'loaded' || list.movies + list.shows === 0}
          >
            Organize
          </button>
          <button
            type="button"
            class="pill"
            onclick={() => {
              editError = null
              editOpen = true
            }}
          >
            Edit
          </button>
          <button
            type="button"
            class="pill danger"
            onclick={() => {
              deleteError = null
              deleteOpen = true
            }}
          >
            Delete
          </button>
        {/if}
      </div>
    </div>

    <div class="about">
      {#if list.description}
        <p class="description">{list.description}</p>
      {/if}
      <p class="order-line">{orderSummary(list)}</p>
    </div>

    {#if organizing}
      <p class="organize-hint">
        {canMove
          ? 'Move titles with the arrows, or take them off the list.'
          : 'Take titles off the list. To arrange them by hand, edit the list and choose Custom order.'}
      </p>
      {#if organizeError}
        <p class="organize-hint error" role="alert">{organizeError}</p>
      {/if}
    {:else if filtersOpen}
      <div class="filters">
        <label class="field">
          Show
          <select bind:value={type}>
            <option value="all">Movies &amp; Shows</option>
            <option value="movie">Movies only</option>
            <option value="show">Shows only</option>
          </select>
        </label>
      </div>
    {/if}

    {#if items.state === 'loading'}
      <div class="grid" aria-hidden="true">
        {#each Array(12) as _, i (i)}
          <div class="skeleton"></div>
        {/each}
      </div>
    {:else if items.state === 'error'}
      <p class="status error">Could not load the list ({items.detail})</p>
    {:else if items.entries.length === 0}
      <p class="status">
        {#if list.movies + list.shows === 0}
          Nothing on this list yet. Open a movie or show and use its add-to-list button, or
          <a href="/video/search" use:routeAction>find something to add</a>.
        {:else}
          Nothing of that kind on this list.
        {/if}
      </p>
    {:else}
      <div class="grid">
        <!-- Keyed on target_type AND id: movie 5 and show 5 both exist. -->
        {#each items.entries as entry, i (keyOf(entry))}
          <div class="cell">
            <WatchlistCard {entry} orderBy={list.order_by === 'added' ? 'added' : 'title'} />
            {#if organizing}
              <div class="tools">
                {#if canMove}
                  <button
                    type="button"
                    class="tool"
                    onclick={() => move(i, -1)}
                    disabled={working || i === 0}
                    aria-label="Move {titleOf(entry)} earlier"
                    title="Move earlier"
                  >
                    ←
                  </button>
                  <button
                    type="button"
                    class="tool"
                    onclick={() => move(i, 1)}
                    disabled={working || i === items.entries.length - 1}
                    aria-label="Move {titleOf(entry)} later"
                    title="Move later"
                  >
                    →
                  </button>
                {/if}
                <button
                  type="button"
                  class="tool remove"
                  onclick={() => removeEntry(entry)}
                  disabled={working}
                  aria-label="Remove {titleOf(entry)} from the list"
                  title="Remove from list"
                >
                  ✕
                </button>
              </div>
            {/if}
          </div>
        {/each}
      </div>
    {/if}

    {#if editOpen}
      <CustomListDialog
        {list}
        busy={saving}
        error={editError}
        onsave={onSave}
        oncancel={() => (editOpen = false)}
      />
    {/if}

    {#if deleteOpen}
      <ChoiceDialog
        heading="Delete this list?"
        subject={list.name}
        note="The movies and shows on it stay in your library."
        actions={[{ id: 'delete', label: 'Delete list' }]}
        busy={deleting}
        error={deleteError}
        onconfirm={onDelete}
        oncancel={() => (deleteOpen = false)}
      />
    {/if}
  {/if}
</section>

<style>
  .back-link {
    margin: 0 0 0.35rem;
    font-size: 0.85rem;
  }

  .back-link a {
    color: var(--text-dim);
    text-decoration: none;
    transition: color 0.15s ease;
  }

  .back-link a:hover {
    color: var(--accent);
  }

  .page-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 0.75rem 1rem;
    flex-wrap: wrap;
    margin-bottom: 0.6rem;
  }

  .page-head h1 {
    min-width: 0;
    overflow-wrap: anywhere;
  }

  .head-actions {
    display: flex;
    flex-wrap: wrap;
    gap: 0.5rem;
  }

  .pill {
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

  .pill:hover:enabled,
  .pill.open {
    border-color: var(--accent);
  }

  .pill.primary {
    background: var(--cta);
    border-color: var(--cta);
    color: #fff;
    font-weight: 600;
  }

  .pill.danger:hover:enabled {
    border-color: var(--err);
    color: var(--err);
  }

  .pill:disabled {
    opacity: 0.55;
    cursor: not-allowed;
  }

  .pill:focus-visible,
  .tool:focus-visible {
    outline: 2px solid var(--accent);
    outline-offset: 2px;
  }

  .chevron {
    color: var(--text-dim);
    font-size: 0.7rem;
  }

  /* The header the built-in lists do not have: what the list is, and how it
     is sorted. */
  .about {
    margin: 0 0 1.25rem;
  }

  .description {
    margin: 0 0 0.4rem;
    max-width: 48rem;
    color: var(--text);
    font-size: 0.95rem;
    line-height: 1.5;
    white-space: pre-line;
    overflow-wrap: anywhere;
  }

  .order-line {
    margin: 0;
    color: var(--text-dim);
    font-size: 0.8rem;
    text-transform: uppercase;
    letter-spacing: 0.06em;
  }

  .organize-hint {
    margin: 0 0 1rem;
    color: var(--text-dim);
    font-size: 0.85rem;
  }

  .organize-hint.error {
    color: var(--err);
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

  .grid {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(var(--poster-min), 1fr));
    gap: 1.25rem 1rem;
  }

  .cell {
    display: flex;
    flex-direction: column;
    gap: 0.4rem;
    min-width: 0;
  }

  .tools {
    display: flex;
    gap: 0.3rem;
  }

  .tool {
    flex: 1 1 0;
    min-height: 2rem;
    padding: 0.2rem 0;
    background: var(--surface);
    color: var(--text);
    border: 1px solid var(--border);
    border-radius: var(--radius-sm);
    font: inherit;
    font-size: 0.9rem;
    cursor: pointer;
  }

  .tool:hover:enabled {
    border-color: var(--accent);
  }

  .tool.remove:hover:enabled {
    border-color: var(--err);
    color: var(--err);
  }

  .tool:disabled {
    opacity: 0.4;
    cursor: not-allowed;
  }

  @media (max-width: 599px) {
    .filters {
      flex-direction: column;
      align-items: stretch;
      gap: 0.6rem;
    }

    .field {
      display: flex;
      justify-content: space-between;
    }
  }

  @media (hover: none) {
    select,
    .pill,
    .tool {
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

  .status a {
    color: var(--accent);
  }

  .status.error {
    color: var(--err);
  }
</style>
