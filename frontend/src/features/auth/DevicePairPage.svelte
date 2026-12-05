<script>
  import { ApiError } from '../../lib/api/client.js'
  import { appPairingLink, approveDevicePairing, displayLabel, readableMessage } from './api.js'
  import { session } from './session.svelte.js'

  // The Android app opens this page in the browser to pair (D-040), with
  // ?name= (the device), ?challenge= (the S256 challenge of a verifier only
  // the app holds) and ?state= (the app's own check that the answer is for
  // the attempt it started). Read once: the page is one approval.
  const params = new URLSearchParams(window.location.search)
  const name = (params.get('name') ?? '').trim()
  const challenge = params.get('challenge') ?? ''
  const appState = params.get('state') ?? ''
  const complete = name !== '' && challenge !== '' && appState !== ''

  /**
   * @type {{ step: 'ask' } | { step: 'approving' } | { step: 'approved', link: string }
   *   | { step: 'error', message: string }}
   */
  let view = $state({ step: 'ask' })

  // Cancelling tells the app, so it stops waiting rather than timing out.
  const cancelLink = appPairingLink({ error: 'denied', state: appState })

  async function allow() {
    view = { step: 'approving' }
    try {
      const { code } = await approveDevicePairing(name, challenge)
      view = { step: 'approved', link: appPairingLink({ code, state: appState }) }
    } catch (err) {
      let message = 'Could not reach the server.'
      if (err instanceof ApiError) {
        if (err.code === 'token_cap') {
          // The account's device cap: nothing is wrong with this page's link, so
          // Allow works again as soon as one device is revoked.
          message = `${readableMessage(err.message)} under Settings → Devices, then tap Allow again.`
        } else if (err.code !== 'validation') {
          message = `Could not allow the device (${err.code}).`
        } else {
          message = `${readableMessage(err.message)}. Start again from the app.`
        }
      }
      view = { step: 'error', message }
    }
  }
</script>

<section>
  <div class="page-head">
    <h1>Pair a device</h1>
  </div>

  <div class="card">
    {#if !complete}
      <p class="lead">This pairing link is incomplete.</p>
      <p class="dim">Start again from the sofalog app: Settings → Server.</p>
    {:else if view.step === 'approved'}
      <p class="lead">{name} is allowed.</p>
      <p class="dim">Return to the app to finish. The link below works for five minutes.</p>
      <div class="actions">
        <!-- A plain anchor: a navigation out to the app, not a route in here. -->
        <a class="cta" href={view.link}>Open sofalog</a>
      </div>
    {:else}
      <p class="lead">Allow <strong>{name}</strong> to use your library?</p>
      <p class="dim">
        Signed in as <strong>{displayLabel(session.user)}</strong>. The device will be able to read
        and change your watch history, ratings and lists — never your account. It stays paired until
        you revoke it under Settings → Devices.
      </p>
      <p class="warn">
        Only continue if you started this from the sofalog app on your own phone just now.
      </p>
      {#if view.step === 'error'}
        <p class="status error">{view.message}</p>
      {/if}
      <div class="actions">
        <button type="button" class="cta" disabled={view.step === 'approving'} onclick={allow}>
          {view.step === 'approving' ? 'Allowing…' : 'Allow'}
        </button>
        <a class="ghost" href={cancelLink}>Cancel</a>
      </div>
    {/if}
  </div>
</section>

<style>
  .page-head {
    margin-bottom: 1rem;
  }

  .card {
    display: flex;
    flex-direction: column;
    gap: 0.75rem;
    max-width: 32rem;
    padding: 1.25rem;
    background: var(--surface);
    border: 1px solid var(--border);
    border-radius: var(--radius-lg);
  }

  p {
    margin: 0;
    line-height: 1.5;
  }

  .lead {
    font-size: 1.05rem;
    overflow-wrap: anywhere;
  }

  .dim {
    color: var(--text-dim);
    font-size: 0.9rem;
  }

  .warn {
    color: var(--warn);
    font-size: 0.85rem;
  }

  .status.error {
    color: var(--err);
    font-size: 0.85rem;
  }

  .actions {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 0.6rem;
    margin-top: 0.25rem;
  }

  a.cta,
  button.cta,
  a.ghost {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    min-height: 2.6rem;
    padding: 0.55rem 1.1rem;
    border-radius: var(--radius-md);
    font-size: 0.95rem;
    font-weight: 600;
    text-decoration: none;
    cursor: pointer;
  }

  a.cta,
  button.cta {
    background: var(--cta);
    border: none;
    color: #fff;
  }

  a.cta:hover,
  button.cta:hover:not(:disabled) {
    background: var(--cta-strong);
  }

  button.cta:disabled {
    opacity: 0.6;
    cursor: default;
  }

  a.ghost {
    background: none;
    border: 1px solid var(--border);
    color: var(--text-dim);
  }
</style>
