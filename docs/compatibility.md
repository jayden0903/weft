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

## Checked for beta 3

- **World state:** the 12 scenes ended as on Paper again, with the same one exception in the order of packets.
- **Fights with GrimAC:** two scripted fights, the same reports and events as on Paper.
- **Shortcuts against Paper's way:** about 3.3 billion comparisons in a town and in PvP, with one and with several threads. One difference, seen once in about 30 rounds of players joining and leaving (whether an axolotl's idle behaviour may be skipped), which also happened with beta 2. We have not explained it yet.
- **Found after the release, only with `-Dweft.areas=true`:** while the land around a player is still loading, chunks within 128 blocks of the player can belong to another area. Such chunks get no random ticks and no mob spawns until the land in between is there. This happened in about half of the rounds of a test with 60 clients who join and leave far apart. By their code, the older betas have the same gap. With the default options it cannot happen. **Fixed on `next`:** 8 rounds without a difference. What remains is a player whose own chunk is not loaded yet: that player counts for no chunk until it is.
- **There and back:** one world went from Weft to Paper, back to Weft and to Paper again, nothing was missing.
- **60 clients joining and leaving with a stop in the middle:** on 1, 2 and more processors, with one and with several threads. All player files and chunks were intact.
- **All connections lost at once, then a stop or `/reload`:** plugins hear that every player has quit.
- **20 minutes of PvP with 100 bots, all plugins and scripts:** 19.9 ticks per second, average tick 10.8 ms, longest 182 ms. The memory in use did not grow.

The 20 minutes of PvP, the way there and back, and the comparisons in the town ran with the build before the last three changes (plugins hear of every quit at a stop, backups of player files, land for many joining players). The scenes, the fights, the unit tests, the joining and leaving with a stop, and part of the comparisons were repeated with the final code.

## Checked for beta 2

With bots, like everything here.

- **World state:** 12 scenes with the same random numbers ended in the same state as on Paper. In one of them the packets come in another order, but they also differ between two runs of Paper.
- **Fights with GrimAC:** two scripted fights. Every client got the same packets in every tick as on Paper, and GrimAC reported the same.
- **Shortcuts against Paper's way:** about 1.9 billion comparisons in a town and in PvP, no difference.
- **There and back:** one world went from Weft to Paper, back to Weft and to Paper again. Blocks, chests, entities, scores and players were all still there each time.
- **`/reload confirm` three times** with ProtocolLib, Skript and players online: the same error lines as on Paper.
- **60 clients joining and leaving about 700 times in 36 seconds, with a stop in the middle:** all player files and chunks were intact after the restart.
- **20 minutes of PvP with 100 bots, all plugins and scripts:** the memory in use did not grow.

Most of these ran with the build right before the last three small repairs. The scenes, the unit tests, the 700 joins and part of the comparisons were repeated with the final code.

**Skript's alias error:** `Could not load aliases concurrently` is a fault in Skript 2.14.3 that also happens on stock Paper. Skript reads its aliases on a second thread while add-ons such as SkBee change the same tables. Weft now prevents it without touching the plugin file. With an add-on that provokes the error, 34 of 42 starts failed on Paper and 0 of 40 on Weft.

## Checked for the first beta

All of this was done with bots. No run lasted for hours, and there were no real players.

- **Fights with GrimAC:** 8 bots played the same two fights on both servers. Every client got the same packets in every tick (about 430,000 in all), and GrimAC reported the same. Within a tick, 11 recipe book packets came at a slightly different place.
- **Shortcuts against Paper's way:** 60 fighters with many plugins and scripts, 660 million comparisons in 181 checks, no difference.
- **Skript and ProtocolLib:** Skript's own tests gave the same results as with Paper's code. ProtocolLib was asked about 870,000 times and never on a wrong thread.
- **18 real plugins, also with `/reload`:** no error that Paper does not have. A few of the 383 recorded answers differ from a stored Paper run. Most of them also differ between two Paper runs, but not all are explained yet.
- **There and back:** one server folder was opened by Paper, Weft, Paper, Weft and Paper again. Weft reported no errors.
- **21 minutes with 60 fighters:** the memory in use did not grow.

## What plugins can notice

- `Bukkit.getName()` returns `Weft`, not `Paper`.
- If a plugin edits chunk data directly through server internals, random ticks may notice the changed blocks late, after up to about 13 seconds.
- If the disk cannot keep up, Weft saves chunks a little later. A villager without offers draws them when it is saved, so with the same seed the offers can differ from Paper's. This was seen on 2 processors. `-Dweft.savegate=false` turns it off.
- With several threads turned on, events of different areas can come in another order. This is off by default.
