#!/usr/bin/env python3
"""Closed-loop HTTP latency benchmark: p50/p95/p99 per path, keep-alive connections.

Usage: bench.py [--base http://localhost:8090] [--concurrency 10] [--requests 3000] [--warmup 500] [--seed 0] PATH...
A PATH may contain {id} with a range suffix, e.g. /client/{id}@1-2000: each request picks a
uniformly random id in that range, seeded by --seed (default 0) so runs are repeatable;
warmup and timed requests draw different ids.
"""
import argparse
import http.client
import json
import random
import threading
import time
from urllib.parse import urlparse


def worker(host, port, path, count, out, errors, seed):
    rng = random.Random(seed)
    template, _, id_range = path.partition("@")
    lo, _, hi = id_range.partition("-")
    conn = http.client.HTTPConnection(host, port, timeout=30)
    for _ in range(count):
        target = template.replace("{id}", str(rng.randint(int(lo), int(hi)))) if id_range else template
        start = time.perf_counter()
        try:
            conn.request("GET", target)
            resp = conn.getresponse()
            resp.read()
            ok = resp.status == 200
        except Exception:
            conn.close()
            conn = http.client.HTTPConnection(host, port, timeout=30)
            ok = False
        if ok:
            out.append((time.perf_counter() - start) * 1000)
        else:
            errors.append(1)
    conn.close()


def run(host, port, path, concurrency, total, seed):
    out, errors, threads = [], [], []
    began = time.perf_counter()
    for i in range(concurrency):
        count = total // concurrency + (1 if i < total % concurrency else 0)
        t = threading.Thread(target=worker, args=(host, port, path, count, out, errors, "%s-%d" % (seed, i)))
        t.start()
        threads.append(t)
    for t in threads:
        t.join()
    elapsed = time.perf_counter() - began
    out.sort()
    if not out:
        return {"path": path, "requests": 0, "errors": len(errors), "rps": 0.0, "p50_ms": None, "p95_ms": None, "p99_ms": None}
    pct = lambda q: round(out[min(len(out) - 1, int(q * len(out)))], 2)
    return {"path": path, "requests": len(out), "errors": len(errors),
            "rps": round(len(out) / elapsed, 1), "p50_ms": pct(0.50),
            "p95_ms": pct(0.95), "p99_ms": pct(0.99)}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default="http://localhost:8090")
    ap.add_argument("--concurrency", type=int, default=10)
    ap.add_argument("--requests", type=int, default=3000)
    ap.add_argument("--warmup", type=int, default=500)
    ap.add_argument("--seed", type=int, default=0)
    ap.add_argument("paths", nargs="+")
    args = ap.parse_args()
    for path in args.paths:
        template, sep, id_range = path.partition("@")
        lo, _, hi = id_range.partition("-")
        if ("{id}" in template) != bool(sep) or (sep and not (lo.isdigit() and hi.isdigit() and int(lo) <= int(hi))):
            ap.error("invalid id range in %s" % path)
    url = urlparse(args.base)
    for path in args.paths:
        run(url.hostname, url.port, path, args.concurrency, args.warmup, "warmup-%d" % args.seed)
        print(json.dumps(run(url.hostname, url.port, path, args.concurrency, args.requests, "timed-%d" % args.seed)))


if __name__ == "__main__":
    main()
