// History is supplied by the benchmark writer, never inferred from page refreshes.
export function historyRows(state, path = '') {
  return (state.kpi_history || []).filter(run => run.campaign_id === state.kpi?.campaign_id)
    .sort((a, b) => Date.parse(a.measured_at) - Date.parse(b.measured_at))
    .map(run => {
      const sample = path ? run.per_endpoint?.[path] : run;
      const coverage = run.endpoints_total > 0 && run.endpoints_ok != null ? run.endpoints_ok / run.endpoints_total * 100 : null;
      const errorRate = path ? (sample?.requests > 0 && sample.errors != null ? sample.errors / sample.requests : null) : run.error_rate;
      const members = Object.entries(run.per_endpoint || {}).filter(([, value]) => value.p95_ms != null || value.p99_ms != null).map(([name]) => name).sort();
      const partial = path ? !sample || sample.requests == null || sample.requests === 0 || sample.errors == null || sample.errors > 0
        : coverage !== 100 || !members.length || members.length !== run.endpoints_total;
      return { run, at: Date.parse(run.measured_at), p95_ms: sample?.p95_ms ?? null, p99_ms: sample?.p99_ms ?? null,
        error_pct: errorRate == null ? null : errorRate * 100, coverage, partial,
        signatures: Object.fromEntries(['p95_ms', 'p99_ms'].map(metric => [metric, JSON.stringify([
          run.source || state.kpi?.source, run.environment || state.kpi?.environment,
          path || Object.entries(run.per_endpoint || {}).filter(([, value]) => value[metric] != null).map(([name]) => name).sort()
        ])])) };
    });
}

export function historySegments(rows, metric, health = false) {
  const segments = [];
  let current = [];
  let signature;
  for (const row of rows) {
    if (row[metric] == null || (!health && (row.partial || row.signatures[metric] !== signature))) {
      if (current.length) segments.push(current);
      current = [];
    }
    signature = row.signatures[metric];
    if (row[metric] == null) continue;
    if (!health && row.partial) segments.push([row]);
    else current.push(row);
  }
  if (current.length) segments.push(current);
  return segments;
}

export function historyChart(rows, metrics, formatNumber, escape, health = false) {
  const left = 65, right = 830, top = 25, bottom = 180;
  const start = rows[0].at, end = rows.at(-1).at;
  const values = rows.flatMap(row => metrics.map(([key]) => row[key])).filter(value => value != null);
  const peak = values.reduce((max, value) => Math.max(max, value), 1);
  const max = health ? 100 : peak <= Number.MAX_VALUE / 1.15 ? peak * 1.15 : peak;
  const x = at => start === end ? (left + right) / 2 : left + (at - start) / (end - start) * (right - left);
  const y = value => bottom - value / max * (bottom - top);
  const ticks = [0, .5, 1].map(fraction => {
    const value = max * fraction;
    return `<line x1="${left}" x2="${right}" y1="${y(value)}" y2="${y(value)}" class="chart-grid"/><text x="${left - 10}" y="${y(value) + 4}" text-anchor="end">${formatNumber(value)}${health ? '%' : ''}</text>`;
  }).join('');
  const times = [...new Set([start, (start + end) / 2, end])].map(at => `<text x="${x(at)}" y="210" text-anchor="middle">${escape(new Date(at).toISOString().slice(5, 19).replace('T', ' '))}</text>`).join('');
  const lines = metrics.map(([key, label, css]) => {
    const segments = historySegments(rows, key, health).map(segment => segment.length > 1 ? `<polyline class="chart-line ${css}" points="${segment.map(row => `${x(row.at)},${y(row[key])}`).join(' ')}"/>` : '').join('');
    const dots = rows.filter(row => row[key] != null).map(row => `<circle class="chart-dot ${css}${!health && row.partial ? ' partial' : ''}" cx="${x(row.at)}" cy="${y(row[key])}" r="4"><title>${escape(`${row.run.label || 'Reading'} · ${row.run.measured_at} · ${label} ${row[key]}${health ? '%' : ' ms'}${!health && row.partial ? ' · partial/unknown coverage' : ''}`)}</title></circle>`).join('');
    return segments + dots;
  }).join('');
  return `<svg viewBox="0 0 900 230" role="img" aria-label="${health ? 'Error rate and healthy endpoint coverage over time, percent' : 'p95 and p99 latency over time, milliseconds'}. Full values in the readings table below.">${ticks}${times}${lines}</svg>`;
}
