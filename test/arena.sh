#!/usr/bin/env bash
# Fights, eats, rides and changes worlds in the example arena, with a Java and a Bedrock client at once.
# The clients are independent of our own packet code. Needs ports 25610 and 25611.
source "$(dirname "$0")/shared.bash"

${BLOOD:-blood} build arena.main --dev -o .cache/bloodyhell-arena >/dev/null
touch "$work"/{java,bedrock}.log
.cache/bloodyhell-arena 2> "$work/host.log" &
for i in $(seq 100); do (exec 3<> /dev/tcp/127.0.0.1/25610) 2>/dev/null && break; sleep 0.05; done
mkfifo "$work/java" "$work/bedrock"
test/java/run.sh bot 127.0.0.1:25610 Alice < "$work/java" > "$work/java.log" 2>&1 &
test/bedrock/run.sh bot -net nethernet 127.0.0.1:25611 Bob < "$work/bedrock" > "$work/bedrock.log" 2>&1 &
exec {j}> "$work/java" {b}> "$work/bedrock"
to=([java]=$j [bedrock]=$b)

expect java '"spawned"'
expect bedrock '"spawned"'
expect java '"entity_added".*"Bob"'
expect bedrock '"entity_added".*"Alice"'
expect java '"health":20.0,"food":10'
expect bedrock 'player.hunger":10'

echo "- fighting"
act java 'attack Bob';                 expect java '"damaged".*"player_attack"'; expect bedrock '"entity_event".*"what":2'
expect bedrock '"attributes".*"health":19'; expect bedrock '"entity_velocity"'
act bedrock 'attack Alice';            expect java '"damaged".*"player_attack"'; expect java '"health":19.0'; expect java '"entity_velocity"'
act java 'command absorb';             expect java '"entity_data".*"17":"4.0"'; expect bedrock '"absorption":4'
act java 'hold 3'
for i in 1 2 3 4; do sleep 0.6; act java 'attack Bob'; done
expect bedrock '"cause":"death.attack.player","event":"died","messages":\["Bob","Alice"\]'
expect bedrock '"chat".*"parameters":\["Bob","Alice"\],.*"translation"'; expect java '"chat".*Bob was slain by Alice'; expect java '"entity_data".*DYING'
act bedrock 'respawn';                 expect bedrock '"respawn".*"state":1'; expect bedrock '"health":20'; expect java '"entity_added".*"Bob"'
act java 'command die';                expect java '"died"'; expect java '"health":0.0'; expect bedrock '"entity_event".*"what":3'
act java 'respawn';                    expect java '"respawned"'; expect java '"health":20.0'; expect java '"spawned"'

act java 'hold 0'
act bedrock 'move 0.5 1 4.5 0 0';      expect java '"entity_moved".*"z":4.5'
act java 'use';                        sleep 1; act java 'release'; expect java '"damaged".*"kind":"arrow"'; expect java '"entity_removed".*"minecraft:arrow"'; expect bedrock '"attributes".*"health":16'
act bedrock 'move 0.5 1 0.5 0 0';      expect java '"entity_moved".*"z":0.5'

echo "- items"
act java 'hold 1'
act java 'command hunger';             expect java '"food":10'
act bedrock 'command hunger';          expect bedrock '"player.hunger":10'
act java 'use';                        expect bedrock '"usingItem"'; expect java '"entity_event".*"what":9'
expect java '"effect".*"regeneration","amplifier":1,"ticks":(99|100)'; expect java '"food":14'; expect bedrock '"effect":"regeneration'
expect java '"effect_removed".*"regeneration"'
act bedrock 'hold 1'
act bedrock 'use';                     expect java '"entity_data".*"8":"1"'; expect bedrock '"effect":"regeneration.*"operation":1'; expect bedrock '"player.hunger":14'
act bedrock 'hold 0'
act bedrock 'use';                     sleep 0.6; act bedrock 'release'; expect java '"entity_added".*"minecraft:arrow"'; expect bedrock '"entity_added".*"minecraft:arrow"'
act java 'hold 2'
act java 'use';                        expect java '"cooldown".*"minecraft:ender_pearl","ticks":20'; expect bedrock '"entity_added".*ender_pearl'; expect java '"teleported"'
act java 'move 0.5 1 0.5 0 0';         expect bedrock '"entity_moved".*"z":0.5'
act bedrock 'command drop';            expect java '"entity_added".*"minecraft:item"'; expect bedrock '"entity_added".*"minecraft:diamond"'; expect java '"taken"'; expect bedrock '"taken"'
act java 'hold 3'
act java 'key drop_item';              expect java '"entity_added".*"minecraft:item"'; expect bedrock '"entity_added".*"minecraft:iron_sword"'; expect java '"entity_velocity"|"entity_moved".*"minecraft:item"'
act java 'command orb';                expect bedrock '"entity_added".*"minecraft:xp_orb"'; expect java '"taken"'
act java 'command clear'

echo "- how entities look"
act java 'command sheep';              expect java '"leashed"'; expect java '"entity_data".*"18":"6"'; expect bedrock '"color":6.*"leashed"'
act java 'command baby';               expect java '"entity_data".*"16":"true"'; expect bedrock '"baby"'
act java 'command dress';              expect java '"equipment".*golden_helmet'; expect bedrock '"armor".*golden_helmet'
act java 'command display';            expect java '"minecraft:block_display"'; expect bedrock '"minecraft:falling_block"'; expect bedrock '"name":"floating"'
act java 'command clear'
act java 'command hide';               expect bedrock '"entity_removed".*"Alice"'
act java 'command show';               expect bedrock '"entity_added".*"Alice"'
act java 'command totem';              expect java '"entity_event".*"what":35'; expect bedrock '"entity_event".*"what":65'

echo "- being a player"
act java 'command fast';               expect java '"attributes".*"movement_speed":0.15'; expect bedrock '"movement":0.15'
act bedrock 'command fast';            expect bedrock '"movement":0.15'; expect java '"attributes".*"movement_speed":0.15'
act java 'command level';              expect java '"experience","level":7,"progress":0.5'
act bedrock 'command level';           expect bedrock '"player.level":7'
act java 'command op';                 expect java '"entity_event".*"what":28'
act bedrock 'command op';              expect bedrock '"commands":4.*"permission":2'
act java 'fly on';                     expect java '"abilities".*"flying":false'
act java 'command fly';                expect java '"abilities".*"mayFly":true.*"flySpeed":0.1'
act bedrock 'command fly';             expect bedrock '"abilities".*"mayFly":true'
act java 'input jump';                 expect java 'boing'
act bedrock 'input jump';              expect bedrock 'boing'
act bedrock 'input'
act java 'command sleep';              expect java '"entity_data".*SLEEPING'; expect bedrock '"sleeping"'
act java 'command wake';               expect java 'STANDING'; expect java '"teleported"'
act java 'command watch';              expect java '"camera"'
act java 'command unwatch'
act bedrock 'move 6.5 1 0.5 0 0';      expect java '"entity_moved".*"x":6.5'
act bedrock 'command watch';           expect bedrock '"(teleported|corrected)".*"x":0.5'
act bedrock 'command unwatch'
for who in java bedrock; do
    act $who 'command up';             expect $who '"teleported".*"pitch":-90'
    act $who 'swing';                  expect $who 'whoosh'
    act $who 'touch 1 0 1';            expect $who 'left .* alone'
    act $who 'hold 8';                 expect $who '"(held|equipment)".*"slot":[^8]'
    act $who 'command first';          expect $who '"(held|equipment)".*"slot":0'
done
act java 'settings de_de 3 left 2';    expect java 'You speak de_de, see [0-9]+ and use the left'; expect bedrock '"entity_data"'
act bedrock 'view 4';                  expect bedrock '"radius":4'
act java 'settings en_us 12 right 127'; act bedrock 'view 8'; expect bedrock '"radius":8'

echo "- riding"
act java 'command add pig';            expect java '"minecraft:pig"'; expect bedrock '"minecraft:pig"'
act java 'interact pig';               expect java '"passengers"'; expect bedrock '"riding".*"seat"'; expect bedrock '"link".*"type":1'
act java 'input sneak';                expect java '"passengers":"\[\]"'; expect bedrock '"link".*"type":0'
act java 'input'
act bedrock 'interact pig';            expect java '"passengers":"\[[0-9]'; expect bedrock '"link".*"type":1'
act bedrock 'input sneak';             expect java '"passengers":"\[\]"'
act bedrock 'input'

echo "- worlds"
act bedrock 'command world 1';         expect java '"entity_removed".*"Bob"'; expect bedrock '"dimension","x"|"dimension":1'; expect bedrock '"dimension":0'; expect bedrock '"chunk"'
act bedrock 'move 3.5 1 0.5 0 0';      expect bedrock '"moved"'
act java 'command world 1';            expect java '"respawned"'; expect java '"spawned"'; expect bedrock '"entity_added".*"Alice"'; expect java '"entity_added".*"Bob".*'
act bedrock 'command world 2';         expect bedrock '"dimension":2'; expect java '"entity_removed".*"Bob"'
act java 'command world 2';            expect java '"respawned","dimension"|"respawned".*'; expect java '"entity_added".*"Bob"'

echo "- one of everything"
act java 'command zoo';                expect java '"minecraft:zombified_piglin"'; expect bedrock '"minecraft:zombie_pigman"'
act java 'chat still here';            expect java 'still here'; expect bedrock 'still here'
sleep 1
act java 'command ping';               expect java 'ping [0-9]'
act bedrock 'command clear';           expect java '"entity_removed"'; expect bedrock '"entity_removed"'
act bedrock 'quit';                    expect java '"player_unlisted"'
act java 'quit';                       expect java '"reason":"quit"'
cat "$work/host.log"
if grep -h '"warning"\|command_error\|"event":"error"' "$work"/*.log; then echo "with warnings"; exit 1; else echo "all passed"; fi
