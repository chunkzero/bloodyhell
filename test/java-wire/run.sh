#!/usr/bin/env bash
# Builds the test program in a workspace of its own, then runs it. See README.md.
set -euo pipefail
root=$(cd "$(dirname "$0")/../.." && pwd)
work=$root/.cache/java-wire-test
mkdir -p "$work/mc" "$work/java/wire"
cp -u "$root"/test/java-wire/*.blood "$work/"
cp -u "$root"/pkg/mc/*.blood "$work/mc/"
cp -u "$root"/pkg/java/registry.blood "$work/registry.blood"
cp -u "$root"/pkg/java/generated/registry.blood "$work/synced.blood"
cp -ru "$root"/pkg/java/wire/*.blood "$root/pkg/java/wire/generated" "$work/java/wire/"
(cd "$work" && "${BLOOD:-blood}" build java_wire_test.main -o java-wire-test >&2)
if [ "${1:-}" = serve ]; then
  # The registries a client knows can't load without the tags they refer to. Empty ones will do.
  exec "$work/java-wire-test" "$@" < <(cd "$root/.cache/vanilla/out/data/minecraft/tags" && find . -name '*.json' |
    sed -nE 's#^\./(worldgen/biome|[^/]+)/(.*)\.json$#\1 \2#p' | grep -vE '^(worldgen|villager_trade) ' | LC_ALL=C sort)
fi
exec "$work/java-wire-test" "$@"
