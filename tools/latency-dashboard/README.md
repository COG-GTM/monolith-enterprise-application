# Monolith latency workbench

A dependency-free, read-only dashboard, separate from the Java application. Requires Node.js 20+; no database, package installation, build step, API credentials or Java changes.

```sh
cd tools/latency-dashboard
npm start
# http://localhost:3100
npm test
```

`PORT` changes the listener. `LATENCY_STATE_FILE` selects the JSON file; by default it reads `~/memory/latency_ea4186/files/latency/state.json`. The JSON is **not** bundled or committed. The API rereads it on every request (5 MiB maximum). Write updates atomically to avoid partially written JSON. Missing or invalid data produces an explicit error; the browser keeps the last successfully loaded snapshot, labelled as such. No results are invented.

## Updating the dashboard

1. The ranking/fix session updates the shared state below and calls `memory_sync`.
2. It messages the dashboard's managing Devin session to call `memory_sync` too. Memory checkouts are per-VM, not a network filesystem; browser refresh cannot synchronize another VM's checkout.
3. The dashboard rereads the local file every 15 seconds while visible. **Refresh data** reads it immediately; the checkbox pauses automatic refresh. No rebuild/redeploy is needed for data-only updates.

The deployed App is protected by Devin's organization authentication. It exposes the contents of the selected JSON to authorized App viewers; do not put secrets or personal data in that file. There are no write endpoints. The session that manages the App must remain unarchived; visits wake a sleeping session, but archiving it takes the App offline.

## State contract (version 1)

Unknown fields are accepted for forward-compatible additions. Arrays are required even when empty. Timestamps use ISO 8601 with timezone. Latencies are milliseconds, traffic is **executions/requests per minute**, and missing numeric measurements are `null`, never zero. `updated_at` is the data timestamp, not the browser's read time. The UI labels snapshots older than 24 hours.

```json
{
  "schema_version": 1,
  "project": {
    "name": "Monolith enterprise application",
    "repository": "https://github.com/COG-GTM/monolith-enterprise-application"
  },
  "updated_at": null,
  "phase": "awaiting_measurements",
  "summary": "Waiting for measured results.",
  "measurement": {
    "source": "pending",
    "environment": "unknown",
    "window_start": null,
    "window_end": null,
    "ranking_method": "traffic_per_minute × (p95_ms + p99_ms) / 2",
    "notes": "Describe trace coverage, sample size, benchmark method and limitations."
  },
  "rankings": [],
  "attempts": [],
  "activity": []
}
```

### `rankings[]`

| Field | Meaning |
| --- | --- |
| `id`, `name` | Required strings; stable unique identifier and readable operation |
| `kind` | `endpoint`, `job`, or `query` |
| `traffic_per_minute` | Number or null; use null when real traffic is unavailable |
| `p95_ms`, `p99_ms` | Nonnegative numbers or null |
| `notes` | Root-cause/evidence notes shown when a path is selected |
| `evidence_url` | Optional http(s) trace or benchmark evidence URL |

The queue sorts by `traffic_per_minute × (p95_ms + p99_ms) / 2 / 1000`, displayed as **tail exposure (s/min)**. This is a prioritization proxy, **not** an estimate of aggregate observed waiting time. Missing input leaves exposure unknown and sorted last. Traffic-zero paths have exposure zero. Source ranking methods and limitations remain visible in Measurement context. Filters and alternate p95/p99/traffic sorts do not mutate the source data.

When all traffic-weighted exposures are unknown but measured p95 values exist, the initial view uses p95 instead and labels the comparison as latency-only. Choosing a sort explicitly preserves that choice across refreshes; unknown traffic is never invented to make a ranking possible.

### `attempts[]`

| Field | Meaning |
| --- | --- |
| `id`, `title` | Required strings |
| `target_id` | The associated ranking's stable id |
| `status` | `proposed`, `investigating`, `benchmarking`, `in_progress`, `measured`, `in_review`, `merged`, `shipped`, `dropped` |
| `before`, `after` | Objects with `p95_ms`, `p99_ms` (number or null) |
| `pr_url` | Optional http(s) pull-request URL |
| `tradeoff` | Cost such as cache staleness, extra memory or write overhead |
| `reproduction` | Text/commands to reproduce the paired measurement |
| `notes` | Outcome, including why an experiment was dropped |
| `production_check` | `{ "status": "pending", "checked_at": null, "p95_ms": null, "p99_ms": null, "notes": "" }` |

Production check statuses: `pending`, `improved`, `unchanged`, `regressed`, `unavailable`. Only `improved` counts as production verified. A merged/shipped PR is **not** automatically verified. Before/after deltas are comparable only with the same workload and methodology; record them in `reproduction`.

### Reset-aware latency KPI history

Optional fields (schema 1 remains backward compatible):

```json
{
  "kpi": {
    "campaign_id": "fresh-baseline-campaign",
    "title": "Latency over time",
    "method": "Equal-weight mean of per-endpoint p95/p99",
    "source": "local benchmark",
    "environment": "fixed local workload",
    "notes": "Real traffic weights unavailable; successful responses only."
  },
  "kpi_history": [
    {
      "id": "baseline-run",
      "campaign_id": "fresh-baseline-campaign",
      "measured_at": "2026-12-15T18:00:00Z",
      "label": "master baseline",
      "revision": "full commit SHA",
      "p95_ms": null,
      "p99_ms": null,
      "error_rate": null,
      "endpoints_ok": 0,
      "endpoints_total": 5,
      "per_endpoint": {},
      "notes": "Illustrative schema only, not a measurement",
      "pr_url": null
    }
  ]
}
```

The writer appends measured readings, not browser polls; same workload, sources and
weights must be used within a campaign. A reset starts a new `campaign_id` and a
master baseline; old campaigns are excluded from the chart and readings table.
Each `per_endpoint` maps a path to `{p95_ms, p99_ms, errors, requests}` (nonnegative
numbers or null; counts are integers). Optional per-reading `source` and
`environment` override campaign labels and break latency lines when changed.
Each reading has a unique nonempty `id`, campaign ID, and timezone-qualified
`measured_at`; points are sorted by measurement time, not spacing or file order.
Error rates are fractions from 0 to 1; healthy endpoint coverage is a count/total.

Aggregate and individual-path views show p95/p99 in milliseconds, a separate
error/coverage percentage plot, and an accessible table with revision, notes and
safe PR links. Missing values are gaps, zero stays zero, and one reading is a
point, not an invented trend. Partial/unknown endpoint coverage is shown as
hollow, unconnected latency points; changing successful endpoint sets also
breaks lines. These endpoint-percentile averages are **not pooled request
percentiles**, nor production improvements. The renderer computes no aggregate
or performance delta from incomplete readings. Do not put real customer or
employee data in history.

### `activity[]`

Objects with `at` (ISO timestamp) and `message` (plain text). The newest 30 are displayed. Strings render as text; links only accept HTTP(S).

## Verification and deployment

`npm test` covers traffic weighting, unknown vs zero measurements, sorting/filtering, validation, live file updates, safe asset routing, missing/corrupt state and read-only HTTP behavior. Browser verification additionally exercises refresh, filters, detail expansion, fix comparisons, unsafe strings/links, error recovery and mobile layout against an isolated test state file.

There is no dev server/build artifact: `npm start` is the production server. Start it on a free port, commit the app, and register that port with `deploy_devin_app`. Use another port for subsequent code deployments so the previous version stays up until traffic switches. No service worker is registered.
