# What the scripts here have in common: a folder that goes away with the servers and clients they started, and clients
# that take lines on a pipe and log what they get. `to` has the pipes, by the name of the log.
set -euo pipefail
cd "$(dirname "$0")/.."
work=$(mktemp -d)
declare -A seen to
finish() {
    kill $(jobs -p) 2>/dev/null || true
    wait 2>/dev/null || true
    rm -rf "$work"
}
trap finish EXIT

die() { echo "FAILED: $1"; tail -n 12 "$work"/*.log | cut -c 1-600; exit 1; }

# Waits until a new line of someone's log matches, for 10 seconds or `tries` times 50 ms.
expect() {
    local who=$1 what=$2 from=${seen[$1]:-0}
    for _ in $(seq "${tries:-200}"); do
        if tail -n "+$((from + 1))" "$work/$who.log" 2>/dev/null | grep -qE -- "$what"; then echo "ok $who: $what"; return; fi
        sleep 0.05
    done
    die "$who never got $what"
}
both() { expect java "$1"; expect bedrock "$1"; }

# Tells a client to do something. What anyone gets from here on counts as new.
act() {
    local log
    for log in "$work"/*.log; do log=${log##*/}; seen[${log%.log}]=$(wc -l < "$work/$log"); done
    echo "$2" >&"${to[$1]}"
}
