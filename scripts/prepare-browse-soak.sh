#!/usr/bin/env bash
# Add two equally large albums and three silent videos to a disposable Android emulator.
# Run scripts/perf-bench.sh seed and populate LiteGalleryBench first. See docs/p0-browsing.md.
set -euo pipefail
count=${1:-100000}
seeds=${SEED_DIR:-$(dirname "$0")/../perf-results/seeds}
pictures=/storage/emulated/0/Pictures
videos=/storage/emulated/0/Movies/LiteVideoP0

if [[ ! "$count" =~ ^[1-9][0-9]{3,5}$ || $# -gt 1 ]]; then
    echo 'Expected the number of images per album (1000–999999)' >&2
    exit 2
fi
for cmd in adb ffmpeg python3; do command -v "$cmd" >/dev/null; done
if [[ "$(adb shell getprop ro.kernel.qemu)" != 1 ]]; then
    echo 'Use a disposable emulator' >&2
    exit 1
fi
for folder in "$pictures/LiteCrossB" "$pictures/LiteCrossC" "$videos"; do
    adb shell "test ! -e $folder" || { echo "Refusing to overwrite $folder" >&2; exit 1; }
done

verify_count() {
    local found
    found=$(adb shell "content query --uri content://media/external/$1/media --projection _id --where \"_data LIKE '$2/%'\" | grep -c '^Row:'" || true)
    echo "$2 indexed $found / $3"
    [[ "$found" == "$3" ]]
}

verify_count images "$pictures/LiteGalleryBench" "$count"
free=$(adb shell df -k /sdcard | awk 'NR==2 {print $4}')
python3 - "$seeds" "$count" "$free" <<'PY'
import io, pathlib, subprocess, sys, tarfile, tempfile

seeds = [p.read_bytes() for p in sorted(pathlib.Path(sys.argv[1]).glob("seed_*.jpg"))]
count, free = map(int, sys.argv[2:])
if not seeds:
    sys.exit("Run scripts/perf-bench.sh seed first")
blocks = [(len(image) + 4095) // 4096 for image in seeds]
needed = sum(blocks[i % len(blocks)] for i in range(count, count * 3)) * 4
if free < needed + 2 * 1024 * 1024:
    sys.exit("Insufficient emulator space for the extra albums and 2 GiB of headroom")

# Use bounded files. Large stdin streams can stall in adb shell even with -T.
def shell(*args):
    return subprocess.check_output(["adb", "shell", *args], text=True).strip()

remote = shell("mktemp", "/data/local/tmp/lg-browse.XXXXXXXX")
try:
    with tempfile.NamedTemporaryFile(suffix=".tar") as batch:
        for index, name in enumerate(("LiteCrossB", "LiteCrossC"), 1):
            folder = "/storage/emulated/0/Pictures/" + name
            shell("mkdir", folder)
            i, end = count * index, count * (index + 1)
            while i < end:
                with tarfile.open(batch.name, mode="w") as archive:
                    while i < end and archive.offset < 128 * 1024 * 1024:
                        data = seeds[i % len(seeds)]
                        entry = tarfile.TarInfo(f"IMG_{i:06d}.jpg")
                        entry.size = len(data)
                        entry.mtime = 1789012345 - i * 60
                        archive.addfile(entry, io.BytesIO(data))
                        i += 1
                subprocess.run(["adb", "push", "-Z", batch.name, remote], check=True)
                shell("tar", "-xf", remote, "-C", folder)
                print(f"{name} created {i - count * index} / {count}", flush=True)
finally:
    shell("rm", "-f", remote)
PY

tmp=$(mktemp -d)
trap 'rm -f "$tmp/clip.mp4"; rmdir "$tmp"' EXIT
adb shell mkdir "$videos"
for index in 1 2 3; do
    ffmpeg -v error -f lavfi -i testsrc2=size=1280x720:rate=24 -t 12 -an \
        -vf "hue=h=$((index * 90))" -c:v libx264 -threads 2 -preset veryfast -pix_fmt yuv420p \
        -g 24 -movflags +faststart -y "$tmp/clip.mp4"
    adb push "$tmp/clip.mp4" "$videos/clip$index.mp4"
done
for name in LiteCrossB LiteCrossC; do
    adb shell content call --uri content://media --method scan_file --arg "$pictures/$name"
    verify_count images "$pictures/$name" "$count"
done
adb shell content call --uri content://media --method scan_file --arg "$videos"
verify_count video "$videos" 3
