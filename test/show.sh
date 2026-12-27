#!/usr/bin/env bash
# Goes through everything `examples/show` can show, and checks what a Java and a Bedrock client get of it.
# The clients are independent of our own packet code. Needs ports 25640 and 25641.
set -euo pipefail
cd "$(dirname "$0")/.."
work=$(mktemp -d)
finish() {
    kill $(jobs -p) 2>/dev/null || true
    wait 2>/dev/null || true
    rm -rf "$work"
}
trap finish EXIT

declare -A seen to
failed=0 tries=400
# Waits until a line someone got since the last `act` matches. Goes on after a failure, to find them all in one run.
expect() {
    local who=$1 what=$2
    for _ in $(seq $tries); do
        if tail -n "+$((${seen[$who]:-0} + 1))" "$work/$who.log" 2>/dev/null | grep -qE -- "$what"; then echo "ok $who: $what"; return; fi
        sleep 0.05
    done
    echo "FAILED $who: $what"
    tail -n "+$((${seen[$who]:-0} + 1))" "$work/$who.log" | grep -vE '"chunk"|set_time|SetTime' | cut -c 1-500
    failed=1
}
# Tells a client to do something.
act() { for w in java bedrock; do seen[$w]=$(wc -l < "$work/$w.log"); done; echo "$2" >&"${to[$1]}"; }
show() { act "${2:-java}" "command $1"; }

mkdir -p .cache/show
# Our own pack, big enough for several pieces, and an icon.
python3 - <<'P'
import binascii, hashlib, json, random, struct, uuid, zipfile, zlib
d = bytearray(hashlib.md5(b"bedrock pack").digest())
d[6], d[8] = d[6] & 0x0F | 0x30, d[8] & 0x3F | 0x80
manifest = {"format_version": 2, "header": {"name": "Shown", "description": "", "uuid": str(uuid.UUID(bytes=bytes(d))), "version": [1, 0, 0], "min_engine_version": [1, 20, 0]},
            "modules": [{"type": "resources", "uuid": str(uuid.UUID(int=7)), "version": [1, 0, 0]}]}
with zipfile.ZipFile(".cache/show/pack.mcpack", "w") as z:
    z.writestr("manifest.json", json.dumps(manifest))
    z.writestr("filler.bin", random.Random(1).randbytes(700000))
chunk = lambda kind, data: struct.pack(">I", len(data)) + kind + data + struct.pack(">I", binascii.crc32(kind + data))
open(".cache/show/icon.png", "wb").write(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", 64, 64, 8, 2, 0, 0, 0)) + chunk(b"IDAT", zlib.compress((b"\0" + b"\xc8\x28\x28" * 64) * 64)) + chunk(b"IEND", b""))
P
size=$(stat -c %s .cache/show/pack.mcpack)

${BLOOD:-blood} build show.main --dev -o .cache/bloodyhell-show >/dev/null
.cache/bloodyhell-show 2> "$work/host.log" &
mkfifo "$work/java" "$work/bedrock"
test/java/run.sh bot 127.0.0.1:25640 Alice < "$work/java" > "$work/java.log" 2>&1 &
test/bedrock/run.sh bot -net nethernet 127.0.0.1:25641 Bob < "$work/bedrock" > "$work/bedrock.log" 2>&1 &
exec {j}> "$work/java" {b}> "$work/bedrock"
to=([java]=$j [bedrock]=$b)
expect java '"spawned"'
expect bedrock "\"spawned\".*Shown 1.0.0 $size bytes"
expect java '"entity_added".*"Bob"'
expect bedrock '"entity_added".*"Alice"'
((failed)) && exit 1
tries=30
echo status >&"$j"
expect java '"status".*"motd":"Show".*Come in.*"faviconBytes":[1-9]'

show title;     expect java 'set_title_text.*Big'; expect java 'set_subtitle_text.*small one'; expect java 'set_titles_animation.*fadeIn=5, stay=40, fadeOut=6'
                expect bedrock 'SetTitle.*Text:§6Big'; expect bedrock 'SetTitle.*small one'; expect bedrock 'SetTitle.*FadeInDuration:5 RemainDuration:40 FadeOutDuration:6'
show clear;     expect java 'clear_titles'; expect bedrock 'SetTitle.*ActionType:0'
show action;    expect java 'overlay.*above the hotbar'; expect bedrock 'SetTitle.*ActionType:4.*above the hotbar'
show sound;     expect java '"sound".*experience_orb.pickup.*volume=0.5, pitch=1.5'; expect java '"sound".*game:custom'; expect java 'sound_entity.*anvil.land'
                expect bedrock 'PlaySound.*random.orb'; expect bedrock 'PlaySound.*game:custom'; expect bedrock 'PlaySound.*random.anvil_land'
show quiet;     expect java 'stop_sound.*anvil.land'; expect bedrock 'StopSound.*random.anvil_land.*StopAll:false'; expect bedrock 'StopSound.*StopAll:true'
show particles; expect java 'level_particles.*flame'; expect java 'level_particles.*count=3'; expect java 'level_particles.*stone'; expect java 'level_particles.*entity_effect'
                expect bedrock '"particle".*basic_flame_particle'; expect bedrock 'LevelEvent.*EventType:16417.*EventData:-32768'; expect bedrock 'LevelEvent.*EventType:2014'; expect bedrock '"particle".*mobspell.*variable.color'
show effect;    expect java 'level_event.*type=2001, .*data=1[,}]'; expect java 'level_event.*type=1031'; expect bedrock 'LevelEvent.*EventType:2001'; expect bedrock '(LevelEvent|LevelSoundEvent|PlaySound).*anvil|EventType:1022'
show 'bar show';       expect java 'boss_event.*Dragon.*NOTCHED_10'; expect bedrock 'BossEvent.*EventType:0.*Dragon'
show 'bar hit';       expect java 'boss_event.*0.75'; expect bedrock 'BossEvent.*0.75'
show 'bar calm';      expect java 'boss_event.*Tired dragon'; expect java 'boss_event.*GREEN'; expect bedrock 'BossEvent.*Tired dragon'; expect bedrock 'BossEvent.*EventType:6.*Colour:3'
show 'bar hide';  expect java 'boss_event.*data'; expect bedrock 'BossEvent.*EventType:2'; expect bedrock '"entity_removed".*creeper'
show 'board show';     expect java 'set_display_objective.*SIDEBAR'; expect java 'set_objective.*Round 1'; expect java 'set_score.*Kills'; expect java 'set_display_objective.*BELOW_NAME'
                expect bedrock 'SetDisplayObjective.*sidebar.*§lRound 1'; expect bedrock 'SetScore.*Kills: §r§c0'; expect bedrock 'SetDisplayObjective.*belowname'
show 'board score';     expect java 'set_score.*Kills.*3'; expect java 'set_objective.*Round 2'; expect bedrock 'SetDisplayObjective.*Round 2'; expect bedrock 'SetScore.*Kills: §r§c3'
show 'board hide'; expect java 'set_objective'; expect bedrock 'RemoveObjective'
show 'team show';      expect java 'set_player_team.*method=0.*Alice.*\[R\].*NEVER.*RED'; expect bedrock '"name":"\[R\] §r§cAlice".*"entity_data"'
show 'team hide'; expect java 'set_player_team'; expect bedrock '"name":"Alice".*"entity_data"'
show 'list show';      expect java 'tab_list.*Welcome.*Have fun'; expect java 'player_info_update.*First'; expect java 'player_listed.*Ghost'; expect bedrock 'player_list.*Ghost'
show 'list hide'; expect java 'player_unlisted.*Ghost'; expect bedrock '"added":false'
show skin;      expect bedrock '"bytes":16384,"event":"skin"'; expect java 'player_info_update.*textures'
act bedrock 'skin mine'; expect bedrock '"skin".*"skin":"mine"'
show text;      expect java '"content".*more 7.*click me.*diamond_sword.*key.jump.*game.missing.*apple'; expect bedrock '"chat".*Look: §r§6\[more\].*fallback'
act java click; expect java 'clicked 7'
show night;     expect java 'set_time.*18000'; expect bedrock 'SetTime Time:18000|SetTime.*Time:18000'; expect bedrock 'GameRulesChanged.*Value:false'
show day;       expect java 'set_time.*1000'; expect bedrock 'GameRulesChanged.*Value:true'
show rain;      expect java '"game_event".*"value":1.0'; expect bedrock 'LevelEvent.*EventType:3001.*EventData:65535'; expect bedrock 'LevelEvent.*EventType:3002.*EventData:32767'
show sun bedrock; expect bedrock 'LevelEvent.*EventType:3003'
show 'border show';    expect java 'initialize_border.*20.0'
show 'border shrink';    expect java 'initialize_border.*oldSize=20.0, newSize=10.0, lerpTime=40'
show 'border hide'; expect java 'border'
show 'pack show';      expect java 'resource_pack_push.*pack.zip.*Pretty please'; expect java 'pack accepted'; expect java 'pack downloaded'; expect java 'pack loaded'
show 'pack hide'; expect java 'resource_pack_pop'
show cookie;    expect java 'store_cookie.*0x010203'; expect java 'cookie game:seen is 3 bytes'
show cookie bedrock; expect bedrock 'cookie game:seen is missing'
show transfer;  expect java 'transfer to 127.0.0.1:25643'
show transfer bedrock; expect bedrock '127.0.0.1.*"transfer".*25643'
if grep -hE '"(warning|error|command_error)"' "$work"/*.log; then failed=1; fi
((failed)) && exit 1
echo "all passed"
