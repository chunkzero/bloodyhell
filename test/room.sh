#!/usr/bin/env bash
# Plays in the example room with Java and Bedrock clients at once, and changes its code while they are in.
# The clients are independent of our own packet code. Needs ports 25570 and 25571.
set -euo pipefail
cd "$(dirname "$0")/.."
work=$(mktemp -d)
source=examples/room/room.blood
cp "$source" "$work/room.blood"
finish() {
    cp "$work/room.blood" "$source"
    kill $(jobs -p) 2>/dev/null || true
    wait 2>/dev/null || true
    rm -rf "$work"
}
trap finish EXIT

die() { echo "FAILED: $1"; tail -n 5 "$work"/*.log; exit 1; }

# Waits until a new line of someone's log matches.
expect() {
    local who=$1 what=$2 from=${seen[$1]:-0} i
    for i in $(seq "${tries:-200}"); do
        if tail -n "+$((from + 1))" "$work/$who.log" 2>/dev/null | grep -qE "$what"; then echo "ok $who: $what"; return; fi
        sleep 0.05
    done
    die "$who never got $what"
}
# Tells a client to do something. What it and the others get from here on counts as new.
declare -A seen
act() { for w in java bedrock host carol; do seen[$w]=$(wc -l < "$work/$w.log"); done; echo "$2" >&"${to[$1]}"; }

${BLOOD:-blood} build bloodyhell.dev.main --dev --export-rt -o .cache/bloodyhell-dev >/dev/null
touch "$work"/{java,bedrock,host,carol}.log
.cache/bloodyhell-dev room 2> "$work/host.log" &
# The first build takes longer than anything after it.
tries=1200 expect host started
mkfifo "$work/java" "$work/bedrock"
test/java/run.sh bot 127.0.0.1:25570 Alice < "$work/java" > "$work/java.log" 2>&1 &
test/bedrock/run.sh bot -net nethernet 127.0.0.1:25571 Bob < "$work/bedrock" > "$work/bedrock.log" 2>&1 &
declare -A to
exec {j}> "$work/java" {b}> "$work/bedrock"
to=([java]=$j [bedrock]=$b)

expect java '"spawned"'
expect bedrock '"spawned"'
expect java '"entity_added".*"Bob"'
expect bedrock '"entity_added".*"Alice"'
act java 'chat hi from java';          expect bedrock 'hi from java'; expect java 'hi from java'
act bedrock 'chat hi from bedrock';    expect java 'hi from bedrock'
act java 'move 3.5 -60 3.5 90 0';      expect bedrock '"entity_moved".*"x":3.5,"y":-60,"yaw":90,"z":3.5'
act bedrock 'move -2.5 -60 0.5 180 0'; expect java '"entity_moved".*"x":-2.5,"y":-60.0,"z":0.5,"yaw":-?180'
act java 'sneak on';                   expect bedrock '"sneaking".*"entity_data"'
act bedrock 'sneak on';                expect java '"entity_data".*CROUCHING'
act java 'place 2 -61 2 up';           expect bedrock '"minecraft:stone".*"x":2,"y":-60,"z":2'; expect java 'block_ack'
act bedrock 'break 2 -60 2';           expect java '"x":2,"y":-60,"z":2,"state":"minecraft:air"'
act bedrock 'hold 1'
act bedrock 'place -2 -61 2 1';        expect java '"x":-2,"y":-60,"z":2,"state":"minecraft:oak_planks"'
act java 'break -2 -60 2';             expect bedrock '"minecraft:air".*"x":-2,"y":-60,"z":2'
act java 'command hello';              expect java 'Hello from the room'
sed -i 's/Hello from the room/Hello from new code/' "$source"
expect host 'reloaded'
act java 'command hello';              expect java 'Hello from new code'
act bedrock 'command hello';           expect bedrock 'Hello from new code'
act bedrock 'quit';                    expect java '"entity_removed"'; expect java '"player_unlisted"'
mkfifo "$work/carol"
test/java/run.sh bot 127.0.0.1:25570 Carol < "$work/carol" > "$work/carol.log" 2>&1 &
exec {c}> "$work/carol"
to[carol]=$c
expect carol '"spawned"';              expect java '"entity_added".*"Carol"'
act carol 'quit';                      expect java '"entity_removed"'; expect java '"player_unlisted"'
act java 'quit';                       expect java '"reason":"quit"'
cat "$work/host.log"
if grep -h '"warning"' "$work"/*.log; then echo "with warnings"; else echo "all passed"; fi
