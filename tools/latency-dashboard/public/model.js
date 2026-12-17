export function validateState(state) {
  if (!state || state.schema_version !== 1) throw new Error('Unsupported schema version');
  for (const key of ['rankings', 'attempts', 'activity']) {
    if (!Array.isArray(state[key]) || state[key].some(item => !item || typeof item !== 'object' || Array.isArray(item))) {
      throw new Error(`${key} must contain objects`);
    }
  }
  for (const key of ['rankings', 'attempts']) {
    const ids = state[key].map(item => item.id);
    if (new Set(ids).size !== ids.length) throw new Error(`Duplicate ${key} ids`);
  }
  if (state.kpi != null && (typeof state.kpi !== 'object' || Array.isArray(state.kpi) || typeof state.kpi.campaign_id !== 'string' || !state.kpi.campaign_id.trim())) throw new Error('KPI needs a campaign_id');
  if (state.kpi_history != null && (!Array.isArray(state.kpi_history) || !state.kpi)) throw new Error('KPI history needs an array and campaign metadata');
  const history = state.kpi_history || [];
  const historyIds = new Set();
  for (const run of history) {
    if (!run || typeof run !== 'object' || Array.isArray(run) || typeof run.id !== 'string' || !run.id.trim() || typeof run.campaign_id !== 'string' || !run.campaign_id.trim() || !run.measured_at) throw new Error('KPI reading needs id, campaign_id and measured_at');
    if (historyIds.has(run.id)) throw new Error('Duplicate KPI reading ids');
    historyIds.add(run.id);
    for (const key of ['p95_ms', 'p99_ms', 'error_rate']) {
      if (run[key] != null && (typeof run[key] !== 'number' || !Number.isFinite(run[key]) || run[key] < 0 || (key === 'error_rate' && run[key] > 1))) throw new Error('Invalid KPI measurement');
    }
    for (const key of ['endpoints_ok', 'endpoints_total']) {
      if (run[key] != null && (!Number.isInteger(run[key]) || run[key] < 0)) throw new Error('Invalid KPI coverage');
    }
    if (run.endpoints_ok != null && (run.endpoints_total == null || run.endpoints_ok > run.endpoints_total)) throw new Error('Invalid KPI coverage');
    if (run.per_endpoint != null) {
      if (typeof run.per_endpoint !== 'object' || Array.isArray(run.per_endpoint)) throw new Error('Invalid per-endpoint readings');
      for (const sample of Object.values(run.per_endpoint)) {
        if (!sample || typeof sample !== 'object' || Array.isArray(sample)) throw new Error('Invalid endpoint measurement');
        for (const key of ['p95_ms', 'p99_ms', 'errors', 'requests']) {
          if (sample[key] != null && (typeof sample[key] !== 'number' || !Number.isFinite(sample[key]) || sample[key] < 0 || (['errors', 'requests'].includes(key) && !Number.isInteger(sample[key])))) throw new Error('Invalid endpoint measurement');
        }
        if (sample.errors != null && sample.requests != null && sample.errors > sample.requests) throw new Error('Endpoint errors exceed requests');
      }
    }
  }
  const timestamps = [state.updated_at, state.measurement?.window_start, state.measurement?.window_end,
    ...state.activity.map(item => item.at), ...state.attempts.map(item => item.production_check?.checked_at), ...history.map(item => item.measured_at)];
  for (const timestamp of timestamps) {
    if (timestamp == null) continue;
    const match = typeof timestamp === 'string' && /^(\d{4})-(\d\d)-(\d\d)T\d\d:\d\d(?::\d\d(?:\.\d+)?)?(?:Z|[+-]\d\d:?\d\d)$/.exec(timestamp);
    if (!match || !Number.isFinite(Date.parse(timestamp))) {
      throw new Error('Timestamps must be ISO 8601 with a timezone');
    }
    const [, year, month, day] = match.map(Number);
    const days = [31, year % 4 === 0 && (year % 100 !== 0 || year % 400 === 0) ? 29 : 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31];
    if (month < 1 || month > 12 || day < 1 || day > days[month - 1]) throw new Error('Invalid calendar date');
  }
  for (const row of state.rankings) {
    if (typeof row.id !== 'string' || typeof row.name !== 'string') throw new Error('Ranking needs id and name');
    for (const key of ['traffic_per_minute', 'p95_ms', 'p99_ms']) {
      if (row[key] != null && (typeof row[key] !== 'number' || !Number.isFinite(row[key]) || row[key] < 0)) {
        throw new Error(`${key} must be a nonnegative number or null`);
      }
    }
  }
  for (const attempt of state.attempts) {
    if (typeof attempt.id !== 'string' || typeof attempt.title !== 'string') throw new Error('Attempt needs id and title');
    for (const sample of [attempt.before, attempt.after, attempt.production_check]) {
      if (sample == null) continue;
      if (typeof sample !== 'object' || Array.isArray(sample)) throw new Error('Invalid measurement');
      for (const key of ['p95_ms', 'p99_ms']) {
        if (sample[key] != null && (typeof sample[key] !== 'number' || !Number.isFinite(sample[key]) || sample[key] < 0)) {
          throw new Error('Invalid attempt latency');
        }
      }
    }
  }
  return state;
}

export function exposure(row) {
  if (![row.traffic_per_minute, row.p95_ms, row.p99_ms].every(value => typeof value === 'number' && Number.isFinite(value) && value >= 0)) return null;
  return row.traffic_per_minute * (row.p95_ms + row.p99_ms) / 2 / 1000;
}

export function rankedRows(rows, query = '', kind = 'all', sort = 'exposure') {
  return rows.filter(row => (kind === 'all' || row.kind === kind) && row.name.toLowerCase().includes(query.toLowerCase()))
    .sort((a, b) => {
      const left = sort === 'exposure' ? exposure(a) : a[sort];
      const right = sort === 'exposure' ? exposure(b) : b[sort];
      if (left == null) return right == null ? a.name.localeCompare(b.name) : 1;
      if (right == null) return -1;
      return right - left || a.name.localeCompare(b.name);
    });
}
