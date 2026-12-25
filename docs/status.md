# Status

Beta 3 is out. Finished features are first collected and reviewed together on `next` and move to `main` after the review. The [releases](https://github.com/jayden0903/weft/releases) are built from `main`.

## What is in beta 3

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
| Compiled Skript triggers (Skript 2.14.3 only) | on |
| Fix for Skript 2.14.3 sometimes failing to load its aliases | on |
| Less memory in use, and memory given back when nobody is online | on |
| Fewer long ticks when chunks load and when many players join or leave | on |
| The world split into areas that tick on several threads (plugin code stays on the server thread) | off, `-Dweft.areas=true` |
| One crowded place shared by several threads (needs `-Dweft.areas=true`) | off, `-Dweft.team=true` |
| Faster startup, and keeping the clock up on virtual servers | off, see the [options](options.md) |

- New chunks are the same as on stock Paper if they are generated in the same order. In a single run on a Mac, overworld generation went from 30 to 311 chunks per second on 1 thread and from 116 to 897 on 4 threads.
- Several threads help most when players are spread out, a little less in crowds, and not in PvP with many plugins. [Numbers](benchmarks.md#the-tick-on-several-threads-optional-off-by-default)

## Reviews

- **Everything joined together:** each beta got a review of all its changes, and the faults found were fixed. What was checked is in [Compatibility](compatibility.md).
- **Ticking on several threads:** Reviewed as well, but one difference is not explained yet: on 6 threads, one test scene with plugins that interfere in fights ends differently than on one thread. It stays off by default. While land is still loading, some chunks near a player can also miss random ticks and mob spawns ([details](compatibility.md#checked-for-beta-3)).
- **Not done yet:** runs of several hours, servers with real players, servers with 16 or more processors, Windows, and processors with two threads per core (only simulated).

## In progress

- Cheaper sending in crowds when a plugin looks at every packet: today that costs about as much as on Paper
- PvP with 200 fighters on 4 vCPUs
- Crowded places on several cores: about 3 times faster is the limit of the present design, so this needs another one

## Other branches

`areas`, `team` and `saves` are earlier states of features that are now on `main`.
