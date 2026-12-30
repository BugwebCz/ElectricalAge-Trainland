#!/usr/bin/env bash
# Integration test of the Custom Chip and PAL Chip: a throwaway plain Forge server (flat world, no players) is started twice,
# mods.eln.server.ChipSelfTest places, runs and digs out chips ("place") and checks them after a restart ("restart").
# Everything stays in build/selftest, which is deleted at the end (KEEP=1 keeps it).
#
# Electrical Age needs the CoFH API (RF), so CoFHCore is copied from MODS.
# Usage: FORGE=/path/to/forge-server MODS=/path/to/mods bash tools/selftest.sh   (build first, see docs/custom-chip.md)
set -euo pipefail
cd "$(dirname "$0")/.."
FORGE="${FORGE:-../forge-server}"
MODS="${MODS:-../../eln-test/mods}"
DIR=build/selftest
JAVA="${JAVA8_HOME:-$(/usr/libexec/java_home -v 1.8)}/bin/java"
JAR="${JAR:-$(ls -t build/libs/Eln-*.jar | grep -v -E 'dev|sources|api' | head -1)}"

rm -rf "$DIR"
mkdir -p "$DIR/mods"
cp "$FORGE"/forge-*-universal.jar "$FORGE"/minecraft_server.1.7.10.jar "$DIR/"
cp -R "$FORGE/libraries" "$DIR/"
cp "$JAR" "$MODS"/CoFHCore-*.jar "$DIR/mods/"
echo "eula=true" > "$DIR/eula.txt"
printf 'server-ip=127.0.0.1\nserver-port=%s\nonline-mode=false\nlevel-type=FLAT\nspawn-protection=0\nview-distance=4\ngenerate-structures=false\nspawn-monsters=false\nspawn-animals=false\n' "${PORT:-25591}" > "$DIR/server.properties"

run() {
  echo "== $1 ($JAR)"
  (cd "$DIR" && "$JAVA" -Xmx1500M -Deln.selftest="$1" -Dfml.queryResult=confirm -Dfile.encoding=UTF-8 -jar forge-*-universal.jar nogui < /dev/null > "$1.log" 2>&1) || true
  grep -a '\[ELN selftest\]' "$DIR/$1.log" | sed 's/^.*\[ELN selftest\] //' || echo "the server did not get to the test"
  grep -a -E 'Exception|ERROR' "$DIR/$1.log" | sort | uniq -c | head -10 || true
}

run place
run restart
ok=0
grep -a -q 'DONE [0-9]* passed, 0 failed' "$DIR/place.log" && grep -a -q 'DONE [0-9]* passed, 0 failed' "$DIR/restart.log" || ok=1
[ "${KEEP:-0}" = 1 ] || rm -rf "$DIR"
exit $ok
