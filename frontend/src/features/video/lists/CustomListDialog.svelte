<script>
  import ModalShell from '../common/components/ModalShell.svelte'
  import { ORDER_KEYS, directionLabels } from './customListOrder.js'

  // The create and edit form of a custom list (D-048): a name, a description
  // and the list's one stored order. The parent owns the request — this
  // collects the four values, hands them over and stays open while `busy`, so
  // a failure keeps what was typed.

  /**
   * @type {{
   *   list?: import('../common/api.js').CustomList | null,
   *   busy?: boolean,
   *   error?: string | null,
   *   onsave: (input: import('../common/api.js').CustomListInput) => void,
   *   oncancel: () => void,
   * }}
   */
  let { list = null, busy = false, error = null, onsave, oncancel } = $props()

  // The initial values are read once per mount on purpose: the dialog is
  // mounted per open.
  // svelte-ignore state_referenced_locally
  let name = $state(list?.name ?? '')
  // svelte-ignore state_referenced_locally
  let description = $state(list?.description ?? '')
  /** @type {'title' | 'rating' | 'added' | 'custom'} */
  // svelte-ignore state_referenced_locally
  let orderBy = $state(list?.order_by ?? 'added')
  /** @type {'asc' | 'desc'} */
  // svelte-ignore state_referenced_locally
  let order = $state(list?.order ?? 'desc')

  const labels = $derived(directionLabels(orderBy))

  // A hand-made order reads top to bottom unless the user says otherwise, so
  // choosing it resets the direction instead of inheriting "newest first".
  function onOrderByChange() {
    if (orderBy === 'custom') order = 'asc'
  }

  /** @param {SubmitEvent} event */
  function submit(event) {
    event.preventDefault()
    if (busy || name.trim() === '') return
    onsave({ name: name.trim(), description: description.trim(), orderBy, order })
  }
</script>

<ModalShell heading={list ? 'Edit list' : 'New list'} {busy} onclose={oncancel}>
  <form class="cl-form" onsubmit={submit}>
    <label class="cl-field">
      <span>Name</span>
      <input type="text" bind:value={name} maxlength="100" required disabled={busy} />
    </label>

    <label class="cl-field">
      <span>Description <em>(optional)</em></span>
      <textarea bind:value={description} maxlength="1000" rows="3" disabled={busy}></textarea>
    </label>

    <div class="cl-row">
      <label class="cl-field">
        <span>Order by</span>
        <select bind:value={orderBy} disabled={busy} onchange={onOrderByChange}>
          {#each ORDER_KEYS as key (key.value)}
            <option value={key.value}>{key.label}</option>
          {/each}
        </select>
      </label>

      <label class="cl-field">
        <span>Direction</span>
        <select bind:value={order} disabled={busy}>
          <option value="asc">{labels.asc}</option>
          <option value="desc">{labels.desc}</option>
        </select>
      </label>
    </div>

    {#if orderBy === 'custom'}
      <p class="cl-note">You arrange the titles yourself on the list's page.</p>
    {:else if orderBy === 'rating'}
      <p class="cl-note">Titles you have not rated come last.</p>
    {/if}

    {#if error}
      <p class="cl-error" role="alert">{error}</p>
    {/if}

    <div class="cl-actions">
      <button type="submit" class="cl-save" disabled={busy || name.trim() === ''}>
        {busy ? 'Saving…' : list ? 'Save' : 'Create list'}
      </button>
      <button type="button" class="cl-cancel" onclick={oncancel} disabled={busy}>Cancel</button>
    </div>
  </form>
</ModalShell>

<style>
  .cl-form {
    display: flex;
    flex-direction: column;
    gap: 0.85rem;
  }

  .cl-field {
    display: flex;
    flex-direction: column;
    gap: 0.3rem;
    flex: 1 1 0;
    min-width: 0;
    color: var(--text-dim);
    font-size: 0.8rem;
  }

  .cl-field em {
    font-style: normal;
    opacity: 0.7;
  }

  .cl-row {
    display: flex;
    gap: 0.75rem;
  }

  /* The app has no shared input styling — this mirrors WatchLogDialog's. */
  input,
  textarea,
  select {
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

  textarea {
    resize: vertical;
    min-height: 4rem;
  }

  input:focus,
  textarea:focus,
  select:focus {
    outline: none;
    border-color: var(--accent);
  }

  .cl-note {
    margin: 0;
    color: var(--text-dim);
    font-size: 0.75rem;
    font-style: italic;
  }

  .cl-error {
    margin: 0;
    color: var(--err);
    font-size: 0.8rem;
  }

  .cl-actions {
    display: flex;
    flex-direction: column;
    gap: 0.5rem;
    margin-top: 0.15rem;
  }

  .cl-save {
    padding: 0.6rem 1.2rem;
    border: none;
    border-radius: 999px;
    background: var(--cta);
    color: #fff;
    font: inherit;
    font-size: 0.9rem;
    font-weight: 600;
    cursor: pointer;
    transition: background var(--ease-lift);
  }

  .cl-save:hover:enabled {
    background: var(--cta-strong);
  }

  .cl-cancel {
    padding: 0.6rem 1rem;
    border: 1px solid var(--border);
    border-radius: 999px;
    background: transparent;
    color: var(--text-dim);
    font: inherit;
    font-size: 0.9rem;
    cursor: pointer;
  }

  .cl-cancel:hover:enabled {
    color: var(--text);
    border-color: var(--text-dim);
  }

  .cl-save:focus-visible,
  .cl-cancel:focus-visible {
    outline: 2px solid var(--accent);
    outline-offset: 2px;
  }

  .cl-save:disabled,
  .cl-cancel:disabled {
    opacity: 0.55;
    cursor: not-allowed;
  }

  @media (hover: none) {
    input,
    select,
    .cl-save,
    .cl-cancel {
      min-height: 2.75rem;
    }
  }
</style>
