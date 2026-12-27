#!/usr/bin/env bash
# A Java and a Bedrock client build, dig and travel in `examples/terrain`. The Java client also lights what it got with
# vanilla's engine and compares. Needs ports 25650 and 25651.
set -euo pipefail
cd "$(dirname "$0")/.."
work=$(mktemp -d)
trap 'kill $(jobs -p) 2>/dev/null || true; wait 2>/dev/null || true; rm -rf "$work"' EXIT
die() { echo "FAILED: $1"; tail -n 5 "$work"/*.log | cut -c1-600; exit 1; }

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
# Asks a client for a block it has. The answer to `block` may come before the change, so it asks again.
shows() {
    local i
    for i in $(seq 40); do
        act "$1" "block $2"
        sleep 0.1
        if tail -n "+$((seen[$1] + 1))" "$work/$1.log" | grep '"event":"block"' | grep -qE "$3"; then echo "ok $1 at $2: $3"; return; fi
    done
    die "$1 has no $3 at $2"
}

${BLOOD:-blood} build terrain.main -o .cache/bloodyhell-terrain >/dev/null
.cache/bloodyhell-terrain &
mkfifo "$work/java" "$work/bedrock"
test/java/run.sh bot 127.0.0.1:25650 Alice < "$work/java" > "$work/java.log" 2>&1 &
test/bedrock/run.sh bot -net nethernet 127.0.0.1:25651 Bob < "$work/bedrock" > "$work/bedrock.log" 2>&1 &
declare -A to
exec {j}> "$work/java" {b}> "$work/bedrock"
to=([java]=$j [bedrock]=$b)
both '"spawned"'
expect java '"entity_added".*"Bob"'
# The farthest corner of what each sees comes last.
expect java '"chunk","x":-12,"z":-12|"chunk".*"x":-1[12],"z":-1[12]'
shows java '20 -60 4' 'terrain:ash'; shows bedrock '20 -60 4' '"biome":"terrain:ash"'; shows bedrock '-20 -60 4' '"biome":"[0-9]+"'; shows java '-20 -60 4' '"biome":"minecraft:'

# Many blocks at once, with light.
act java 'command build'
expect java 'ClientboundSectionBlocksUpdate|"x":4,"y":103,"z":4,"state":"minecraft:glowstone"'
shows bedrock '4 103 4' 'minecraft:glowstone'
shows java '4 103 4' '"state":"minecraft:glowstone'; shows java '4 101 4' '"skyLight":0,"blockLight":13'
act java light; expect java '"light","chunks":[1-9][0-9]+,.*"wrong":0[,}]'

# Blocks turn to who places them and join their neighbors.
act java 'hold 1'; act java 'place 1 100 3 west'
both '"x":0,"y":100,"z":3'
shows java '0 100 3' 'oak_stairs\[facing=south,half=bottom'; shows bedrock '0 100 3' 'oak_stairs.*"upside_down_bit":0'
act bedrock 'hold 2'; act bedrock 'place 1 102 3 4'
shows java '0 102 3' 'oak_fence\[east=true'; shows bedrock '0 102 3' 'oak_fence'
act java 'hold 3'; act java 'place 1 104 2 up'
shows java '1 106 2' 'oak_door\[.*half=upper'; shows bedrock '1 105 2' 'wooden_door.*"upper_block_bit":0'
act java 'hold 4'; act java 'place 1 102 1 west'
shows java '0 102 1' 'wall_torch\[facing=west'; shows bedrock '0 102 1' 'torch.*"torch_facing_direction":"east"'
act bedrock 'hold 5'; act bedrock 'place 3 104 2 1'; act bedrock 'place 4 104 2 1'
shows java '3 105 2' 'chest\[.*type=(left|right)'; shows bedrock '3 105 2' '"pairx":4'
act java light; expect java '"light","chunks":[1-9][0-9]+,.*"wrong":0[,}]'

# What a block carries.
act java 'command undo'; shows bedrock '4 103 4' 'minecraft:air'; shows java '4 103 4' 'minecraft:air'
act java 'command sign'
shows java '4 100 4' 'Hello.*a sign'; shows bedrock '4 100 4' '"Text":"Hello.*from.*a sign'
act java 'pick_block 4 100 4';    expect java 'You picked oak_sign'; expect java '"slot".*oak_sign'
act bedrock 'pick_block 4 100 4'; expect bedrock 'You picked oak_sign'; expect bedrock '"slot".*oak_sign'

# Digging takes the time it takes, and others see it.
act java 'command build'; shows bedrock '3 99 3' 'minecraft:stone'
act java 'move 2.5 100 2.5 0 0'; act bedrock 'move 5.5 100 5.5 0 0'
act java 'command survival'; act bedrock 'command survival'
act java 'hold 0'; act bedrock 'hold 0'
sleep 0.5
act java 'break 1 100 2 3';     expect java '"x":1,"y":100,"z":2,"state":"minecraft:stone"'
act java 'break 1 101 2 13';    expect bedrock 'LevelEvent\{EventType:3600 Position:\[1 101 2\] EventData:5461'; expect bedrock '"minecraft:air".*"x":1,"y":101,"z":2'
act bedrock 'break 7 100 5 3';  sleep 0.5; shows java '7 100 5' '"state":"minecraft:stone"'; shows bedrock '7 100 5' 'minecraft:stone'
act bedrock 'break 7 101 5 13'; expect java '"crack"'; expect java '"x":7,"y":101,"z":5,"state":"minecraft:air"'
act java light; expect java '"light","chunks":[1-9][0-9]+,.*"wrong":0[,}]'

# A world of another height.
act java 'command tall';    expect java '"spawned".*"y":1\.0'
act bedrock 'command tall'; expect bedrock '"dimension":1000,"event":"dimension"'
shows java '0 0 0' 'minecraft:end_stone'; shows bedrock '0 -100 0' 'minecraft:end_stone'
act bedrock 'command land'; expect bedrock '"dimension":0,"event":"dimension"'
shows bedrock '0 100 0' '"loaded":true'
act java 'quit';            expect java '"reason":"quit"'
act bedrock 'quit'
if grep -h '"warning"' "$work"/*.log; then echo "with warnings"; else echo "all passed"; fi
