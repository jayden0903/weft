#!/usr/bin/env python3
"""Evaluates the [weft-ab-each] lines of a server log: python3 scripts/ab-each.py <log> [skip-first-rounds] [phase ...]

Prints the mean of each side per phase, and what each side costs against all switches on (paired by round, 95 % interval).
Rounds with a block above 1.5x the median one (joins, or something else on the machine) are dropped.
"""
import json, math, re, statistics as st, sys

log, skip = sys.argv[1], int(sys.argv[2]) if len(sys.argv) > 2 else 4
rounds = {}
for line in open(log, errors="replace"):
    m = re.search(r"\[weft-ab-each\] (\{.*\})", line)
    if m:
        d = json.loads(m.group(1))
        rounds.setdefault(d["round"], {})[d["side"]] = d
sides = sorted({s for r in rounds.values() for s in r}, key=lambda s: (s != "all", s != "none", s))
full = [r for _, r in sorted(rounds.items()) if len(r) == len(sides)][skip:]
if len(full) < 4:
    sys.exit(f"only {len(full)} complete rounds")
limit = 1.5 * st.median([d["tick"] for r in full for d in r.values()])
kept = [r for r in full if max(d["tick"] for d in r.values()) <= limit]
print(f"{len(kept)} rounds of {len(sides)} sides, {len(full) - len(kept)} dropped (a block above {limit:.1f} ms)")
wanted = sys.argv[3:] or [k for k in kept[0]["all"] if k not in ("round", "side", "max") and max(st.mean(r[s][k] for r in kept) for s in sides) >= 0.02]
print(f"{'phase':<16}" + "".join(f"{s.replace('without ', '- '):>24}" for s in sides))
for key in wanted:
    out = f"{key:<16}"
    for side in sides:
        mean = st.mean(r[side][key] for r in kept)
        d = [r[side][key] - r["all"][key] for r in kept]
        out += f"{mean:>9.3f}" + (" " * 15 if side == "all" else f" {st.mean(d):>+7.3f}+-{1.98 * st.stdev(d) / math.sqrt(len(d)):.3f}")
    print(out)
