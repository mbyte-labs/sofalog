<script>
  // The IMDb stack of a details page's "Ratings" row (D-042): a divider, then
  // IMDb's mark, score and vote count beside TMDB's. The page renders it only
  // when the server says IMDb ratings are on and the title has an IMDb id; the
  // score itself is this component's own request, so the page never waits on
  // it. The server answers from its cache and asks OMDb only when that is a
  // day old; a request that fails leaves the dash.
  import { IMDB_PATH } from '../../../../lib/brandMarks.js'
  import { getIMDbRating } from '../api.js'
  import BrandIcon from './BrandIcon.svelte'

  /**
   * `imdbId` is the title's own IMDb id — or, with `season` and `episode`, the
   * owning SHOW's: an episode is looked up by its position.
   *
   * @type {{ imdbId: string, season?: number, episode?: number }}
   */
  let { imdbId, season, episode } = $props()

  /** @type {import('../api.js').IMDbRating | null} */
  let score = $state(null)
  let seq = 0

  $effect(() => {
    const params = { imdbId, season, episode }
    const mine = ++seq
    score = null
    getIMDbRating(params)
      .then((got) => {
        if (mine === seq) score = got
      })
      .catch(() => {
        // Nothing to say: the dash stays, and the next view asks again.
      })
  })
</script>

<div class="score-divider" aria-hidden="true"></div>
<div class="score">
  <span class="score-logo imdb-logo">
    <BrandIcon path={IMDB_PATH} size={36} label="IMDb" />
  </span>
  {#if score?.rating != null}
    <span class="score-value">{score.rating.toFixed(1)}</span>
  {:else}
    <span class="score-value pending">—</span>
  {/if}
  {#if score?.votes != null}
    <span class="score-votes">{score.votes.toLocaleString()} votes</span>
  {:else if score?.fetched_at != null}
    <span class="score-votes pending">{score.rating != null ? 'no votes' : 'no rating'}</span>
  {:else}
    <span class="score-votes pending">&nbsp;</span>
  {/if}
</div>
