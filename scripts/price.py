#!/usr/bin/env python3
"""What the same work costs on many threads and why, from the [weft-scale] lines of a run with -Dweft.scale=0,1,3,7 -Dweft.counts=<counts.dylib>.

    python3 scripts/price.py [--skip N] [--quiet C] [--phases] <log> [<log>...]

Per number of threads, against the smallest one, factors whose product is the price of the areas' work:
  work    instructions: something is done more often, or in another way
  cpi     cycles per instruction on the fast cores: caches, memory, lines that several threads write, locks that spin
  clock   cycles per second on the fast cores
  slow    a part of the instructions ran on the slow cores, which need more time for them
  waits   time on the wall that is no processor time: locks that sleep, a core taken away
The last columns: that time in ms per tick, the time that threads have waited for the main thread to run code of plugins (they spin first, so some of it is processor time), and how often
  gc      pauses of the garbage collector in ms per tick, times the threads that stand still meanwhile. At most so much, some pauses come between two ticks
--skip N    rounds to leave out after 95 % of the players joined (default 3)
--quiet C   only rounds in which other programs used fewer than C cores
--phases    also the parts of an area's tick
"""
import argparse, collections, json, re, statistics as st
F = "ins0 cyc0 usr0 sys0 ins1 cyc1 usr1 sys1 wall lane calls".split()
TICK = 125 / 3  # ns of a tick of the clock on Apple processors
p = argparse.ArgumentParser(); p.add_argument("logs", nargs="+"); p.add_argument("--skip", type=int, default=3); p.add_argument("--quiet", type=float, default=99); p.add_argument("--phases", action="store_true")
args = p.parse_args()

def rounds(path):
    out = collections.OrderedDict(); scene = 0
    for line in open(path, errors="replace"):
        if "WEFTFIX-START" in line: out.clear()
        if "WEFTFIX-END" in line: break
        if m := re.search(r"\[weft-scale\] (\{.*\})", line):
            b = json.loads(m[1])
            if "counts" in b: out.setdefault(b["round"], {})[b["workers"]] = b
    levels = sorted({n for r in out.values() for n in r}); full = [r for r in out.values() if len(r) == len(levels)]
    most = max(b["players"] for r in full for b in r.values())
    full = [r for r in full if all(b["players"] >= .95 * most and max(0, b["cpu_machine"] - b["cpu_process"]) / b["wall"] <= args.quiet for b in r.values())][args.skip:]
    return levels, full

for path in args.logs:
    levels, full = rounds(path)
    if not full: print(path, "no rounds"); continue
    print(f"\n{path}: {len(full)} rounds; other programs used {'/'.join('%.1f' % st.mean(max(0, r[n]['cpu_machine'] - r[n]['cpu_process']) / r[n]['wall'] for r in full) for n in levels)} cores")
    phases = [k for k in full[0][levels[0]]["counts"]]
    def total(n, keys):  # per tick
        s = dict.fromkeys(F, 0.0)
        for r in full:
            for k in keys:
                for f, v in zip(F, r[n]["counts"].get(k, [0] * 11)): s[f] += v / 20 / len(full)
        return s
    def line(name, keys):
        base = None
        for n in levels:
            s = total(n, keys); ins = s["ins0"] + s["ins1"]
            if not ins or not s["ins0"]: continue
            t0 = (s["usr0"] + s["sys0"]) * TICK; t1 = (s["usr1"] + s["sys1"]) * TICK; cpu = t0 + t1
            cpi0 = s["cyc0"] / s["ins0"]; cpi1 = s["cyc1"] / s["ins1"] if s["ins1"] else 0; f0 = s["cyc0"] / t0; f1 = s["cyc1"] / t1 if t1 else 0
            v = dict(ins=ins, cpi=cpi0, f=f0, slow=cpu / ins / (cpi0 / f0), waits=s["wall"] / cpu, wall=s["wall"])
            base = base or v; b = base
            print(f"{name:16s}{n + 1:3d} {v['wall'] / 1e6:8.3f} {v['wall'] / b['wall']:6.3f} {ins / b['ins']:6.3f} {cpi0 / b['cpi']:6.3f} {b['f'] / f0:6.3f} {v['slow'] / b['slow']:6.3f} {v['waits'] / b['waits']:6.3f}   "
                  f"{ins / 1e6:8.2f} {1 / cpi0:5.2f} {1 / cpi1 if cpi1 else 0:5.2f} {f0:5.2f} {f1:5.2f} {100 * s['ins1'] / ins:4.0f}% {v['waits']:5.3f} {(s['sys0'] + s['sys1']) * TICK / cpu * 100:5.1f}% {(s['wall'] - cpu) / 1e6:7.3f} {s['lane'] / 1e6:6.3f} {s['calls']:6.1f}" + (f" {(n + 1) * st.mean(r[n]['gc_ms'] for r in full) / 20:6.3f}" if name == "all" else ""))
    print(f"{'':16s}thr     wall  price =  work x   cpi x clock x  slow x waits   Minstr   ipc  slow   GHz  slow  instr  wall/cpu kernel  off ms  lane  calls     gc")
    line("all", phases)
    if args.phases:
        for k in phases: line(k, [k])
