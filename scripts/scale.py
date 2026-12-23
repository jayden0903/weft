#!/usr/bin/env python3
"""Evaluates the [weft-scale] lines of one or more server logs (-Dweft.scale=0,1,3,7): how the tick time depends on the threads.

    python3 scripts/scale.py [--skip N] [--quiet C] [--all] <log> [<log>...]

Prints Markdown. Per log: the time of every phase with each number of workers, the speed-up against the smallest number with a
95 % interval, a fit and the CPU time. With several logs also a comparison of them.

--skip N  rounds to leave out after 95 % of the players joined (default 2). In a log of WeftFixture only what lies between
          WEFTFIX-START and WEFTFIX-END counts, scene by scene
--quiet C leave out rounds in which other programs used more than C cores for longer than a block (the load generator is one of them)
--all     also phases below 0.02 ms

How it computes: a round has one block of 20 ticks per number of workers, and every comparison is made inside the rounds. Ticks
above 4x the median of the slowest number are left out everywhere (saves, joins, GC). The fit is serial + parallel / threads, with
threads = workers + 1. If that is better, it has a third part that grows with every worker. Without a worker other code can run,
so with enough other numbers 0 is not part of the fit. Its intervals come from leaving out one round at a
time. The serial part is an extrapolation to infinitely many threads that cost nothing, no measurement.
"""
import argparse, collections, json, math, re, statistics as st, sys

T95 = {4: 2.78, 5: 2.57, 6: 2.45, 7: 2.36, 8: 2.31, 9: 2.26, 10: 2.23, 12: 2.18, 15: 2.13, 20: 2.09, 30: 2.04, 60: 2.0}
# the others are inside of these
TOP = ("scheduler scheduled_ticks chunk_system spawn_count chunk_list chunk_loop broadcast tracker block_events activation "
       "entities block_entities connections end_listeners").split()


def t95(df):
    return next((T95[k] for k in sorted(T95, reverse=True) if df >= k), 3.2) if df < 120 else 1.98


def read(path):
    """{scene or "": [block]}"""
    scenes, scene, marked = collections.OrderedDict(), None, False
    for line in open(path, errors="replace"):
        if m := re.search(r"WEFTFIX-START (\S+)", line):
            scene, marked = m[1], True
            scenes[scene] = []
        elif "WEFTFIX-END" in line:
            scene = None
        elif m := re.search(r"\[weft-scale\] (\{.*\})", line):
            block = json.loads(m[1])
            if scene:
                scenes[scene].append(block)
            elif not marked:
                scenes.setdefault("", []).append(block)
    if marked:
        scenes.pop("", None)
        for blocks in scenes.values():
            del blocks[:1]  # it began before the measurement
    return scenes


def others(block):
    """cores that other programs used"""
    return max(0.0, block.get("cpu_machine", 0) - block["cpu_process"]) / block["wall"]


def rounds_of(blocks, args, skip):
    """[{workers: block}], complete rounds only"""
    rounds = collections.OrderedDict()
    for b in blocks:
        rounds.setdefault(b["round"], {})[b["workers"]] = b
    levels = sorted({b["workers"] for b in blocks})
    full = [r for r in rounds.values() if len(r) == len(levels)]
    most = max((b["players"] for r in full for b in r.values()), default=0)
    return levels, [r for r in full if all(b["players"] >= 0.95 * most for b in r.values())
                    and max(map(others, r.values())) <= args.quiet][skip:]


def solve(rows, values):
    """Least squares for a few unknowns, by elimination."""
    n = len(rows[0])
    a = [[sum(r[i] * r[j] for r in rows) for j in range(n)] + [sum(r[i] * v for r, v in zip(rows, values))] for i in range(n)]
    for i in range(n):
        pivot = max(range(i, n), key=lambda k: abs(a[k][i]))
        a[i], a[pivot] = a[pivot], a[i]
        for k in range(n):
            if k != i:
                f = a[k][i] / a[i][i]
                a[k] = [x - f * y for x, y in zip(a[k], a[i])]
    return [a[i][n] / a[i][i] for i in range(n)]


def fit(levels, means):
    """serial, parallel, per worker, root of the mean square error"""
    best = None
    for extra in (False, True) if len(levels) > 3 else (False,):
        rows = [[1.0, 1.0 / (n + 1)] + ([float(n)] if extra else []) for n in levels]
        got = solve(rows, means)
        left = sum((sum(x * g for x, g in zip(r, got)) - m) ** 2 for r, m in zip(rows, means))
        error = math.sqrt(left / max(1, len(levels) - len(got)))
        if best is None or error < best[3] and got[2] > 0:
            best = (got[0], got[1], got[2] if extra else 0.0, error)
    return best


def table(head, rows):
    out = ["| " + " | ".join(head) + " |", "|" + "|".join(["---"] + ["---:"] * (len(head) - 1)) + "|"]
    return "\n".join(out + ["| " + " | ".join(r) + " |" for r in rows]) + "\n"


def evaluate(name, blocks, args):
    levels, rounds = rounds_of(blocks, args, 0 if name.partition(":")[2] else args.skip)
    print(f"\n## {name}\n")
    if len(rounds) < 4 or len(levels) < 2:
        print(f"only {len(rounds)} complete rounds, run it longer")
        return None
    base = levels[0]
    limit = 4000 * max(st.median([t / 1000 for r in rounds for t in r[n]["us"]["tick"]]) for n in levels)
    ticks = {n: [[i for i, t in enumerate(r[n]["us"]["tick"]) if t <= limit] or range(20) for r in rounds] for n in levels}
    dropped = [20 * len(rounds) - sum(map(len, ticks[n])) for n in levels]
    phases = [p for p in dict.fromkeys(k for r in rounds for b in r.values() for k in b["us"])]

    def series(phase, n):
        """ms per block"""
        out = []
        for r, kept in zip(rounds, ticks[n]):
            us = r[n]["us"]
            if phase == "server":
                values = [us["tick"][i] - us.get("end_listeners", [0] * 20)[i] for i in kept]
            elif phase == "main only":
                values = [us["tick"][i] - us.get("end_listeners", [0] * 20)[i] - us["entities"][i] for i in kept]
            elif phase == "unnamed" and phase not in us: # logs from before the server says it itself
                values = [us["tick"][i] - sum(us[p][i] for p in TOP if p in us) for i in kept]
            else:
                values = [us[phase][i] for i in kept] if phase in us else [0]
            out.append(sum(values) / len(values) / 1000)
        return out

    data = {p: {n: series(p, n) for n in levels} for p in ["tick", "server", "main only"] + [p for p in phases[1:] if p != "unnamed"] + ["unnamed"]}
    players = st.median(b["players"] for r in rounds for b in r.values())
    minutes = sum(b["wall"] * 20 for r in rounds for b in r.values()) / 6e7
    print(f"{len(rounds)} rounds of {len(levels)} blocks, {20 * len(rounds)} ticks for each number of workers, {minutes:.1f} min; players {players:.0f}; "
          f"ticks above {limit / 1000:.0f} ms left out: {'/'.join(map(str, dropped))}; time from tick to tick "
          + "/".join(f"{st.mean(r[n]['wall'] for r in rounds) / 1000:.1f}" for n in levels) + " ms")
    third = max(1, len(rounds) // 3)
    drift = [st.mean(st.mean(data["tick"][n][s]) for n in levels) for s in (slice(0, third), slice(-third, None))]
    print(f"Mean tick in the first and the last third of the rounds: {drift[0]:.2f} and {drift[1]:.2f} ms.")

    def speedup(phase, n):
        a, b = data[phase][base], data[phase][n]
        ratio = st.mean(a) / st.mean(b)
        error = t95(len(a) - 1) * st.stdev([x - ratio * y for x, y in zip(a, b)]) / math.sqrt(len(a)) / st.mean(b)
        return ratio, error

    head = ["workers"] + [str(n) for n in levels]
    shown = [p for p in data if args.all or max(st.mean(data[p][n]) for n in levels) >= 0.02]
    print("\n**Time in ms.** `server` is the tick without the listeners of ServerTickEndEvent, `main only` is `server` without `entities`; "
          "`main_alone` is the tick without what areas can take, `unnamed` what has no name; spawn, mid_tick, parallel_wait and the like lie inside other phases.\n")
    print(table(head, [[p] + [f"{st.mean(data[p][n]):.3f}" for n in levels] for p in shown]))
    print(f"**Speed-up against {base} workers**, with the 95 % interval\n")
    print(table(["workers"] + head[2:], [[p] + ["{:.2f} ± {:.2f}".format(*speedup(p, n)) for n in levels[1:]] for p in shown if min(st.mean(data[p][n]) for n in levels) > 0]))

    if "areas" in data:
        mean = {p: [st.mean(data[p][n]) for n in levels] for p in ("tick", "main_alone", "areas", "area_work", "area_longest", "parallel_wait") if p in data}
        print("**Areas**, per tick. The price is what all areas cost together against the smallest number; idle is the time between the first area and the barrier in which a thread had none\n")
        print(table(["threads"] + [str(n + 1) for n in levels], [
            ["tick, ms"] + [f"{v:.2f}" for v in mean["tick"]], ["speed-up"] + [f"{mean['tick'][0] / v:.2f}" for v in mean["tick"]],
            ["main alone, ms"] + [f"{v:.3f}" for v in mean["main_alone"]], ["areas until the barrier, ms"] + [f"{v:.2f}" for v in mean["areas"]],
            ["work of all areas, ms"] + [f"{v:.2f}" for v in mean["area_work"]], ["price"] + [f"{v / mean['area_work'][0]:.3f}" for v in mean["area_work"]],
            ["idle"] + [f"{100 * max(0.0, 1 - w / ((n + 1) * a)):.1f} %" for n, w, a in zip(levels, mean["area_work"], mean["areas"])],
            ["dearest area, ms"] + [f"{v:.2f}" for v in mean["area_longest"]]]))

    fits = {}
    rows = []
    fitted = [n for n in levels if n > 0] if len(levels) > 5 else levels
    for p in ("server", "entities", "main only"):
        got = fit(fitted, [st.mean(data[p][n]) for n in fitted])
        leave = [fit(fitted, [(sum(data[p][n]) - data[p][n][j]) / (len(rounds) - 1) for n in fitted]) for j in range(len(rounds))]
        error = [t95(len(rounds) - 1) * math.sqrt((len(rounds) - 1) / len(rounds) * sum((g[i] - st.mean(l[i] for l in leave)) ** 2 for g in leave)) for i in range(3)]
        fits[p] = got, error
        at_once = got[0] + got[1]
        best = min(levels, key=lambda n: st.mean(data[p][n]))
        rows.append([p, f"{got[0]:.2f} ± {error[0]:.2f}", f"{100 * got[0] / at_once:.0f} %", f"{got[1]:.2f} ± {error[1]:.2f}", f"{got[2]:.4f} ± {error[2]:.4f}", f"{got[3]:.3f}", f"{best}: {st.mean(data[p][best]):.2f}"])
    print(f"**Fit** serial + parallel / (workers + 1) + extra x workers, in ms, from {fitted[0]} to {fitted[-1]} workers\n")
    print(table(["", "serial part", "share", "parallel part", "extra per worker", "error of the fit", "fastest measured"], rows))

    cpu = {k: [st.mean(r[n][k] for r in rounds) / 1000 for n in levels] for k in ("cpu_process", "cpu_main", "cpu_workers")}
    rest = [p - m - w for p, m, w in zip(cpu["cpu_process"], cpu["cpu_main"], cpu["cpu_workers"])]

    def price(i, n):
        saved = st.mean(data["server"][base]) - st.mean(data["server"][n])
        return f"{(cpu['cpu_process'][i] - cpu['cpu_process'][0]) / saved:.1f}" if saved > 0.02 else "-"

    print("**CPU time in ms per tick**, from tick to tick (with what happens between them)\n")
    print(table(head, [["main thread"] + [f"{v:.2f}" for v in cpu["cpu_main"]], ["workers"] + [f"{v:.2f}" for v in cpu["cpu_workers"]], ["other threads (network, chunks, GC, JIT)"] + [f"{v:.2f}" for v in rest],
                       ["whole process"] + [f"{v:.2f}" for v in cpu["cpu_process"]], ["CPU spent per ms saved in `server`"] + [
                           price(i, n) for i, n in enumerate(levels)],
                       ["cores used by other programs"] + [f"{st.mean(others(r[n]) for r in rounds):.1f}" for n in levels],
                       ["GC pauses, ms per 1000 ticks"] + [f"{1000 * st.mean(r[n]['gc_ms'] for r in rounds) / 20:.0f}" for n in levels]]))

    return {"name": name, "levels": levels, "data": data, "fits": fits, "speedup": speedup, "cpu": cpu, "players": players}


def compare(results):
    print("\n## Comparison\n")
    levels = [n for n in results[0]["levels"] if all(n in r["levels"] for r in results)]
    head = [""] + [r["name"] for r in results]
    rows = [[f"server, {n} workers, ms"] + [f"{st.mean(r['data']['server'][n]):.2f}" for r in results] for n in levels]
    rows += [[f"speed-up with {n}"] + ["{:.2f} ± {:.2f}".format(*r["speedup"]("server", n)) for r in results] for n in levels[1:]]
    for p in ("server", "entities", "main only"):
        rows.append([f"serial part of {p}, ms"] + [f"{r['fits'][p][0][0]:.2f} ± {r['fits'][p][1][0]:.2f}" for r in results])
    print(table(head, rows))
    phases = [p for p in results[0]["data"] if all(p in r["data"] for r in results) and max(st.mean(r["data"][p][levels[0]]) for r in results) >= 0.05]
    print(f"**Phases with {levels[0]} workers**, ms\n")
    print(table(head, [[p] + [f"{st.mean(r['data'][p][levels[0]]):.3f}" for r in results] for p in phases]))
    if all(r["players"] for r in results):
        print("**The same per player**, us\n")
        print(table(head, [[p] + [f"{1000 * st.mean(r['data'][p][levels[0]]) / r['players']:.1f}" for r in results] for p in phases]))


parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
parser.add_argument("--skip", type=int, default=2)
parser.add_argument("--quiet", type=float, default=math.inf)
parser.add_argument("--all", action="store_true")
parser.add_argument("logs", nargs="+")
args = parser.parse_args()
results = []
for path in args.logs:
    label = path.split("/")[-2] if path.endswith("console.log") and "/" in path else path.split("/")[-1]
    for scene, blocks in read(path).items():
        results.append(evaluate(f"{label}:{scene}" if scene else label, blocks, args))
results = [r for r in results if r]
if not results:
    sys.exit("no [weft-scale] lines, or too few")
if len(results) > 1:
    compare(results)
