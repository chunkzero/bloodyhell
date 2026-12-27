#!/usr/bin/env bash
# A Java and a Bedrock client watch arrows and mobs in `examples/mobs`. Needs ports 25620 and 25621.
source "$(dirname "$0")/shared.bash"

${BLOOD:-blood} build mobs.main --dev -o .cache/bloodyhell-mobs >/dev/null
.cache/bloodyhell-mobs &
mkfifo "$work/java" "$work/bedrock"
test/java/run.sh bot 127.0.0.1:25620 Alice < "$work/java" > "$work/java.log" 2>&1 &
test/bedrock/run.sh bot -net nethernet 127.0.0.1:25621 Bob < "$work/bedrock" > "$work/bedrock.log" 2>&1 &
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
act java 'command clear';  both '"entity_removed".*"minecraft:zombie"'
# One flies in the air, one stays in the water, one shoots and one comes along.
act java 'command bat';    both '"entity_added".*"minecraft:bat"'; both '"entity_moved".*"minecraft:bat".*"y":-5[0-9]'
act java 'command cod';    both '"entity_added".*"minecraft:cod"'; both '"entity_moved".*"minecraft:cod".*"y":-6[1-3]'
act java 'command clear';  both '"entity_removed".*"minecraft:cod"'
act java 'command skeleton'; both '"entity_added".*"minecraft:skeleton"'
expect java '"bundle","parts":\["minecraft:skeleton",.*"set_equipment"'
expect bedrock '"armor".*"helmet":"minecraft:iron_helmet"'
both '"entity_added".*"minecraft:arrow"'; expect java 'The skeleton hits you'
act java 'command clear';  both '"entity_removed".*"minecraft:skeleton"'
act java 'command wolf';   both '"entity_added".*"minecraft:wolf"'
act java 'move 1.5 -60 -9.5 0 0'; both '"entity_moved".*"minecraft:wolf".*"z":-[6-9]'
act java 'quit';           expect bedrock '"entity_removed".*"Alice"'
act bedrock 'quit'
if grep -h '"warning"' "$work"/*.log; then echo "with warnings"; else echo "all passed"; fi
