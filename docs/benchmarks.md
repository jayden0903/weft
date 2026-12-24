# Benchmarks

All numbers were measured with bots. Weft has not been measured yet on a server with many real players. Unless stated otherwise, the server ticks on one thread.

## Apple M5 Pro

Stock Paper 1.21.4 (build 232) and Weft ran as separate servers with the same world, the same bots and the same Java options. Each number is the average of two runs, and slow ticks are included. Apple M5 Pro, Java 21, time fixed at night (many mobs), 24 December 2026.

| Paper → Weft | 20 players, spread out | 100 players in a town | About 100 players in a lobby |
|---|---|---|---|
| Average tick | 17.3 → 5.2 ms | 12.2 → 4.3 ms | 2.2 → 1.2 ms |
| Slow ticks (p99) | 25.8 → 9.1 ms | 18.5 → 6.7 ms | 5.9 → 3.7 ms |
| CPU time of the main thread per tick (including between ticks) | 17.8 → 6.0 ms | 13.9 → 6.2 ms | 3.5 → 2.3 ms |
| CPU of the whole server (cores) | 0.57 → 0.29 | 0.60 → 0.32 | 0.28 → 0.16 |
| Memory of live objects | 1088 → 1104 MB | 539 → 593 MB | 431 → 461 MB |

- The reduction is certain, its exact size is not. There were only two runs per side, and the bots and other work shared the same Mac. The 95% confidence intervals for the reduction of the average tick are 67–72% (spread out), 55–72% (town) and 36–58% (lobby).
- The gain may be smaller by day or on servers with few mobs (not measured).
- **Where Weft does worse:** When players gather in one place, it uses 7–10% more memory. Slower ticks after an autosave have not improved. Startup takes about the same time or up to half a second longer.
- Plugins that hook into the network, such as ProtocolLib, reduce the gain. In a test that imitates this, the CPU saved in the lobby fell from 45% to 26%.
- Servers with many plugins have not been compared with stock Paper on this machine.

## EPYC server with 4 vCPUs

Measured the same way on two rented Linux servers (EPYC 7003, 8 GB of memory). Ubuntu 24.04, Java 21, 4 GB heap, one thread, night, 24 December 2026. Averages of 2 to 3 runs, recalculated separately from the raw logs.

| Paper → Weft | 20 players, spread out | 100 players in a town | About 100 players in a lobby |
|---|---|---|---|
| Average tick | 35.0 → 14.9 ms | 25.2 → 10.8 ms | 8.9 → 4.2 ms |
| Slow ticks (p99) | 45.4 → 23.0 ms | 36.4 → 16.5 ms | 18.6 → 15.2 ms |
| CPU time of the main thread per tick (including between ticks) | 35.6 → 16.2 ms | 26.6 → 13.1 ms | 10.5 → 6.4 ms |
| CPU of the whole server (cores) | 0.98 → 0.61 | 1.05 → 0.66 | 0.75 → 0.43 |

- With 20 players spread out, Weft is 3.3x faster on the Mac but 2.3x faster here. This server lowers the clock of idle cores, so Weft, which has less to do, runs at a lower clock. With large memory pages and the option that keeps the clock up (`-Dweft.awake=25`), both on `next`, 20 spread-out players go from 38.3 to 11.3 ms, or 3.4x (two runs each). The option costs about 0.2 cores of extra CPU.
- With 20 players spread out, repeated runs of the same server differed by up to 39%.

In the tables below, Weft is a development version that is not on `main` yet. The preview joins all of this work and has not been measured as a whole.

### Servers with few players

Bots spread out in the wild, no plugins, one thread, 4 GB heap. Averages of two runs of 5 minutes. CPU and memory are those of the whole server process. Weft is the `next` branch here.

| Paper → Weft | 0 players | 3 players | 10 players |
|---|---|---|---|
| CPU of the whole server (cores) | 0.04 → 0.04 | 0.36 → 0.20 | 0.70 → 0.34 |
| Average tick | under 1 ms | 11.0 → 3.8 ms | 22.5 → 7.5 ms |
| Memory (RSS) | 1.07 → 1.17 GB | 2.02 → 1.63 GB | 1.98 → 1.87 GB |

- Weft's memory was measured once each (2 minutes with 0 players, 5 minutes with 3 and 10) after a fix: large memory pages used to fill heap that was not in use yet. Before the fix it was 1.64–1.93 GB with 0 players, 1.59–1.88 GB with 3 and 1.94–1.95 GB with 10.
- Weft's CPU and tick times are from before that fix. A single run after it was slightly higher: 0.21 cores and 4.1 ms with 3 players, 0.36 cores and 8.1 ms with 10. We do not know yet whether the fix causes this or whether it is normal variation between runs.
- Memory varied a lot between runs of the same server (Paper with 3 players: 1.64–2.40 GB).

### How many players it holds

The number of players before the average tick reaches 50 ms. No plugins, two runs each.

| | Stock Paper | Weft, one thread | Weft, 2 helper threads |
|---|---|---|---|
| Players spread out | about 30 | about 90–105 | 119 or more |
| Players in a small town | about 230 | about 500 | about 470–500 |

### PvP with 18 plugins and many scripts

The number of players who can all fight in a 200×400 arena while the server keeps 20 ticks per second. Bots were added step by step, in two or more runs.

| Stock Paper | Weft, one thread |
|---|---|
| about 65–80 | about 90–105 |

Later, on the same kind of server but with 8 vCPUs, one step of the ladder at a time, 20 seconds each. Weft is a development version with the crowd and network parts of the preview. "Holds" means 20 ticks per second and 95% of the answers within 0.25 seconds.

| | Stock Paper | Weft |
|---|---|---|
| 4 of the 8 vCPUs | 17–19 ticks per second at 60–75 players | holds 120 (one run), 150 did not hold (three runs) |
| All 8 vCPUs | 19 ticks per second at 60 players, 16 at 75 (one run) | holds 150 (two runs), 200 is the edge |

- Paper does not gain from more cores here: its main thread fills one core while 3 to 4 others are idle.
- With `entity-tracking-range` set to 64 for players and 48 for everything else in `spigot.yml` (default 128 and 96), 150 players held on 4 vCPUs in both runs. Players farther away than that are then invisible.

### Against Purpur

Purpur 1.21.4 (build 2416) and Weft (a development version from shortly before the preview), no plugins, default settings, 4 of 8 vCPUs, 4 GB heap. Two runs each, crosswise on two servers. Average tick of each run:

| | Purpur | Weft |
|---|---|---|
| 20 players, spread out | 38.0 and 37.8 ms | 11.9 and 11.4 ms |
| 100 players in a town | 26.9 and 27.1 ms | 8.0 and 8.2 ms |

### Generating new chunks

5 players fly into new land for 60 seconds. Default settings on both sides, two runs each.

| | Stock Paper | Weft |
|---|---|---|
| New chunks | 14 per second | 168 per second |
| Distance flown (at most 1,295 blocks) | about 400 blocks | 1,295 blocks |
| Average tick meanwhile | 5.4 ms | 14.4 ms |

- On 4 cores, Paper uses 1 thread for generation and Weft uses 3. With 3 threads on both sides, Weft is 4.4x faster right after startup and 5–8x faster later on. For a single player the gain is at most about 4.5x, because Paper limits each player to 75 chunks per second by default (calculated).
- If chunks are generated in the same order, the land is the same as on stock Paper. 88,368 generation steps (4,080 finished chunks) with 3 seeds in the overworld, the Nether and the End were compared, and all of them matched.
- When players crowded into one place, helper threads did not help on 4 cores. In PvP with many plugins they made the server slower (one run each).
- **Where Weft does worse:**
  - When about 100 spread-out players left at once, the chunks waiting to be saved filled a 5 GB heap. This happened in all three long tests, and the server crashed in two of them. It is fixed on `next`: three tests with 100 players leaving at once (one with a 5 GB heap, two with 4 GB) passed without errors, and the longest tick while they left was 0.18–0.24 seconds. Stock Paper, in a single run with a 5 GB heap, ran out of memory while they left (OutOfMemoryError).
  - Still open: when 100 players join within 20 seconds, memory fills up and garbage collection stops the server 1 to 3 times for about a second.
  - The longest tick when new land is first generated is longer than on Paper (about 210–440 ms against 44–116 ms).

## Where the time is saved

Measured inside a single Weft server by turning the optimizations on and off in turns. 20 bots spread out, 120 seconds. **This is not a comparison with stock Paper.**

| Time per tick | Off (Paper's code) | On | Difference |
|---|---|---|---|
| Total | 16.6 ms | 5.6 ms | -66% |
| Entities | 7.0 ms | 3.6 ms | -49% |
| Chunk ticking (spawning, random ticks) | 4.6 ms | 0.8 ms | -81% |
| Tracking | 1.3 ms | 0.4 ms | -72% |

- "Off" still includes what it costs Weft to keep its records up to date.
- Stretches with ticks longer than 4 times the median (saving, logins, garbage collection) were left out on both sides, so spikes do not show in this table.
- Some work moved from the tick to the time between ticks, which this table does not include. The rows "CPU time of the main thread per tick" above do include it.
