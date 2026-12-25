# Options

All of these go into the start command, before `-jar`.

## Turning optimizations off

Most optimizations have a switch of their own.

| Option | What it does |
|---|---|
| `-Dweft.<name>=false` | Turns off one optimization |
| `-Dweft.all=false` | Turns off all of them (if even the random numbers have to match Paper) |

## Several threads (off by default)

| Option | What it does |
|---|---|
| `-Dweft.areas=true` | Splits the world into areas, one for each group of players far from the others, and ticks them on several threads |
| `-Dweft.team=true` | Also shares one crowded place between the threads (needs `-Dweft.areas=true`) |
| `-Dweft.threads=<n>` | Number of helper threads beside the main thread. Default: 2 on 4 processors, 3 on 5 to 8, 5 on more |

On a server with 8 vCPUs, 4 threads made the average tick 3.2 times shorter with 120 spread-out players (measured with an earlier version), 2.0 to 2.2 times with 400 players in a town and 2.1 to 2.2 times with 100. In PvP with many plugins they brought next to nothing. [All numbers](benchmarks.md#the-tick-on-several-threads-optional-off-by-default)

- Plugin code stays on the main thread. Listeners can hear the events of different areas in another order than on Paper, so try it with your plugins first.
- More threads are not always better. On that server, 8 threads were slower than 4 in crowds.
- Nobody has measured a server with 16 or more processors yet.

## Shortcuts for network plugins (on by default)

| Option | What it does |
|---|---|
| `-Dweft.pass=false` | Packets go through the network handlers of all plugins again, also of those that do nothing with them |
| `-Dweft.grim=false` | Leaves GrimAC as it is. Weft knows only version 2.3.74 and never touches others |
| `-Dweft.net.streamHandlers=<names>` | For handlers next to the socket that only count bytes: several packets may reach them in one buffer. If this helps, Weft names the handler in the log |
| `-Dweft.via.pass=false` | Packets that need no translation go through ViaVersion again. Weft knows only version 5.13.2 |

## Long ticks, memory and Skript (on by default)

| Option | What it does |
|---|---|
| `-Dweft.longticks=100` | Logs what the main thread waited for in every tick longer than 100 ms |
| `-Dweft.poi.together=false` | Villagers in search of a bed read land that is not loaded one chunk after the other again, as on Paper |
| `-Dweft.saves.confirmlater=false` | The main thread waits again until the disk has confirmed each player file |
| `-Dweft.chunkloader.pace=false` | Land far from the players comes at full speed again, even if ticks are long and at least 8 players wait for land |
| `-Dweft.leave.queue=false` | All players who leave at once are handled in the same tick again |
| `-Dweft.gen.giveway.short=false` | World generation no longer steps back when the main thread lacks a processor. Land appears sooner when many players join, but there are more long ticks |
| `-Dweft.giveback=false` | No garbage collection to give memory back when nobody is online (30 seconds after the start, 2 minutes after the last player left). It only works if `-Xms` is smaller than `-Xmx` |
| `-Dweft.skript.start=false` | Leaves the loading of aliases in Skript 2.14.3 as it is |

## Measuring and checking

| Option | What it does |
|---|---|
| `-Dweft.timings=true` | Logs the time of each phase of the tick |
| `-Dweft.ab=<names>` or `-Dweft.ab=all` | Turns optimizations on and off in turns within one server to compare them (read the result with `scripts/ab.py`) |
| `-Dweft.verify=true` | Compares every shortcut with Paper's way (slow, for testing) |

## Faster startup (optional)

With the options below, Java saves the classes it has loaded to `weft.jsa` when the server stops and uses them again at the next start. Startup takes 20–30% less time (measured on a Mac). Tick times and chunk generation after startup stay the same, and plugins behave the same.

```sh
java -Xms4G -Xmx4G -XX:+AutoCreateSharedArchive -XX:SharedArchiveFile=weft.jsa -XX:+VerifySharedSpaces -Xlog:cds=off,cds+dynamic=off -jar weft.jar nogui
```

- The first start is as slow as before. Writing the file makes that stop take 3–5 seconds longer and needs about 0.3 GB of extra memory. The file is about 130 MB, or up to 260 MB with many plugins.
- If you replace the server jar or the file gets damaged, Java ignores the old file and Weft deletes it so that a new one is written. The next two starts are then as slow as before. You can also delete the file yourself at any time.
- If a run stops before the server is fully up, for example because the EULA has not been accepted, its file holds only half of the classes. Weft deletes it at the next start, and the run after that writes a new one.
- Do not use these options if your start command has `-javaagent` (for example authlib-injector), `-agentlib` or `-agentpath`. Without an existing `weft.jsa`, Java prints `Error occurred during CDS dumping` and exits without starting the server.
- Always include `-XX:+VerifySharedSpaces`. Without it, the server may fail to start if the file gets damaged on disk.

## Faster on virtual servers (optional)

On Linux, Weft asks the system to use large 2 MB pages for the heap memory that is already in use. It does not change any system settings. Turn this off with `-Dweft.hugepages=false`.

Many hosts lower the clock of idle virtual servers. If yours does, add `-Dweft.awake=25` to the start command. The main thread then stays awake for 25 ms of every tick, and the clock drops less. On an EPYC with 4 vCPUs and both turned on, the average tick went from 13.3–14.4 to 11.4–12.1 ms with 20 players spread out, and from 9.1–9.2 to 7.5–7.7 ms with 100 players in a town.

- This costs about half a core of extra CPU while players are online. Do not use it in containers with a CPU limit or on servers whose clock does not drop.
- It changes nothing on servers so busy that ticks take longer than 25 ms.

## Size of the world files

Weft compresses chunks more lightly than Paper, which makes saving faster. In return, the files in the `region` folders are 6–8% larger (measured in the overworld, the Nether and the End, generated with three datapacks). The format and the contents are the same as Paper's, so other servers and tools can read them as usual.

- `-Dweft.savepack.level=6` in the start command saves chunks at the same size as Paper.
- Without this option, Weft uses the number in `misc.compression-level` of `config/paper-global.yml` if there is one. Paper uses that value for network compression only.
