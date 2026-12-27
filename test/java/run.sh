#!/usr/bin/env bash
# Builds the peer when a source is newer than the last build, then runs it.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../.." && pwd)
vanilla=$root/.cache/vanilla
out=$root/.cache/test-java
[[ -d $vanilla/libraries ]] || { echo "missing $vanilla: unpack the 26.4.1 server bundle there first" >&2; exit 2; }
cp=$(printf '%s:' "$vanilla"/versions/26.4.1/server-26.4.1.jar $(find "$vanilla/libraries" -name '*.jar' | sort))
mkdir -p "$out"
(
    flock 9
    if [[ ! -e $out/built || -n $(find "$here" -name '*.java' -newer "$out/built") ]]; then
        rm -rf "$out/classes"
        javac -nowarn -proc:none -d "$out/classes" -cp "$cp" "$here"/*.java
        touch "$out/built"
    fi
) 9>"$out/lock"
exec java -XX:TieredStopAtLevel=1 -XX:+UseSerialGC -Xmx1g --enable-native-access=ALL-UNNAMED \
    --sun-misc-unsafe-memory-access=allow -Dlog4j2.configurationFile="$here/log4j2.xml" \
    -cp "$out/classes:$cp" Peer "$@"
