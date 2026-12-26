#!/bin/bash
# Build the PadTouch overlay APK without Gradle: aapt2 link -> javac -> d8 -> zipalign -> apksigner.
set -euo pipefail

APP_DIR="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_HOME:-/opt/android-sdk}"
BT="$SDK/build-tools/37.0.0"
JAR="$SDK/platforms/android-37.2/android.jar"
OUT="$APP_DIR/build"
KS="$APP_DIR/debug.keystore"

command -v aapt2 >/dev/null 2>&1 || export PATH="$BT:$PATH"
[ -x "$BT/aapt2" ] || { echo "aapt2 not found in $BT" >&2; exit 1; }

rm -rf "$OUT"
mkdir -p "$OUT/gen" "$OUT/classes"

cd "$APP_DIR"
"$BT/aapt2" link -o "$OUT/base.apk" \
  --manifest AndroidManifest.xml \
  -I "$JAR" \
  --java "$OUT/gen" \
  --min-sdk-version 29 --target-sdk-version 33 \
  --version-code 5 --version-name 1.4

find src "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
javac -source 11 -target 11 -Xlint:-options -classpath "$JAR" \
  -d "$OUT/classes" @"$OUT/sources.txt"

find "$OUT/classes" -name '*.class' > "$OUT/classes.txt"
"$BT/d8" --lib "$JAR" --output "$OUT" @"$OUT/classes.txt"

python3 - "$OUT/base.apk" "$OUT/classes.dex" "$OUT/unaligned.apk" <<'PY'
import sys, zipfile
base, dex, out = sys.argv[1:4]
with zipfile.ZipFile(base) as zin, zipfile.ZipFile(out, 'w') as zout:
    for item in zin.infolist():
        zout.writestr(item, zin.read(item.filename))
    zout.write(dex, 'classes.dex', compress_type=zipfile.ZIP_DEFLATED)
PY

"$BT/zipalign" -f 4 "$OUT/unaligned.apk" "$OUT/aligned.apk"

if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -alias androiddebugkey \
    -storepass android -keypass android -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=PadTouch Debug,O=Debug,C=US" >/dev/null
fi
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
  --out "$OUT/padtouch-overlay.apk" "$OUT/aligned.apk"
"$BT/apksigner" verify "$OUT/padtouch-overlay.apk"
echo "Built $OUT/padtouch-overlay.apk"
