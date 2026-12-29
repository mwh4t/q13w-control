#!/bin/bash
# builds and signs Q13W-Control.apk using android build-tools or cached gradle jars
set -euo pipefail
umask 077

out="${1:?Supply an absolute APK output path}"
[[ "$out" == /* ]] || exit 2
cd "$(dirname "$0")"

AAPT2="${AAPT2:-}"
PLATFORM="${PLATFORM:-}"
D8_JAR="${D8_JAR:-}"
APKSIG_JAR="${APKSIG_JAR:-}"
BT="${BT:-}"

if [[ -n "$BT" ]]; then
    AAPT2="${AAPT2:-$BT/aapt2}"
    D8_JAR="${D8_JAR:-$BT/lib/d8.jar}"
fi
if [[ -z "$AAPT2" ]]; then
    AAPT2=$(find "$HOME/.gradle/caches" -name aapt2 -type f 2>/dev/null | sort -V | tail -n 1 || true)
fi
if [[ -z "$PLATFORM" ]]; then
    PLATFORM=$(find "$HOME/.gradle/caches" -name android.jar -type f -exec ls -S {} + 2>/dev/null | head -n 1 || true)
fi
RES_PLATFORM="${RES_PLATFORM:-$PLATFORM}"
if [[ -z "$D8_JAR" ]]; then
    D8_JAR=$(find "$HOME/.gradle/caches" -name "r8*.jar" -type f 2>/dev/null | sort -V | tail -n 1 || true)
fi
if [[ -z "$APKSIG_JAR" ]]; then
    APKSIG_JAR=$(find "$HOME/.gradle/caches" -name "apksig-*.jar" ! -name "*sources*" -type f 2>/dev/null | sort -V | tail -n 1 || true)
fi

[[ -x "$AAPT2" && -f "$PLATFORM" && -f "$D8_JAR" ]] || {
    echo "missing build tool: AAPT2=$AAPT2 PLATFORM=$PLATFORM D8_JAR=$D8_JAR" >&2
    exit 1
}

work=$(mktemp -d "${TMPDIR:-/tmp}/q13control.XXXXXXXX")
trap 'rm -rf -- "$work"' EXIT

keys="${KEY_DIR:-$HOME/Library/Application Support/hackalice/q13w-control}"
mkdir -p "$work"/{classes,dex,art,gen,signer,res/drawable-nodpi,res/xml}
cp -f res/xml/profile_accessibility.xml "$work/res/xml/"

javac -encoding UTF-8 --release 11 -d "$work/art" Tile.java
java -Djava.awt.headless=true -cp "$work/art" local.q13w.control.Tile "$work/res/drawable-nodpi"

"$AAPT2" compile --dir "$work/res" -o "$work/res.zip"
"$AAPT2" link -I "$RES_PLATFORM" --java "$work/gen" -o "$work/base.apk" --manifest AndroidManifest.xml "$work/res.zip"

javac -encoding UTF-8 --release 11 -cp "$PLATFORM" -d "$work/classes" \
    "$work/gen/local/q13w/control/R.java" \
    AppLauncher.java AudioStreamer.java BootReceiver.java Channels.java ControlPrefs.java \
    ControlService.java LightActivity.java MainActivity.java McpServer.java ProfileAutoSelectService.java \
    ProjectionActivity.java TvAudioHal.java

java -cp "$D8_JAR" com.android.tools.r8.D8 --min-api 29 --lib "$PLATFORM" \
    --output "$work/dex" $(find "$work/classes" -name "*.class")

(cd "$work/dex" && zip -q -0 "$work/base.apk" classes.dex)

if [[ ! -e "$keys" ]]; then
    mkdir -p -m 700 "$keys"
    openssl rand -hex 24 > "$keys/sign.pass"
    chmod 600 "$keys/sign.pass"
    keytool -genkeypair -alias q13control -keystore "$keys/sign.p12" -storetype PKCS12 \
        -storepass:file "$keys/sign.pass" -keyalg RSA -keysize 3072 -validity 10000 \
        -dname "CN=Local Q13W Control"
    chmod 600 "$keys/sign.p12"
fi

if [[ -n "$BT" && -x "$BT/zipalign" && -f "$BT/lib/apksigner.jar" ]]; then
    "$BT/zipalign" -f 4 "$work/base.apk" "$work/aligned.apk"
    java -jar "$BT/lib/apksigner.jar" sign --ks "$keys/sign.p12" --ks-key-alias q13control \
        --ks-pass "file:$keys/sign.pass" --v4-signing-enabled false \
        --out "$work/control.apk" "$work/aligned.apk"
    java -jar "$BT/lib/apksigner.jar" verify "$work/control.apk"
else
    [[ -f "$APKSIG_JAR" ]] || { echo "missing APKSIG_JAR" >&2; exit 1; }
    javac -encoding UTF-8 --release 11 -cp "$APKSIG_JAR" -d "$work/signer" ApkSignHelper.java
    java -cp "$work/signer:$APKSIG_JAR" ApkSignHelper \
        "$keys/sign.p12" "$keys/sign.pass" q13control "$work/base.apk" "$work/control.apk"
fi

"$AAPT2" dump badging "$work/control.apk" | grep -E '^package:|^launchable-activity:|^leanback-launchable-activity:|^application:'
cp -f "$work/control.apk" "$out"
echo "built and signed $out"
