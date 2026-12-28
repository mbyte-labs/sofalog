<script>
  // The modal mechanics of ChoiceDialog and WatchLogDialog, as a shell for
  // dialogs whose body is a form or a list (the custom-list dialogs, D-048):
  // scrim-as-button, Escape, a focus trap, focus in on open and back to the
  // opener on close, and a scroll lock that restores the previous value. The
  // body is the caller's; so is the request — while `busy` the shell refuses
  // to close, so a failure keeps its context.

  /**
   * @type {{
   *   heading: string,
   *   busy?: boolean,
   *   closeLabel?: string,
   *   onclose: () => void,
   *   children: import('svelte').Snippet,
   * }}
   */
  let { heading, busy = false, closeLabel = 'Cancel', onclose, children } = $props()

  /** @type {HTMLDivElement | undefined} */
  let panelEl = $state()
  /** @type {HTMLElement | null} whatever opened us, refocused on unmount */
  const opener = /** @type {HTMLElement | null} */ (document.activeElement)

  // The first field takes focus when there is one; otherwise the panel does,
  // so Escape reaches the handler without tabbing first.
  $effect(() => {
    const field = /** @type {HTMLElement | null} */ (
      panelEl?.querySelector('input[type="text"], textarea')
    )
    ;(field ?? panelEl)?.focus()
  })

  $effect(() => {
    return () => opener?.focus()
  })

  $effect(() => {
    const previous = document.body.style.overflow
    document.body.style.overflow = 'hidden'
    return () => {
      document.body.style.overflow = previous
    }
  })

  function close() {
    if (busy) return
    onclose()
  }

  /** @param {KeyboardEvent} event */
  function onWindowKey(event) {
    if (event.key === 'Escape') {
      event.preventDefault()
      close()
    }
  }

  /** @param {KeyboardEvent} event */
  function onPanelKey(event) {
    if (event.key !== 'Tab' || panelEl == null) return
    const stops = /** @type {HTMLElement[]} */ ([
      ...panelEl.querySelectorAll('button, input, [href], select, textarea'),
    ]).filter(
      (el) =>
        !(/** @type {HTMLButtonElement} */ (el).disabled) && el.getAttribute('tabindex') !== '-1',
    )
    if (stops.length === 0) return
    const first = stops[0]
    const last = stops[stops.length - 1]
    if (event.shiftKey && document.activeElement === first) {
      event.preventDefault()
      last.focus()
    } else if (!event.shiftKey && document.activeElement === last) {
      event.preventDefault()
      first.focus()
    }
  }
</script>

<svelte:window onkeydown={onWindowKey} />

<div class="ms" role="dialog" aria-modal="true" aria-labelledby="ms-heading">
  <button type="button" class="ms-scrim" aria-label={closeLabel} onclick={close}></button>

  <!-- The keydown is the focus trap, not an interaction of the panel itself. -->
  <!-- svelte-ignore a11y_no_static_element_interactions -->
  <div class="ms-panel" bind:this={panelEl} tabindex="-1" onkeydown={onPanelKey}>
    <h2 id="ms-heading">{heading}</h2>
    {@render children()}
  </div>
</div>

<style>
  /* ChoiceDialog's rung of the z-index ladder documented in App.svelte. */
  .ms {
    position: fixed;
    inset: 0;
    z-index: 60;
    display: flex;
    align-items: center;
    justify-content: center;
    padding: 1rem;
  }

  .ms-scrim {
    position: absolute;
    inset: 0;
    border: 0;
    padding: 0;
    background: rgb(0 0 0 / 0.6);
    backdrop-filter: blur(4px);
    cursor: default;
  }

  .ms-panel {
    position: relative;
    display: flex;
    flex-direction: column;
    gap: 1rem;
    width: min(26rem, 100%);
    max-height: calc(100dvh - 2rem);
    overflow-y: auto;
    overscroll-behavior: contain;
    padding: 1.15rem 1.2rem 1.25rem;
    background: var(--surface);
    border: 1px solid var(--border);
    border-radius: var(--radius-lg);
    box-shadow: var(--shadow-lift);
  }

  .ms-panel:focus {
    outline: none;
  }

  h2 {
    margin: 0;
    font-size: 1.05rem;
  }

  /* Phone: the card becomes a bottom sheet, as ChoiceDialog's does. */
  @media (max-width: 599px) {
    .ms {
      align-items: flex-end;
      padding: 0;
    }

    .ms-panel {
      width: 100%;
      max-height: 85dvh;
      padding: 1.15rem max(1.2rem, env(safe-area-inset-right))
        calc(1.25rem + env(safe-area-inset-bottom)) max(1.2rem, env(safe-area-inset-left));
      border-radius: var(--radius-lg) var(--radius-lg) 0 0;
      animation: ms-rise 0.2s ease;
    }
  }

  @keyframes ms-rise {
    from {
      transform: translateY(1.5rem);
      opacity: 0.6;
    }
  }
</style>
