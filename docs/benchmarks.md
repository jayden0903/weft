# Benchmarks

All numbers were measured with bots, at night with many mobs. Weft has not been measured yet on a server with many real players. Two values are two runs. Unless a table says otherwise, the main tick ran on one thread, which was the default up to beta 3. The large comparison with Paper, Folia and Leaf was made with the first beta. What changed since then is in the next sections.

## After beta 4

Helper threads are always at work now, Weft does not switch them on and off any more. Average tick on the same EPYC servers, 26 December 2026. These are test builds with a fixed number of helpers.

| | 3 helpers | 5 helpers |
|---|---|---|
| 120 players spread out, 8 vCPUs | 18.4 / 18.5 ms | **15.9 / 15.7 ms** |

- **PvP with 18 plugins and scripts, 100 fighters:** with helpers always at work ticks are longer than in beta 4, which sent them away there. On 8 vCPUs 9.2 to 10.3 ms with 3 helpers (four runs), beta 4 had 9.4 ms on average (seven runs). On 4 vCPUs 11.6 ms with 2 helpers (one run), beta 4 had 9.9 ms (eleven runs). `one-thread=true` avoids that.
- **Not measured yet:** the setting for 8 or more processors as it is now, 5 helpers of which at most 3 join the main thread in one crowded place, in a crowd.

**Less work in PvP with many plugins** (newer than the numbers above). Apple M5 Pro limited to 8 processors, 150 fighters, 18 plugins and scripts, average tick. Each pair was switched on and off in turns inside one running server, ± is one standard error:

| What changed | Average tick |
|---|---|
| The chunk lists of the players are made in the pause before the tick | -0.34 ± 0.03 ms |
| After a hit or a bite only the inventory slots that changed are compared | -0.21 ± 0.05 ms |
| Only players whose view of an entity changed are looked at | -0.14 ± 0.05 ms |
| Kinds of work that plugins listen to stay on the main thread from the start | **+0.32 ± 0.08 ms** |

- A tick took 3.5 to 4.0 ms there before. The first change saves no work, it only moves it out of the tick, and a server without a pause gains nothing from it.
- **The last change made ticks longer on this Mac**, but freed the processor time of the helpers (about 5 ms per tick). It is meant for servers with few and slower processors: on 4 EPYC vCPUs one tick thread had been faster than several with 130 to 200 fighters. With the change it has not been measured there yet. `-Dweft.kinds.route=false` turns it off.
- A helper thread for the chunk lists was tried as well. It gained too little and stays off.
- **Empty server:** nobody is woken for ticks with next to nothing in them. On a Mac, 30 seconds took 0.71 seconds of processor time, with one tick thread 0.73 (one run each).

## Beta 4

EPYC 7003, 26 December 2026, on two equal servers at the same time, then swapped. The values are in the order of the pairs. Weft ran without any options. The tables were measured with builds shortly before the last one. What changed since then are repairs, and that helpers begin earlier with 4 to 7 processors. Short checks afterwards: 170 and 200 fighters were held in both of two runs (95% of the answers within 0.10 / 0.20 seconds with 200), 120 players spread out took 18.2 ms per tick on 8 vCPUs (one run), and 27.2 / 31.4 ms on 4 vCPUs with the final build.

### Several threads

On by default since beta 4 with 4 or more processors.

| Average tick | Paper | One thread (`-Dweft.parallel=false`) | **Beta 4** |
|---|---|---|---|
| 120 players spread out, 4 vCPUs | 259 / 253 ms | – | **29.0 / 30.7 ms** |
| The same, other pairs | – | 74.4 / 70.9 ms | **32.1 / 34.1 ms** |
| 120 players spread out, 8 vCPUs | 280 / 326 ms | – | **15.8 / 15.4 ms** |
| The same, other pairs | – | 72.8 / 75.7 ms | **15.3 / 15.9 ms** |
| 100 players in a town, 8 vCPUs | – | 8.2 / 9.2 ms | **6.4 / 5.3 ms** |
| 400 players in a town, 8 vCPUs | – | 18.8 / 19.3 ms | **15.5 / 15.5 ms** |
| PvP with 18 plugins and scripts, 100 fighters, 8 vCPUs | – | **11.1 / 9.3 / 10.0 / 10.1 ms** | 11.4 / 9.5 / 10.5 / 10.4 ms |

- **120 players spread out:** beta 4 held 20 ticks per second in all 8 runs, one thread 12.7 to 13.6, Paper 2.8 to 3.7. Paper was far beyond its limit here, so do not read this as a general factor: with 20 players it is about 3 times. These rows ran with a 5 GB heap, and Paper had 4.2 GB of it in use.
- **While 120 players join on 4 processors** ticks stay long for a while: 10 to 16 ticks per second, and 20 only 56 and 61 seconds after the first player (two runs of the final build; 119 of the 120 were there after 24 seconds). Helpers began after 13 and 18 seconds. Without the rule that they begin at once when players are far apart, helpers began after 69 and 73 seconds, and 20 ticks per second were reached after 68 and 72. With 8 processors, 20 were reached 5 to 20 seconds after the last one had joined.
- **In PvP with many plugins helpers bring nothing**, and trying them costs a little: the average tick was 2 to 5% longer in all four pairs. `one-thread=true` avoids that.
- **In towns the slowest ticks can get longer.** With 400 players p99 was 35.8 / 29.9 ms instead of 26.3 / 29.3, and the longest tick 68 / 66 ms instead of 34 / 34.

### Against beta 3, 4 vCPUs

| | Beta 3 | **Beta 4** |
|---|---|---|
| 20 players spread out, average tick | 15.8 / 15.4 / 14.4 / 15.5 ms | 15.7 / 14.6 / 14.1 / 15.0 ms |
| 100 players in a town, average tick | 8.4 / 7.8 ms | 8.2 / 8.7 ms |
| PvP with 18 plugins and scripts, 200 fighters, 95% of the answers within | 1.28 / 1.03 s | **0.09 / 0.25 s** |
| The same, memory in use after a collection (earlier build) | 2.75 / 2.50 GB | **1.27 / 1.10 GB** |
| 250 players in a town and a plugin that sees every packet, network threads (earlier build) | 1.64 / 1.57 cores | **0.68 / 0.68 cores** |
| 100 players join the PvP field, longest tick (six runs) | 212 to 391 ms | 199 to 351 ms |

- **PvP: 170 fighters were held in all 16 runs, 200 in 11 of 16.** "Held" means 20 ticks per second and 95% of the answers within 0.25 seconds. In the other five runs it was 0.26 to 0.43 seconds, still at 20 ticks per second. All 4 processors are full then, and the bots run on them too.
- **400 players in a town and a plugin that sees every packet** (Mac, one run each): the network threads took 0.66 cores, beta 3 and Paper's code 1.42.

## Beta 3 against beta 2

EPYC 7003, 4 of 8 vCPUs, 4 GB heap, 25 December 2026, crosswise on two equal servers.

| | Beta 2 | **Beta 3** |
|---|---|---|
| 20 players spread out, average tick | 15.6 / 15.0 ms | 15.5 / 15.1 ms |
| 100 players in a town, average tick | 8.5 / 9.4 ms | 8.3 / 9.3 ms |
| PvP with 18 plugins and scripts, most fighters held | 130 | **170** |
| The same with 170 fighters, average tick | 27.5 / 27.0 ms | **20.5 / 24.6 ms** |
| The same with 170 fighters, 95% of the answers within | 4.1 / 2.1 s | **0.07 / 0.09 s** |
| 100 players leave within 10 seconds, longest tick | 163 / 197 ms | **82 / 80 ms** |
| 100 players join within 20 seconds, 90% of the land is there after | 60 / 60 / 63 s | 65 / 55 s |
| The same, ticks per second in the first 35 seconds | 10.2 / 11.0 / 8.6 | 9.3 / 9.9 |
| The same, longest tick | 210 / 336 / 332 ms | 203 / 211 ms |

- **In normal play the average tick is the same.** Beta 3 is about PvP with many players and about long ticks.
- "Held" means 20 ticks per second and 95% of the answers within 0.25 seconds. 170 fighters were held in 11 of 12 runs. In the other one, 95% of the answers took 0.40 seconds, still at 20 ticks per second. So there is little room left: 200 fighters were held in one run of 8. The two rows with 170 fighters are from the direct comparison with beta 2.
- **100 players joining at once** is about as slow as in beta 2. These three rows were measured later in the day, when the servers ran slower.
- **Long ticks while players join at night:** villagers in search of a bed made the main thread wait for up to 81 chunks, read one after the other. This hurts most on Windows, whose clock wakes waiting threads late. We imitated that clock on a Mac limited to 6 cores with 12 threads, with `-Dweft.areas=true -Dweft.team=true` and 100 players joining. The longest tick was 212 / 340 / 319 ms with beta 2 and 39 / 32 / 32 / 29 ms with the repair. Beta 3 has not run on Windows itself yet.


## Beta 2 against the first beta

EPYC 7003, 4 of 8 vCPUs, 4 GB heap, 25 December 2026, crosswise on two equal servers. These servers ran slower than during the comparison with Paper below, so do not mix the numbers.

| | First beta | **Beta 2** |
|---|---|---|
| 20 players spread out, average tick (mean of five runs) | 14.8 ms | 14.9 ms |
| 100 players in a town, average tick | 9.4 / 9.8 ms | 8.9 / 9.8 ms |
| PvP with plugins and scripts, 100 fighters, average tick | 11.8 / 12.3 ms | 11.2 / 12.9 ms |
| The same, processor time of the main thread per tick | 17.8 / 16.9 ms | **16.0 / 16.8 ms** |
| 100 players in a town, memory really in use | 518 / 513 MB | **359 / 360 MB** |
| 100 players join in 20 seconds, longest tick | 1,401 / 1,283 ms | **223 / 214 ms** |
| 30 players join, 2 cores with 4 threads (simulated), ticks over 100 ms | 39 / 45 | **7 / 2** |
| 100 players leave at once, longest tick | 183 / 188 ms | 256 / 216 ms |

- **The average tick is the same.** Beta 2 is about long ticks, memory and repairs.
- **The last line but one is a fault of the first beta.** On processors with two threads per core (Hyper-Threading, SMT), the main thread sometimes rested while chunks were loading. We could only simulate such a processor.
- "Memory really in use" is what is left after a full garbage collection.

**20 minutes of PvP** with 100 bots, all plugins and scripts, on the two servers at the same time, one run each (with the build right before the last three small repairs):

| | Paper | **Beta 2** |
|---|---|---|
| Ticks per second | 9.8 | **20.0** |
| Average tick | 55.2 ms | **12.2 ms** |
| Slow ticks (p99) | 290 ms | **39.8 ms** |
| Longest tick | 1,107 ms | **234 ms** |

The tick times leave out the work between two ticks. That is why Paper has fewer ticks per second than its average tick suggests.

## Rented server: EPYC 7003, 4 vCPUs

4 GB heap, Java 21, 25 December 2026. Paper and Weft ran at the same time on two equal servers, then the servers were swapped. Paper 1.21.4 build 232, Folia 1.21.4 build 6 (alpha) and Leaf 1.21.4 build 525, all as delivered.

| | Paper | Folia | Leaf | **Weft** |
|---|---|---|---|---|
| 20 players spread out, average tick | 36.9 / 36.5 ms | 13.2 / 13.6 ms | 30.9 ms | **11.7 / 11.8 ms** |
| 20 players spread out, slow ticks (p99) | 50.7 / 50.0 ms | 26.1 / 26.1 ms | 43.5 ms | **17.3 / 19.4 ms** |
| 20 players spread out, CPU of the whole server (cores) | 1.03 / 1.00 | 1.05 / 1.05 | 0.93 | **0.48 / 0.54** |
| 100 players in a town, average tick | 27.4 / 27.0 ms | 29.6 / 33.5 ms | 25.8 / 25.4 ms | **8.2 / 8.1 ms** |
| 400 players in a town, ticks per second | 5.8 / 6.1 | 0.9 | 6.7 / 6.5 | **20.0 / 20.0** |
| PvP with 18 plugins and scripts, 65 fighters, average tick | 22.9 / 24.6 ms | – | 23.1 / 23.7 ms | **9.6 / 8.9 ms** |
| PvP with 18 plugins and scripts, most fighters held | 65 | – | 65 | **130** |
| 5 players, CPU of the whole server (cores) | 0.47 / 0.50 | – | – | **0.26 / 0.26** |

- "Held" means 20 ticks per second and 95% of the answers within 0.25 seconds. Players were added step by step. Paper and Leaf began to struggle at 80, Weft at 150.
- Folia could not run the PvP test, because Skript, WorldGuard, EssentialsX and others do not support it. With their threads set by hand, Folia and Leaf may do better.
- The server has 8 vCPUs, of which 4 were used.

## Apple M5 Pro

18 cores, 25 December 2026, Paper beside or right after Weft. The bots ran on the same machine. The Folia values are from the day before.

| Average tick | Paper | Folia | **Weft** |
|---|---|---|---|
| 20 players spread out | 16.0 / 13.4 ms | 6.7 ms | **4.7 / 4.0 ms** |
| 120 players spread out | 81.6 / 80.6 ms (12 ticks per second) | 20.5 / 24.7 ms | **18.7 / 18.9 ms** |
| 100 players in a town | 9.2 / 9.2 ms | 14.1 ms | **2.6 / 2.8 ms** |
| 400 players in a town | 36.5 / 32.6 ms | 40.4 / 39.2 ms | **6.8 / 6.7 ms** |
| 100 players in a lobby | 2.0 / 2.0 ms | 2.7 ms | **0.8 / 0.7 ms** |
| PvP with 18 plugins and scripts, 200 fighters (one run) | 30.5 ms | – | **7.3 ms** |

### New land

5 players fly over land that does not exist yet.

| | Paper | Folia | **Weft** |
|---|---|---|---|
| New chunks per second | 154 / 156 | 156 / 157 | **167 / 167** |
| CPU of the whole server meanwhile (cores) | 5.0 / 5.0 | 5.0 / 5.1 | **1.1 / 1.1** |
| New chunks per second with 8 cores (one run each) | 67 | 67 | **167** |

167 chunks per second is all that five players flying at this speed need, so it is not Weft's limit.

## A fixed number of tick threads (beta 3 and older)

Before beta 4 the number of threads was fixed by hand and did not change by itself. Average tick on the EPYC server with all 8 vCPUs, two runs each. The two rows for the town are from the changes in beta 3, the others from the first beta.

| | 1 thread | 2 threads | 4 threads | 8 threads |
|---|---|---|---|---|
| 120 players spread out | 61.7 / 57.9 ms | 33.5 / 32.7 ms | 18.4 / 18.8 ms | 16.9 / 16.0 ms |
| 400 players in a town | 18.0 / 16.9 ms | 13.1 / 11.8 ms | 9.0 / 7.8 ms | 13.4 / 13.3 ms |
| 100 players in a town | 9.5 / 8.3 ms | 6.1 / 5.6 ms | 4.3 / 3.9 ms | 6.2 / 5.3 ms |
| PvP with 18 plugins and scripts, 100 fighters | 11.9 / 12.1 ms | 11.1 / 11.7 ms | 10.6 / 11.9 ms | 16.8 / 17.1 ms |

- The further apart the players are, the more it helps. In PvP with many plugins it brings next to nothing, and too many threads make crowds slower there. On the Mac, 8 threads were best: 400 players in a town went from 6.10 to 2.16 ms (one run).
- It shortens the average, but not every tick. In the town of 100 on the Mac, the slow ticks got longer (p99 7.2 ms instead of 3.7 and 4.1).

## Where Weft does worse

- **Empty server:** It uses as much CPU as Paper, about 4% of a core.
- **Ticks over new land:** Folia's are shorter (p95 4 ms, Weft 13 ms). With only 8 cores Paper's are as well (6 ms), but it makes less than half as many chunks.
- **Many players joining at once:** Since beta 2, land appears later, because world generation steps back for the main thread. With 100 players joining within 20 seconds, 90% of it was there after 44 / 44 seconds instead of 38 / 42 in the first beta.
- **100 spread-out players leaving at once:** The last ones stay in the world for up to about 2 seconds longer. With the first beta, the 4 and 5 GB heaps were nearly full for a moment, so give such a server more memory.
- **PvP with many plugins:** slower than with one tick thread, because helpers bring nothing there and are always at work. [Numbers](#after-beta-4)

**Memory is no longer on this list.** Beta 2 holds less than Paper: with 100 players in a town 357 MB instead of 534 MB (Mac, one run each). An empty server on the EPYC took 0.62 / 0.63 GB, Paper 0.97 / 1.87 GB, both with `-Xms128M -Xmx4G`. With `-Xms` equal to `-Xmx`, nothing is given back.

# Older measurements

The numbers below come from development versions before the beta, measured on 24 December 2026 on EPYC servers. They were not repeated with the beta.

## Against Purpur

Purpur 1.21.4 (build 2416) and Weft (a development version from shortly before the first preview), no plugins, default settings, 4 of 8 vCPUs, 4 GB heap. Two runs each, crosswise on two servers. Average tick of each run:

| | Purpur | Weft |
|---|---|---|
| 20 players, spread out | 38.0 and 37.8 ms | 11.9 and 11.4 ms |
| 100 players in a town | 26.9 and 27.1 ms | 8.0 and 8.2 ms |

## Servers with few players

Bots spread out in the wild, no plugins, one thread, 4 GB heap. Averages of two runs of 5 minutes. CPU and memory are those of the whole server process.

| Paper → Weft | 0 players | 3 players | 10 players |
|---|---|---|---|
| CPU of the whole server (cores) | 0.04 → 0.04 | 0.36 → 0.20 | 0.70 → 0.34 |
| Average tick | under 1 ms | 11.0 → 3.8 ms | 22.5 → 7.5 ms |
| Memory (RSS) | 1.07 → 1.17 GB | 2.02 → 1.63 GB | 1.98 → 1.87 GB |

- Weft's memory was measured once each (2 minutes with 0 players, 5 minutes with 3 and 10) after a fix: large memory pages used to fill heap that was not in use yet. Before the fix it was 1.64–1.93 GB with 0 players, 1.59–1.88 GB with 3 and 1.94–1.95 GB with 10.
- Weft's CPU and tick times are from before that fix. A single run after it was slightly higher: 0.21 cores and 4.1 ms with 3 players, 0.36 cores and 8.1 ms with 10. We do not know yet whether the fix causes this or whether it is normal variation between runs.
- Memory varied a lot between runs of the same server (Paper with 3 players: 1.64–2.40 GB).

## How many players it holds

The number of players before the average tick reaches 50 ms. 4 vCPUs, no plugins, two runs each.

| | Stock Paper | Weft, one thread | Weft, 2 helper threads |
|---|---|---|---|
| Players spread out | about 30 | about 90–105 | 119 or more |
| Players in a small town | about 230 | about 500 | about 470–500 |

In PvP with all 8 vCPUs and one tick thread, a development version held 150 fighters in two runs. Paper reached 16 ticks per second with 75 (one run).

## Generating new chunks

5 players fly into new land for 60 seconds. 4 vCPUs, default settings on both sides, two runs each.

| | Stock Paper | Weft |
|---|---|---|
| New chunks | 14 per second | 168 per second |
| Distance flown (at most 1,295 blocks) | about 400 blocks | 1,295 blocks |
| Average tick meanwhile | 5.4 ms | 14.4 ms |

- On 4 cores, Paper uses 1 thread for generation and Weft uses 3. With 3 threads on both sides, Weft is 4.4x faster right after startup and 5–8x faster later on. For a single player the gain is at most about 4.5x, because Paper limits each player to 75 chunks per second by default (calculated).
- If chunks are generated in the same order, the land is the same as on stock Paper. 88,368 generation steps (4,080 finished chunks) with 3 seeds in the overworld, the Nether and the End were compared, and all of them matched.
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
