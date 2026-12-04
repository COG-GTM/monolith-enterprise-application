import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtemp, writeFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { request } from 'node:http';
import { dashboardServer } from './server.mjs';
import { exposure, rankedRows, validateState } from './public/model.js';

const initial = { schema_version: 1, rankings: [], attempts: [], activity: [] };

test('traffic-weighted tails prioritize high-volume paths; unknowns never become zero', () => {
  const slow = { id: 'slow', name: '/slow', kind: 'endpoint', p95_ms: 1000, p99_ms: 2000, traffic_per_minute: 1 };
  const busy = { id: 'busy', name: '/busy', kind: 'endpoint', p95_ms: 100, p99_ms: 200, traffic_per_minute: 100 };
  const unknown = { id: 'unknown', name: 'unknown', kind: 'query', p95_ms: null, p99_ms: null, traffic_per_minute: null };
  const zero = { ...slow, id: 'zero', name: 'zero', traffic_per_minute: 0 };
  assert.equal(exposure(busy), 15);
  assert.equal(exposure(unknown), null);
  assert.equal(exposure(zero), 0);
  assert.deepEqual(rankedRows([unknown, slow, zero, busy]).map(row => row.id), ['busy', 'slow', 'zero', 'unknown']);
  assert.deepEqual(rankedRows([slow, busy], '', 'all', 'p99_ms').map(row => row.id), ['slow', 'busy']);
  assert.deepEqual(rankedRows([slow, busy, unknown], 'BUS', 'endpoint').map(row => row.id), ['busy']);
  assert.deepEqual(rankedRows([slow, busy, unknown], '', 'query').map(row => row.id), ['unknown']);
});

test('schema rejects unsupported versions and invalid measurements but accepts missing metrics', () => {
  assert.equal(validateState(initial), initial);
  for (const invalid of [null, {}, { ...initial, schema_version: 2 }, { ...initial, attempts: [null] }, { ...initial, rankings: [{ id: 'a', name: 'a', p95_ms: -1 }] }, { ...initial, rankings: [{ id: 'a', name: 'a', traffic_per_minute: '12' }] }, { ...initial, attempts: [{ id: 'a', title: 'a', after: { p95_ms: -1 } }] }]) {
    assert.throws(() => validateState(invalid));
  }
  assert.doesNotThrow(() => validateState({ ...initial, rankings: [{ id: 'a', name: 'a', p95_ms: null }] }));
  assert.throws(() => validateState({ ...initial, rankings: [{ id: 'a', name: 'one' }, { id: 'a', name: 'two' }] }));
  assert.throws(() => validateState({ ...initial, attempts: [{ id: 'a', title: 'one' }, { id: 'a', title: 'two' }] }));
  assert.throws(() => validateState({ ...initial, updated_at: '2026-12-04T13:00:00' }));
  assert.doesNotThrow(() => validateState({ ...initial, updated_at: '2026-12-04T13:00:00+00:00' }));
  assert.doesNotThrow(() => validateState({ ...initial, updated_at: '2026-12-04T13:00Z' }));
  assert.doesNotThrow(() => validateState({ ...initial, updated_at: '2026-12-04T13:00:00+0000' }));
  assert.throws(() => validateState({ ...initial, updated_at: '2026-02-30T13:00:00Z' }));
});

test('API reads current state, rejects corruption, and never exposes arbitrary files or writes', async t => {
  const folder = await mkdtemp(join(tmpdir(), 'latency-dashboard-test-'));
  const stateFile = join(folder, 'state.json');
  const server = dashboardServer({ stateFile });
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  const base = `http://127.0.0.1:${server.address().port}`;
  t.after(async () => {
    server.closeAllConnections();
    await new Promise(resolve => server.close(resolve));
    await rm(folder, { recursive: true, force: true });
  });
  assert.equal((await fetch(`${base}/api/state`)).status, 503);
  const malformedStatus = await new Promise((resolve, reject) => {
    const call = request(`${base}/`, { path: 'http://[' }, response => {
      response.resume();
      resolve(response.statusCode);
    });
    call.on('error', reject);
    call.end();
  });
  assert.equal(malformedStatus, 400);
  await writeFile(stateFile, JSON.stringify(initial));
  const response = await fetch(`${base}/api/state`);
  assert.equal(response.headers.get('cache-control'), 'no-store');
  assert.deepEqual((await response.json()).state, initial);
  await writeFile(stateFile, JSON.stringify({ ...initial, summary: 'New measurement' }));
  assert.equal((await (await fetch(`${base}/api/state`)).json()).state.summary, 'New measurement');
  await writeFile(stateFile, '{invalid json');
  assert.equal((await fetch(`${base}/api/state`)).status, 503);
  assert.equal((await fetch(`${base}/server.mjs`)).status, 404);
  await writeFile(stateFile, JSON.stringify({ ...initial, summary: 'x'.repeat(5 * 1024 * 1024) }));
  assert.equal((await fetch(`${base}/api/state`)).status, 503);
  await writeFile(stateFile, JSON.stringify(initial));
  assert.equal((await fetch(`${base}/api/state`)).status, 200);
  assert.equal((await fetch(`${base}/api/state`, { method: 'POST', body: '{}' })).status, 405);
  const page = await fetch(base);
  assert.equal(page.status, 200);
  assert.match(page.headers.get('content-security-policy'), /script-src 'self'/);
  for (const asset of ['/app.js', '/model.js', '/styles.css', '/icon.svg', '/icon-192.png', '/icon-512.png', '/manifest.webmanifest']) {
    assert.equal((await fetch(`${base}${asset}`)).status, 200, asset);
  }
});
