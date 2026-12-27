#!/usr/bin/env bash
# Compares `anvil/` with vanilla's own code and Polar's own library, then lets a Java and a Bedrock client build in a
# vanilla world in `examples/anvil` and looks at what was saved. Needs ports 25675 to 25677. The world comes from
# vanilla's server, once: run this with EULA=true if you agree to https://aka.ms/MinecraftEULA.
set -euo pipefail
export LC_ALL=C
cd "$(dirname "$0")/.."
root=$PWD
world=$root/.cache/test-anvil/world
work=$(mktemp -d)
trap 'kill $(jobs -p) 2>/dev/null || true; wait 2>/dev/null || true; rm -rf "$work"' EXIT
die() { echo "FAILED: $1"; tail -n 5 "$work"/*.log 2>/dev/null | cut -c1-600; exit 1; }

# Runs vanilla's server in a folder and tells it lines, once it is up.
vanilla() {
    local dir=$1 cp
    cp=$(printf '%s:' "$root/.cache/vanilla/versions/26.4.1/server-26.4.1.jar" $(find "$root/.cache/vanilla/libraries/" -name '*.jar'))
    printf 'server-ip=127.0.0.1\nserver-port=25675\nonline-mode=false\nlevel-seed=bloodyhell\nview-distance=4\nsimulation-distance=3\n' > "$dir/server.properties"
    echo "eula=${EULA:-false}" > "$dir/eula.txt"
    (
        cd "$dir"
        { for _ in $(seq 240); do grep -qs 'Done (' out.log && break; sleep 0.25; done; cat; } |
            timeout 120 java -Xmx2g -cp "$cp" net.minecraft.server.Main nogui > out.log 2>&1
    )
}

if [[ ! -e $world ]]; then
    [[ ${EULA:-} == true ]] || die "no world yet, see the top of this script"
    mkdir "$work/make"
    {
        for d in overworld the_nether the_end; do echo "execute in $d run forceload add -48 -48 63 63"; done
        echo 'fill 0 210 0 15 225 15 stone'
        echo 'setblock 5 200 5 oak_sign[rotation=3]{front_text:{messages:["Hello","from","vanilla",""]}}'
        echo 'setblock 6 200 5 chest[facing=west]{Items:[{Slot:0b,id:"stone",count:3}]}'
        echo 'summon armor_stand 8 201 8 {CustomName:"Stan"}'
        sleep 20; echo 'save-all flush'; sleep 3; echo stop
    } | vanilla "$work/make"
    mkdir -p "$(dirname "$world")"
    mv "$work/make/world" "$world"
fi

${BLOOD:-blood} build anvil_test.main -o .cache/bloodyhell-anvil-test >/dev/null
${BLOOD:-blood} build saved.main -o .cache/bloodyhell-saved >/dev/null
ours=.cache/bloodyhell-anvil-test
test/java/run.sh anvil "$world/dimensions/minecraft/overworld/entities" entities 2>/dev/null | sort > "$work/entities"
[[ -s $work/entities ]] || die "no entities"
same() { cmp "$1" "$2" && [[ -s $1 ]] || die "$3 differs"; echo "ok $3, $(wc -l < "$1") lines"; }

# FOLDER LOWEST_SECTION SECTIONS SKY: what vanilla reads, and what we do, without what only vanilla's lines have.
theirs() { test/java/run.sh anvil "$@" 2>/dev/null | sort; }
mine() { "$ours" dump "$@" 2>/dev/null | sort; }
dimension() {
    local dir=$world/dimensions/minecraft/$1/region
    theirs "$dir" "${@:2}" > "$work/$1"
    mine "$dir" "${@:2}" > "$work/$1.ours"
    same <(sed 's/ carried=.*//' "$work/$1") "$work/$1.ours" "$1, read by both"
}
# Into new files, and over files that are there.
copied() {
    local from=$world/dimensions/minecraft/overworld to=$work/$1
    if [[ $1 == lz4 || $1 == zlib ]]; then cp -r "$from" "$to"; fi
    for kind in region entities; do "$ours" copy "$from/$kind" "$to/$kind" -4 24 true "$1"; done
    theirs "$to/region" -4 24 true > "$work/$1.chunks"
    same "$work/overworld" "$work/$1.chunks" "written as $1, read by vanilla"
    test/java/run.sh anvil "$to/entities" entities 2>/dev/null | sort > "$work/$1.entities"
    same "$work/entities" "$work/$1.entities" "entities written as $1"
}
every() {
    "$ours" every "$work/every"
    [[ -e $work/every/c.0.-1.mcc ]] || die "not too big for a region file"
    same <(theirs "$work/every" -4 24 true | sed 's/ lit=.*//') <(mine "$work/every" -4 24 true | sed 's/ lit=.*//') "every block state and biome, in .mcc files"
}
polar() {
    test/anvil/polar/run.sh make "$world/dimensions/minecraft/overworld" "$work/w.polar" >/dev/null 2>&1
    test/anvil/polar/run.sh dump "$work/w.polar" 2>/dev/null | sort > "$work/polar"
    "$ours" polar "$work/w.polar" | sort > "$work/polar.ours"
    same "$work/polar" "$work/polar.ours" "a Polar world, read by both"
}
# At once, though not all: each JVM takes some memory.
all() { local p; for p in "$@"; do wait "$p" || exit 1; done; }
dimension overworld -4 24 true & a=$!; dimension the_nether 0 16 false & b=$!; dimension the_end 0 16 true & c=$!; polar & d=$!
all $a $b $c $d
copied zlib & a=$!; copied gzip & b=$!; copied plain & c=$!; copied lz4 & d=$!; every & e=$!
all $a $b $c $d $e

# Waits until a new line of someone's log matches.
expect() {
    local who=$1 what=$2 from=${seen[$1]:-0} i
    for i in $(seq 200); do
        if tail -n "+$((from + 1))" "$work/$who.log" 2>/dev/null | grep -qE "$what"; then echo "ok $who: $what"; return; fi
        sleep 0.05
    done
    die "$who never got $what"
}
declare -A seen to
act() { for w in java bedrock; do seen[$w]=$(wc -l < "$work/$w.log"); done; echo "$2" >&"${to[$1]}"; }
# Asks a client for a block it has. The answer to `block` may come before the change, so it asks again.
shows() {
    local i
    for i in $(seq 40); do
        act "$1" "block $2"
        sleep 0.1
        if tail -n "+$((seen[$1] + 1))" "$work/$1.log" | grep '"event":"block"' | grep -qE "$3"; then echo "ok $1 at $2: $3"; return; fi
    done
    die "$1 has no $3 at $2"
}
play() {
    seen=()
    WORLD=$work/played .cache/bloodyhell-saved 2> "$work/game.log" & game=$!
    rm -f "$work/java" "$work/bedrock"; mkfifo "$work/java" "$work/bedrock"
    test/java/run.sh bot 127.0.0.1:25676 Alice < "$work/java" > "$work/java.log" 2>&1 & bots=$!
    test/bedrock/run.sh bot -net nethernet 127.0.0.1:25677 Bob < "$work/bedrock" > "$work/bedrock.log" 2>&1 & bots="$bots $!"
    exec {j}> "$work/java" {b}> "$work/bedrock"
    to=([java]=$j [bedrock]=$b)
    expect java '"spawned"'; expect bedrock '"spawned"'
}
leave() {
    act java quit; act bedrock quit
    wait $bots || true
    kill $game; wait $game 2>/dev/null || true
    if grep -h '"warning"' "$work"/{java,bedrock}.log; then die "with warnings"; fi
}

cp -r "$world" "$work/played"
play
shows java '5 200 5' 'oak_sign\[rotation=3.*Hello'; shows bedrock '5 200 5' 'standing_sign.*Hello'
shows java '6 200 5' 'chest\[facing=west'; shows bedrock '6 200 5' 'minecraft:chest'
shows java '0 -64 0' 'minecraft:bedrock'; shows bedrock '0 -64 0' 'minecraft:bedrock'
act java 'move 2.5 226 2.5 0 0'; act bedrock 'move 5.5 226 5.5 0 0'
act java 'hold 0'; act java 'place 3 225 3 up'
shows bedrock '3 226 3' 'oak_stairs'
act bedrock 'break 7 225 7'
shows java '7 225 7' 'minecraft:air'
act java 'command save'
sleep 1
leave
played=$work/played/dimensions/minecraft/overworld/region
theirs "$played" -4 24 true > "$work/played.theirs"
same <(sed 's/ carried=.*//' "$work/played.theirs") <(mine "$played" -4 24 true) "what was built, read by both"
changed=$(comm -13 "$work/overworld" "$work/played.theirs" | cut -d' ' -f1,2)
[[ $changed == "0 0" ]] || die "not just the chunk 0 0 changed, but: $changed"
echo "ok all other chunks are as they were"
play
shows java '3 226 3' 'oak_stairs'; shows bedrock '7 225 7' 'minecraft:air'
leave

# Vanilla's server itself.
{
    echo 'execute if block 3 226 3 oak_stairs if block 7 225 7 air if block 5 200 5 oak_sign[rotation=3] run say BUILT'
    echo 'data get block 6 200 5 Items'
    sleep 2; echo stop
} | { [[ ${EULA:-} == true ]] || { cat >/dev/null; exit; }; mv "$work/played" "$work/world"; mkdir "$work/server"; mv "$work/world" "$work/server/world"; vanilla "$work/server"
    grep -q 'BUILT' "$work/server/out.log" && grep -q 'count: 3' "$work/server/out.log" || { cat "$work/server/out.log"; die "vanilla's server doesn't see it"; }
    if grep -E 'ERROR|corrupt|invalid' "$work/server/out.log"; then die "vanilla's server complains"; fi
    echo "ok vanilla's server sees what was built"; }
echo "all passed"
