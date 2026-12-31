#!/usr/bin/env bash
# Inspect the packaged manifest and the R8 output, not just Gradle's DSL.
set -euo pipefail
tools=${BUILD_TOOLS:-${ANDROID_HOME:?}/build-tools/36.0.0}
output=${1:-app/build/outputs}
for edition in core plus; do
  for type in benchmark release; do
    variant="$edition${type^}"
    suffix=
    [[ $type != release ]] || suffix=-unsigned
    apk="$output/apk/$edition/$type/app-$edition-$type$suffix.apk"
    test -s "$output/mapping/$variant/mapping.txt"
    metadata=$("$tools/aapt" dump badging "$apk")
    if grep -q '^application-debuggable' <<<"$metadata"; then
      echo "$variant is debuggable" >&2
      exit 1
    fi
    manifest=$("$tools/aapt" dump xmltree "$apk" AndroidManifest.xml)
    if [[ $type == benchmark ]]; then
      "$tools/apksigner" verify "$apk"
      grep -A2 'E: profileable' <<<"$manifest" | grep -q 'android:shell.*0xffffffff'
    elif grep -q 'E: profileable' <<<"$manifest"; then
      echo "$variant unexpectedly exposes profiling" >&2
      exit 1
    fi
    permissions=$("$tools/aapt" dump permissions "$apk")
    if [[ $edition == core ]]; then
      if grep -Eq 'android.permission.(INTERNET|ACCESS_NETWORK_STATE)' <<<"$permissions"; then
        echo "$variant has network permissions" >&2
        exit 1
      fi
    else
      grep -Fq 'android.permission.INTERNET' <<<"$permissions"
    fi
    python3 - "$apk" "$type" <<'PYTHON'
import sys
import zipfile

with zipfile.ZipFile(sys.argv[1]) as apk:
    dex = [apk.read(name) for name in apk.namelist() if name.endswith(".dex")]
    for label in (b"GalleryIndex", b"GalleryBatch", b"GalleryThumbnail", b"gallery.trace"):
        if not dex or any(label in code for code in dex) != (sys.argv[2] == "benchmark"):
            raise SystemExit(f"Unexpected performance marker configuration in {sys.argv[1]}")
PYTHON
    echo "Verified $variant"
  done
done
