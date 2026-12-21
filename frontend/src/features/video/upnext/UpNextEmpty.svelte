<script>
  import { route } from '@mateothegreat/svelte5-router'

  // Up Next with nothing to offer and no filter narrowing it: the app's mark,
  // a line saying why the page is empty, and three ways on — the Android
  // app's empty page, in the SPA's own cards, and in the same words. One text
  // serves a library that was never used and one that is caught up. Links
  // only: Up Next stays a pure local page, and no provider credit is repeated
  // here.
  const actions = [
    {
      href: '/video/search',
      title: 'Search',
      blurb: 'Look up a movie or show by name',
      icon: 'M10.5 4a6.5 6.5 0 1 0 0 13 6.5 6.5 0 0 0 0-13ZM20 20l-4.9-4.9',
    },
    {
      href: '/video/trending',
      title: 'Discover',
      blurb: 'See what everyone is watching this week',
      icon: 'M3 17l6-6 4 4 8-8M15 7h6v6',
    },
    {
      href: '/settings',
      title: 'Settings',
      blurb: 'Your TMDB account, backups, devices and time zone',
      icon: 'M4 6h9M17 6h3M4 12h3M11 12h9M4 18h11M19 18h1M15 4v4M9 10v4M17 16v4',
    },
  ]
</script>

<div class="empty">
  <div class="mark" aria-hidden="true">
    <span class="glow"></span>
    <img src="./icons/logo-mark.svg" alt="" />
  </div>

  <h2>Your sofa is ready</h2>
  <p class="why">
    Nothing up next right now. Mark an episode watched and the show's next one appears here.
  </p>

  <ul class="actions">
    {#each actions as action (action.href)}
      <li>
        <a href={action.href} use:route>
          <span class="icon" aria-hidden="true">
            <svg viewBox="0 0 24 24">
              <path d={action.icon} />
            </svg>
          </span>
          <span class="text">
            <span class="title">{action.title}</span>
            <span class="blurb">{action.blurb}</span>
          </span>
          <span class="chevron" aria-hidden="true">›</span>
        </a>
      </li>
    {/each}
  </ul>
</div>

<style>
  .empty {
    display: flex;
    flex-direction: column;
    align-items: center;
    max-width: 26rem;
    margin: 0 auto;
    padding: 1.5rem 0 2rem;
    text-align: center;
  }

  /* The mark drifts over a glow that breathes with it. */
  .mark {
    position: relative;
    display: grid;
    place-items: center;
    width: 11rem;
    height: 11rem;
  }

  .glow {
    position: absolute;
    inset: 0;
    border-radius: 50%;
    background: radial-gradient(circle, var(--accent-tint-strong), transparent 70%);
    animation: glow-breathe 2.8s ease-in-out infinite alternate;
  }

  .mark img {
    position: relative;
    width: 7.5rem;
    height: 7.5rem;
    animation: mark-drift 2.8s ease-in-out infinite alternate;
  }

  @keyframes glow-breathe {
    from {
      opacity: 0.6;
      transform: scale(0.85);
    }
    to {
      opacity: 1;
      transform: scale(1);
    }
  }

  @keyframes mark-drift {
    from {
      transform: translateY(4px);
    }
    to {
      transform: translateY(-4px);
    }
  }

  h2 {
    margin: 0.25rem 0 0;
    font-size: 1.4rem;
  }

  .why {
    margin: 0.5rem 0 0;
    color: var(--text-dim);
    font-size: 0.9rem;
    line-height: 1.5;
  }

  .actions {
    display: flex;
    flex-direction: column;
    gap: 0.75rem;
    width: 100%;
    margin: 1.75rem 0 0;
    padding: 0;
    list-style: none;
    text-align: left;
  }

  .actions a {
    display: flex;
    align-items: center;
    gap: 0.9rem;
    padding: 0.85rem 0.9rem;
    background: var(--surface);
    border: 1px solid var(--border);
    border-radius: var(--radius-md);
    text-decoration: none;
    transition:
      border-color var(--ease-lift),
      transform var(--ease-lift);
  }

  .actions a:hover {
    border-color: var(--accent);
    transform: translateY(-1px);
  }

  .icon {
    display: grid;
    place-items: center;
    flex: none;
    width: 2.5rem;
    height: 2.5rem;
    border-radius: 50%;
    background: var(--accent-tint);
  }

  .icon svg {
    width: 1.25rem;
    height: 1.25rem;
    fill: none;
    stroke: var(--accent-soft);
    stroke-width: 2;
    stroke-linecap: round;
    stroke-linejoin: round;
  }

  .text {
    display: flex;
    flex: 1;
    flex-direction: column;
    gap: 0.2rem;
    min-width: 0;
  }

  .title {
    color: var(--text);
    font-weight: 600;
  }

  .blurb {
    color: var(--text-dim);
    font-size: 0.85rem;
    line-height: 1.4;
  }

  .chevron {
    color: var(--text-dim);
    font-size: 1.4rem;
    line-height: 1;
  }

  @media (prefers-reduced-motion: reduce) {
    .glow,
    .mark img {
      animation: none;
    }
  }
</style>
