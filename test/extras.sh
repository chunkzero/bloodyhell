#!/usr/bin/env bash
# Goes through signs, books, maps, crafting and the rest of `examples/extras` with a Java and a Bedrock client.
# The clients are independent of our own packet code. Needs ports 25680 and 25681.
set -euo pipefail
cd "$(dirname "$0")/.."
work=$(mktemp -d)
finish() {
    kill $(jobs -p) 2>/dev/null || true
    wait 2>/dev/null || true
    rm -rf "$work"
}
trap finish EXIT

declare -A seen to
failed=0 tries=400
# Waits until a line someone got since the last `act` matches. Goes on after a failure, to find them all in one run.
expect() {
    local who=$1 what=$2
    for _ in $(seq $tries); do
        if tail -n "+$((${seen[$who]:-0} + 1))" "$work/$who.log" 2>/dev/null | grep -qE -- "$what"; then echo "ok $who: $what"; return; fi
        sleep 0.05
    done
    echo "FAILED $who: $what"
    tail -n "+$((${seen[$who]:-0} + 1))" "$work/$who.log" | grep -vE '"chunk"|set_time|SetTime' | cut -c 1-500
    failed=1
}
# Tells a client to do something.
act() { for w in java bedrock; do seen[$w]=$(wc -l < "$work/$w.log"); done; echo "$2" >&"${to[$1]}"; }
show() { act "${2:-java}" "command $1"; }

${BLOOD:-blood} build extras.main --dev -o .cache/bloodyhell-extras >/dev/null
.cache/bloodyhell-extras 2> "$work/host.log" &
mkfifo "$work/java" "$work/bedrock"
for _ in $(seq $tries); do grep -q started "$work/host.log" && break; sleep 0.05; done
test/java/run.sh bot 127.0.0.1:25680 Alice < "$work/java" > "$work/java.log" 2>&1 &
test/bedrock/run.sh bot -net nethernet 127.0.0.1:25681 Bob < "$work/bedrock" > "$work/bedrock.log" 2>&1 &
exec {j}> "$work/java" {b}> "$work/bedrock"
to=([java]=$j [bedrock]=$b)
expect java 'code_of_conduct.*Be nice'; expect java 'server_links.*example.com'; expect java 'custom_report_details.*extras'
expect java '"spawned"'; expect java 'Brand vanilla'
expect bedrock '"recipes"'; expect bedrock '"spawned"'
expect java '"entity_added".*"Bob"'
expect bedrock '"entity_added".*"Alice"'
((failed)) && exit 1
tries=40

show sign;            expect java 'open_sign_editor.*x=2, y=-60, z=0.*FRONT'; expect java 'block_entity_data'
act java 'sign 2 -60 0 Hello|there||'; expect java 'Signed Hello, there'; expect bedrock 'Text":"Hello.*"block_entity"'
show sign bedrock;    expect bedrock 'OpenSign.*FrontSide:true'
act bedrock 'sign 2 -60 0 Hey|you'; expect bedrock 'Signed Hey, you'; expect java 'block_entity_data'
show read;            expect java 'set_player_inventory'; expect java 'open_book'
show read bedrock;    expect bedrock '"form".*Once.*The end'
show write;           expect java 'writable_book'
act java 'book 0 First|Second'; expect java 'Wrote First, signed: false'
act java 'book 0 First Mine';   expect java 'Wrote First, signed: true'; expect java 'written_book'
show write bedrock;   expect bedrock 'writable_book'
act bedrock 'book 0 Page Mine'; expect bedrock 'Wrote Page, signed: true'; expect bedrock 'written_book'
show map;             expect java 'map_item_data.*id=5.*Here'; expect java 'filled_map.*map_id'
show map bedrock;     expect bedrock 'ClientBoundMapItemData.*MapID:5'; expect bedrock 'filled_map.*map_uuid'
act bedrock 'map 9';  expect bedrock 'Needs map 9'
show boom;            expect java 'Boom: true'; expect java 'level_particles.*explosion'; expect java '"sound".*explode'
                      expect bedrock '"particle".*explosion'; expect bedrock 'explode'
show goal;            expect java 'update_advancements.*shouldReset=true, added=.*extras:win'; expect java 'extras:win=.*obtained=1970'; expect java 'added=.*bloodyhell:toast.*showAdvancements=true'; expect bedrock 'ToastRequest.*Winner'; expect bedrock 'ToastRequest.*Lunch'
show 'way true';      expect java 'waypoint.*operation=TRACK.*x=100'; expect bedrock 'LocatorBar'
show 'way false';     expect java 'waypoint.*operation=UNTRACK'; expect bedrock 'LocatorBar'
show rules;           expect java '"game_event","id":11,"value":1.0'; expect bedrock 'GameRulesChanged.*showcoordinates.*false.*doimmediaterespawn.*true'
show blur;            expect java 'post_effects.*creeper'
act java stats;       expect java 'award_stats.*jump.*7'
show wait;            expect java 'cooldown.*ender_pearl.*40'
show wait bedrock;    expect bedrock 'ender_pearl.*40'

show craft;           expect java 'recipe_book_add'; expect java '"item":"8 minecraft:oak_log'
act java 'recipe 0';  expect java '"slot":1,"item":"1 minecraft:oak_log'; expect java '"slot":0,"item":"4 minecraft:oak_planks'
act java 'click 0 0 pickup'; expect java 'Crafts 0, 1 times'
act java 'click 40 0 pickup'
show table;           expect java '"opened".*crafting'
act java 'recipe 1';  expect java '"item":"1 minecraft:wooden_axe'
act java 'click 0 0 pickup'; expect java 'Crafts 1, 1 times'
act java close
show craft bedrock;   expect bedrock '"item":"8 minecraft:oak_log'
act bedrock inventory; expect bedrock '"opened"'
act bedrock 'request craft 1 2 own/11 own/9'; expect bedrock '"request".*"ok":true'; expect bedrock 'Crafts 0, 2 times'
act bedrock window;   expect bedrock '"own/11":"8 minecraft:oak_planks","own/9":"6 minecraft:oak_log'
act bedrock 'request craft 1 60 own/11 own/9'; expect bedrock '"request".*"ok":false'
act bedrock close;    expect bedrock '"closed"'
show table bedrock;   expect bedrock '"opened"'
act bedrock 'request place own/9 grid/32 1, place own/9 grid/33 1, place own/9 grid/35 1, place own/10 grid/36 1, place own/10 grid/39 1'
                      expect bedrock '"request".*"ok":true'
act bedrock 'request craft 2 1 own/12 grid/32 grid/33 grid/35 grid/36 grid/39'; expect bedrock 'Crafts 1, 1 times'; expect bedrock '"request".*"ok":true'
act bedrock close

show kit;             expect java 'diamond_sword.*extras:frost'; expect java 'potion.*swiftness'; expect java 'firework_rocket.*(STAR|star)'
                      expect java 'iron_chestplate.*extras:dots'; expect java 'white_banner.*extras:heart'; expect java 'goat_horn.*extras:toot'; expect java 'diamond.*extras:tune'
                      expect java 'stick.*equippable'
show kit bedrock;     expect bedrock 'diamond_sword.*ench'; expect bedrock 'firework_rocket.*Fireworks'; expect bedrock 'golden_chestplate.*Trim'; expect bedrock 'banner.*Patterns'
show form;            expect java '"dialog".*"buttons":\["Eat","Site","Copy"\]'
act java 'press 0 {"0":"One\nTwo"}'; expect java 'Answered eat'
show form bedrock;    expect bedrock '"form".*textures/items/apple'
id=$(grep -oE '"event":"form","id":[0-9]+' "$work/bedrock.log" | tail -1 | grep -oE '[0-9]+$')
act bedrock "form $id 2"; expect bedrock '"default":"secret".*"form"'
show scores;          expect java 'set_display_objective.*LIST'; expect java 'set_score.*Alice.*12'; expect bedrock 'SetDisplayObjective.*DisplaySlot:list'; expect bedrock 'SetScore.*Score:12'
act java 'suggest horse b'; expect java '"suggestions".*bolt.*The fast one'
show 'tag red';       show 'tagged @a[tag=red]'; expect java 'Tagged: 1'
show 'tagged @a[tag=!red]' bedrock; expect bedrock 'Tagged: 1'
show 'column ~3 -5';  expect java 'Column 3 -5'
show herd;            expect java '"entity_added".*minecraft:cow'
                      expect bedrock '"entity_properties".*"minecraft:climate_variant":"cold"'; expect bedrock '"variant":8.*"entity_data"|"entity_data".*"variant":8'
show zap;             expect java '"damaged".*"kind":"zap"'; expect bedrock '"entity_event".*"what":2'
show pot;             expect java 'potted_poppy'; expect bedrock 'minecraft:poppy.*FlowerPot.*"block_entity"'
show adventure;       expect java '"game_event"'
act java 'hold 2';    act java 'break 0 -61 2 6'; expect java 'Broke it'
act java 'hold 3';    act java 'place 1 -61 2 up'; expect bedrock '"block_update".*"name":"minecraft:stone"'
if grep -hE '"(warning|error|command_error)"' "$work"/*.log; then failed=1; fi
((failed)) && exit 1
echo "all passed"
