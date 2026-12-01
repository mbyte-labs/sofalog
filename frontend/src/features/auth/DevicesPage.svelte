<script>
  import { ApiError } from '../../lib/api/client.js'
  import { formatInstant } from '../../lib/time.js'
  import { listTokens, mintToken, readableMessage, revokeToken } from './api.js'

  /** @typedef {import('./api.js').APIToken} APIToken */

  /**
   * @type {{ state: 'loading' }
   *   | { state: 'loaded', tokens: APIToken[] }
   *   | { state: 'error', detail: string }}
   */
  let view = $state({ state: 'loading' })

  // Guards out-of-order responses: a mutation reloads the list while an
  // earlier load may still be in flight.
  let seq = 0

  let confirmingRevoke = $state(/** @type {number | null} */ (null))
  let rowBusy = $state(false)
  let rowError = $state('')
  let notice = $state('')

  // Create form.
  let name = $state('')
  let creating = $state(false)
  let createError = $state('')

  /**
   * The freshly minted pairing, held ONLY here: never in storage, the URL or
   * a log. It is the one moment the secret exists outside the device, and it
   * is dropped on Done and when the page goes away.
   *
   * `qr` is null until the code is drawn; `qrFailed` says it never will be.
   *
   * @type {{ name: string, baseUrl: string, secret: string,
   *   qr: { size: number, path: string } | null, qrFailed: boolean } | null}
   */
  let pairing = $state(null)
  let copied = $state(/** @type {'url' | 'token' | null} */ (null))

  // Writing to the clipboard needs a secure context; on plain http over the
  // LAN the API is absent, and the text stays selectable by hand.
  const canCopy = typeof navigator !== 'undefined' && !!navigator.clipboard?.writeText

  function load() {
    const id = ++seq
    listTokens()
      .then(({ tokens }) => {
        if (id === seq) view = { state: 'loaded', tokens }
      })
      .catch((err) => {
        if (id === seq)
          view = { state: 'error', detail: err instanceof ApiError ? err.code : 'unreachable' }
      })
  }

  $effect(() => {
    load()
    return () => {
      pairing = null
    }
  })

  /** @param {unknown} err @param {string} fallback */
  function messageFor(err, fallback) {
    if (!(err instanceof ApiError)) return 'Could not reach the server.'
    // Validation messages (the name's length, the device limit) are actionable as-is.
    if (err.code === 'validation') return readableMessage(err.message)
    return `${fallback} (${err.code}).`
  }

  /** @param {string} iso */
  function day(iso) {
    return formatInstant(iso, { year: 'numeric', month: 'short', day: 'numeric' })
  }

  /** @param {number} id */
  function askRevoke(id) {
    notice = ''
    rowError = ''
    confirmingRevoke = id
  }

  function closeRow() {
    confirmingRevoke = null
    rowError = ''
  }

  /** @param {APIToken} token */
  async function confirmRevoke(token) {
    rowBusy = true
    rowError = ''
    try {
      await revokeToken(token.id)
      notice = `Revoked ${token.name}. It can no longer reach this server.`
      closeRow()
      load()
    } catch (err) {
      if (err instanceof ApiError && err.code === 'not_found') {
        // Already revoked elsewhere: the list is what was stale, not the wish.
        closeRow()
        load()
      } else {
        rowError = messageFor(err, 'Could not revoke the device')
      }
    } finally {
      rowBusy = false
    }
  }

  /** @param {SubmitEvent} e */
  async function submitCreate(e) {
    e.preventDefault()
    creating = true
    createError = ''
    notice = ''
    try {
      const res = await mintToken(name)
      pairing = {
        name: res.token.name,
        baseUrl: res.base_url,
        secret: res.secret,
        qr: null,
        qrFailed: false,
      }
      name = ''
      load()
      // The QR library is its own chunk, loaded only now. Should it fail to
      // load, the address and the token below still pair the device by hand.
      try {
        const { pairingPayload, qrPath } = await import('./qr.js')
        if (pairing) pairing.qr = qrPath(pairingPayload(res.base_url, res.secret))
      } catch {
        if (pairing) pairing.qrFailed = true
      }
    } catch (err) {
      createError = messageFor(err, 'Could not create the pairing code')
    } finally {
      creating = false
    }
  }

  /** @param {'url' | 'token'} what @param {string} text */
  async function copy(what, text) {
    try {
      await navigator.clipboard.writeText(text)
      copied = what
    } catch {
      copied = null
    }
  }

  function done() {
    pairing = null
    copied = null
    load()
  }
</script>

<section>
  <div class="page-head">
    <h1>Devices</h1>
  </div>

  <p class="blurb">
    Pair the sofalog Android app with this server. Each device gets its own access code, which lets
    it read and change <strong>your library</strong> — never your account: it cannot change your sign-in
    or create other codes. A code does not expire; revoke it here to cut a device off.
  </p>

  {#if notice}
    <p class="status ok">{notice}</p>
  {/if}

  {#if view.state === 'loading'}
    <ul class="devices">
      {#each [0, 1] as i (i)}
        <li class="device skeleton"></li>
      {/each}
    </ul>
  {:else if view.state === 'error'}
    <p class="status error">Could not load your devices ({view.detail})</p>
  {:else if view.tokens.length === 0}
    <p class="empty">No devices paired yet.</p>
  {:else}
    <ul class="devices">
      {#each view.tokens as token (token.id)}
        <li class="device">
          <div class="row">
            <div class="who">
              <span class="name">{token.name}</span>
              <span class="meta">
                Added {day(token.created_at)} ·
                {token.last_used_at ? `Last used ${day(token.last_used_at)}` : 'Never used'}
              </span>
            </div>
            <div class="actions">
              {#if confirmingRevoke === token.id}
                <span class="confirm-text">Revoke {token.name}?</span>
                <button class="danger" disabled={rowBusy} onclick={() => confirmRevoke(token)}>
                  {rowBusy ? 'Revoking…' : 'Revoke'}
                </button>
                <button class="ghost" disabled={rowBusy} onclick={closeRow}>Cancel</button>
              {:else}
                <button class="ghost danger-text" onclick={() => askRevoke(token.id)}>
                  Revoke
                </button>
              {/if}
            </div>
          </div>
          {#if confirmingRevoke === token.id && rowError}
            <p class="status error">{rowError}</p>
          {/if}
        </li>
      {/each}
    </ul>
  {/if}

  {#if pairing}
    <h2>Pair {pairing.name}</h2>
    <div class="pairing">
      {#if pairing.qr}
        <!-- Fixed black on white, whatever the theme: a scanner needs the contrast. -->
        <svg
          class="qr"
          viewBox="0 0 {pairing.qr.size} {pairing.qr.size}"
          shape-rendering="crispEdges"
          role="img"
          aria-label="Pairing code for {pairing.name}"
        >
          <rect width={pairing.qr.size} height={pairing.qr.size} fill="#fff" />
          <path d={pairing.qr.path} fill="#000" />
        </svg>
      {:else if pairing.qrFailed}
        <div class="qr placeholder">The code could not be drawn. Enter the two values by hand.</div>
      {:else}
        <div class="qr placeholder">Preparing the code…</div>
      {/if}

      <div class="pairing-text">
        <p class="lead">Scan this with the sofalog app.</p>
        <p class="warn">
          This code is shown <strong>once</strong>. It cannot be displayed again — if you lose it,
          revoke the device and create a new one. Anyone who has it can read and change your
          library.
        </p>

        <p class="manual-head">Or enter it by hand</p>
        <div class="field">
          <span class="field-label">Server address</span>
          <div class="field-row">
            <code>{pairing.baseUrl}</code>
            {#if canCopy}
              <button class="ghost" onclick={() => pairing && copy('url', pairing.baseUrl)}>
                {copied === 'url' ? 'Copied' : 'Copy'}
              </button>
            {/if}
          </div>
        </div>
        <div class="field">
          <span class="field-label">Access code</span>
          <div class="field-row">
            <code>{pairing.secret}</code>
            {#if canCopy}
              <button class="ghost" onclick={() => pairing && copy('token', pairing.secret)}>
                {copied === 'token' ? 'Copied' : 'Copy'}
              </button>
            {/if}
          </div>
        </div>

        <button type="button" class="done" onclick={done}>Done</button>
      </div>
    </div>
  {:else}
    <h2>Add a device</h2>
    <form class="create" onsubmit={submitCreate}>
      <label>
        <span>Device name</span>
        <input
          type="text"
          bind:value={name}
          placeholder="Pixel 9"
          maxlength="64"
          autocomplete="off"
          required
        />
      </label>
      <p class="hint">A label for you — it is how the device appears in the list above.</p>
      {#if createError}
        <p class="status error">{createError}</p>
      {/if}
      <button type="submit" disabled={creating}>
        {creating ? 'Creating…' : 'Create pairing code'}
      </button>
    </form>
  {/if}
</section>

<style>
  .page-head {
    margin-bottom: 1rem;
  }

  .blurb {
    margin: 0 0 1rem;
    max-width: 40rem;
    color: var(--text-dim);
    font-size: 0.9rem;
    line-height: 1.5;
  }

  h2 {
    margin: 1.75rem 0 0.75rem;
    font-size: 1rem;
    font-weight: 600;
  }

  .empty {
    margin: 0;
    color: var(--text-dim);
    font-size: 0.9rem;
  }

  .devices {
    display: flex;
    flex-direction: column;
    gap: 0.5rem;
    margin: 0;
    padding: 0;
    list-style: none;
    max-width: 40rem;
  }

  .device {
    padding: 0.75rem 0.9rem;
    background: var(--surface);
    border: 1px solid var(--border);
    border-radius: var(--radius-md);
  }

  .device.skeleton {
    height: 3.6rem;
    animation: skeleton-pulse 1.5s ease-in-out infinite;
  }

  .row {
    display: flex;
    align-items: center;
    gap: 0.5rem 0.75rem;
    flex-wrap: wrap;
  }

  .who {
    display: flex;
    flex-direction: column;
    gap: 0.15rem;
    min-width: 0;
  }

  .name {
    font-weight: 600;
    overflow-wrap: anywhere;
  }

  .meta,
  .confirm-text {
    color: var(--text-dim);
    font-size: 0.8rem;
  }

  .actions {
    display: flex;
    align-items: center;
    gap: 0.4rem;
    margin-left: auto;
  }

  .pairing {
    display: flex;
    flex-wrap: wrap;
    gap: 1.25rem;
    max-width: 40rem;
    padding: 1.25rem;
    background: var(--surface);
    border: 1px solid var(--border);
    border-radius: var(--radius-lg);
  }

  .qr {
    flex: 0 0 auto;
    width: 15rem;
    max-width: 100%;
    aspect-ratio: 1;
    border-radius: var(--radius-sm);
  }

  .qr.placeholder {
    display: grid;
    place-items: center;
    padding: 1rem;
    text-align: center;
    background: var(--bg);
    border: 1px dashed var(--border);
    color: var(--text-dim);
    font-size: 0.85rem;
  }

  .pairing-text {
    display: flex;
    flex: 1 1 16rem;
    flex-direction: column;
    gap: 0.6rem;
    min-width: 0;
  }

  .lead {
    margin: 0;
    font-weight: 600;
  }

  .warn {
    margin: 0;
    color: var(--text-dim);
    font-size: 0.82rem;
    line-height: 1.45;
  }

  .manual-head {
    margin: 0.4rem 0 0;
    color: var(--text-dim);
    font-size: 0.72rem;
    font-weight: 600;
    text-transform: uppercase;
    letter-spacing: 0.04em;
  }

  .field {
    display: flex;
    flex-direction: column;
    gap: 0.25rem;
  }

  .field-label {
    color: var(--text-dim);
    font-size: 0.8rem;
  }

  .field-row {
    display: flex;
    align-items: flex-start;
    gap: 0.5rem;
  }

  code {
    flex: 1 1 auto;
    min-width: 0;
    padding: 0.4rem 0.5rem;
    background: var(--bg);
    border: 1px solid var(--border);
    border-radius: var(--radius-sm);
    color: var(--text);
    font-size: 0.8rem;
    overflow-wrap: anywhere;
    user-select: all;
  }

  .done {
    align-self: flex-start;
    margin-top: 0.4rem;
    padding: 0.5rem 1.25rem;
  }

  .hint {
    margin: 0;
    color: var(--text-dim);
    font-size: 0.8rem;
  }

  .create {
    display: flex;
    flex-direction: column;
    gap: 0.75rem;
    max-width: 22rem;
    padding: 1.25rem;
    background: var(--surface);
    border: 1px solid var(--border);
    border-radius: var(--radius-lg);
  }

  label {
    display: flex;
    flex-direction: column;
    gap: 0.3rem;
    font-size: 0.85rem;
    color: var(--text-dim);
  }

  input {
    padding: 0.5rem 0.6rem;
    background: var(--bg);
    border: 1px solid var(--border);
    border-radius: var(--radius-sm);
    color: var(--text);
    font-size: 0.95rem;
  }

  input:focus {
    outline: none;
    border-color: var(--accent);
  }

  .status {
    margin: 0.6rem 0 0;
    font-size: 0.85rem;
  }

  .status.error {
    color: var(--err);
  }

  .status.ok {
    margin: 0 0 1rem;
    color: var(--ok);
  }

  button {
    padding: 0.55rem;
    background: var(--cta);
    border: none;
    border-radius: var(--radius-md);
    color: #fff;
    font-size: 0.95rem;
    font-weight: 600;
    cursor: pointer;
    transition: background var(--ease-lift);
  }

  button:hover:not(:disabled) {
    background: var(--cta-strong);
  }

  button:disabled {
    opacity: 0.6;
    cursor: default;
  }

  button.ghost {
    flex: 0 0 auto;
    padding: 0.35rem 0.6rem;
    background: none;
    border: 1px solid var(--border);
    color: var(--text-dim);
    font-size: 0.8rem;
    font-weight: 500;
  }

  button.ghost:hover:not(:disabled) {
    background: rgb(255 255 255 / 0.05);
    color: var(--text);
  }

  button.danger-text {
    color: var(--err);
  }

  button.danger {
    padding: 0.35rem 0.7rem;
    background: var(--err);
    color: #1f1e1d;
    font-size: 0.8rem;
  }

  button.danger:hover:not(:disabled) {
    background: #ea9494;
  }
</style>
