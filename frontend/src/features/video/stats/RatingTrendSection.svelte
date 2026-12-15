<script>
  // §3.5: the average rating per month on a fixed 0–10 scale, and the last
  // 90 days against everything before. A year charts its own twelve months.
  // All time charts every rating instead: each calendar month over all the
  // years at once, and a second chart with one bar per year that holds a
  // rating. Which one is the server's call — `calendar_months` and `years`
  // are null in a year.
  import StatSection from './StatSection.svelte'
  import StatsBarChart from './StatsBarChart.svelte'
  import { formatMonth, formatMonthName, plural, signedDelta } from '../common/format.js'
  import { trendVerdict } from './labels.js'

  /** @type {{ trend: import('../common/api.js').StatsRatingTrend, period: string, isPastYear: boolean }} */
  let { trend, period, isPastYear } = $props()

  /** @param {number | null} average @param {number} count */
  const body = (average, count) =>
    average == null
      ? 'No ratings'
      : `${average.toFixed(1)} avg · ${plural(count, 'rating', 'ratings')}`

  // One shape for both month charts: the short axis label, the tooltip title.
  const months = $derived(
    trend.calendar_months
      ? trend.calendar_months.map((m) => ({
          label: formatMonthName(m.month, true),
          title: formatMonthName(m.month),
          count: m.count,
          average: m.average,
        }))
      : trend.months.map((m) => ({
          label: formatMonth(m.month, true),
          title: formatMonth(m.month),
          count: m.count,
          average: m.average,
        })),
  )
  const years = $derived(trend.years ?? [])

  /** @param {import('../common/api.js').StatsRatingSample} s */
  const sample = (s) => (s.average == null ? `— (0)` : `${s.average.toFixed(1)} avg (${s.count})`)
</script>

<StatSection
  label="Ratings over time"
  caption={trend.calendar_months
    ? 'Average rating per calendar month, all years (movies & shows)'
    : 'Average rating per month (movies & shows)'}
>
  <StatsBarChart
    labels={months.map((m) => m.label)}
    values={months.map((m) => m.average ?? 0)}
    fixedMax={10}
    thinLabels
    tooltipLines={(i) => [months[i].title, body(months[i].average, months[i].count)]}
    ariaLabel={trend.calendar_months
      ? 'Average rating per calendar month, all years'
      : 'Average rating per month'}
  />
  {#if years.length > 0}
    <p class="card-caption per-year">Average rating per year</p>
    <StatsBarChart
      labels={years.map((y) => String(y.year))}
      values={years.map((y) => y.average)}
      fixedMax={10}
      autoSkip
      tooltipLines={(i) => [String(years[i].year), body(years[i].average, years[i].count)]}
      ariaLabel="Average rating per year"
    />
  {/if}
  <dl class="facts">
    <div class="fact">
      <dt class="fact-label">{isPastYear ? `Last 90 days of ${period}` : 'Last 90 days'}</dt>
      <dd class="fact-value">{sample(trend.recent)}</dd>
    </div>
    <div class="fact">
      <dt class="fact-label">Before that</dt>
      <dd class="fact-value">{sample(trend.earlier)}</dd>
    </div>
    {#if trend.delta != null && trend.verdict != null}
      <div class="fact">
        <dt class="fact-label">{trendVerdict(trend.verdict)}</dt>
        <dd class="fact-value delta" class:up={trend.delta > 0} class:down={trend.delta < 0}>
          {signedDelta(trend.delta)}
        </dd>
      </div>
    {/if}
  </dl>
</StatSection>

<style>
  .facts {
    margin-top: 1rem;
  }

  .per-year {
    margin-top: 1.25rem;
  }

  dd {
    margin: 0;
  }
</style>
