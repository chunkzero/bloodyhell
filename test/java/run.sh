#!/usr/bin/env bash
# Builds the peer once for each version of its source, then runs it.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../.." && pwd)
vanilla=$root/.cache/vanilla
# Other checkouts share this folder, so each version of the client has its own.
out=$root/.cache/test-java/$(cat "$here"/*.java | sha256sum | cut -c1-12)
[[ -d $vanilla/libraries ]] || { echo "missing $vanilla: unpack the 26.4.1 server bundle there first" >&2; exit 2; }
cp=$(printf '%s:' "$vanilla"/versions/26.4.1/server-26.4.1.jar $(find "$vanilla/libraries" -name '*.jar' | sort))
mkdir -p "$out"
(
    flock 9
    if [[ ! -e $out/built ]]; then
        rm -rf "$out/classes"
        javac -nowarn -proc:none -d "$out/classes" -cp "$cp" "$here"/*.java
        touch "$out/built"
    fi
) 9>"$out/lock"
exec java -XX:TieredStopAtLevel=1 -XX:+UseSerialGC -Xmx1g --enable-native-access=ALL-UNNAMED \
    --sun-misc-unsafe-memory-access=allow -Dlog4j2.configurationFile="$here/log4j2.xml" \
    -cp "$out/classes:$cp" Peer "$@"
