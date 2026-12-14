<script>
  // The user's own stack of a details page's "Ratings" row: a divider, then
  // the app's mark, their rating and an action — the provider stacks' shape
  // (.score in detail-page.css), third after TMDB's and IMDb's. It is the one
  // stack that can be pressed, and it writes nothing itself: the page opens
  // the rate dialog from it, so a thumb scrolling past can never rate.
  import { ratingColor } from '../common/ratingColor.js'

  /**
   * @type {{
   *   value?: number | null,
   *   disabled?: boolean,
   *   onclick: () => void,
   * }}
   */
  let { value = null, disabled = false, onclick } = $props()
</script>

<div class="score-divider" aria-hidden="true"></div>
<button
  type="button"
  class="score score-own"
  aria-label={value != null ? `Your rating: ${value} out of 10. Change` : 'Rate'}
  {disabled}
  {onclick}
>
  <span class="score-logo">
    <img src="./icons/logo-mark.svg" alt="" width="36" height="36" />
  </span>
  {#if value != null}
    <span class="score-value" style="color: {ratingColor(value)}">{value}</span>
  {:else}
    <span class="score-value pending">—</span>
  {/if}
  <!-- The caption is the action, where the others carry a vote count. -->
  <span class="score-votes score-action">
    {value != null ? 'Change' : 'Rate'} <span aria-hidden="true">›</span>
  </span>
</button>

<style>
  /* A button wearing the stack's layout: only what a bare <button> adds is
     reset here, the rest is .score's. The padding gives the focus ring and
     the thumb some room; the matching negative margin keeps the stack where
     its siblings' rhythm puts it. */
  .score-own {
    min-width: 2.75rem;
    margin: -0.3rem -0.5rem;
    padding: 0.3rem 0.5rem;
    border: none;
    border-radius: var(--radius-md);
    background: none;
    color: inherit;
    font: inherit;
    cursor: pointer;
  }

  .score-action {
    color: var(--text);
    font-weight: 600;
    white-space: nowrap;
  }

  .score-own:focus-visible {
    outline: 2px solid var(--accent);
    outline-offset: 2px;
  }

  .score-own:disabled {
    cursor: default;
  }

  /* Re-colours on hover and nothing more: no lift, nothing to get stuck on a
     touch screen. */
  @media (hover: hover) {
    .score-own:hover:enabled .score-action {
      text-decoration: underline;
      text-underline-offset: 0.15em;
    }
  }
</style>
