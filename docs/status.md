# Status

Finished features are first collected and reviewed together on `next`, and move to `main` after the review. **Do not rely on anything on `next` yet.** The [previews](https://github.com/jayden0903/weft/releases) are built from `next`.

## What is on `next`

| Feature | Default |
|---|---|
| Less computing and sending when players crowd into one place | on |
| Fast generation of new chunks on several threads | on |
| Saving that keeps up when many players leave at once, and no saving of unchanged chunks | on |
| Player files saved on another thread | on |
| Cheaper mob pathfinding (same results as Paper) | on |
| Fixes for slow spots on servers with a lot of Skript (2.14.3, 2.16.2) and ProtocolLib (5.4.0) | on |
| Loading of Java 25 classes | on |
| Less work for the network threads: packets that no plugin acts on go past it, shortcuts for GrimAC 2.3.74 and ViaVersion 5.13.2 | on |
| Compiled Skript triggers (Skript 2.14.3 only) | on |
| The world split into areas that tick on several threads (plugin code stays on the server thread) | off, `-Dweft.areas=true` |
| One crowded place shared by several threads (needs `-Dweft.areas=true`) | off, `-Dweft.team=true` |
| Faster startup, and keeping the clock up on virtual servers | off, see the [options on `next`](https://github.com/jayden0903/weft/blob/next/docs/options.md) |

- New chunks are the same as on stock Paper if they are generated in the same order. In a single run on a Mac, overworld generation went from 30 to 311 chunks per second on 1 thread and from 116 to 897 on 4 threads.
- On 4 cores, several threads bring nothing in crowded places, and in PvP with many plugins they make the server slower. On a server with 8 vCPUs, 4 threads were the fastest in crowds (1.6–1.8x faster than one thread), and 8 threads were hardly faster than one. If you try it there, add `-Dweft.threads=3` (3 helpers and the main thread).

## Reviews

- **Everything joined together:** the final review is done, and the faults it found are fixed. What was checked is in [Compatibility](compatibility.md).
- **Ticking on several threads:** Reviewed as well, but one difference is not explained yet: on 6 threads, one test scene with plugins that interfere in fights ends differently than on one thread. It stays off by default.
- **Still to do before the first beta:** the speed comparison with Paper, Purpur, Folia and Leaf.
- **Not done yet:** runs of several hours, servers with real players, servers with 16 or more processors.

## In progress

- PvP servers with many plugins: less work on the main thread (built and reviewed, comes after the beta)
- Crowded places on several cores
- Spreading players evenly over the network threads
- Tick spikes during autosaves

## Other branches

`areas`, `team` and `saves` are earlier states of features that are now on `next`.
