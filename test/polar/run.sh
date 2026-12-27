#!/usr/bin/env bash
# Times Polar (MIT, https://github.com/hollow-cube/polar) on Minestom: run.sh dump|pack|time|memory FILES.
# Everything it downloads and builds stays in .cache.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
out=$here/../../.cache/polar
export BUILD_DIR=$out/build
[[ -x $out/build/install/polar-bench/bin/polar-bench && $out/build/install -nt $here/src/main/java/Bench.java ]] ||
    "${GRADLE:-gradle}" -q -p "$here" --project-cache-dir "$out/gradle" installDist >&2
exec "$out/build/install/polar-bench/bin/polar-bench" "$@"
