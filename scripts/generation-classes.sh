#!/usr/bin/env bash
# Makes weft-server/src/main/resources/weft/generation-classes.txt: the classes that the server first needs when it makes land with villages, bastions and the like.
#
#   scripts/generation-classes.sh <log>@<seconds>... > weft-server/src/main/resources/weft/generation-classes.txt
#
# The logs come from servers that ran without the list and then made new chunks in all dimensions, several seeds, no players; seconds: when they said "Done", since the start of Java:
#   java -Dweft.generation.classes=false -Xlog:class+load=info:file=<log>:uptime ...
set -euo pipefail
for log in "$@"; do
  sed -n 's/^\[\([0-9.]*\)s\][^ ]* *\]* *\([^ ]*\) source: .*/\1 \2/p' "${log%@*}" | awk -v done="${log##*@}" '$1 > done { print $2 }'
done | grep -E '^(net\.minecraft|io\.papermc|org\.(bukkit|spigotmc)|com\.(destroystokyo|mojang)|ca\.spottedleaf|weft)\.' | grep -v 'Lambda\|\$\$\|/0x' | LC_ALL=C sort -u
