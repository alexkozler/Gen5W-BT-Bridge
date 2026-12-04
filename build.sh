#!/bin/sh
# Builds the proof of concept:
#   gen5w-bridge-hmgapi-<v>.zip        the head unit app as an HMG-API mod (HMG-API 1.1.0 and later;
#                                      signed with the mod's author key; ADR 0007)
#   gen5w-bridge-hmgapi-stick-<v>.zip  a stick for HMG-API (HMGAPI/updates/ with the mod, and the README)
#   bridge-poc-phone-<v>.apk           the phone test app (sideload; built against Android 17,
#                                      targets Android 15, runs on 8+)
# There is no NEMESIS package any more (0.2.0 was the last).
# Toolchain as in Shortcut Drawer and EQ Engine, no Gradle: javac (Java 8 bytecode), d8, aapt2,
# Google's apksig. The head unit app is built against the Android 4.1 library and signed v1 (like
# every app on the unit). The phone app is built against the Android SDK's API 37 platform and
# signed v2 (Android 8+ needs no v1); the SDK's apksigner checks both apps again. The mod is signed
# with tools/modsign (Shortcut Drawer's), in the format HMG-API's installer reads.
# Runs on Linux, WSL or Docker (Ubuntu 24.04, OpenJDK 21, zip; the SDK in the Docker volume
# bridge-android-sdk, made by tools/android-sdk/install.sh):
#   docker run --rm -v "<repo>:/src" -v "<Gen5W-Drawer>/devtools:/devtools:ro" -e BRG_TOOLS=/devtools \
#       -v bridge-android-sdk:/opt/android-sdk:ro -e BRG_ANDROID_SDK=/opt/android-sdk \
#       -w /src bridge-build sh build.sh
# The build tools (devtools/, not in git) are the same files as Shortcut Drawer's: BRG_TOOLS can point
# at that folder. Nothing from the car is needed. docs/build.md has the details.
set -e
HERE=$(cd "$(dirname "$0")" && pwd)
T=${BRG_TOOLS:-$HERE/devtools}
SDK=${BRG_ANDROID_SDK:-$HERE/android-sdk}
KEYS=${BRG_KEYS:-$HERE/keys}
ANDROID_JAR=$T/android-4.1.1.4.jar
PHONE_JAR=$SDK/platforms/android-37.0/android.jar
APKSIGNER=$SDK/build-tools/37.0.0/apksigner
LINT=$SDK/cmdline-tools/latest/bin/lint
AAPT2=$T/aapt2/aapt2
D8="java -cp $T/r8-8.13.25.jar com.android.tools.r8.D8"
APKSIG=$T/apksig-8.13.2.jar
JDK_HOME=$(dirname "$(dirname "$(readlink -f "$(which javac)")")")
for f in "$ANDROID_JAR" "$AAPT2" "$T/r8-8.13.25.jar" "$APKSIG"; do
    [ -f "$f" ] || { echo "missing $f (see docs/build.md)"; exit 1; }
done
for f in "$PHONE_JAR" "$APKSIGNER" "$LINT"; do
    [ -f "$f" ] || { echo "missing $f: the Android SDK (BRG_ANDROID_SDK=$SDK) needs command-line tools 24.0, platforms/android-37.0 and build-tools/37.0.0 (tools/android-sdk/install.sh, docs/build.md)"; exit 1; }
done

# One version for both apps, from the mod's mod.json; every other place must say the same.
VER=$(sed -n 's/^  "version": "\([0-9][0-9.]*\)",$/\1/p' "$HERE/hmgapi/mod.json")
[ -n "$VER" ] || { echo "no \"version\" in hmgapi/mod.json"; exit 1; }
for chk in \
    "hu/src/com/gen5w/bridge/hu/Version.java:static final String NAME = \"$VER\";" \
    "hu/AndroidManifest.xml:android:versionName=\"$VER\"" \
    "hmgapi/README-BRIDGE-POC.txt:Gen5W Bridge POC $VER" \
    "phone/src/com/gen5w/bridge/phone/Version.java:static final String NAME = \"$VER\";" \
    "phone/AndroidManifest.xml:android:versionName=\"$VER\""; do
    f=${chk%%:*}
    want=${chk#*:}
    grep -qF "$want" "$HERE/$f" || { echo "version mismatch: $f does not have '$want' (hmgapi/mod.json says $VER)"; exit 1; }
done

EPOCH=${SOURCE_DATE_EPOCH:-1577836800}
export TZ=UTC LC_ALL=C
stamp() { find "$@" -exec touch -h -d "@$EPOCH" {} + ; }

echo "== checks"
sh "$HERE/tests/core.sh"
sh "$HERE/tests/check_hu_scope.sh"
for s in dash bash mksh; do
    if command -v $s >/dev/null; then $s -n "$HERE/hmgapi/bin/save-usb.sh"; else echo "($s not installed: save-usb.sh not parsed with it)"; fi
done

B=$HERE/build
rm -rf "$B"
mkdir -p "$B/tool"

# The keys: the apps' signing key (one for both test apps; an update installs over an app only with
# the same key) and the HMG-API author key (HMG-API updates a mod only when the same key signed it;
# the mod's UUID comes from it). Neither is ever committed; both must be backed up. A missing key
# stops the build; BRG_NEW_KEY=1 makes the missing one(s) (first build only).
javac --release 8 -Xlint:-options -cp "$APKSIG" -d "$B/tool" "$HERE/tools/apktool/ApkTool.java" "$HERE/tools/modsign/ModSign.java"
if [ ! -f "$KEYS/bridge-poc.keystore" ] || [ ! -f "$KEYS/hmgapi-author.key" ]; then
    if [ "${BRG_NEW_KEY:-}" != 1 ]; then
        echo "keys/bridge-poc.keystore or keys/hmgapi-author.key is missing. Restore it, or make a new one with BRG_NEW_KEY=1 (an app or mod signed with the old key must then be removed first)." >&2
        exit 1
    fi
    mkdir -p "$KEYS"
fi
if [ ! -f "$KEYS/bridge-poc.keystore" ]; then
    keytool -genkeypair -keystore "$KEYS/bridge-poc.keystore" -storetype JKS -alias bridge -keyalg RSA -keysize 2048 \
        -validity 10000 -storepass bridgepoc -keypass bridgepoc -dname 'CN=Gen5W Bridge POC,O=Gen5W Bridge,C=US' 2>/dev/null
    echo "made keys/bridge-poc.keystore: back it up"
fi
if [ ! -f "$KEYS/hmgapi-author.key" ]; then
    java -cp "$B/tool" ModSign keygen "$KEYS/hmgapi-author.key"
fi

# app <name> <dir> <android library jar> <minSdk> <targetSdk> <out.apk> [v2]
app() {
    N=$1; D=$2; LIB=$3; MIN=$4; TGT=$5; OUT=$6; V2=${7:-}
    W=$B/$N
    mkdir -p "$W/classes" "$W/dex" "$W/res"
    echo "== $N app (minSdk $MIN, targetSdk $TGT, built against ${LIB#"$T/"})"
    $AAPT2 compile --dir "$D/res" -o "$W/res/res.zip"
    $AAPT2 link -I "$LIB" --manifest "$D/AndroidManifest.xml" \
        --min-sdk-version "$MIN" --target-sdk-version "$TGT" --no-auto-version --java "$W/gen" -o "$W/res.apk" "$W/res/res.zip"
    javac --release 8 -encoding UTF-8 -Xlint:-options -cp "$LIB" -d "$W/classes" \
        $(find "$HERE/core/src" "$D/src" "$W/gen" -name '*.java' | sort)
    # The Android 4.1 jar from Maven has no java.* classes, so d8 also gets the JDK's.
    $D8 --min-api "$MIN" --release --lib "$LIB" --lib "$JDK_HOME" --output "$W/dex" $(find "$W/classes" -name '*.class' | sort)
    cp "$W/res.apk" "$W/unsigned.apk"
    stamp "$W/dex"
    (cd "$W/dex" && zip -q -X "$W/unsigned.apk" classes.dex)
    java -cp "$APKSIG:$B/tool" ApkTool sign "$W/unsigned.apk" "$OUT" "$KEYS/bridge-poc.keystore" bridge bridgepoc "$MIN" $V2
    java -cp "$APKSIG:$B/tool" ApkTool verify "$OUT" "$MIN"
    [ -z "$V2" ] || java -cp "$APKSIG:$B/tool" ApkTool verify "$OUT" "$TGT"
    # A second, independent check with the SDK's own apksigner.
    "$APKSIGNER" verify --min-sdk-version "$MIN" "$OUT"
    echo "apksigner: $OUT verifies from API $MIN"
}

app hu "$HERE/hu" "$ANDROID_JAR" 19 19 "$B/BridgePOC.apk"
app phone "$HERE/phone" "$PHONE_JAR" 26 35 "$B/phone.apk" v2

# Android Lint on the phone app (the API 37 library no longer stops calls newer than its minSdk 26;
# lint's NewApi check does). Any error or warning stops the build; phone/lint.xml lists the few
# deliberate exceptions.
echo "== phone app: Android Lint"
"$LINT" --sdk-home "$SDK" --config "$HERE/phone/lint.xml" --sources "$HERE/phone/src" --sources "$HERE/core/src" \
    --classpath "$B/phone/classes" -Werror --exitcode --quiet --text stdout "$HERE/phone"

rm -f "$HERE"/gen5w-bridge-poc-*.zip "$HERE"/gen5w-bridge-hmgapi-*.zip "$HERE"/bridge-poc-phone-*.apk

echo "== HMG-API mod"
M=$B/hmgapi/gen5w-bridge
mkdir -p "$M/app" "$M/bin"
cp "$HERE/hmgapi/mod.json" "$M/"
cp "$B/BridgePOC.apk" "$M/app/"
cp "$HERE/hmgapi/bin/save-usb.sh" "$M/bin/"
python3 "$HERE/tests/check_mod.py" "$M"
find "$M" -type d -exec chmod 755 {} +
find "$M" -type f -exec chmod 644 {} +
chmod 755 "$M/bin/"*
stamp "$M"
java -cp "$B/tool" ModSign sign "$M" "$KEYS/hmgapi-author.key"
java -cp "$B/tool" ModSign verify "$M"
stamp "$M"
# files at the zip's root, no top folder (HMG-API's mkmodpkg.sh does the same)
(cd "$M" && find . -type f | sed 's#^\./##' | sort | zip -q -X -D -@ "$HERE/gen5w-bridge-hmgapi-$VER.zip")
H=$B/hmgapi-stick
mkdir -p "$H/HMGAPI/updates"
cp "$HERE/gen5w-bridge-hmgapi-$VER.zip" "$H/HMGAPI/updates/gen5w-bridge-$VER.zip"
cp "$HERE/hmgapi/README-BRIDGE-POC.txt" "$H/"
chmod 644 "$H/README-BRIDGE-POC.txt" "$H/HMGAPI/updates/"*
stamp "$H"
(cd "$H" && printf 'HMGAPI/updates/gen5w-bridge-%s.zip\nREADME-BRIDGE-POC.txt\n' "$VER" | zip -q -X -D -@ "$HERE/gen5w-bridge-hmgapi-stick-$VER.zip")

cp "$B/phone.apk" "$HERE/bridge-poc-phone-$VER.apk"

echo "== built"
for z in "$HERE"/gen5w-bridge-hmgapi-*"$VER".zip "$HERE/bridge-poc-phone-$VER.apk"; do
    set -- $(sha256sum "$z")
    echo "  ${z##*/}  $1"
done
