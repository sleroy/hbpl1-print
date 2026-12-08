#!/bin/bash
#
# Builds the signed release APK into dist/.
#
#   . ~/.config/hbpl1-print/keystore.env     # HBPL1_KEYSTORE, ..._PASSWORD
#   tools/release.sh
#
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
cd "$ROOT"
: "${HBPL1_KEYSTORE:?source the keystore env file first}"
SDK=${ANDROID_HOME:-$HOME/Android/Sdk}
APKSIGNER=$(ls -d "$SDK"/build-tools/*/apksigner | sort -V | tail -1)

tools/check-vendored.sh
./gradlew -q clean testDebugUnitTest lintRelease assembleRelease

VERSION=$(sed -n 's/.*versionName = "\(.*\)".*/\1/p' app/build.gradle.kts)
OUT=dist/hbpl1-print-$VERSION.apk
mkdir -p dist
cp app/build/outputs/apk/release/app-release.apk "$OUT"
"$APKSIGNER" verify --print-certs "$OUT" | grep -E 'Signer #1 certificate (DN|SHA-256)'
(cd dist && sha256sum "$(basename "$OUT")" >"$(basename "$OUT").sha256")
echo "$ROOT/$OUT"
