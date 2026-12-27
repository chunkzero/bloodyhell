#!/usr/bin/env bash
# Jo on Java and Bo on Bedrock see the others differently: without their helmets, and with another entry in the tab
# list or none. Kim on Java and Cy on Bedrock see everything as it is. All play `examples/show`.
# Needs ports 25640, 25641 and 25644.
source "$(dirname "$0")/shared.bash"

${BLOOD:-blood} build show.main --dev -o .cache/bloodyhell-show >/dev/null
.cache/bloodyhell-show 2> "$work/host.log" &
join() {
    local who=$1 fd; shift
    mkfifo "$work/$who"
    "$@" < "$work/$who" > "$work/$who.log" 2>&1 &
    exec {fd}> "$work/$who"
    to[$who]=$fd
}
for who in Jo Kim; do join $who test/java/run.sh bot 127.0.0.1:25640 $who; done
for who in Bo Cy; do join $who test/bedrock/run.sh bot -net nethernet 127.0.0.1:25641 $who; done
for who in Jo Kim Bo Cy; do for other in Jo Kim Bo Cy; do [ $who = $other ] || expect $who "\"entity_added\".*\"name\":\"$other\""; done; done

id() { grep '"entity_added"' "$work/$1.log" | grep "\"name\":\"$2\"" | tail -n 1 | grep -oE '"id":[0-9]+'; }
# What someone sees on another's head: hat VIEWER OTHER [ITEM]
hat() {
    case $1 in
        Jo | Kim) expect $1 "\"equipment\",$(id $1 $2),\"items\":\{(\"mainhand\":\"[^\"]*\",?)?${3:+\"head\":\"1 $3\"}\}" ;;
        *) expect $1 "\"armor\",\"helmet\":\"${3-}\",$(id $1 $2)\}" ;;
    esac
}
uuid() { grep '"entity_added"' "$work/Jo.log" | grep "\"name\":\"$1\"" | tail -n 1 | grep -oE '[0-9a-f-]{36}'; }
iron=minecraft:iron_helmet
cy=$(uuid Cy) kim=$(uuid Kim)
somebody="$cy.*listed=true.*Somebody.*listOrder=9" plain="$cy.*listed=true.*displayName=null.*listOrder=0"

act Kim 'command hats';         hat Jo Cy $iron; hat Kim Cy $iron; hat Bo Kim $iron; hat Cy Kim $iron
act Jo 'command view rename';   expect Jo "$somebody"; hat Jo Cy
act Bo 'command view rename';   hat Bo Kim
declare -A since=([Jo]=${seen[Jo]} [Bo]=$(wc -l < "$work/Bo.log"))
# With whatever they take in hand.
act Kim 'command hold stick';   hat Jo Cy; hat Kim Cy $iron; hat Bo Kim; hat Cy Kim $iron
act Cy 'command skin';          expect Jo "$somebody"; hat Jo Cy; expect Kim "$plain"; hat Kim Cy $iron
act Jo 'command again';         expect Jo "$somebody"; hat Jo Cy; expect Jo '"spawned"'
act Cy 'command back';          hat Jo Cy; hat Kim Cy $iron
act Kim 'command back';         hat Bo Kim; hat Cy Kim $iron
act Jo 'command back';          hat Jo Cy
act Bo 'command back';          hat Bo Kim

act Jo 'command view unlist';   expect Jo "$cy.*listed=false"
act Bo 'command view unlist';   expect Bo "\"added\":false.*$kim"
act Jo 'command again';         expect Jo "\"player_listed\",\"uuid\":\"$cy\".*\"listed\":false"; hat Jo Cy; expect Jo '"spawned"'
# Bedrock's client needs an entry for the skin of who appears, so there is one for a moment.
act Kim 'command back';         expect Bo "\"added\":true.*$kim"; expect Bo '"entity_added".*"Kim"'; hat Bo Kim; expect Bo "\"added\":false.*$kim"
for who in Jo Bo; do if tail -n "+$((since[$who] + 1))" "$work/$who.log" | grep -E "\"(equipment|armor)\".*$iron"; then die "$who saw a helmet"; fi; done

act Jo 'command view clear';    expect Jo "$plain"; hat Jo Cy $iron
act Bo 'command view clear';    expect Bo "\"added\":true.*$kim"; hat Bo Kim $iron
for who in Kim Cy; do if grep -E 'Somebody|listed=false|"added":false' "$work/$who.log"; then die "$who saw what others see"; fi; done
if grep -hE '"(warning|error|command_error)"' "$work"/*.log; then die "with warnings"; fi
echo "all passed"
