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
    MANIFEST_TREE="$manifest" python3 - "$apk" "$type" "$output/mapping/$variant/mapping.txt" "$repo/app/src" "$edition" <<'PYTHON'
import os
import pathlib
import re
import sys
import xml.etree.ElementTree as ET
import zipfile

apk_path, build_type, mapping_path, src_root, edition = sys.argv[1:6]
app_pkg = "org.iurl.litegallery"
res_roots = [pathlib.Path(src_root) / "main" / "res", pathlib.Path(src_root) / edition / "res"]

xml_fragments = set()
layout_views = set()
for res_dir in res_roots:
    if not res_dir.is_dir():
        continue
    for xml_file in sorted(res_dir.glob("xml*/*.xml")):
        root = ET.parse(xml_file).getroot()
        for elem in root.iter():
            for attr, value in elem.attrib.items():
                if (attr == "fragment" or attr.endswith("}fragment")) and value.strip():
                    xml_fragments.add(value.strip())
    for layout_file in sorted(res_dir.glob("layout*/*.xml")):
        root = ET.parse(layout_file).getroot()
        for elem in root.iter():
            tag = elem.tag.rsplit("}", 1)[-1]
            if tag.startswith(f"{app_pkg}."):
                layout_views.add(tag)
            view_cls = elem.attrib.get("class", "").strip()
            if view_cls.startswith(f"{app_pkg}."):
                layout_views.add(view_cls)

manifest_components = set()
component_tags = {"application", "activity", "activity-alias", "service", "receiver", "provider"}
current_indent = None
for line in os.environ["MANIFEST_TREE"].splitlines():
    stripped = line.lstrip(" ")
    indent = len(line) - len(stripped)
    if stripped.startswith("E: "):
        tag = stripped[3:].split(" ", 1)[0]
        current_indent = indent if tag in component_tags else None
    elif current_indent is not None:
        if indent <= current_indent:
            current_indent = None
        elif indent == current_indent + 2 and stripped.startswith("A: android:name"):
            match = re.search(r'="([^"]+)"', stripped)
            if match:
                name = match.group(1)
                if name.startswith("."):
                    name = f"{app_pkg}{name}"
                if name.startswith(f"{app_pkg}."):
                    manifest_components.add(name)

if not xml_fragments:
    raise SystemExit(f"No android:fragment declarations found for {edition}")
if not layout_views:
    raise SystemExit(f"No custom views found in layouts for {edition}")
if not manifest_components:
    raise SystemExit(f"No app components found in AndroidManifest.xml for {apk_path}")

required_classes = xml_fragments | layout_views | manifest_components

renamed = {}
with open(mapping_path, encoding="utf-8") as fh:
    for line in fh:
        if not line or line[0].isspace() or line.startswith("#") or " -> " not in line:
            continue
        original, mapped = line.strip().split(" -> ", 1)
        mapped = mapped.rstrip(":")
        if original in required_classes:
            renamed[original] = mapped

with zipfile.ZipFile(apk_path) as apk:
    dex = [apk.read(name) for name in apk.namelist() if name.endswith(".dex")]
    for label in (b"GalleryIndex", b"GalleryBatch", b"GalleryThumbnail", b"gallery.trace"):
        if not dex or any(label in code for code in dex) != (build_type == "benchmark"):
            raise SystemExit(f"Unexpected performance marker configuration in {apk_path}")
    for cls in sorted(required_classes):
        if cls in renamed and renamed[cls] != cls:
            raise SystemExit(f"R8 renamed referenced class {cls} to {renamed[cls]} in {mapping_path}")
        descriptor = f"L{cls.replace('.', '/')};".encode("utf-8")
        if not dex or not any(descriptor in code for code in dex):
            raise SystemExit(f"Missing referenced class {cls} in {apk_path}")
PYTHON
    echo "Verified $variant"
  done
done
