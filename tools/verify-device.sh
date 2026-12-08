#!/bin/bash
#
# Installs the debug app + tests, runs DeviceTest on the connected device
# or emulator, pulls the rasters and printer streams it produced, re-encodes
# each raster with a host build of native/foo2hbpl1.c, and requires
# identical printer streams (ignoring DATE/TIME comments and the host name).
#
#   ADB=~/Android/Sdk/platform-tools/adb tools/verify-device.sh
#
set -euo pipefail
ADB=${ADB:-adb}
PKG=io.github.sleroy.hbpl1print
ROOT=$(cd "$(dirname "$0")/.." && pwd)
W=$(mktemp -d); trap 'rm -rf "$W"' EXIT

(cd "$ROOT" && ./gradlew -q installDebug installDebugAndroidTest)
"$ADB" shell am instrument -w -e class "$PKG.DeviceTest" \
    "$PKG.test/androidx.test.runner.AndroidJUnitRunner" | tee "$W/instr.log" | tail -3
grep -q '^OK (' "$W/instr.log" || { echo "DeviceTest failed"; exit 1; }

cc -std=gnu17 -O2 -o "$W/foo2hbpl1" "$ROOT/native/foo2hbpl1.c"
norm() { LC_ALL=C sed -e '/^@PJL COMMENT DATE=/d' -e '/^@PJL COMMENT TIME=/d' \
    -e 's/@CNAM=[^"]*"/@CNAM=host"/' "$1"; }

fail=0
for base in portrait:pam mono2:pgm; do
    name=${base%%:*}; ext=${base##*:}
    for f in "$name.$ext" "$name.hbpl"; do
	"$ADB" exec-out run-as "$PKG" cat "files/verify/$f" >"$W/$f"
	[ -s "$W/$f" ] || { echo "missing $f on device: run connectedDebugAndroidTest first"; exit 2; }
    done
    "$W/foo2hbpl1" -m 1 -J "device test" -U android <"$W/$name.$ext" >"$W/$name.host"
    if cmp -s <(norm "$W/$name.hbpl") <(norm "$W/$name.host"); then
	echo "PASS $name: device stream == host stream ($(stat -c %s "$W/$name.hbpl") bytes)"
    else
	echo "FAIL $name: device and host streams differ"; fail=1
    fi
done
exit $fail
