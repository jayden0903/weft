# How close is Weft to Paper?

There are three kinds of optimizations.

| Kind | Which | How it was checked |
|---|---|---|
| **Identical results** | Most optimizations | 10 small scenes with the same random numbers as stock Paper build 232. The world state was compared 910 times and was always the same. |
| **Same odds only** | Random ticks (crops, leaves, fire, ice, snow) and natural spawning | They draw random numbers differently, so with the same seed other mobs appear and things grow in another order than on Paper. The odds were compared statistically (see below). |
| **Slightly different timing** | For example, how often chunk work is looked at within a tick, or spreading many logins over several ticks | Checked by reading the code, not tested separately. |

**The 910 comparisons ran with the random tick and spawning optimizations turned off, in scenes without natural spawning.** Both are on by default, so the random numbers differ and the world states cannot be compared one by one. That is why they were compared statistically. The comparison says nothing about situations that do not occur in the 10 scenes.

- **Random ticks and mob counts:** Compared with stock Paper 232 running separately. No difference was found in 37 kinds of blocks (crops, fire, ice and others) or in the number of mobs.
- **Spawn attempts:** Run inside Weft, alternating with Paper's spawning code. With about 4.15 million groups on each side, the difference was +0.05% (±0.18) in the overworld and 0.00% (±0.22) in the Nether. In the End it was +0.02% (±0.28), with about 3.15 million mobs on each side.
- **Limits:** This does not prove that there is no difference. Rare events such as growing saplings could be off by a few percent without this test noticing. Places where players crowd together, daytime, and spawn rules from datapacks have not been compared yet.

If even the random numbers have to match Paper, use Paper's code with `-Dweft.all=false`. With this setting, 910 comparisons in the same scenes were all identical too.

## What plugins can notice

- `Bukkit.getName()` returns `Weft`, not `Paper`.
- If a plugin edits chunk data directly through server internals, random ticks may notice the changed blocks late, after up to about 13 seconds.
