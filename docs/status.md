# Status

Finished features are first collected and reviewed together on `next`, and move to `main` after the review. **Do not rely on anything on `next` yet.**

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
| The world split into areas that tick on several threads (plugin code stays on the server thread) | off, `-Dweft.areas=true` |
| One crowded place shared by several threads (needs `-Dweft.areas=true`) | off, `-Dweft.team=true` |
| Faster startup, and keeping the clock up on virtual servers | off, see the [options on `next`](https://github.com/jayden0903/weft/blob/next/docs/options.md) |

- New chunks are the same as on stock Paper if they are generated in the same order. In a single run on a Mac, overworld generation went from 30 to 311 chunks per second on 1 thread and from 116 to 897 on 4 threads.
- In PvP with many plugins, turning on several threads still makes the server slower. This is being worked on.

## Reviews

- **Ticking on several threads:** Two reviews are done (one tried to break it, one ran it with 18 real plugins), and the faults they found are fixed. One of them could freeze the server for good when ProtocolLib was installed.
- **Still to do:** a review of everything joined together: Skript, sending, saving and chunk generation.

## In progress

- Servers with many plugins and a lot of Skript
- Networking
- Crowded places on several cores
- Tick spikes during autosaves

## Other branches

`areas`, `team` and `saves` are earlier states of features that are now on `next`.
