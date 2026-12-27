#!/usr/bin/env bash
# Types commands and fills in forms in examples/commands with a Java and a Bedrock client at once. Both are independent of our own
# packet code, and the Java one checks lines with Mojang's own command parser. Needs ports 25630 and 25631.
source "$(dirname "$0")/shared.bash"

${BLOOD:-blood} build commands.main --dev -o .cache/bloodyhell-commands >/dev/null
touch "$work"/{java,bedrock,host}.log
.cache/bloodyhell-commands 2> "$work/host.log" &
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

# Every other kind of value, in both editions.
try() { act java "check try $1"; expect java '"NO_ISSUES"'; for who in java bedrock; do act $who "command try $1"; expect $who "Read: (§r)?$2"; done; }
try 'uuid 069a79f4-44e9-4726-a5be-fca90e38aaf5'  '069a79f4-44e9-4726-a5be-fca90e38aaf5'
try 'color ff8800'                               '.*16746496'
try 'nbt {a:[1,2,3]}'                            'a list of 3'
try 'text {text:"hi",color:red}'                 '.*hi'
try 'range 1.5..4 3..'                           'true false 3 0'
try 'look 90 -45'                                '90(.0)? -45'
try 'numbers -7 2.5 0.5'                         '-7 2.5 0.5'
try 'kinds flame minecraft:entity.pig.ambient pig speed max_health swiftness' 'flame entity.pig.ambient pig speed max_health swiftness'
try 'stack diamond_sword[custom_name="Slicer"]'  'diamond_sword true'
try 'near @e[distance=..50]'                     '2'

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

# The same form in both editions; what it says is read like a command.
act java 'command shop';                        expect java '"dialog","title":"Shop","inputs":\["i0=.*1.*","i1=5.0f","i2=1b","i3=.*for you.*"\],"buttons":\["Buy","Sell","Leave"\]'
act java 'press 0 {i1:7f,i3:"a \"b\" \\\\"}';      expect java 'Bought 7 diamond, wrapped: true, note: a .*b.* '
act java 'command shop';                        expect java '"dialog"'
act java 'press 2';                             expect java 'Come back soon'
act java 'command shop';                        expect java '"dialog"'
act java 'press 1 {i1:65f}'; act java 'press 0'; act java 'command warp go nowhere'; expect java 'There is no warp nowhere'
act bedrock 'command shop';                     expect bedrock '"type":"custom_form".*"event":"form","id":1'
act bedrock 'form 1 busy';                      expect bedrock '"event":"form","id":2'
act bedrock 'form 2 [null,0,12,false,"hi there",0]'; expect bedrock 'Bought 12 stone, wrapped: false, note: hi there'
act bedrock 'command shop';                     expect bedrock '"event":"form","id":3'
act bedrock 'form 3 close';                     expect bedrock 'Come back soon'
act java 'command menu';                        expect java '"title":"Warps","inputs":\[\],"buttons":\["spawn","shop"\]'
act java 'press 0';                             expect java '"teleported".*"x":0.5'
act bedrock 'command menu';                     expect bedrock '"type":"form".*"event":"form","id":4'
act bedrock 'form 4 1';                         expect bedrock '"teleported"'
act bedrock 'command shop';                     expect bedrock '"event":"form","id":5'
act java 'command close';                       expect bedrock '"form_closed"'; expect java '"dialog_closed"'
if grep -hE 'Sold|Bought 5' "$work"/*.log; then die 'an answer that is out of range or late was taken'; fi

act bedrock 'quit'; act java 'quit';            expect java '"reason":"quit"'
cat "$work/host.log"
if grep -h '"warning"' "$work"/*.log; then echo "with warnings"; exit 1; else echo "all passed"; fi
