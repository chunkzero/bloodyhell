#!/bin/sh
# Builds and runs the Bedrock test peer: run.sh bot|ping|decode ..., or run.sh reference [flags] for the dragonfly
# server that the peer itself is checked against. The Go toolchain and every build output stay in .cache.
set -eu
here=$(cd "$(dirname "$0")" && pwd)
cache=$(cd "$here/../.." && pwd)/.cache
version=go1.26.12
sum=625e6b3f7170876645a980a9c5813c1bba8b3182ba2d06f002b8dcbb599b9f1f # As published on go.dev for linux-amd64.

if [ ! -x "$cache/go/go/bin/go" ]; then
	mkdir -p "$cache/go"
	curl -fsSL -o "$cache/go/$version.tar.gz" "https://go.dev/dl/$version.linux-amd64.tar.gz"
	echo "$sum  $cache/go/$version.tar.gz" | sha256sum -c - >&2
	tar -C "$cache/go" -xzf "$cache/go/$version.tar.gz"
fi
export GOPATH="$cache/go/path" GOCACHE="$cache/go/build" GOMODCACHE="$cache/go/mod"
export GOTOOLCHAIN=local GOENV=off GOTELEMETRY=off

source=$here program=bedrockpeer
if [ "${1-}" = reference ]; then
	shift
	source=$here/reference program=reference
fi
(cd "$source" && "$cache/go/go/bin/go" build -trimpath -o "$cache/bedrock-peer/$program" .)
exec "$cache/bedrock-peer/$program" "$@"
