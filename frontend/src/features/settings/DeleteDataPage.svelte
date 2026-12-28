<script>
  // Delete data (D-044): the Android app's page of the same name, for the
  // account on this server. Two actions, one confirmation each.
  //
  // "Movies and shows" is one request. "Everything" is that same request and
  // then the routes the TMDB account and Account pages already use — unlink,
  // then each setting back to its default. The library goes FIRST: it is the
  // step the server may refuse (an import is running), and refusing it must
  // leave nothing half done. Every step is idempotent, so pressing the button
  // again after a failure finishes the job.
  import { route } from '@mateothegreat/svelte5-router'
  import { ApiError } from '../../lib/api/client.js'
  import { getSessionStatus, setClock24h, setMatchWatchlist, setTimezone } from '../auth/api.js'
  import { applyStatus, session } from '../auth/session.svelte.js'
  import { deleteLibrary, unlinkTMDB } from './api.js'

  // The web has nothing that stops a file import, so the sentence does not
  // offer it.
  const IMPORT_RUNNING = 'An import is running. Wait for it to finish before deleting anything.'

  /** @type {'library' | 'everything' | null} which action is asking "are you sure?" */
  let confirming = $state(null)
  /** @type {'library' | 'everything' | null} which action is running */
  let busy = $state(null)
  /** @type {{ kind: 'ok' | 'error', for: 'library' | 'everything', text: string } | null} */
  let notice = $state(null)

  /** @param {'library' | 'everything'} which */
  function ask(which) {
    notice = null
    confirming = which
  }

  /**
   * @param {unknown} err
   * @param {string} fallback
   */
  function failure(err, fallback) {
    return err instanceof ApiError && err.code === 'conflict' ? IMPORT_RUNNING : fallback
  }

  async function removeLibrary() {
    confirming = null
    busy = 'library'
    try {
      await deleteLibrary()
      notice = { kind: 'ok', for: 'library', text: 'Movies and shows deleted.' }
    } catch (err) {
      notice = {
        kind: 'error',
        for: 'library',
        text: failure(err, 'Deleting failed. Nothing was removed.'),
      }
    } finally {
      busy = null
    }
  }

  async function removeEverything() {
    const id = session.user?.id
    if (id == null) return
    confirming = null
    busy = 'everything'
    try {
      await deleteLibrary()
      await unlinkTMDB()
      // The columns' defaults: the server's zone, a 24-hour clock, no matching.
      await setTimezone(id, null)
      await setClock24h(id, true)
      await setMatchWatchlist(id, false)
      // The zone and clock in force come off the session probe.
      applyStatus(await getSessionStatus())
      // The page stays: navigation in the SPA is an anchor, never a call.
      notice = { kind: 'ok', for: 'everything', text: 'Everything deleted.' }
    } catch (err) {
      notice = {
        kind: 'error',
        for: 'everything',
        text: failure(err, 'Deleting failed. Try again.'),
      }
    } finally {
      busy = null
    }
  }
</script>

<section>
  <div class="page-head">
    <h1>Delete data</h1>
  </div>

  <h2>Movies and shows</h2>
  <div class="card">
    <p>
      Removes your whole library from this server: watch history, ratings, watchlist, favorites,
      your own lists, dropped shows and owned copies. Your settings and your TMDB account link stay.
    </p>
    <div class="actions">
      {#if busy === 'library'}
        <button type="button" class="ghost" disabled>Deleting…</button>
      {:else if confirming === 'library'}
        <span class="confirm-text">
          Delete your movies and shows? Your watch history, ratings, watchlist, favorites, lists,
          dropped shows and copies are removed, here and on every paired device at its next sync.
          This cannot be undone.
        </span>
        <button type="button" class="danger" onclick={removeLibrary}>Delete</button>
        <button type="button" class="ghost" onclick={() => (confirming = null)}>Cancel</button>
      {:else}
        <button
          type="button"
          class="ghost danger-text"
          disabled={busy !== null}
          onclick={() => ask('library')}
        >
          Delete movies and shows
        </button>
      {/if}
    </div>
    {#if notice?.for === 'library'}
      <p
        class="status"
        class:error={notice.kind === 'error'}
        role={notice.kind === 'error' ? 'alert' : 'status'}
      >
        {notice.text}
      </p>
    {/if}
  </div>

  <h2>Everything</h2>
  <div class="card">
    <p>
      Removes everything sofalog keeps for your account — your library, your settings and the TMDB
      account link — as if you had just signed in for the first time. Your account itself and your
      paired devices stay.
    </p>
    <div class="actions">
      {#if busy === 'everything'}
        <button type="button" class="ghost" disabled>Deleting…</button>
      {:else if confirming === 'everything'}
        <span class="confirm-text">
          Delete everything? Your library, your settings and the TMDB account link are removed, and
          every paired device is emptied at its next sync. This cannot be undone.
        </span>
        <button type="button" class="danger" onclick={removeEverything}>Delete everything</button>
        <button type="button" class="ghost" onclick={() => (confirming = null)}>Cancel</button>
      {:else}
        <button
          type="button"
          class="danger"
          disabled={busy !== null}
          onclick={() => ask('everything')}
        >
          Delete everything
        </button>
      {/if}
    </div>
    {#if notice?.for === 'everything'}
      <p
        class="status"
        class:error={notice.kind === 'error'}
        role={notice.kind === 'error' ? 'alert' : 'status'}
      >
        {notice.text}
        {#if notice.kind === 'ok'}
          <a href="/video" use:route>Back to your library</a>
        {/if}
      </p>
    {/if}
  </div>

  <p class="footnote">
    Neither action deletes anything on TMDB: a linked account keeps its ratings and lists.
  </p>
</section>

<style>
  .page-head {
    margin-bottom: 1rem;
  }

  h2 {
    margin: 0 0 0.6rem;
  }

  .card {
    max-width: 40rem;
    margin-bottom: 2rem;
    padding: 0.9rem 1rem;
    background: var(--surface);
    border: 1px solid var(--border);
    border-radius: var(--radius-md);
  }

  .card p {
    margin: 0;
    color: var(--text-dim);
    font-size: 0.9rem;
    line-height: 1.5;
  }

  .actions {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 0.5rem;
    margin-top: 0.9rem;
  }

  .confirm-text {
    flex-basis: 100%;
    color: var(--text);
    font-size: 0.9rem;
    line-height: 1.5;
  }

  /* The settings pages' buttons (TMDB account, Devices). */
  button {
    display: inline-flex;
    align-items: center;
    justify-content: center;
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

  button.danger-text {
    color: var(--err);
  }

  button.danger-text:hover:not(:disabled) {
    background: var(--err-tint);
    border-color: var(--err);
    color: var(--err);
  }

  button.danger {
    background: var(--err);
    color: #fff;
  }

  .card p.status {
    margin-top: 0.75rem;
    color: var(--text);
  }

  .card p.status.error {
    color: var(--err);
  }

  .card p.status a {
    color: var(--accent-soft);
    font-weight: 600;
  }

  .footnote {
    max-width: 40rem;
    margin: 0;
    color: var(--text-dim);
    font-size: 0.85rem;
    line-height: 1.5;
  }
</style>
