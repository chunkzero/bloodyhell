#!/usr/bin/env bash
# Types commands in examples/commands with a Java and a Bedrock client at once. Both are independent of our own
# packet code, and the Java one checks lines with Mojang's own command parser. Needs ports 25630 and 25631.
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
    for i in $(seq 200); do
        if tail -n "+$((from + 1))" "$work/$who.log" | grep -qE -- "$what"; then echo "ok $who: $what"; return; fi
        sleep 0.05
    done
    die "$who never got $what"
}
# Tells a client to do something. What it and the other get from here on counts as new.
declare -A seen to
act() { for w in java bedrock; do seen[$w]=$(wc -l < "$work/$w.log"); done; echo "$2" >&"${to[$1]}"; }

${BLOOD:-blood} build commands.main --dev -o .cache/commands >/dev/null
touch "$work"/{java,bedrock,host}.log
.cache/commands 2> "$work/host.log" &
mkfifo "$work/java" "$work/bedrock"
sleep 0.3
test/java/run.sh bot 127.0.0.1:25630 Alice < "$work/java" > "$work/java.log" 2>&1 &
test/bedrock/run.sh bot -net nethernet 127.0.0.1:25631 Bob < "$work/bedrock" > "$work/bedrock.log" 2>&1 &
exec {j}> "$work/java" {b}> "$work/bedrock"
to=([java]=$j [bedrock]=$b)

expect java '"spawned"'
expect java '"commands".*"warp go <name>".*"mode survival".*"mode survival <who>"'
expect java '"pick <items> -> again"'
expect bedrock '"spawned"'
expect bedrock '"commands".*"warp \(go: go\) \(name: spawn\)".*"mode \(mode: survival\|creative\|adventure\|spectator\) \[who: 8\]"'
if grep -h '"commands"' "$work"/*.log | grep -q '"give'; then die "give was shown to someone who can't use it"; fi

# What it takes to be shown a command, and to use it.
act java 'command give @s stone';               expect java 'Unknown command.*give @s stone.*HERE'
act java 'command trust Bob';                   expect bedrock '"commands".*"give\|g \(to: 8\) \(item: Item\) \[count: 1\]"'
act java 'command trust Alice';                 expect java '"commands".*"give <to> <item> <count>"'
act java 'command give @a minecraft:stone 5';   expect java 'Gave 5 stone to 2'
act bedrock 'command g @s glass';               expect bedrock '"command_output".*"message":"Gave 1 glass to 1".*"success":true.*"successCount":1'
act bedrock 'command give Bob glass 65';        expect bedrock '"command_output".*This has to be from 1 to 64.*"success":false.*"successCount":0'
act java 'command trust Alice false';           expect java '"commands"'
act java 'command trust Alice';                 expect java '"commands".*"give'

# The client's own parser agrees with ours.
for line in 'give @a[distance=..5] minecraft:stone 5' 'give Bob stone' 'set ~ ~-1 ~ oak_log[axis=x]' 'mode creative @s' 'pick stone dirt glass' \
    'warp add there 1.5 -60 ~2' 'warp delete there' 'countdown 2s' 'sudo say hi there' 'trust Alice false'; do
    act java "check $line";                     expect java '"NO_ISSUES"'
done
for line in 'give @e stone' 'give @a stone 65' 'mode creative @a' 'pick' 'warp' 'set 1 2 stone'; do act java "check $line"; expect java '"PARSE_ERRORS"'; done
act java 'command set ~ ~-1 ~2 oak_log[axis=x]'; expect java '"block_change".*"y":-61,"z":2,"state":"minecraft:oak_log\[axis=x\]"'
expect bedrock '"minecraft:oak_log"'
act java 'command pick stone dirt glass';       expect java 'Picked (stone|dirt|glass) of 3'

# Suggestions: Java asks, Bedrock was told.
act bedrock 'command warp add shop 3.5 -60 3.5'; expect bedrock '"commands".*"warp \(go: go\) \(name: spawn\|shop\)"'; expect bedrock 'Added shop'
act java 'suggest warp go s';                   expect java '"suggestions","start":9,"length":1,"texts":\["spawn","shop"\]'
act java 'suggest pick "ä𝄞" ston';               expect java '"suggestions","start":12,"length":4,"texts":\["stone"'
act java 'suggest mode creative B';             expect java '"start":15,"length":1,"texts":\["Bob"\]'
act bedrock 'command warp go nowhere';          expect bedrock 'There is no warp nowhere'
act java 'command warp go shop';                expect java '"teleported".*"x":3.5,"y":-60.0,"z":3.5'

# The console, and a timer.
act java 'command sudo give @a dirt';           expect java 'The server did it: 1'
act java 'command sudo nothing';                expect java 'The server failed: 1'
act bedrock 'command countdown 2s';             expect bedrock '2\.\.\.'; expect bedrock '1\.\.\.'; expect bedrock 'Go!'

act bedrock 'quit'; act java 'quit';            expect java '"reason":"quit"'
cat "$work/host.log"
if grep -h '"warning"' "$work"/*.log; then echo "with warnings"; exit 1; else echo "all passed"; fi
