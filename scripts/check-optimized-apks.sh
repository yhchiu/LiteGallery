#!/usr/bin/env bash
# Inspect the packaged manifest and the R8 output, not just Gradle's DSL.
set -euo pipefail
tools=${BUILD_TOOLS:-${ANDROID_HOME:?}/build-tools/36.0.0}
output=${1:-app/build/outputs}
repo=$(cd "$(dirname "$0")/.." && pwd)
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
    python3 - "$apk" "$type" "$output/mapping/$variant/mapping.txt" "$repo/app/src/main/res/xml" <<'PYTHON'
import pathlib
import sys
import xml.etree.ElementTree as ET
import zipfile

apk_path, build_type, mapping_path, xml_dir = sys.argv[1:5]

xml_fragments = set()
for xml_file in sorted(pathlib.Path(xml_dir).glob("*.xml")):
    root = ET.parse(xml_file).getroot()
    for elem in root.iter():
        for attr, value in elem.attrib.items():
            if (attr == "fragment" or attr.endswith("}fragment")) and value.strip():
                xml_fragments.add(value.strip())
if not xml_fragments:
    raise SystemExit(f"No android:fragment declarations found under {xml_dir}")

renamed = {}
with open(mapping_path, encoding="utf-8") as fh:
    for line in fh:
        if not line or line[0].isspace() or line.startswith("#") or " -> " not in line:
            continue
        original, mapped = line.strip().split(" -> ", 1)
        mapped = mapped.rstrip(":")
        if original in xml_fragments:
            renamed[original] = mapped

with zipfile.ZipFile(apk_path) as apk:
    dex = [apk.read(name) for name in apk.namelist() if name.endswith(".dex")]
    for label in (b"GalleryIndex", b"GalleryBatch", b"GalleryThumbnail", b"gallery.trace"):
        if not dex or any(label in code for code in dex) != (build_type == "benchmark"):
            raise SystemExit(f"Unexpected performance marker configuration in {apk_path}")
    for cls in sorted(xml_fragments):
        if cls in renamed and renamed[cls] != cls:
            raise SystemExit(f"R8 renamed XML-referenced fragment {cls} to {renamed[cls]} in {mapping_path}")
        descriptor = f"L{cls.replace('.', '/')};".encode("utf-8")
        if not dex or not any(descriptor in code for code in dex):
            raise SystemExit(f"Missing XML-referenced fragment {cls} in {apk_path}")
PYTHON
    echo "Verified $variant"
  done
done
