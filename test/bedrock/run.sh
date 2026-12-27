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
# go.mod points at these two.
fetch() {
	[ ! -e "$cache/$2" ] || return 0
	mkdir "$cache/$2.$$"
	curl -fsSL -o "$cache/$2.tar.gz" "https://github.com/$1/$2/archive/$3.tar.gz"
	tar -C "$cache/$2.$$" --strip-components=1 -xzf "$cache/$2.tar.gz"
	mv "$cache/$2.$$" "$cache/$2"
}
fetch df-mc dragonfly 0c07324ab0b81a36fd4db54c55d3ed72ebc403cb
fetch Sandertv gophertunnel dd47b582c155fb454ce8a747242a71c88b8502a7
export GOPATH="$cache/go/path" GOCACHE="$cache/go/build" GOMODCACHE="$cache/go/mod"
export GOTOOLCHAIN=local GOENV=off GOTELEMETRY=off

source=$here program=bedrockpeer
if [ "${1-}" = reference ]; then
	shift
	source=$here/reference program=reference
fi
# Other checkouts share this folder, so each version of the client has its own.
out=$cache/bedrock-peer/$program-$(cat "$source"/*.go "$source"/go.* | sha256sum | cut -c1-12)
[ -x "$out" ] || (cd "$source" && "$cache/go/go/bin/go" build -trimpath -o "$out.$$" . && mv "$out.$$" "$out")
exec "$out" "$@"
