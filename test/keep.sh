#!/usr/bin/env bash
# A Java and a Bedrock client build in `examples/keep`. Then the server is killed, and later stopped, and each time
# everything is still there. Needs ports 25670 and 25671.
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
declare -A seen to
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
both() { shows java "$1" "$2"; shows bedrock "$1" "${3:-$2}"; }

# Starts the server and both clients, with logs of their own for round $1.
begin() {
    .cache/bloodyhell-keep "$work/keep.world" >> "$work/server.log" 2>&1 &
    server=$!
    [[ -p $work/java ]] || mkfifo "$work/java" "$work/bedrock"
    for w in java bedrock; do [[ ! -f $work/$w.log ]] || mv "$work/$w.log" "$work/$w-before-$1.log"; seen[$w]=0; done
    test/java/run.sh bot 127.0.0.1:25670 Alice < "$work/java" > "$work/java.log" 2>&1 &
    clients=$!
    test/bedrock/run.sh bot -net nethernet 127.0.0.1:25671 Bob < "$work/bedrock" > "$work/bedrock.log" 2>&1 &
    clients="$clients $!"
    exec {j}> "$work/java" {b}> "$work/bedrock"
    to=([java]=$j [bedrock]=$b)
    expect java '"spawned"'; expect bedrock '"spawned"'
}
leave() {
    exec {j}>&- {b}>&-
    # shellcheck disable=SC2086
    kill $clients 2>/dev/null || true
    wait 2>/dev/null || true
}

${BLOOD:-blood} build keep.main -o .cache/bloodyhell-keep >/dev/null
begin 1
act java 'hold 0';    act java 'place 2 -61 2 up'
act bedrock 'hold 1'; act bedrock 'place 6 -61 2 1'
act java 'command sign'
act java 'command cow'
expect bedrock 'minecraft:cow'
both '2 -60 2' 'oak_stairs'
both '6 -60 2' 'chest'
both '4 -60 4' 'Still.*here'
# It saves every two seconds.
sleep 3
kill -9 "$server"
leave

begin 2
expect java '[Vv]isit [34]'; expect java '"entity_added".*cow'; expect bedrock 'minecraft:cow'
both '2 -60 2' 'oak_stairs'
both '6 -60 2' 'chest'
both '4 -60 4' 'Still.*here'
act bedrock 'hold 2'; act bedrock 'place 8 -61 8 1'
shows java '8 -60 8' 'glowstone'
# Right away, so that nothing but stopping can have saved it.
act java 'command stop'
for _ in $(seq 100); do kill -0 "$server" 2>/dev/null || break; sleep 0.05; done
! kill -0 "$server" 2>/dev/null || die "the server never stopped"
leave

begin 3
both '2 -60 2' 'oak_stairs'
both '8 -60 8' 'glowstone'
act java quit
[[ ! -s $work/server.log ]] || die "the server complained: $(cat "$work/server.log")"
echo "ok the file has $(stat -c %s "$work/keep.world") bytes"
if grep -h '"warning"' "$work"/*.log; then echo "with warnings"; else echo "all passed"; fi
