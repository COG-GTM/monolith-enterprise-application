#!/usr/bin/env python3
"""CI client: ask Devin to run the iac-plan-review skill on a PR and map its verdict to an exit code.

Usage: devin_review.py --pr <url> --stage prod|nonprod --report iac-report.json --plan plan.json|cdk.out --out iac-review.md
Env:   DEVIN_API_KEY (required), DEVIN_API_BASE (default https://api.devin.ai), DEVIN_REVIEW_TIMEOUT (s, default 1500)

Exit: 0 APPROVE, 2 BLOCK, 3 ESCALATE, 1 tool/API error (treat as failed gate).
Uses POST /v1/sessions with structured_output_schema and polls GET /v1/sessions/{id}. Stdlib only.
"""
from __future__ import annotations

import argparse
import json
import os
import sys
import time
import urllib.error
import urllib.request

SCHEMA = {
    "type": "object",
    "required": ["verdict", "summary", "findings"],
    "properties": {
        "verdict": {"type": "string", "enum": ["APPROVE", "BLOCK", "ESCALATE"]},
        "summary": {"type": "string"},
        "findings": {
            "type": "array",
            "items": {
                "type": "object",
                "required": ["check", "result", "evidence"],
                "properties": {
                    "check": {"type": "string", "description": "R1..R9 or checker rule id"},
                    "result": {"type": "string", "enum": ["PASS", "BLOCK", "ESCALATE", "NOTE"]},
                    "evidence": {"type": "string"},
                    "resource": {"type": "string"},
                    "remediation": {"type": "string"},
                },
            },
        },
        "exceptions_used": {"type": "array", "items": {"type": "string"}},
    },
}

EXIT = {"APPROVE": 0, "BLOCK": 2, "ESCALATE": 3}


def api(method: str, path: str, body: dict | None = None) -> dict:
    base = os.environ.get("DEVIN_API_BASE", "https://api.devin.ai").rstrip("/")
    req = urllib.request.Request(base + path, method=method, data=json.dumps(body).encode() if body else None,
                                 headers={"Authorization": f"Bearer {os.environ['DEVIN_API_KEY']}", "Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=60) as r:
        return json.load(r)


def render(out: dict, stage: str, report: dict, session_url: str) -> str:
    counts = {s: sum(1 for f in report.get("findings", []) if f.get("severity") == s) for s in ("BLOCK", "WARN", "INFO")}
    n = report.get("resource_changes", report.get("resources", "?"))
    lines = [f"## IaC policy gate ({stage})", "", f"**Verdict: {out['verdict']}**", "",
             f"Deterministic: BLOCK {counts['BLOCK']} · WARN {counts['WARN']} · INFO {counts['INFO']} ({n} resources, policy {report.get('policy', '?')})", "",
             f"AI review ([session]({session_url})): {out.get('summary', '')}", ""]
    for f in out.get("findings", []):
        res = f" `{f['resource']}`" if f.get("resource") else ""
        rem = f" -> {f['remediation']}" if f.get("remediation") else ""
        lines.append(f"- **{f['check']} {f['result']}**{res}: {f['evidence']}{rem}")
    if out.get("exceptions_used"):
        lines += ["", "Exceptions used: " + ", ".join(out["exceptions_used"])]
    if out["verdict"] == "ESCALATE":
        lines += ["", "Architecture review required: an @org/architecture reviewer must approve and add the `arb-approved` label."]
    return "\n".join(lines) + "\n"


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--pr", required=True)
    ap.add_argument("--stage", required=True)
    ap.add_argument("--report", required=True)
    ap.add_argument("--plan", required=True)
    ap.add_argument("--out", required=True)
    args = ap.parse_args()
    if not os.environ.get("DEVIN_API_KEY"):
        sys.stderr.write("DEVIN_API_KEY not set\n")
        return 1

    with open(args.report, encoding="utf-8") as fh:
        report = json.load(fh)
    det = "\n".join(f"[{f.get('severity')}] {f.get('rule') or f.get('id')} {f.get('resource')}: {f.get('message')}" for f in report.get("findings", [])) or "(no findings)"

    prompt = (
        f"Run the /iac-pipeline-guard:iac-plan-review skill for {args.pr} (stage: {args.stage}).\n"
        f"Check out the PR head, regenerate the plan ({args.plan}) if you need to, and perform the AI review section (R1-R9) "
        f"against the PR description, any ADR under docs/adr/, and policy/approved-infra.yaml + policy/exceptions.yaml. "
        f"The deterministic checker already produced these findings; do not re-run it, treat BLOCK findings as final BLOCK:\n{det}\n\n"
        "Do not modify the repository, do not push, do not comment on the PR; the pipeline posts your result. "
        "Return the review as structured output."
    )
    try:
        s = api("POST", "/v1/sessions", {"prompt": prompt, "structured_output_schema": SCHEMA, "tags": ["iac-policy-gate", args.stage],
                                          "title": f"IaC policy gate: {args.pr}", "idempotent": True, "unlisted": True})
    except urllib.error.HTTPError as e:
        sys.stderr.write(f"Devin API error {e.code}: {e.read()[:500]!r}\n")
        return 1
    sid, url = s["session_id"], s.get("url", "")
    print(f"Devin review session: {url}")

    deadline = time.time() + int(os.environ.get("DEVIN_REVIEW_TIMEOUT", "1500"))
    out = None
    while time.time() < deadline:
        d = api("GET", f"/v1/sessions/{sid}")
        so = d.get("structured_output")
        if isinstance(so, dict) and so.get("verdict") in EXIT and d.get("status_enum") in ("finished", "blocked", "expired"):
            out = so
            break
        if d.get("status_enum") in ("finished", "expired") and not so:
            sys.stderr.write("session ended without structured output\n")
            break
        time.sleep(20)
    if out is None:
        out = {"verdict": "ESCALATE", "summary": f"AI review did not complete in time or returned no structured output ({url}); human review required.", "findings": []}
        # append blocking findings so the comment is still useful
        for f in report.get("findings", []):
            if f.get("severity") == "BLOCK":
                out["findings"].append({"check": f.get("rule") or f.get("id"), "result": "BLOCK", "evidence": f.get("message", ""), "resource": f.get("resource", "")})
    if any(f.get("severity") == "BLOCK" for f in report.get("findings", [])):
        out["verdict"] = "BLOCK"
    with open(args.out, "w", encoding="utf-8") as fh:
        fh.write(render(out, args.stage, report, url))
    print(f"Verdict: {out['verdict']}")
    return EXIT[out["verdict"]]


if __name__ == "__main__":
    sys.exit(main())
