<script>
  import { route } from '@mateothegreat/svelte5-router'
  import { logout } from '../auth/api.js'
  import { clearSession, session } from '../auth/session.svelte.js'
  import { DISCORD_PATH, DISCORD_VIEWBOX, GITHUB_PATH } from '../../lib/brandMarks.js'

  const GITHUB_URL = 'https://github.com/mbyte-labs/sofalog'
  const DISCORD_URL = 'https://discord.gg/ytpAqgRDyh'

  // One entry per settings page. Adding a section is a line here plus a route
  // in App.svelte — the sidebar reaches Settings through the account chip
  // either way, so it never grows an entry per section.
  const sections = $derived([
    {
      href: '/settings/account',
      title: 'Account',
      // Under single sign-on there is no password here to change.
      blurb: session.auth.oidc
        ? 'Who you are signed in as, and where that comes from.'
        : 'Change your password.',
    },
    {
      href: '/settings/data-sources',
      title: 'Data Sources',
      blurb:
        'The third-party services sofalog fetches metadata and artwork from, what each one provides, and the privacy policy.',
    },
    {
      href: '/settings/restore',
      title: 'Backup & restore',
      blurb:
        'Download a backup of your library, or bring one back — from sofalog, the Android app, a Ticket Box export or your Trakt account.',
    },
    {
      href: '/settings/external',
      title: 'External services',
      blurb:
        'Link your own TMDB account, scan the Jellyfin server, and see whether IMDb ratings are on for this server.',
    },
    {
      href: '/settings/devices',
      title: 'Devices',
      blurb: 'Pair the Android app with this server, and revoke a device.',
    },
    // Registration is closed; the admin is the only one who can add accounts.
    ...(session.user?.is_admin
      ? [
          {
            href: '/settings/users',
            title: 'Users',
            blurb: session.auth.oidc
              ? 'See accounts and set the emails single sign-on matches on.'
              : 'Add accounts, reset passwords, remove people.',
          },
        ]
      : []),
    // Last on purpose: the destructive page sits at the bottom of the list.
    {
      href: '/settings/delete',
      title: 'Delete data',
      blurb: 'Remove your movies and shows, or everything sofalog keeps for your account.',
    },
  ])

  async function doLogout() {
    try {
      await logout()
    } finally {
      // Even if the server was unreachable, drop the local session — the
      // next boot probe re-syncs with reality.
      clearSession()
    }
  }
</script>

<section>
  <div class="page-head">
    <h1>Settings</h1>
  </div>

  <ul class="sections">
    {#each sections as section (section.href)}
      <li>
        <a href={section.href} use:route>
          <span class="title">{section.title}</span>
          <span class="blurb">{section.blurb}</span>
        </a>
      </li>
    {/each}
  </ul>

  <!-- The links that leave the app, so they are set apart from the route links above. -->
  <h2 class="group">Community</h2>
  <a class="community" href={GITHUB_URL} target="_blank" rel="noreferrer noopener">
    <svg class="github" viewBox="0 0 24 24" aria-hidden="true">
      <path d={GITHUB_PATH} />
    </svg>
    <span class="text">
      <span class="title">GitHub</span>
      <span class="blurb">The source code, the issue tracker and the releases.</span>
    </span>
    <span class="chevron" aria-hidden="true">›</span>
  </a>
  <a class="community" href={DISCORD_URL} target="_blank" rel="noreferrer noopener">
    <span class="disc" aria-hidden="true">
      <svg viewBox={DISCORD_VIEWBOX}>
        <path d={DISCORD_PATH} />
      </svg>
    </span>
    <span class="text">
      <span class="title">Discord</span>
      <span class="blurb">Ask for help, share an idea, or just say hi.</span>
    </span>
    <span class="chevron" aria-hidden="true">›</span>
  </a>

  <!-- Sign-out lives here rather than in the `sections` list above: every
     entry there is a route link, and this is the page's one action. -->
  <button type="button" class="logout" onclick={doLogout}>
    <svg viewBox="0 0 24 24" width="16" height="16" aria-hidden="true">
      <path
        d="M9 21H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h4M16 17l5-5-5-5M21 12H9"
        fill="none"
        stroke="currentColor"
        stroke-width="2"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
    </svg>
    Log out
  </button>
</section>

<style>
  .page-head {
    margin-bottom: 1rem;
  }

  .sections {
    display: flex;
    flex-direction: column;
    gap: 0.5rem;
    margin: 0;
    padding: 0;
    list-style: none;
    max-width: 40rem;
  }

  .group {
    margin: 1.5rem 0 0.5rem;
    color: var(--text-dim);
    font-size: 0.8rem;
    font-weight: 600;
    letter-spacing: 0.06em;
    text-transform: uppercase;
  }

  .community {
    display: flex;
    align-items: center;
    gap: 0.9rem;
    max-width: 40rem;
  }

  .community + .community {
    margin-top: 0.5rem;
  }

  /* GitHub's mark takes the text colour, so it reads on either theme. */
  .github {
    flex: none;
    width: 2.5rem;
    height: 2.5rem;
    fill: var(--text);
  }

  /* Discord's blurple and white: the brand's own colours, never themed. */
  .disc {
    display: grid;
    place-items: center;
    flex: none;
    width: 2.5rem;
    height: 2.5rem;
    border-radius: 50%;
    background: #5865f2;
  }

  .disc svg {
    width: 1.5rem;
    fill: #fff;
  }

  .text {
    display: flex;
    flex: 1;
    flex-direction: column;
    gap: 0.2rem;
    min-width: 0;
  }

  .chevron {
    color: var(--text-dim);
    font-size: 1.4rem;
    line-height: 1;
  }

  .sections a {
    display: flex;
    flex-direction: column;
    gap: 0.2rem;
  }

  .sections a,
  .community {
    padding: 0.75rem 0.9rem;
    background: var(--surface);
    border: 1px solid var(--border);
    border-radius: var(--radius-md);
    text-decoration: none;
    transition:
      border-color var(--ease-lift),
      transform var(--ease-lift);
  }

  .sections a:hover,
  .community:hover {
    border-color: var(--accent);
    transform: translateY(-1px);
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

  /* Same card treatment as the section links, but fit-content wide so it does
     not read as a fourth destination. */
  .logout {
    display: flex;
    align-items: center;
    gap: 0.5rem;
    width: fit-content; /* a block-level flex button would otherwise stretch */
    margin-top: 1.5rem;
    padding: 0.75rem 0.9rem;
    background: var(--surface);
    border: 1px solid var(--border);
    border-radius: var(--radius-md);
    color: var(--text);
    font-size: 0.95rem;
    font-weight: 600;
    cursor: pointer;
    transition:
      border-color var(--ease-lift),
      transform var(--ease-lift);
  }

  .logout:hover {
    border-color: var(--accent);
    transform: translateY(-1px);
  }
</style>
