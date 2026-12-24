#!/usr/bin/env python3
"""trace.py <file of -Dweft.areas.trace> [threads]: where the threads stand while areas run.

For each number of threads: how long the areas take, how much of that every thread stands (late: before its first area, gap: between two areas, end: after its last one),
what would be the best possible (the work divided by the threads, or the longest area), how good the order is, and how good the forecast of the costs."""
import sys, collections, statistics as st

def med(v): return st.median(v) if v else 0
rounds = collections.defaultdict(list)
slow_areas = collections.defaultdict(list)
MARKS = 'cpu calls scheduled loader chunks tracker blockevents entities blockentities second'.split()
for line in open(sys.argv[1]):
    if ' T' not in line: continue
    p = line.split()
    try:
        tick, n, start, barrier = int(p[0]), int(p[1]), int(p[2]), int(p[3])
        areas = [tuple(int(x) for x in a.split(',')) for a in p[4:-1] if a[0] not in '+*']
        second = [(0, 0) + tuple(int(x) for x in a[1:].split(',')) for a in p[4:-1] if a[0] == '+']
        took = int(p[-1][1:])
        for a in p[4:-1]:
            if a[0] == '*': slow_areas[n].append([int(x) for x in a[1:].split(',')])
    except ValueError: continue
    if areas: rounds[n].append((tick, start, barrier, areas, second, took))
want = [int(x) for x in sys.argv[2].split(',')] if len(sys.argv) > 2 else sorted(rounds)
for n in want:
    ticks = rounds[n]
    wall = []; idle = []; late = []; gap = []; end = []; mainlate = []; bound = []; greedy = []; best = []; err = []; longest = []; lastlong = []; slow = collections.defaultdict(list); used = []
    seconds = []
    for tick, start, barrier, areas, second, took in ticks:
        w = barrier - start
        wall.append(w)
        cost = [e - s for _, _, _, s, e in areas]
        more = sum(a[4] - a[3] for a in second); seconds.append(more)
        idle.append(1 - (sum(cost) + more) / (w * n) if w else 0)
        by = collections.defaultdict(list)
        for a in areas + second: by[a[2]].append(a)
        used.append(len(by))
        l = g = z = 0
        for t in range(n):
            mine = sorted(by.get(t, []), key=lambda a: a[3])
            if not mine:
                l += w; continue
            l += mine[0][3] - start
            if t == 0: mainlate.append(mine[0][3] - start)
            z += barrier - mine[-1][4]
            g += sum(b[3] - a[4] for a, b in zip(mine, mine[1:]))
        late.append(l / (n * w)); gap.append(g / (n * w)); end.append(z / (n * w))
        bound.append(max(max(cost), (sum(cost) + more) / n))
        longest.append(max(cost))
        def plan(order):
            t = [0] * n
            for c in order:
                i = t.index(min(t)); t[i] += c
            return max(t)
        greedy.append(plan(cost))  # the order in which they were taken, if every thread began at once
        best.append(plan(sorted(cost, reverse=True)))
        err.append(sum(abs(a[1] - (a[4] - a[3])) for a in areas) / max(1, sum(cost)))
    print(f'{n} threads, {len(ticks)} ticks: areas take {med(wall):.0f} us (mean {st.mean(wall):.0f}); standing {100*st.mean(idle):.1f} % (median {100*med(idle):.1f}): late {100*st.mean(late):.1f}, gaps {100*st.mean(gap):.1f}, end {100*st.mean(end):.1f}')
    print(f'    possible at best {med(bound):.0f} us (mean {st.mean(bound):.0f}); same costs, all at once, order as run {med(greedy):.0f} ({st.mean(greedy):.0f}), order by the true costs {med(best):.0f} ({st.mean(best):.0f}); second halves {med(seconds):.0f}; longest area {med(longest):.0f} ({st.mean(longest):.0f}); forecast wrong by {100*st.mean(err):.0f} %; main begins after {med(mainlate):.0f} us')
    v = slow_areas[n]
    if v:
        print(f'    areas above the limit: {len(v)} in {len(ticks)} ticks; on average us', {k: round(st.mean(x[i + 1] for x in v)) for i, k in enumerate(MARKS)})
        top = collections.Counter()
        for x in v:
            steps = x[3:]; whole = sum(steps)
            top['not running' if x[1] < whole / 2 else MARKS[2 + steps.index(max(steps))]] += 1
        print('    what most of the time went into:', dict(top.most_common()))
