# Status

Beta 4 is out. Finished features are first collected and reviewed together on `next` and move to `main` after the review. The [releases](https://github.com/jayden0903/weft/releases) are built from `main`.

## What is in beta 4

| Feature | Default |
|---|---|
| Less computing and sending when players crowd into one place | on |
| Fast generation of new chunks on several threads | on |
| Saving that keeps up when many players leave at once, and no saving of unchanged chunks | on |
| Player files and `level.dat` saved on another thread | on |
| Cheaper mob pathfinding (same results as Paper) | on |
| Fixes for slow spots on servers with a lot of Skript (2.14.3, 2.16.2) and ProtocolLib (5.4.0) | on |
| Loading of Java 25 classes | on |
| Less work for the network threads: packets that no plugin acts on go past it, shortcuts for GrimAC 2.3.74 and ViaVersion 5.13.2 | on |
| Cheap sending in crowds even if a plugin looks at every packet | on |
| Compiled Skript triggers (Skript 2.14.3 only) | on |
| Fix for Skript 2.14.3 sometimes failing to load its aliases | on |
| Less memory in use, and memory given back when nobody is online | on |
| Fewer long ticks when chunks load and when many players join or leave | on |
| The world split into areas that tick on several threads (plugin code stays on the server thread) | always on with 4 or more processors |
| One crowded place shared by several threads | the same |
| Faster startup, and keeping the clock up on virtual servers | off, see the [options](options.md) |

- New chunks are the same as on stock Paper if they are generated in the same order. In a single run on a Mac, overworld generation went from 30 to 311 chunks per second on 1 thread and from 116 to 897 on 4 threads.
- Several threads help most when players are spread out, a little less in crowds, and not in PvP with many plugins. There ticks get a little longer with them, and `one-thread=true` is faster. [Numbers](benchmarks.md#several-threads)

## Reviews

- **Everything joined together:** each beta got a review of all its changes, and the faults found were fixed. What was checked is in [Compatibility](compatibility.md).
- **Ticking on several threads:** On by default since beta 4, after a review of its own. The test fight that ended differently on 6 threads is explained: the test plugin decided by how many ticks a player had been standing there, and that depends on how fast land loads. One thread differs from itself in the same way. With repeatable decisions, 1, 3, 4 and 6 threads end the same.
- **Not done yet:** servers with real players, servers with 16 or more processors, Windows, and processors with two threads per core (only simulated).

## In progress

- PvP with 200 fighters on 4 vCPUs: held in 11 of 16 runs so far
- Other Minecraft versions, beginning with 1.20.1
- Crowded places on several cores: about 3 times faster is the limit of the present design. Another design for PvP with many plugins, split by kind of work instead of by place, was tried on `next`: at most 1.4 times faster by calculation, so only its cheap parts stay

## Other branches

`areas`, `team` and `saves` are earlier states of features that are now on `main`.
