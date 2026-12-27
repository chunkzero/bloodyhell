#!/usr/bin/env bash
# Builds the test program in a workspace of its own, then runs it. See README.md.
set -euo pipefail
root=$(cd "$(dirname "$0")/../.." && pwd)
work=$root/.cache/java-wire-test
mkdir -p "$work/mc" "$work/java/wire"
cp -u "$root"/test/java-wire/*.blood "$work/"
cp -u "$root"/mc/*.blood "$work/mc/"
cp -ru "$root"/java/wire/*.blood "$root/java/wire/generated" "$work/java/wire/"
(cd "$work" && "${BLOOD:-blood}" build java_wire_test.main -o java-wire-test >&2)
exec "$work/java-wire-test" "$@"
