#!/usr/bin/env bash
# A Java and a Bedrock client watch arrows and a zombie in `examples/mobs`. Needs ports 25620 and 25621.
set -euo pipefail
cd "$(dirname "$0")/.."
work=$(mktemp -d)
trap 'kill $(jobs -p) 2>/dev/null || true; wait 2>/dev/null || true; rm -rf "$work"' EXIT
die() { echo "FAILED: $1"; tail -n 5 "$work"/*.log; exit 1; }

# Waits until a new line of someone's log matches.
expect() {
    local who=$1 what=$2 from=${seen[$1]:-0} i
    for i in $(seq 200); do
        if tail -n "+$((from + 1))" "$work/$who.log" 2>/dev/null | grep -qE "$what"; then echo "ok $who: $what"; return; fi
        sleep 0.05
    done
    die "$who never got $what"
}
both() { expect java "$1"; expect bedrock "$1"; }
declare -A seen
act() { for w in java bedrock; do seen[$w]=$(wc -l < "$work/$w.log"); done; echo "$2" >&"${to[$1]}"; }

${BLOOD:-blood} build mobs.main --dev -o .cache/bloodyhell-mobs >/dev/null
.cache/bloodyhell-mobs &
mkfifo "$work/java" "$work/bedrock"
test/java/run.sh bot 127.0.0.1:25620 Alice < "$work/java" > "$work/java.log" 2>&1 &
test/bedrock/run.sh bot -net nethernet 127.0.0.1:25621 Bob < "$work/bedrock" > "$work/bedrock.log" 2>&1 &
declare -A to
exec {j}> "$work/java" {b}> "$work/bedrock"
to=([java]=$j [bedrock]=$b)
both '"spawned"'
expect java '"entity_added".*"Bob"'
expect bedrock '"entity_added".*"Alice"'

# The arrow stops at the wall, at the same place for both, and falls once the wall is gone.
act java 'command shoot';  both '"entity_added".*"minecraft:arrow"'
both '"entity_moved".*"minecraft:arrow".*"z":8(\.0)?[,}]'
both '"entity_velocity".*"x":0(\.0)?,"y":0(\.0)?,"z":0'
act java 'move 1.5 -60 5.5 0 0'; expect bedrock '"entity_moved".*"z":5.5'
for y in -57 -58 -59 -60; do act java "break 1 $y 8"; done
both '"entity_moved".*"minecraft:arrow".*"y":-60(\.0)?,'
# An arrow pushes the zombie and is gone. The zombie comes and strikes all the same.
act java 'command zombie'; both '"entity_added".*"minecraft:zombie"'
act java 'command shoot';  both '"entity_added".*"minecraft:arrow"'; both '"entity_removed".*"minecraft:arrow"'
both '"entity_velocity".*"y":0\.[0-9]'
both '"entity_moved".*"minecraft:zombie"'
expect java 'The zombie strikes you'
act java 'quit';           expect bedrock '"entity_removed".*"Alice"'
act bedrock 'quit'
if grep -h '"warning"' "$work"/*.log; then echo "with warnings"; else echo "all passed"; fi
