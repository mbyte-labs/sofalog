<script>
  import { untrack } from 'svelte'
  import { route as routeAction } from '@mateothegreat/svelte5-router'
  import ModalShell from './ModalShell.svelte'
  import { addToCustomList, getCustomLists, removeFromCustomList } from '../api.js'
  import { ApiError } from '../../../../lib/api/client.js'

  // Which of the user's own lists (D-048) hold this movie or show: one row
  // per list, pressed when it does. A press adds or removes and waits for the
  // server — adding an untracked title pulls it local, which takes seconds and
  // can fail — so each row shows its own pending state. The dialog owns these
  // requests because it owns the rows; the page is only told when an add
  // tracked the title, so it can adopt the local id.
  //
  // The rows are the ten newest lists, plus every older list that holds the
  // title — a hidden row would read as "on no list". The search box looks
  // through all of them by name. Both are done here, over the one response
  // that already holds every list — there is no paged or searched request.

  const SHOWN = 10

  /**
   * @type {{
   *   targetType: 'movie' | 'show',
   *   target: { id?: number | null, tmdbId?: number | null },
   *   subject: string,
   *   ontracked?: (res: import('../api.js').TrackResult) => void,
   *   onclose: () => void,
   * }}
   */
  let { targetType, target, subject, ontracked, onclose } = $props()

  // The local id, once known: the prop's, or the one an add here minted.
  // svelte-ignore state_referenced_locally
  let localId = $state(target.id ?? null)

  /**
   * @type {{ state: 'loading' }
   *   | { state: 'error' }
   *   | { state: 'loaded', lists: import('../api.js').CustomListSummary[] }}
   */
  let view = $state(/** @type {any} */ ({ state: 'loading' }))
  /** @type {number | null} the list whose write is in flight */
  let pending = $state(null)
  /** @type {string | null} */
  let error = $state(null)
  let query = $state('')
  // The lists that held the title when the response loaded, plus the ones an
  // add here put it on. A removal leaves the id in, so a row never vanishes
  // under the pointer.
  /** @type {number[]} */
  let held = $state([])

  /** @type {import('../api.js').CustomListSummary[]} */
  const all = $derived(view.state === 'loaded' ? view.lists : [])
  const needle = $derived(query.trim().toLocaleLowerCase())
  const shown = $derived(
    needle === ''
      ? all.filter((list, i) => i < SHOWN || held.includes(list.id))
      : all.filter((list) => list.name.toLocaleLowerCase().includes(needle)),
  )

  $effect(() => {
    // Once per mount: an add here changes `localId`, and a refetch then
    // would redraw the rows mid-press. An untracked title is on no list, so
    // there is nothing to mark.
    const id = untrack(() => localId)
    getCustomLists(id != null ? { targetType, targetId: id } : {})
      .then((lists) => {
        // The server answers oldest first; the dialog leads with the newest.
        // Not `toReversed()`: it is newer than the browsers the SPA supports.
        held = lists.filter((list) => list.contains).map((list) => list.id)
        view = { state: 'loaded', lists: [...lists].reverse() }
      })
      .catch(() => {
        view = { state: 'error' }
      })
  })

  /** @param {import('../api.js').CustomListSummary} list */
  async function toggle(list) {
    if (pending != null) return
    pending = list.id
    error = null
    try {
      if (list.contains) {
        await removeFromCustomList(list.id, targetType, /** @type {number} */ (localId))
        list.contains = false
        if (targetType === 'movie') list.movies -= 1
        else list.shows -= 1
      } else {
        const res = await addToCustomList(
          list.id,
          localId != null
            ? { targetType, id: localId }
            : { targetType, tmdbId: /** @type {number} */ (target.tmdbId) },
        )
        localId = res.target_id
        list.contains = true
        if (!held.includes(list.id)) held = [...held, list.id]
        if (targetType === 'movie') list.movies += 1
        else list.shows += 1
        ontracked?.(res)
      }
    } catch (err) {
      error =
        err instanceof ApiError && err.code === 'provider_unavailable'
          ? 'TMDB is unreachable right now — try again in a moment.'
          : 'Saving failed — try again.'
    } finally {
      pending = null
    }
  }
</script>

<ModalShell heading="Add to a list" busy={pending != null} closeLabel="Close" {onclose}>
  <p class="al-subject">{subject}</p>

  {#if view.state === 'loading'}
    <p class="al-note">Loading your lists…</p>
  {:else if view.state === 'error'}
    <p class="al-error" role="alert">Could not load your lists.</p>
  {:else if view.lists.length === 0}
    <p class="al-note">
      You have no lists of your own yet. Make one on the
      <a href="/video/lists" use:routeAction>Lists page</a>.
    </p>
  {:else}
    <input
      type="search"
      class="al-search"
      placeholder="Search your lists…"
      aria-label="Search your lists"
      bind:value={query}
    />
    {#if shown.length === 0}
      <p class="al-note">No list matches “{query.trim()}”.</p>
    {/if}
    <ul class="al-lists">
      {#each shown as list (list.id)}
        <li>
          <button
            type="button"
            class="al-row"
            class:on={list.contains}
            aria-pressed={list.contains}
            disabled={pending != null}
            onclick={() => toggle(list)}
          >
            <span class="al-check" aria-hidden="true">{list.contains ? '✓' : ''}</span>
            <span class="al-name">{list.name}</span>
            <span class="al-count">
              {pending === list.id ? 'Saving…' : list.movies + list.shows}
            </span>
          </button>
        </li>
      {/each}
    </ul>
    {#if needle === '' && shown.length < all.length}
      <p class="al-note">
        {#if shown.length > SHOWN}
          Showing {shown.length} of your {all.length} lists: the {SHOWN} newest and the ones this is on
          — search to find the others.
        {:else}
          Showing your {SHOWN} newest lists of {all.length} — search to find the others.
        {/if}
      </p>
    {/if}
  {/if}

  {#if error}
    <p class="al-error" role="alert">{error}</p>
  {/if}

  <button type="button" class="al-close" onclick={onclose} disabled={pending != null}>
    Done
  </button>
</ModalShell>

<style>
  .al-subject {
    margin: -0.85rem 0 0;
    color: var(--text-dim);
    font-size: 0.85rem;
  }

  .al-note {
    margin: 0;
    color: var(--text-dim);
    font-size: 0.85rem;
  }

  .al-note a {
    color: var(--accent);
  }

  .al-error {
    margin: 0;
    color: var(--err);
    font-size: 0.8rem;
  }

  /* The app has no shared input styling — this mirrors CustomListDialog's. */
  .al-search {
    width: 100%;
    box-sizing: border-box;
    padding: 0.5rem 0.6rem;
    background: var(--bg);
    color: var(--text);
    border: 1px solid var(--border);
    border-radius: var(--radius-sm);
    font: inherit;
    font-size: 0.9rem;
  }

  .al-search:focus {
    outline: none;
    border-color: var(--accent);
  }

  .al-lists {
    display: flex;
    flex-direction: column;
    gap: 0.4rem;
    margin: 0;
    padding: 0;
    list-style: none;
  }

  .al-row {
    display: flex;
    align-items: center;
    gap: 0.65rem;
    width: 100%;
    padding: 0.55rem 0.7rem;
    background: var(--bg);
    color: var(--text);
    border: 1px solid var(--border);
    border-radius: var(--radius-md);
    font: inherit;
    font-size: 0.9rem;
    text-align: left;
    cursor: pointer;
  }

  .al-row:hover:enabled {
    border-color: var(--accent);
  }

  .al-row.on {
    border-color: var(--cta);
    background: rgb(124 92 255 / 0.12);
  }

  .al-check {
    display: grid;
    place-items: center;
    flex-shrink: 0;
    width: 1.25rem;
    height: 1.25rem;
    border: 1.5px solid var(--border);
    border-radius: 0.3rem;
    font-size: 0.8rem;
    line-height: 1;
  }

  .al-row.on .al-check {
    border-color: var(--cta);
    background: var(--cta);
    color: #fff;
  }

  .al-name {
    flex: 1 1 auto;
    min-width: 0;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .al-count {
    flex-shrink: 0;
    color: var(--text-dim);
    font-size: 0.8rem;
    font-variant-numeric: tabular-nums;
  }

  .al-close {
    padding: 0.6rem 1rem;
    border: 1px solid var(--border);
    border-radius: 999px;
    background: transparent;
    color: var(--text-dim);
    font: inherit;
    font-size: 0.9rem;
    cursor: pointer;
  }

  .al-close:hover:enabled {
    color: var(--text);
    border-color: var(--text-dim);
  }

  .al-row:focus-visible,
  .al-close:focus-visible {
    outline: 2px solid var(--accent);
    outline-offset: 2px;
  }

  .al-row:disabled,
  .al-close:disabled {
    opacity: 0.6;
    cursor: not-allowed;
  }

  @media (hover: none) {
    .al-row,
    .al-close {
      min-height: 2.75rem;
    }
  }
</style>
