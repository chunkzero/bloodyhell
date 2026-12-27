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
    for i in $(seq 200); do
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
expect host started
mkfifo "$work/java" "$work/bedrock"
test/java/run.sh bot 127.0.0.1:25600 Alice < "$work/java" > "$work/java.log" 2>&1 &
test/bedrock/run.sh bot -net nethernet 127.0.0.1:25601 Bob < "$work/bedrock" > "$work/bedrock.log" 2>&1 &
declare -A to
exec {j}> "$work/java" {b}> "$work/bedrock"
to=([java]=$j [bedrock]=$b)

expect java '"spawned"'
expect bedrock '"spawned"'
expect bedrock '"creative","groups":[1-9]'
