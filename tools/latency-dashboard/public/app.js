import { exposure, rankedRows, validateState } from './model.js';
import { historyRows, historyChart } from './history.js';

const ui = Object.fromEntries([...document.querySelectorAll('[id]')].map(node => [node.id, node]));
let state;
let selected;
let refreshing = false;
let sortChosen = false;
const activeStatuses = new Set(['investigating', 'benchmarking', 'in_progress', 'in_review', 'proposed', 'measured']);
const shippedStatuses = new Set(['shipped', 'merged']);

function escape(value) {
  return String(value ?? '').replace(/[&<>"']/g, character => ({
    '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'
  })[character]);
}

function link(url, label, focusKey = '') {
  try {
    const parsed = new URL(url);
    if (['http:', 'https:'].includes(parsed.protocol)) return `<a href="${escape(parsed.href)}" data-focus="${escape(focusKey)}" target="_blank" rel="noopener noreferrer">${escape(label)} ↗</a>`;
  } catch { /* Invalid and unsafe links are rendered as text. */ }
  return `<span>${escape(label)}</span>`;
}

function number(value, suffix = '') {
  if (typeof value !== 'number' || !Number.isFinite(value)) return '—';
  if (value > 0 && value < 0.01) return `${value.toExponential(1)}${suffix}`;
  const formatted = value.toLocaleString(undefined, { maximumFractionDigits: value < 10 ? 2 : 1 });
  return `${formatted}${suffix}`;
}

function date(value) {
  const parsed = value ? new Date(value) : null;
  if (!parsed || Number.isNaN(parsed.getTime())) return 'Not recorded';
  return parsed.toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' });
}

function label(value) {
  return String(value || 'pending')
    .replaceAll('_', ' ')
    .replace(/^./, character => character.toUpperCase());
}

function renderRankings() {
  const hasExposure = state.rankings.some(row => exposure(row) != null);
  if (!sortChosen) ui.sort.value = !hasExposure && state.rankings.some(row => row.p95_ms != null) ? 'p95_ms' : 'exposure';
  ui['ranking-method'].textContent = !state.rankings.length ? 'Waiting for measurements'
    : hasExposure ? 'Traffic-weighted tail latency available'
    : 'Weighted score unavailable · latency-only comparison';
  const rows = rankedRows(state.rankings, ui.search.value.trim(), ui.kind.value, ui.sort.value);
  ui['rank-count'].textContent = state.rankings.length;
  ui['ranking-rows'].innerHTML = rows.map((row, index) => `<tr${selected === row.id ? ' class="selected"' : ''}>
    <td class="rank">${(ui.sort.value === 'exposure' ? exposure(row) : row[ui.sort.value]) == null ? '—' : index + 1}</td><th scope="row"><button class="path-button" type="button" data-path="${escape(row.id)}" aria-expanded="${selected === row.id}">${escape(row.name)}</button><span class="path-type">${escape(label(row.kind || 'unclassified'))}</span></th>
    <td class="numeric">${number(row.traffic_per_minute)}</td><td class="numeric">${number(row.p95_ms, ' ms')}</td><td class="numeric">${number(row.p99_ms, ' ms')}</td><td class="numeric exposure">${number(exposure(row), ' s/min')}</td></tr>`).join('');
  ui['rank-empty'].hidden = rows.length > 0;
  if (!rows.length) {
    ui['rank-empty'].innerHTML = state.rankings.length
      ? '<span class="empty-icon">⌕</span><h3>No matching paths</h3><p>Try a different search or path type.</p>'
      : '<span class="empty-icon">↗</span><h3>Waiting for the first measurement</h3><p>Endpoints, background jobs and queries will appear here once they have been measured. No synthetic numbers.</p>';
  }
  const detail = rows.find(row => row.id === selected);
  ui['path-detail'].hidden = !detail;
  if (detail) {
    ui['path-detail'].innerHTML = `<div class="detail-heading"><h3>${escape(detail.name)}</h3><button id="close-detail" class="quiet" type="button" aria-label="Close path details">Close ×</button></div><p>${escape(detail.notes || 'No investigation notes yet.')}</p>${detail.evidence_url ? link(detail.evidence_url, 'View measurement evidence', `evidence:${detail.id}`) : '<span class="muted">No trace link recorded</span>'}`;
  }
}

function delta(before, after) {
  if (typeof before !== 'number' || typeof after !== 'number' || before <= 0) return 'Not measured';
  const improvement = (before - after) / before * 100;
  return `${number(Math.abs(improvement), '%')} ${improvement >= 0 ? 'lower' : 'higher'}`;
}

function renderAttempts() {
  const openAttempts = new Set([...ui['attempt-list'].querySelectorAll('details[open]')].map(node => node.dataset.attempt));
  ui['attempt-count'].textContent = state.attempts.length;
  const filter = ui['attempt-filter'].value;
  const attempts = state.attempts.filter(attempt => filter === 'all'
    || (filter === 'active' && activeStatuses.has(attempt.status))
    || (filter === 'shipped' && shippedStatuses.has(attempt.status))
    || (filter === 'dropped' && attempt.status === 'dropped'));
  ui['attempt-list'].innerHTML = attempts.length ? attempts.map(attempt => {
    const before = attempt.before || {};
    const after = attempt.after || {};
    const production = attempt.production_check || {};
    return `<article class="panel attempt"><div class="attempt-heading"><div><span class="small-label">${escape(attempt.target_id || 'EXPERIMENT')}</span><h3>${escape(attempt.title)}</h3></div><span class="phase">${escape(label(attempt.status))}</span></div>
      <div class="comparison"><div><span class="small-label">P95 · BEFORE → AFTER</span><p>${number(before.p95_ms, ' ms')} <span class="arrow">→</span> ${number(after.p95_ms, ' ms')}</p><span class="muted">${delta(before.p95_ms, after.p95_ms)}</span></div><div><span class="small-label">P99 · BEFORE → AFTER</span><p>${number(before.p99_ms, ' ms')} <span class="arrow">→</span> ${number(after.p99_ms, ' ms')}</p><span class="muted">${delta(before.p99_ms, after.p99_ms)}</span></div><div><span class="small-label">PRODUCTION CHECK</span><p class="production-status">${escape(label(production.status || 'pending'))}</p><span class="muted">${production.checked_at ? date(production.checked_at) : production.status && production.status !== 'pending' ? 'Check time not recorded' : 'Not yet verified in production'}</span></div></div>
      <div class="attempt-notes"><p><strong>Cost / trade-off</strong> ${escape(attempt.tradeoff || 'Not documented yet.')}</p>${attempt.notes ? `<p><strong>Finding</strong> ${escape(attempt.notes)}</p>` : ''}${production.notes ? `<p><strong>Production</strong> ${escape(production.notes)}</p>` : ''}${production.p95_ms != null || production.p99_ms != null ? `<p><strong>Production latency</strong> p95 ${number(production.p95_ms, ' ms')} · p99 ${number(production.p99_ms, ' ms')}</p>` : ''}</div>
      <div class="attempt-footer">${attempt.pr_url ? link(attempt.pr_url, 'Open pull request', `pr:${attempt.id}`) : '<span class="muted">No pull request yet</span>'}<details data-attempt="${escape(attempt.id)}"${openAttempts.has(attempt.id) ? ' open' : ''}><summary>Reproduce measurement</summary><pre>${escape(attempt.reproduction || 'Reproduction steps have not been recorded.')}</pre></details></div></article>`;
  }).join('') : `<div class="panel empty compact"><h3>${state.attempts.length ? 'No fixes match this status' : 'Every experiment, including the ones we drop'}</h3><p>${state.attempts.length ? 'Choose another status to see more.' : 'Before / after measurements, trade-offs, pull requests and production checks will be tracked here.'}</p></div>`;
}

function renderHistory() {
  const kpi = state.kpi || {};
  const runs = historyRows(state);
  const paths = [...new Set(runs.flatMap(row => Object.keys(row.run.per_endpoint || {})))].sort();
  const options = '<option value="">Aggregate KPI</option>' + paths.map(path => `<option value="${escape(path)}">${escape(path)}</option>`).join('');
  const chosen = ui['kpi-path'].value;
  if (ui['kpi-path'].innerHTML !== options) {
    ui['kpi-path'].innerHTML = options;
    ui['kpi-path'].value = paths.includes(chosen) ? chosen : '';
  }
  const path = ui['kpi-path'].value;
  const rows = historyRows(state, path);
  ui['kpi-title'].textContent = kpi.title || kpi.name || 'Latency over time';
  ui['kpi-context'].textContent = kpi.campaign_id
    ? `${kpi.method || 'Endpoint-percentile average'} · ${kpi.source || 'Source not recorded'} · ${kpi.environment || 'Environment not recorded'} · Campaign: ${kpi.campaign_id}. ${kpi.notes || ''}`
    : 'Waiting for the reset campaign and its master baseline.';
  ui['kpi-empty'].hidden = rows.length > 0;
  ui['kpi-plots'].hidden = !rows.length;
  ui['kpi-readings'].hidden = !rows.length;
  const warnings = [];
  if (rows.length === 1) warnings.push('First reading only — another comparable reading is needed for a trend.');
  if (rows.some(row => row.partial)) warnings.push('Some readings have partial or unknown coverage; do not compare them as whole-application improvements.');
  if (rows.some(row => row.error_pct > 0)) warnings.push('Requests failed in this window; latency percentiles cover successful responses only.');
  ui['kpi-warning'].textContent = warnings.join(' ');
  ui['kpi-warning'].hidden = !warnings.length;
  if (!rows.length) return;
  ui['kpi-chart'].innerHTML = historyChart(rows, [['p95_ms', 'p95', 'p95'], ['p99_ms', 'p99', 'p99']], number, escape);
  ui['kpi-health'].innerHTML = historyChart(rows, [['error_pct', 'Request errors', 'errors'], ['coverage', 'Healthy endpoints', 'coverage']], number, escape, true);
  ui['kpi-rows'].innerHTML = rows.map(row => `<tr><td>${escape(new Date(row.at).toISOString())}</td><th scope="row">${escape(row.run.label || 'Reading')}<span class="path-type">${escape(row.run.revision || 'Revision not recorded')}</span></th><td class="numeric">${row.p95_ms == null ? '—' : escape(row.p95_ms)}</td><td class="numeric">${row.p99_ms == null ? '—' : escape(row.p99_ms)}</td><td class="numeric">${number(row.error_pct, '%')}</td><td>${row.run.endpoints_ok == null || row.run.endpoints_total == null ? 'Unknown' : `${row.run.endpoints_ok} / ${row.run.endpoints_total}`}${row.partial ? ' · partial/unknown coverage' : ''}</td><td class="kpi-evidence">${escape(row.run.notes || 'No reading notes')}<p>${escape(row.run.source || kpi.source || 'Source not recorded')} · ${escape(row.run.environment || kpi.environment || 'Environment not recorded')}</p>${row.run.pr_url ? link(row.run.pr_url, 'Pull request', `kpi-pr:${row.run.id}`) : 'No pull request'}</td></tr>`).join('');
}

function updateFreshness() {
  const updated = state?.updated_at ? new Date(state.updated_at).getTime() : NaN;
  const stale = Number.isFinite(updated) && Date.now() - updated > 24 * 60 * 60 * 1000;
  ui.updated.textContent = `Data updated ${date(state?.updated_at)}${stale ? ' · more than 24h old' : ''}`;
}

function render() {
  const focused = document.activeElement;
  const focusPath = focused?.dataset.path;
  const focusAttempt = focused?.closest('details[data-attempt]')?.dataset.attempt;
  const focusId = focused?.id;
  const focusKey = focused?.dataset.focus;
  const measurement = state.measurement || {};
  ui.phase.textContent = label(state.phase);
  updateFreshness();
  ui.summary.textContent = state.summary || 'Follow the latest measurements and optimization experiments.';
  const trafficKnown = state.rankings.filter(row => typeof row.traffic_per_minute === 'number');
  const cards = [
    ['Paths tracked', number(state.rankings.length), 'Endpoints, jobs and queries'],
    ['Measured traffic', trafficKnown.length ? number(trafficKnown.reduce((sum, row) => sum + row.traffic_per_minute, 0), ' /min') : '—', `${trafficKnown.length} of ${state.rankings.length} paths report traffic`],
    ['Active fixes', number(state.attempts.filter(attempt => activeStatuses.has(attempt.status)).length), 'Investigation through review'],
    ['Production verified', number(state.attempts.filter(attempt => attempt.production_check?.status === 'improved').length), 'Improvement confirmed after shipping']
  ];
  ui.metrics.innerHTML = cards.map(([title, value, note]) => `<article class="metric"><h2>${title}</h2><p>${value}</p><span>${note}</span></article>`).join('');
  ui['source-label'].textContent = `${label(measurement.source)} · ${label(measurement.environment || 'unknown environment')}`;
  ui['source-details'].innerHTML = `<dl><div><dt>Source</dt><dd>${escape(label(measurement.source))}</dd></div><div><dt>Environment</dt><dd>${escape(label(measurement.environment || 'unknown'))}</dd></div><div><dt>Observation window</dt><dd>${date(measurement.window_start)} → ${date(measurement.window_end)}</dd></div><div><dt>Source ranking method</dt><dd>${escape(measurement.ranking_method || 'Not documented')}</dd></div></dl><p>${escape(measurement.notes || 'No additional context recorded.')}</p><p class="muted">The priority queue uses the tail-exposure formula shown below it. Local benchmarks are not production traces.</p>`;
  renderRankings();
  renderAttempts();
  renderHistory();
  ui['activity-list'].innerHTML = [...state.activity].sort((a, b) => (Date.parse(b.at) || 0) - (Date.parse(a.at) || 0)).slice(0, 30).map(entry => `<li><time>${date(entry.at)}</time><span>${escape(entry.message)}</span></li>`).join('') || '<li class="muted">No activity recorded yet.</li>';
  if (!focused?.isConnected) {
    const target = focusPath ? [...ui['ranking-rows'].querySelectorAll('[data-path]')].find(node => node.dataset.path === focusPath)
      : focusAttempt ? [...ui['attempt-list'].querySelectorAll('details')].find(node => node.dataset.attempt === focusAttempt)?.querySelector('summary')
      : focusKey ? [...document.querySelectorAll('[data-focus]')].find(node => node.dataset.focus === focusKey)
      : document.getElementById(focusId);
    (target || ui.main).focus({ preventScroll: true });
  }
}

async function refresh() {
  if (refreshing) return;
  refreshing = true;
  const restoreRefreshFocus = document.activeElement === ui.refresh;
  ui.refresh.disabled = true;
  ui.refresh.textContent = '↻ Refreshing…';
  try {
    const response = await fetch('/api/state', { cache: 'no-store', signal: AbortSignal.timeout(10000) });
    const result = await response.json();
    if (!response.ok) throw new Error(result.error || `Data unavailable (${response.status})`);
    validateState(result.state);
    state = result.state;
    render();
    ui.error.hidden = true;
    ui['last-read'].textContent = `Last read ${date(result.read_at)}`;
  } catch (error) {
    if (state) updateFreshness();
    ui.error.textContent = `${error.message}. ${state ? 'Showing the last successfully loaded data.' : 'Refresh to try again.'}`;
    ui.error.hidden = false;
    if (!state) {
      ui.phase.textContent = 'Data unavailable';
      ui.summary.textContent = 'No measurements can be displayed until the shared data is available.';
    }
  } finally {
    refreshing = false;
    ui.refresh.disabled = false;
    ui.refresh.textContent = '↻ Refresh data';
    if (restoreRefreshFocus && (document.activeElement === document.body || document.activeElement === ui.main)) {
      ui.refresh.focus({ preventScroll: true });
    }
  }
}

ui.refresh.addEventListener('click', refresh);
ui.sort.addEventListener('input', () => { sortChosen = true; });
for (const control of [ui.search, ui.kind, ui.sort]) {
  control.addEventListener('input', () => { if (state) renderRankings(); });
}
ui['attempt-filter'].addEventListener('change', () => { if (state) renderAttempts(); });
ui['kpi-path'].addEventListener('change', () => { if (state) renderHistory(); });
ui['ranking-rows'].addEventListener('click', event => {
  const button = event.target.closest('[data-path]');
  if (!button) return;
  selected = selected === button.dataset.path ? undefined : button.dataset.path;
  renderRankings();
  [...ui['ranking-rows'].querySelectorAll('[data-path]')].find(node => node.dataset.path === button.dataset.path)?.focus();
});
ui['path-detail'].addEventListener('click', event => {
  if (!event.target.closest('#close-detail')) return;
  const previous = selected;
  selected = undefined;
  renderRankings();
  [...ui['ranking-rows'].querySelectorAll('[data-path]')].find(node => node.dataset.path === previous)?.focus();
});
setInterval(() => { if (ui['auto-refresh'].checked && !document.hidden) refresh(); }, 15000);
setInterval(() => { if (state) updateFreshness(); }, 60000);
document.addEventListener('visibilitychange', () => { if (!document.hidden && ui['auto-refresh'].checked) refresh(); });
refresh();
