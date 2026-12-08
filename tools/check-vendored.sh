#!/bin/bash
# Fails if native/foo2hbpl1.c differs from the reviewed upstream version.
set -euo pipefail
EXPECTED=50123e68f16e55d0273b28f96fdc2b776e93d659c762b36939075062f2ab1a6b
cd "$(dirname "$0")/.."
actual=$(sha256sum native/foo2hbpl1.c | cut -d' ' -f1)
if [ "$actual" != "$EXPECTED" ]; then
    echo "native/foo2hbpl1.c changed (sha256 $actual)." >&2
    echo "Fix it upstream in sleroy/foo2zjs, re-vendor, update native/UPSTREAM and this hash." >&2
    exit 1
fi
echo "native/foo2hbpl1.c matches upstream (sha256 $EXPECTED)"
