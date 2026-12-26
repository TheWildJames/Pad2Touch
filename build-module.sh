#!/bin/bash
# Assemble the KernelSU module zip: module files + built overlay APK at zip root.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
VER=$(sed -n 's/^version=//p' "$ROOT/module/module.prop" | head -1)
OUT="$ROOT/padtouch-${VER}.zip"
STAGE="$(mktemp -d)"
trap 'rm -rf "$STAGE"' EXIT

cp -a "$ROOT/module/." "$STAGE/"
[ -f "$ROOT/overlay-app/build/padtouch-overlay.apk" ] || { echo "build the app first: overlay-app/build.sh" >&2; exit 1; }
cp -f "$ROOT/overlay-app/build/padtouch-overlay.apk" "$STAGE/padtouch-overlay.apk"
rm -rf "$STAGE/bin" && mkdir -p "$STAGE/bin"
cp -f "$ROOT/module/bin/padtouch" "$STAGE/bin/padtouch"
chmod 755 "$STAGE/bin/padtouch" "$STAGE/action.sh" "$STAGE/service.sh" "$STAGE/hotinstall.sh" "$STAGE/uninstall.sh" "$STAGE/customize.sh" "$STAGE/common.sh"

(cd "$STAGE" && zip -qr - .) > "$OUT"
cp -f "$OUT" "$ROOT/padtouch.zip"
echo "Built $OUT"
