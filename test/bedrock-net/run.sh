#!/bin/sh
# Builds the Blood echo server and the go-nethernet client and runs the client against it: run.sh [client flags].
# It uses the Go toolchain that test/bedrock/run.sh installs, and leaves everything in .cache.
set -eu
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../.." && pwd)
cache=$root/.cache
out=$cache/bedrock-net
mkdir -p "$out"
export GOPATH="$cache/go/path" GOCACHE="$cache/go/build" GOMODCACHE="$cache/go/mod"
export GOTOOLCHAIN=local GOENV=off GOTELEMETRY=off
(cd "$here" && "$cache/go/go/bin/go" build -trimpath -o "$out/peer" .)
(cd "$root" && blood build echo.main --release -o "$out/echo" >&2)
"$out/echo" 127.0.0.1:0 > "$out/echo.log" &
server=$!
trap 'kill $server 2> /dev/null || true' EXIT
until grep -q listening "$out/echo.log"; do sleep 0.1; done
"$out/peer" -server "127.0.0.1:$(sed -n 's/^listening on //p' "$out/echo.log")" -pid $server "$@"
