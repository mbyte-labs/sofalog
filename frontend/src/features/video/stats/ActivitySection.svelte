<script>
  // §3.8: plays per month, the daily heatmap, weekdays, time of day, the
  // habit facts and the first play. A year charts its own twelve months. All
  // time charts every play instead: each calendar month over all the years at
  // once, and one bar per year that holds a play. Which one is the server's
  // call — `calendar_months` and `years` are null in a year.
  import StatSection from './StatSection.svelte'
  import StatsBarChart from './StatsBarChart.svelte'
  import PlaysHeatmap from './PlaysHeatmap.svelte'
  import TitleRow from './TitleRow.svelte'
  import { formatDay, formatMonth, formatMonthName, plural } from '../common/format.js'
  import { dayOf } from '../../../lib/time.js'
  import { PARTS, WEEKDAYS_LONG, WEEKDAYS_SHORT } from './labels.js'

  /**
   * @type {{
   *   activity: import('../common/api.js').StatsActivity,
   *   period: string,
   *   isPastYear: boolean,
   * }}
   */
  let { activity, period, isPastYear } = $props()

  const isYear = $derived(period !== 'all')
  // One shape for both month charts: the short axis label, the tooltip title.
  const months = $derived(
    activity.calendar_months
      ? activity.calendar_months.map((m) => ({
          label: formatMonthName(m.month, true),
          title: formatMonthName(m.month),
          plays: m.plays,
        }))
      : activity.months.map((m) => ({
          label: formatMonth(m.month, true),
          title: formatMonth(m.month),
          plays: m.plays,
        })),
  )
  const years = $derived(activity.years ?? [])
  const hasWeekday = $derived(activity.weekday.some((n) => n > 0))

  const tod = $derived.by(() => {
    const t = activity.time_of_day
    if (!t) return null
    const values = PARTS.map((p) => t[p.key])
    const total = values.reduce((s, n) => s + n, 0)
    const dominant = PARTS.find((p) => p.key === t.dominant) ?? PARTS[0]
    return { values, total, dominant, share: Math.round((t[dominant.key] / total) * 100) }
  })

  const facts = $derived.by(() => {
    const out = [{ label: 'Longest streak', value: plural(activity.longest_streak, 'day', 'days') }]
    if (!isPastYear && activity.current_streak != null)
      out.push({ label: 'Current streak', value: plural(activity.current_streak, 'day', 'days') })
    if (activity.tracking_days != null)
      out.push({ label: 'Tracking for', value: plural(activity.tracking_days, 'day', 'days') })
    if (activity.active_days != null)
      out.push({ label: 'Active days', value: plural(activity.active_days, 'day', 'days') })
    return out
  })

  const first = $derived.by(() => {
    const f = activity.first_play
    if (!f) return null
    const date = formatDay(dayOf(f.watched_at))
    return {
      title: f.title,
      sub: f.episode ? `S${f.episode.season}E${f.episode.number} · ${date}` : date,
    }
  })
</script>

<StatSection label="Watch activity" plain>
  <div class="card">
    <p class="card-caption">
      {activity.calendar_months ? 'Plays per month, all years' : `Plays per month in ${period}`}
    </p>
    <StatsBarChart
      labels={months.map((m) => m.label)}
      values={months.map((m) => m.plays)}
      thinLabels
      tooltipLines={(i) => [months[i].title, plural(months[i].plays, 'play', 'plays')]}
      ariaLabel={activity.calendar_months
        ? 'Plays per calendar month, all years'
        : 'Plays per month'}
    />
  </div>

  {#if years.length > 0}
    <div class="card">
      <p class="card-caption">Plays per year</p>
      <StatsBarChart
        labels={years.map((y) => String(y.year))}
        values={years.map((y) => y.plays)}
        autoSkip
        tooltipLines={(i) => [String(years[i].year), plural(years[i].plays, 'play', 'plays')]}
        ariaLabel="Plays per year"
      />
    </div>
  {/if}

  <div class="card">
    <PlaysHeatmap
      heatmap={activity.heatmap}
      caption={isYear ? `Plays per day in ${period}` : 'Plays over the last year'}
    />
  </div>

  {#if hasWeekday}
    <div class="card">
      <p class="card-caption">Plays by weekday</p>
      <StatsBarChart
        labels={WEEKDAYS_SHORT}
        values={activity.weekday}
        height={110}
        tooltipLines={(i) => [WEEKDAYS_LONG[i], plural(activity.weekday[i], 'play', 'plays')]}
        ariaLabel="Plays by weekday"
      />
    </div>
  {/if}

  {#if tod}
    <div class="card">
      <p class="card-caption">Plays by time of day</p>
      <StatsBarChart
        labels={PARTS.map((p) => p.label)}
        values={tod.values}
        height={110}
        tooltipLines={(i) => [
          `${PARTS[i].label} (${PARTS[i].range})`,
          plural(tod.values[i], 'play', 'plays'),
          `${Math.round((tod.values[i] / tod.total) * 100)}%`,
        ]}
        ariaLabel="Plays by time of day"
      />
      <dl class="facts">
        <div class="fact">
          <dt class="fact-label">{tod.dominant.persona}</dt>
          <dd class="fact-value">{tod.share}% {tod.dominant.span}</dd>
        </div>
      </dl>
    </div>
  {/if}

  <div class="card">
    <dl class="facts">
      {#each facts as f (f.label)}
        <div class="fact">
          <dt class="fact-label">{f.label}</dt>
          <dd class="fact-value">{f.value}</dd>
        </div>
      {/each}
    </dl>
  </div>

  {#if first}
    <div class="card">
      <h3 class="sub-label first">{isYear ? `First play of ${period}` : 'Where it all started'}</h3>
      <ul class="row-list">
        <TitleRow title={first.title} sub={first.sub} />
      </ul>
    </div>
  {/if}
</StatSection>

<style>
  .facts {
    margin-top: 0.9rem;
  }

  .card > .facts {
    margin-top: 0;
  }

  dd {
    margin: 0;
  }

  .sub-label.first {
    margin-top: 0;
  }
</style>
