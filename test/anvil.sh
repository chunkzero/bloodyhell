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
${BLOOD:-blood} build saved.main -o .cache/bloodyhell-anvil >/dev/null
ours=.cache/bloodyhell-anvil-test
same() {
    local a; a=$(mktemp "$work/XXXX")
    cat "$1" > "$a"
    cmp "$a" "$2" && [[ -s $a ]] || die "$3 differs"
    echo "ok $3, $(wc -l < "$a") lines"
}

# FOLDER LOWEST_SECTION SECTIONS SKY: what vanilla reads, and what we do, which is less.
theirs() { test/java/run.sh anvil "$1/region" "${@:2}" 2>/dev/null | sort; }
living() { test/java/run.sh anvil "$1/entities" entities 2>/dev/null | grep -v 'Entities:\[\]' | sort; }
mine() { "$ours" dump "$@" 2>/dev/null | sort; }
# For chunks without light, which whoever reads them has to make.
unlit() { sed 's/ lit=.*//'; }
bare() { sed -E 's/ (WORLD_SURFACE|carried)=.*//' "$1"; }
over=$world/dimensions/minecraft/overworld
living "$over" > "$work/entities"
dimension() {
    theirs "$world/dimensions/minecraft/$1" "${@:2}" > "$work/$1"
    mine "$world/dimensions/minecraft/$1" "${@:2}" > "$work/$1.ours"
    same <(bare "$work/$1") "$work/$1.ours" "$1, read by both"
}
# Into new files, and over files that are there. Vanilla reads the same of them down to the heights and structures.
copied() {
    local to=$work/$1
    if [[ $1 == lz4 || $1 == zlib ]]; then cp -r "$over" "$to"; fi
    "$ours" copy "$over" -4 24 true "$to" "$1"
    theirs "$to" -4 24 true > "$work/$1.chunks"
    same "$work/overworld" "$work/$1.chunks" "written as $1, read by vanilla"
    living "$to" > "$work/$1.entities"
    same "$work/entities" "$work/$1.entities" "entities written as $1"
}
every() {
    "$ours" every "$work/every" -4 24 true
    [[ -e $work/every/region/c.0.-1.mcc ]] || die "not too big for a region file"
    same <(theirs "$work/every" -4 24 true | unlit) <(mine "$work/every" -4 24 true | unlit) "every block state and biome, in .mcc files"
}
# Into a file of `save`, which has to hold the same.
converted() {
    local to; to=$(mktemp -u "$work/XXXX.world")
    "$ours" convert "$@" "$to" > "$to.txt"
    grep -q ' 0 wrong$' "$to.txt" || die "converted $(cat "$to.txt")"
    echo "ok converted $1: $(cat "$to.txt")"
}
polar() {
    test/anvil/polar/run.sh make "$world/dimensions/minecraft/overworld" "$work/w.polar" >/dev/null 2>&1
    test/anvil/polar/run.sh dump "$work/w.polar" 2>/dev/null | sort > "$work/polar"
    "$ours" polar "$work/w.polar" | sort > "$work/polar.ours"
    same "$work/polar" "$work/polar.ours" "a Polar world, read by both"
    converted "$work/w.polar"
}
# At once, though not all: each JVM takes some memory. The clients play meanwhile.
all() { local p; for p in "$@"; do wait "$p" || exit 1; done; }
dimension overworld -4 24 true & a=$!; dimension the_nether 0 16 false & b=$!; dimension the_end 0 16 true & c=$!; polar & d=$!
all $a $b $c $d
copied zlib & a=$!; copied gzip & b=$!; copied plain & c=$!; copied lz4 & d=$!; every & e=$!; converted "$over" -4 24 true & f=$!
copies="$a $b $c $d $e $f"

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
    .cache/bloodyhell-anvil "$work/played" 2> "$work/game.log" & game=$!
    rm -f "$work/java" "$work/bedrock"; mkfifo "$work/java" "$work/bedrock"
    test/java/run.sh bot 127.0.0.1:25676 Alice < "$work/java" > "$work/java.log" 2>&1 & bots=$!
    test/bedrock/run.sh bot -net nethernet 127.0.0.1:25677 Bob < "$work/bedrock" > "$work/bedrock.log" 2>&1 & bots="$bots $!"
    exec {j}> "$work/java" {b}> "$work/bedrock"
    to=([java]=$j [bedrock]=$b)
    expect java '"spawned"'; expect bedrock '"spawned"'
}
leave() {
    act java 'command stop'
    wait $game || die "the game didn't end well"
    kill $bots 2>/dev/null || true
    wait $bots 2>/dev/null || true
    if grep -h '"warning"' "$work"/{java,bedrock}.log; then die "with warnings"; fi
}

cp -r "$world" "$work/played"
play
shows java '5 200 5' 'oak_sign\[rotation=3.*Hello'; shows bedrock '5 200 5' 'Hello.*standing_sign'
shows java '6 200 5' 'chest\[facing=west'; shows bedrock '6 200 5' 'minecraft:chest'
shows java '0 -64 0' 'minecraft:bedrock'; shows bedrock '0 -64 0' 'minecraft:bedrock'
act java 'hold 0'; act java 'place 3 70 2 up'
shows bedrock '3 71 2' 'oak_stairs'
act bedrock 'break 2 70 2'
shows java '2 70 2' 'minecraft:air'
# Biomes change from one block to the next.
shows java '46 48 -48' '"biome":"minecraft:savanna"'; shows java '47 48 -48' '"biome":"minecraft:river"'
leave
played=$work/played/dimensions/minecraft/overworld
theirs "$played" -4 24 true > "$work/played.theirs"
same <(unlit < "$work/played.theirs") <(mine "$played" -4 24 true | unlit) "what was built, read by both"
same "$work/entities" <(living "$played") "entities after playing"
changed=$(comm -13 "$work/overworld" "$work/played.theirs" | cut -d' ' -f1,2)
[[ $changed == "0 0" ]] || die "not just the chunk 0 0 changed, but: $changed"
echo "ok all other chunks are as they were"
# Vanilla's server itself.
served() {
    mkdir "$work/server"
    cp -r "$work/played" "$work/server/world"
    {
        echo 'execute if block 3 71 2 oak_stairs if block 2 70 2 air if block 5 200 5 oak_sign[rotation=3] run say BUILT'
        echo 'data get block 6 200 5 Items'
        sleep 2; echo stop
    } | vanilla "$work/server"
    grep -q 'BUILT' "$work/server/out.log" && grep -q 'count: 3' "$work/server/out.log" || { cat "$work/server/out.log"; die "vanilla's server doesn't see it"; }
    if grep -E 'ERROR|corrupt|invalid' "$work/server/out.log"; then die "vanilla's server complains"; fi
    echo "ok vanilla's server sees what was built"
}
if [[ ${EULA:-} == true ]]; then served & copies="$copies $!"; else echo "skipped vanilla's server: no EULA=true"; fi
play
shows java '3 71 2' 'oak_stairs'; shows bedrock '2 70 2' 'minecraft:air'
leave
all $copies
echo "all passed"
