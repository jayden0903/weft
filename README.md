<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/assets/logo-dark.svg">
    <img src="docs/assets/logo-light.svg" alt="Weft" height="100">
  </picture>
</p>

<p align="center">
  <b>Your Paper plugins, a third of the tick time.</b><br>
  A Minecraft server forked from Paper 1.21.4
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Minecraft-1.21.4-e5481f?style=flat-square" alt="Minecraft 1.21.4">
  <img src="https://img.shields.io/badge/Java-21-59636e?style=flat-square" alt="Java 21">
  <a href="LICENSE.md"><img src="https://img.shields.io/badge/license-GPL--3.0-59636e?style=flat-square" alt="GPL-3.0"></a>
  <img src="https://img.shields.io/badge/status-beta-59636e?style=flat-square" alt="Beta">
</p>

<p align="center">
  <a href="#getting-started">Getting started</a> ·
  <a href="docs/benchmarks.md">Benchmarks</a> ·
  <a href="docs/compatibility.md">Compatibility</a> ·
  <a href="docs/options.md">Options</a> ·
  <a href="docs/status.md">Status</a>
</p>

<br>

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/assets/tick-dark.svg">
    <img src="docs/assets/tick-light.svg" alt="Average tick time. 20 players spread out: Paper 36.7 ms, Weft 11.8 ms. 100 players in a town: 27.2 ms, 8.2 ms. 65 fighters in PvP with 18 plugins: 23.8 ms, 9.3 ms." width="760">
  </picture>
</p>

<p align="center">
  <sub>Averages of two runs with the same world, the same bots and the same Java options. <a href="docs/benchmarks.md">Method and all numbers</a></sub>
</p>

| On the same server | Paper | **Weft** |
|---|---|---|
| 400 players in a town | 6 ticks per second | **20 ticks per second** |
| 120 players spread out, several tick threads | 4 ticks per second | **20 ticks per second** |
| PvP with 18 plugins and scripts, most fighters at 20 ticks per second | 65 | **170** |
| 20 players spread out, CPU of the whole server | 1.0 cores | **0.5 cores** |

> [!WARNING]
> This is a beta. It has been tested with bots only, not yet on a server with many real players. Back up your worlds before you try it. Weft is a working title.

## Features

- **Your plugins stay as they are.** Drop in ordinary Paper plugins. As on Paper, plugin code runs on the main thread only.
- **Faster on a single thread.** Weft cuts work that Paper repeats every tick for nothing. All numbers above are with one tick thread, unless the table says otherwise.
- **Checked against Paper.** We ran the same scenes on both and compared the world state 910 times, with no differences. Random ticks and natural spawning draw other random numbers, so we compared their odds statistically. [Details](docs/compatibility.md)
- **Optimizations can be switched off.** Most have a switch of their own. Turn a suspicious one off with `-Dweft.<name>=false`, or all of them with `-Dweft.all=false`.
- **The main tick on several threads.** Always on with 4 or more processors, from the start of the server to its end. With 120 players spread out on 8 vCPUs, ticks got almost 5 times shorter. In one big crowd it can cost more than it brings, and one line in a file turns it off. [Details](docs/options.md#several-threads)

## Getting started

**To try it:** download the jar from the [releases](https://github.com/jayden0903/weft/releases) and use it in place of your Paper jar. You need Java 21.

**To build it yourself**, you need Git and Java 21:

```sh
git clone https://github.com/jayden0903/weft.git
cd weft
./gradlew applyAllPatches
./gradlew createMojmapPaperclipJar
```

The jar is in `weft-server/build/libs/`.

<details>
<summary>Running the tests</summary>

<br>

```sh
./gradlew test                    # Paper's tests and Weft's tests
./gradlew :weft-server:weftTest   # only Weft's tests
```

</details>

## Documentation

| Page | What it covers |
|---|---|
| [Benchmarks](docs/benchmarks.md) | All numbers against Paper, Folia, Leaf and Purpur, and where Weft does worse |
| [Compatibility](docs/compatibility.md) | What is identical to Paper and what is not |
| [Options](docs/options.md) | Several threads, turning optimizations off, faster startup, virtual servers, size of world files |
| [Status](docs/status.md) | What is being built, and the branches |

Found a bug or a plugin that does not work? Please open an [issue](https://github.com/jayden0903/weft/issues).

## License

Weft is based on [Paper](https://github.com/PaperMC/Paper) and inherits its GPL-3.0 license. See [LICENSE.md](LICENSE.md).
