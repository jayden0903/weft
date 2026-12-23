#!/usr/bin/env python3
"""Evaluates the [weft-ab] lines of a server log: python3 scripts/ab.py <log> [skip-first-pairs]

Prints per phase: ms with the switches off, on, and the paired difference with a 95 % interval.
Pairs with a tick above 4x the median tick (saves, joins, GC) are dropped on both sides alike.
"""
import json, math, re, statistics as st, sys

log, skip = sys.argv[1], int(sys.argv[2]) if len(sys.argv) > 2 else 15
pairs = {}
for line in open(log, errors="replace"):
    m = re.search(r"\[weft-ab\] (\{.*\})", line)
    if m:
        d = json.loads(m.group(1))
        pairs.setdefault(d["pair"], {})[d["on"]] = d
full = [p for k, p in sorted(pairs.items()) if len(p) == 2][skip:]
if len(full) < 5:
    sys.exit(f"only {len(full)} complete pairs")
limit = 4 * st.median([s["tick"] for p in full for s in p.values()])
kept = [p for p in full if max(s["max"] for s in p.values()) <= limit]
print(f"{len(kept)} pairs, {len(full) - len(kept)} dropped (a tick above {limit:.1f} ms)")
print(f"{'phase':<16}{'off':>9}{'on':>9}{'saved':>9}{'+-95%':>8}{'saved %':>9}")
for key in [k for k in kept[0][True] if k not in ("pair", "on", "max")]:
    off, on = [p[False][key] for p in kept], [p[True][key] for p in kept]
    if max(st.mean(off), st.mean(on)) < 0.002:
        continue
    d = [a - b for a, b in zip(off, on)]
    err = 1.98 * st.stdev(d) / math.sqrt(len(d))
    mark = " " if abs(st.mean(d)) > err else "?"  # ? = not resolved
    print(f"{key:<16}{st.mean(off):>9.3f}{st.mean(on):>9.3f}{st.mean(d):>9.3f}{err:>8.3f}{100 * st.mean(d) / max(st.mean(off), 1e-9):>8.1f}%{mark}")
