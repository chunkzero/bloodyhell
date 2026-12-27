#!/usr/bin/env bash
# A Java and a Bedrock client buy in the example shop, click in the same windows and get to see the same.
# Both clients are independent of our own packet code, and guess what a click does before the server says so.
# Needs ports 25600 and 25601.
set -euo pipefail
cd "$(dirname "$0")/.."
work=$(mktemp -d)
finish() {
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
act() { for w in java bedrock host; do seen[$w]=$(wc -l < "$work/$w.log"); done; echo "$2" >&"${to[$1]}"; }

${BLOOD:-blood} build bloodyhell.dev.main --dev --export-rt -o .cache/bloodyhell-dev >/dev/null
touch "$work"/{java,bedrock,host}.log
.cache/bloodyhell-dev shop 2> "$work/host.log" &
tries=1200 expect host started
mkfifo "$work/java" "$work/bedrock"
test/java/run.sh bot 127.0.0.1:25600 Alice < "$work/java" > "$work/java.log" 2>&1 &
test/bedrock/run.sh bot -net nethernet 127.0.0.1:25601 Bob < "$work/bedrock" > "$work/bedrock.log" 2>&1 &
declare -A to
exec {j}> "$work/java" {b}> "$work/bedrock"
to=([java]=$j [bedrock]=$b)

expect java '"spawned"'
expect bedrock '"spawned"'
expect bedrock '"creative","groups":[1-9]'

# A click in the shop is denied and buys instead, so the client that guessed otherwise is put right.
act java 'command shop';                expect java '"opened".*"Shop"'; expect java '"content".*"size":63'
act java 'click 11 0 pickup';           expect java 'Bought diamond_sword'; expect java '"slot":54,"item":"3 minecraft:emerald"'
expect java '"cursor","item":""'
act java 'click 11 0 pickup';           expect java 'Not enough emeralds'
act java 'close';                       expect java 'Come again'
act bedrock 'command shop';             expect bedrock '"opened".*Shop'
act bedrock 'request take window/15 cursor 1'
expect bedrock '"request".*"ok":false'; expect bedrock 'Bought apple'; expect bedrock '"item":"7 minecraft:emerald"'
act bedrock 'close';                    expect bedrock 'Come again'

# Both use one window. Mojang's own menus guess what each click does, and the server has nothing to correct.
act java 'command open generic_9x3';    expect java '"opened"'
act bedrock 'command open generic_9x3'; expect bedrock '"opened"'
from=$(wc -l < "$work/java.log")
act java 'click 0 1 pickup';            expect bedrock '"item":"16 minecraft:cobblestone","slot":0'
act java 'drag 0 1 2 3';                expect bedrock '"item":"5 minecraft:cobblestone","slot":3'
act java 'click 2 0 quick_move';        expect bedrock '"item":"","slot":2'
act java 'click 0 0 pickup';            expect bedrock '"item":"17 minecraft:cobblestone","slot":0'
act java 'click 0 0 pickup'
act java 'click 0 0 pickup_all';        expect bedrock '"item":"","slot":3'
act java 'click 4 0 pickup';            expect bedrock '"item":"32 minecraft:cobblestone","slot":4'
act java 'click 4 1 swap';              expect bedrock '"item":"10 minecraft:stone","slot":4'
act java 'click 4 1 throw';             expect java 'Dropped 10 stone'; expect bedrock '"item":"","slot":4'
if tail -n "+$((from + 1))" "$work/java.log" | grep -E '"event":"(slot|cursor)"'; then die "java guessed wrong"; fi
act bedrock 'request place own/1 window/8 4'
expect bedrock '"ok":true';             expect java '"slot":8,"item":"4 minecraft:stone"'
act bedrock 'request place own/1 window/9 7'
expect bedrock '"ok":false'; act bedrock 'close'; expect bedrock '"closed"'
act java 'command open hopper';         expect java '"opened".*"hopper"'
act java 'close'

# Items with everything on them, worn, held in the other hand and thrown out.
act java 'command kit';                 expect java '"slot":38,.*custom_data.*Coat.*Warm.*protection'
act java 'click 38 0 quick_move';       expect bedrock '"chestplate":"minecraft:leather_chestplate"'
act java 'key swap_item_with_offhand';  expect java '"slot":45,"item":"3 minecraft:emerald"'
act java 'key swap_item_with_offhand';  expect java '"slot":36,"item":"3 minecraft:emerald"'
act java 'click 6 0 pickup'
act java 'click -999 0 pickup';         expect java 'Dropped 1 leather_chestplate'
act java 'key drop_item';               expect java 'Dropped 1 emerald'
act bedrock 'command kit';              expect bedrock 'leather_chestplate.*Coat.*slot":2'
act bedrock 'inventory';                expect bedrock '"opened"'
act bedrock 'request place own/2 armor/1 1'; expect bedrock '"ok":true'; expect java '"equipment"'
act bedrock 'close'
act bedrock 'offhand';                  expect bedrock '"item":"7 minecraft:emerald","slot":0,"window":119'

# Creative players make items, and bundles hold them.
act java 'command creative';            expect java '"game_event"'
act java 'creative 40 bundle 1'
act java 'creative 41 diamond_sword[custom_name="Fang",damage=5] 1'
act java 'click 41 0 pickup'
act java 'click 40 0 pickup';           expect java '"slot":40,.*bundle_contents.*Fang'
act java 'click 40 1 pickup';           expect java '"cursor","item":".*Fang'
act bedrock 'command creative';         expect bedrock '"game_mode"'
act bedrock 'request create 5 own/4 64'; expect bedrock '"ok":true'
act bedrock 'window';                   expect bedrock '"own/4":"64 '

# What windows have besides slots.
act java 'command open furnace';        expect java '"window_data","property":2,"value":50'
act bedrock 'command open furnace';     expect bedrock '"window_data".*"value":200'
act bedrock 'command close';            expect bedrock '"byServer":true,"event":"closed"'
act java 'command open enchantment';    expect java '"window_data","property":7,"value":1'
act java 'button 0';                    expect java 'Button 0'
act java 'command open anvil';          expect java '"opened".*"anvil"'
act java 'rename Tooth';                expect java 'Name Tooth'
act java 'command open merchant';       expect java '"trades".*2 minecraft:emerald for 1 minecraft:leather_chestplate'
act java 'trade 0';                     expect java 'Trade 0'
cat "$work/host.log"
if grep -hE '"(warning|error|command_error|disconnected)"' "$work"/*.log; then echo "with warnings"; exit 1; else echo "all passed"; fi
