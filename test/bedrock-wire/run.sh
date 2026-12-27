#!/bin/sh
# Checks bedrock.wire against gophertunnel: run.sh samples | fuzz | recorded <file from the peer's bot -record>.
# The program is its own workspace, copied to .cache.
set -eu
root=$(cd "$(dirname "$0")/../.." && pwd)
work="$root/.cache/bedrock-wire"
mkdir -p "$work/mc" "$work/bedrock/wire/generated" "$work/wiretest"
cp -u "$root"/pkg/mc/*.blood "$work/mc/"
cp -u "$root"/pkg/bedrock/wire/*.blood "$work/bedrock/wire/"
cp -u "$root"/pkg/bedrock/wire/generated/*.blood "$work/bedrock/wire/generated/"
cp -u "$root"/test/bedrock-wire/*.blood "$work/wiretest/"
cat > "$work/workspace.blood" <<'W'
Workspace {
    members: ["mc", "bedrock/wire", "wiretest"]
    toolchain: "0.0.25"
}
W
(cd "$work" && "${BLOOD:-blood}" build wiretest.main -o wiretest.bin >&2)
case $1 in
samples)
	"$work/wiretest.bin" server | "$root/test/bedrock/run.sh" decode
	"$work/wiretest.bin" client | "$root/test/bedrock/run.sh" decode -client
	;;
fuzz) "$work/wiretest.bin" fuzz ;;
recorded) "$work/wiretest.bin" recorded < "$2" ;;
esac
