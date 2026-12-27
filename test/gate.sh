#!/usr/bin/env bash
# Goes through `examples/gate` in every login mode, with stand-ins on this machine for the account services and the
# proxies. Needs ports 25660 to 25667. `gate.sh MODE` runs only offline, online or proxies.
set -euo pipefail
cd "$(dirname "$0")/.."
if [ -z "${1-}" ]; then
    ${BLOOD:-blood} build gate.main --dev -o .cache/bloodyhell-gate >/dev/null
    test/java/run.sh >/dev/null 2>&1 || true; test/bedrock/run.sh >/dev/null 2>&1 || true
    "$0" offline & a=$!
    "$0" online & b=$!
    "$0" proxies & c=$!
    bad=0; for p in $a $b $c; do wait $p || bad=1; done
    exit $bad
fi
work=$(mktemp -d)
trap 'kill $(jobs -p) 2>/dev/null || true; wait 2>/dev/null || true; rm -rf "$work"' EXIT
die() { echo "FAILED: $1"; tail -n 5 "$work"/*.log; exit 1; }

declare -A seen to
# Waits until a new line of someone's log matches.
expect() {
    local who=$1 what=$2 from=${seen[$1]:-0} i
    for i in $(seq 200); do
        if tail -n "+$((from + 1))" "$work/$who.log" 2>/dev/null | grep -qE "$what"; then echo "ok $who: $what"; return; fi
        sleep 0.05
    done
    die "$who never got $what"
}
never() { if grep -E "$2" "$work/$1.log"; then die "$1 got $2"; fi; }
act() { for log in "$work"/*.log; do log=${log##*/}; seen[${log%.log}]=$(wc -l < "$work/$log"); done; echo "$2" >&"${to[$1]}"; }
# Starts something whose input stays open: start NAME COMMAND...
start() {
    local who=$1 fd; shift
    mkfifo "$work/$who"
    "$@" < "$work/$who" > "$work/$who.log" 2>&1 &
    exec {fd}> "$work/$who"
    to[$who]=$fd
}
java() { local who=$1 at=$2 name=$3; shift 3; start "$who" test/java/run.sh bot "127.0.0.1:$at" "$name" "$@"; }
bedrock() { local who=$1 at=$2 name=$3; shift 3; start "$who" test/bedrock/run.sh bot -net nethernet "$@" "127.0.0.1:$at" "$name"; }
# The gate for this mode, in place of the last one.
gate() {
    if [ -n "${host-}" ]; then kill "$host"; wait "$host" 2>/dev/null || true; fi
    .cache/bloodyhell-gate "$@" 2> "$work/gate-$3.log" &
    host=$!
    expect "gate-$3" '^open'
}

offline() {
    gate 25660 25661 offline
    java alice 25660 Alice
    bedrock bob 25661 Bob
    java eve 25660 Eve
    java slow 25660 Slow
    java modded 25660 Modded gate:version=030201
    java plain 25660 Plain
    java nick 25660 Nick
    bedrock eve2 25661 Eve
    for who in alice bob slow modded plain nick; do expect $who '"spawned"'; done
    expect eve '"disconnected".*Not you, Eve';  expect eve2 'Not you, Eve'
    expect alice '"player_listed".*"Renamed","properties":1'
    expect alice '"brand","text":"bloodyhell"'
    java faker 25660 Modded;                    expect faker '"disconnected".*You need the gate mod'
    java again 25660 Alice;                     expect again '"disconnected".*playing'
    test/java/run.sh legacy 127.0.0.1:25660 > "$work/legacy.log"
    expect legacy '§1\|127\|26.4.1\|bloodyhell\|6\|5000","ended":true'
    expect legacy '"bloodyhell§6§5000","ended":true'
    # Channels, on both editions.
    act alice 'brand hello';                    expect alice '"brand","text":"hello"'
    act bob 'message gate:echo hello';          expect bob '"channel":"gate:echo","data":"hello"'
    # Packets watched, changed and stopped, both ways, for one player and not for another.
    for who in alice bob; do act $who 'command tap'; done
    for who in alice bob; do
        act $who 'chat stop'
        act $who 'chat hidden'
        act $who 'chat the cat';                expect $who "\[tapped\] .*the dog"
                                                expect plain '"<[A-Za-z]*> the dog"'
        never $who 'stop"|hidden';              never plain 'stop"'; grep -q hidden "$work/plain.log" || die "plain never got hidden"
    done
    # Back into configuration, while others play on.
    act alice 'command again';                  expect alice '"spawned"'
    act plain 'chat welcome back';              expect alice 'welcome back'
    act bob 'command kickme';                   expect bob '"disconnect".*As you wish'
    expect alice '"entity_removed".*"Bob"'
}

online() {
    # Accounts. The sessions take half a second to answer, and the game goes on.
    start sessions test/java/run.sh sessions 127.0.0.1:25664
    start issuer test/bedrock/run.sh issuer 127.0.0.1:25665
    expect sessions serving; expect issuer serving
    gate 25662 25663 online http://127.0.0.1:25664/hasJoined http://127.0.0.1:25665
    java online 25662 Alice sessions=http://127.0.0.1:25664
    bedrock online2 25663 Bob -issuer http://127.0.0.1:25665
    java pirate 25662 Mallory
    bedrock pirate2 25663 Mallory
    for bad in expired stranger audience stolen; do bedrock $bad 25663 Mallory -issuer http://127.0.0.1:25665 -bad $bad; done
    expect online '"spawned"';                  expect online2 '"spawned"'
    expect gate-online 'login Alice .*verified=true.*skin=true'
    expect gate-online 'login Bob .*verified=true'
    expect pirate '"disconnected"'
    for who in pirate2 expired stranger audience stolen; do expect $who 'account could not be checked'; done
    never gate-online Mallory
    # Whoever has the account takes the place of a connection that was lost.
    java online3 25662 Alice sessions=http://127.0.0.1:25664
    expect online3 '"spawned"';                 expect online '"disconnected"'
}

proxies() {
    gate 25666 25667 velocity secret
    java velocity 25666 Alice velocity=secret
    java wrong 25666 Alice velocity=guess
    java direct 25666 Alice
    expect velocity '"spawned"';                expect gate-velocity 'login Alice .*verified=true from=10.1.2.3 skin=true'
    expect wrong '"disconnected"';              expect direct '"disconnected"'

    gate 25666 25667 bungee token
    java bungee 25666 Alice bungee=token
    java wrong2 25666 Alice bungee=guess
    java direct2 25666 Alice
    expect bungee '"spawned"';                  expect gate-bungee 'login Alice .*verified=true from=10.1.2.3 skin=true'
    expect wrong2 '"disconnected"';             expect direct2 '"disconnected"'

    gate 25666 25667 haproxy
    java first 25666 First haproxy=10.1.2.3;    expect first '"spawned"'
    java second 25666 Second haproxy=10.1.2.3;  expect second '"spawned"'
    expect gate-haproxy 'login First .*from=10.1.2.3'
    java third 25666 Third haproxy=10.1.2.3;    expect third '"disconnected"'
    java other 25666 Other haproxy=10.1.2.4;    expect other '"spawned"'
    java direct3 25666 Direct;                  expect direct3 '"disconnected"'
    # Says nothing, and is gone after two seconds.
    exec {idle}<> /dev/tcp/127.0.0.1/25666
    timeout 5 cat <&"$idle" >/dev/null || die "an idle connection was kept"
}

"$1"
if grep -h '"warning"' "$work"/*.log | grep -v 'account check'; then echo "$1: with warnings"; else echo "$1: all passed"; fi
