# Options

All of these go into the start command, before `-jar`.

## Turning optimizations off

Most optimizations have a switch of their own.

| Option | What it does |
|---|---|
| `-Dweft.<name>=false` | Turns off one optimization |
| `-Dweft.all=false` | Turns off all of them (if even the random numbers have to match Paper) |

## Measuring and checking

| Option | What it does |
|---|---|
| `-Dweft.timings=true` | Logs the time of each phase of the tick |
| `-Dweft.ab=<names>` or `-Dweft.ab=all` | Turns optimizations on and off in turns within one server to compare them (read the result with `scripts/ab.py`) |
| `-Dweft.verify=true` | Compares every shortcut with Paper's way (slow, for testing) |
