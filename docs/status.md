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

- **Ticking on several threads:** Two reviews are done (one tried to break it, one ran it with 18 real plugins), and the faults they found are fixed. One of them could freeze the server for good when ProtocolLib was installed.
- **Crowds, Skript, sending and saving:** joined, and being reviewed together now. The network part is being reviewed as well.
- **Still to do:** the final review of everything joined together, with long runs, updates from Paper and back, and many plugins.

## In progress

- PvP servers with many plugins: less work on the main thread
- Crowded places on several cores
- Spreading players evenly over the network threads
- Tick spikes during autosaves

## Other branches

`areas`, `team` and `saves` are earlier states of features that are now on `next`.
