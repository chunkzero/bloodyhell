#!/usr/bin/env bash
# Runs Polar.java with Polar's own library, which it downloads the first time. The rest comes with vanilla.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../../.." && pwd)
jars=$root/.cache/test-polar
mkdir -p "$jars"
(
    flock 9
    [[ -e $jars/complete ]] || while read -r sum path; do
        curl -sfL --retry 3 -o "$jars/$(basename "$path")" "https://repo1.maven.org/maven2/$path"
        echo "$sum  $jars/$(basename "$path")" | sha256sum -c --quiet
    done <<'JARS'
9b3799b2e1abc8a5a437cd04fc763ade975efa2aa0d5fe2935ac30af0bbaee10 dev/hollowcube/polar/1.17.1/polar-1.17.1.jar
e9cde62efcd8e569b1c76307e6dafa803c4fa8fefa628722dab78379e91b7a46 net/minestom/minestom/2026.12.17a-26.4.1/minestom-2026.12.17a-26.4.1.jar
accf9c622532e11c8ac16a76cb1b2e12da8d923135b403bd8121d02ee4198665 net/minestom/data/26.4.1-rv1/data-26.4.1-rv1.jar
d4725bce2c3e4f3df54cbea8bf5966e240872bb7ba7658572ededaef28a01d83 com/github/luben/zstd-jni/1.5.7-7/zstd-jni-1.5.7-7.jar
d9021fb0a7935c7dd480407a1e0dfe760d57771949a2c19faa2fdfa1dd1208f2 org/jctools/jctools-core-jdk11/4.0.7/jctools-core-jdk11-4.0.7.jar
fab373e48733e00bdf7114edbdb49f54114b0237e088b161c05984a6705fed50 org/jctools/jctools-core/4.0.7/jctools-core-4.0.7.jar
b6c569e1a0925b9eeb349e12db35e2237556107e3336657e0b2ebde261d8afd7 net/kyori/ansi/1.1.1/ansi-1.1.1.jar
97b69b4b17dfe02217c9131ad342564cbc9aebd04c75eb689639b5f78fd4b11c net/kyori/option/1.1.0/option-1.1.0.jar
7e52fe7190be3e87b3b3f71712cfa12315fcd27109f302a7b440c12f01fae827 net/kyori/adventure-api/5.2.0/adventure-api-5.2.0.jar
0184d173200e2eef8fbc791f622d1d58fd459f8930c616b5a4fe79e83eda6c55 net/kyori/adventure-key/5.2.0/adventure-key-5.2.0.jar
834e94d6c883ac5dba43054632bc383eee6e39bd42ba1b87b6b6f47bcf84554b net/kyori/adventure-nbt/5.2.0/adventure-nbt-5.2.0.jar
ae79b7f3846c5d973b37c7eec03190bd44e182918d1346e7705c5991a1b5dfb3 net/kyori/adventure-text-logger-slf4j/5.2.0/adventure-text-logger-slf4j-5.2.0.jar
e1871aba1511dbe49cff211c10f85682886014161e5d629318aa69583c31a2c0 net/kyori/adventure-text-minimessage/5.2.0/adventure-text-minimessage-5.2.0.jar
9229d090832e288018f3df69027602dcda253118358585dc2728f84597e9ca9d net/kyori/adventure-text-serializer-ansi/5.2.0/adventure-text-serializer-ansi-5.2.0.jar
64b3e45d93aa57f4da9b257d16c8f2172612d9e3312b061f4892fd426922d2c3 net/kyori/adventure-text-serializer-commons/5.2.0/adventure-text-serializer-commons-5.2.0.jar
5b2ad1c8a65e7fa0811279b51a45d5fc574b6a6354097b545e4fdb5b68aaed73 net/kyori/adventure-text-serializer-gson/5.2.0/adventure-text-serializer-gson-5.2.0.jar
adb5410006175b9aa6343bfadd0bd11c4a6955ee2abc1a58abe2a3fa6cbd9ab5 net/kyori/adventure-text-serializer-json/5.2.0/adventure-text-serializer-json-5.2.0.jar
1231a0de417de66c59e2f2a3892ecca6b8d48621df6f1d9a2f81b01f57e328b7 net/kyori/adventure-text-serializer-legacy/5.2.0/adventure-text-serializer-legacy-5.2.0.jar
f6424cc038a631b79cc4b74b6b353d5d007c99b38f9be482e0c2448a00eecd21 net/kyori/adventure-text-serializer-plain/5.2.0/adventure-text-serializer-plain-5.2.0.jar
0ad79b73206c1cb7b1e270a7847329b804fed30a33d38347f41464eb98163087 space/vectrix/flare/flare/2.0.1/flare-2.0.1.jar
a44e793c1f9e0b3cdc6084da18fd93083353a600b54b20dc7d6826aec64d041f space/vectrix/flare/flare-fastutil/2.0.1/flare-fastutil-2.0.1.jar
JARS
    touch "$jars/complete"
) 9>"$jars/lock"
cp=$(printf '%s:' "$jars"/*.jar $(find "$root/.cache/vanilla/libraries" -name '*.jar'))
exec java -XX:TieredStopAtLevel=1 -XX:+UseSerialGC -Dlog4j2.configurationFile="$root/test/java/log4j2.xml" -cp "$cp" "$here/Polar.java" "$@"
