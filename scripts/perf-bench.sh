#!/usr/bin/env bash
#
# LiteGallery large-library benchmark (device + adb).
#
# Fills the device with a large synthetic photo library (50,000 images by
# default), then measures the numbers the "smooth at 50k photos" goal cares
# about, so two builds (e.g. a baseline build and a fix) can be compared
# on the same phone with the same data.
#
# Subcommands
#   seed      Make the seed JPEGs on this computer (ImageMagick or Pillow)
#   push      Copy the seeds to the device as COUNT files in one album
#   run       Measure the installed build and write a results file
#   compare   Print two results files side by side with the change in %
#   clean     Delete the benchmark album from the device
#
# Usage
#   scripts/perf-bench.sh seed    [--seeds N] [--size WxH]
#   scripts/perf-bench.sh push    [--count N]
#   scripts/perf-bench.sh run     --label NAME [--runs N] [--flings N]
#                                 [--thumb-tap X,Y] [--no-prompt]
#   scripts/perf-bench.sh compare RESULTS_A RESULTS_B
#   scripts/perf-bench.sh clean
#
# Options
#   --seeds N        Distinct seed images (default: 200)
#   --size WxH       Seed image size (default: 1280x960). Real camera photos
#                    are larger; the default keeps 50k files at a few GB.
#                    Use 4000x3000 for a heavier decode test if storage allows.
#   --count N        Images in the benchmark album (default: 50000)
#   --label NAME     Name of this measurement, e.g. baseline or fix-3
#   --runs N         Repetitions for start-up and viewer timings (default: 5)
#   --flings N       Fast swipes per direction in the scroll test (default: 30)
#   --thumb-tap X,Y  Screen point tapped to open the viewer (default: centre)
#   --no-prompt      Never wait for Enter; needs a root shell to open the folder
#   -h, --help       Show this help
#
# What "run" measures
#   cold_start_ms        am start -W TotalTime of MainActivity after force-stop
#   folder_open_ms       ActivityTaskManager "Displayed" time of the folder screen
#   scroll_*             dumpsys gfxinfo after COUNT-image folder fling test
#   viewer_open_ms       "Displayed" time of the viewer, tapped from the grid
#   viewer_fully_drawn_ms "Fully drawn" time of the viewer (first photo decoded)
#   pss_kb               dumpsys meminfo TOTAL PSS after the scroll test
#
# The folder screen is not exported. With a root shell (userdebug/emulator
# "Google APIs" image) the script opens it directly; on a normal phone it asks
# you to open the benchmark album by hand and press Enter.
#
# Requirements: adb on PATH, the app installed (any build type), storage
# permission granted (the script grants it). Set ANDROID_SERIAL when several
# devices are connected. Results go to perf-results/ (ignored by git).

set -euo pipefail

PKG="org.iurl.litegallery"
ALBUM="LiteGalleryBench"
DEVICE_DIR="/sdcard/Pictures/$ALBUM"
DEVICE_PATH="/storage/emulated/0/Pictures/$ALBUM"
DEVICE_TMP="/data/local/tmp/litegallery_bench"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
SEED_DIR="$REPO_ROOT/perf-results/seeds"
RESULTS_DIR="$REPO_ROOT/perf-results"

SEEDS=200
SIZE="1280x960"
COUNT=50000
LABEL=""
RUNS=5
FLINGS=30
THUMB_TAP=""
PROMPT=1

usage() { sed -n '2,/^$/p' "$0" | sed 's/^# \{0,1\}//'; exit "${1:-0}"; }
log()  { printf '\033[1;34m==>\033[0m %s\n' "$*"; }
warn() { printf '\033[1;33mWARN:\033[0m %s\n' "$*" >&2; }
die()  { printf '\033[1;31mERROR:\033[0m %s\n' "$*" >&2; exit 1; }
dsh()  { adb shell "$@" | tr -d '\r'; }

[[ $# -ge 1 ]] || usage 1
CMD="$1"; shift
case "$CMD" in -h|--help) usage 0 ;; esac

POSITIONAL=()
while [[ $# -gt 0 ]]; do
  case "$1" in
    --seeds) SEEDS="$2"; shift ;;
    --size) SIZE="$2"; shift ;;
    --count) COUNT="$2"; shift ;;
    --label) LABEL="$2"; shift ;;
    --runs) RUNS="$2"; shift ;;
    --flings) FLINGS="$2"; shift ;;
    --thumb-tap) THUMB_TAP="$2"; shift ;;
    --no-prompt) PROMPT=0 ;;
    -h|--help) usage 0 ;;
    -*) echo "Unknown option: $1" >&2; usage 1 ;;
    *) POSITIONAL+=("$1") ;;
  esac
  shift
done

need_device() {
  command -v adb >/dev/null || die "adb not found. Install Android SDK platform-tools and add it to PATH."
  adb get-state >/dev/null 2>&1 || die "No device connected (see 'adb devices'; set ANDROID_SERIAL if several)."
}

median() { sort -n | awk '{a[NR]=$1} END {if (NR==0) print "NA"; else if (NR%2) print a[(NR+1)/2]; else print int((a[NR/2]+a[NR/2+1])/2)}'; }

# "+1s234ms" / "+567ms" -> milliseconds
displayed_ms() { sed -E 's/.*\+(([0-9]+)s)?([0-9]+)ms.*/\2 \3/' | awk '{print ($1==""?0:$1)*1000 + $2}'; }

# --------------------------------------------------------------- seed ----

cmd_seed() {
  mkdir -p "$SEED_DIR"
  rm -f "$SEED_DIR"/seed_*.jpg
  log "Making $SEEDS seed images of $SIZE in $SEED_DIR"
  local gen=""
  if command -v magick >/dev/null; then gen="magick"
  elif command -v convert >/dev/null; then gen="convert"
  elif python3 -c "import PIL" 2>/dev/null; then gen="pillow"
  else die "Needs ImageMagick (magick/convert) or Python Pillow (pip install pillow)."
  fi
  if [[ "$gen" == "pillow" ]]; then
    python3 - "$SEED_DIR" "$SEEDS" "$SIZE" <<'PY'
import random, sys
from PIL import Image, ImageDraw
out, n, size = sys.argv[1], int(sys.argv[2]), sys.argv[3]
w, h = (int(v) for v in size.split("x"))
rnd = random.Random(42)
for i in range(n):
    a = [rnd.randrange(256) for _ in range(3)]
    b = [rnd.randrange(256) for _ in range(3)]
    img = Image.new("RGB", (w, h))
    px = ImageDraw.Draw(img)
    for y in range(h):
        t = y / max(1, h - 1)
        px.line([(0, y), (w, y)], fill=tuple(int(a[c] + (b[c] - a[c]) * t) for c in range(3)))
    for _ in range(12):
        x0, y0 = rnd.randrange(w), rnd.randrange(h)
        px.rectangle([x0, y0, x0 + rnd.randrange(w // 3), y0 + rnd.randrange(h // 3)],
                     fill=tuple(rnd.randrange(256) for _ in range(3)))
    img.save(f"{out}/seed_{i:04d}.jpg", quality=85)
PY
  else
    local i a b
    for ((i = 0; i < SEEDS; i++)); do
      a=$(printf '#%06x' $(( (i * 2654435761) & 0xFFFFFF )))
      b=$(printf '#%06x' $(( (i * 40503 + 12345) & 0xFFFFFF )))
      "$gen" -size "$SIZE" "gradient:$a-$b" \
        -fill "$b" -draw "rectangle $((i % 7 * 50)),$((i % 5 * 60)) $((i % 7 * 50 + 300)),$((i % 5 * 60 + 200))" \
        -quality 85 "$SEED_DIR/$(printf 'seed_%04d.jpg' "$i")"
    done
  fi
  log "Done: $(find "$SEED_DIR" -name 'seed_*.jpg' | wc -l) seeds, $(du -sh "$SEED_DIR" | cut -f1)"
}

# --------------------------------------------------------------- push ----

cmd_push() {
  need_device
  local seeds
  seeds=$(find "$SEED_DIR" -name 'seed_*.jpg' 2>/dev/null | wc -l)
  (( seeds > 0 )) || die "No seeds in $SEED_DIR. Run '$0 seed' first."

  local seed_kb free_kb need_kb
  seed_kb=$(du -sk "$SEED_DIR" | cut -f1)
  need_kb=$(( seed_kb * COUNT / seeds ))
  free_kb=$(dsh df -k /sdcard | awk 'NR==2 {print $4}')
  log "Album needs about $((need_kb / 1024)) MB; device has $((free_kb / 1024)) MB free"
  (( free_kb > need_kb + 1024 * 1024 )) || die "Not enough free space (keep at least 1 GB spare). Lower --count or --size."

  log "Pushing $seeds seeds"
  dsh rm -rf "$DEVICE_TMP" "$DEVICE_DIR" >/dev/null
  dsh mkdir -p "$DEVICE_TMP" "$DEVICE_DIR"
  adb push "$SEED_DIR"/. "$DEVICE_TMP/" >/dev/null

  # Copy on the device: no 50k-file transfer, and each file gets its own date
  # (one minute apart, newest first) so "sort by date" has real work to do.
  log "Making $COUNT images in $DEVICE_DIR on the device (takes a few minutes)"
  cat > "$RESULTS_DIR/.fill.sh" <<EOF
cd $DEVICE_TMP || exit 1
set -- seed_*.jpg
seeds=\$#
now=\$(date +%s)
stamp=1
touch -d "@\$now" probe 2>/dev/null || { stamp=0; echo "  touch -d @time unsupported: files keep their copy time"; }
rm -f probe
i=0
while [ \$i -lt $COUNT ]; do
  n=\$(( i % seeds + 1 ))
  eval "src=\\\${\$n}"
  f=\$(printf '$DEVICE_DIR/IMG_%06d.jpg' \$i)
  cp "\$src" "\$f" || exit 1
  [ \$stamp -eq 1 ] && touch -d "@\$(( now - i * 60 ))" "\$f"
  i=\$(( i + 1 ))
  [ \$(( i % 5000 )) -eq 0 ] && echo "  \$i / $COUNT"
done
exit 0
EOF
  adb push "$RESULTS_DIR/.fill.sh" "$DEVICE_TMP/fill.sh" >/dev/null
  rm -f "$RESULTS_DIR/.fill.sh"
  adb shell sh "$DEVICE_TMP/fill.sh" | tr -d '\r'

  # Android 11+ indexes files written through /sdcard when they are closed.
  log "Waiting for MediaStore to index the album"
  local indexed=0 tries=0
  while (( tries < 30 )); do
    indexed=$(dsh content query --uri content://media/external/images/media --projection _id \
      --where "_data LIKE '$DEVICE_PATH/%'" | grep -c '^Row:' || true)
    (( indexed >= COUNT )) && break
    sleep 10; tries=$((tries + 1))
    echo "  indexed $indexed / $COUNT"
  done
  if (( indexed < COUNT )); then
    warn "MediaStore knows $indexed of $COUNT images. Reboot the phone (MediaStore rescans"
    warn "storage on boot), then open LiteGallery once so it refreshes its index."
  else
    log "MediaStore has all $COUNT images"
  fi
}

# ---------------------------------------------------------------- run ----

grant_permissions() {
  local sdk="$1"
  if (( sdk >= 33 )); then
    dsh pm grant "$PKG" android.permission.READ_MEDIA_IMAGES >/dev/null 2>&1 || true
    dsh pm grant "$PKG" android.permission.READ_MEDIA_VIDEO >/dev/null 2>&1 || true
  else
    dsh pm grant "$PKG" android.permission.READ_EXTERNAL_STORAGE >/dev/null 2>&1 || true
  fi
}

has_root() {
  [[ "$(dsh id -u)" == "0" ]] && return 0
  adb root >/dev/null 2>&1 || return 1
  adb wait-for-device; sleep 1
  [[ "$(dsh id -u)" == "0" ]]
}

screen_size() {
  local s
  s=$(dsh wm size | awk -F': ' '/Override size/ {print $2}')
  [[ -n "$s" ]] || s=$(dsh wm size | awk -F': ' '/Physical size/ {print $2}')
  echo "$s"
}

open_folder() {
  # Leaves the folder screen in front and prints its "Displayed" time (or NA).
  local root="$1" line
  adb logcat -c
  if [[ "$root" == 1 ]]; then
    dsh am start -W -n "$PKG/.FolderViewActivity" \
      --es extra_folder_path "'$DEVICE_PATH'" --es extra_folder_name "$ALBUM" >/dev/null
  else
    read -r -p "    Open the '$ALBUM' album on the phone, wait for thumbnails, then press Enter " </dev/tty
  fi
  sleep 3
  line=$(adb logcat -d -s ActivityTaskManager:I ActivityManager:I | tr -d '\r' \
    | grep "Displayed $PKG/.FolderViewActivity" | tail -1 || true)
  if [[ -n "$line" ]]; then displayed_ms <<< "$line"; else echo NA; fi
}

cmd_run() {
  need_device
  [[ -n "$LABEL" ]] || die "--label is required (e.g. --label baseline)"
  dsh pm path "$PKG" | grep -q package: || die "$PKG is not installed."
  mkdir -p "$RESULTS_DIR"

  local sdk size w h root=0
  sdk=$(dsh getprop ro.build.version.sdk)
  grant_permissions "$sdk"
  size=$(screen_size); w=${size%x*}; h=${size#*x}
  has_root && root=1
  (( root == 1 || PROMPT == 1 )) || die "No root shell: drop --no-prompt and open the album by hand."
  local version
  version=$(dsh dumpsys package "$PKG" | awk -F= '/versionName/ {print $2; exit}')
  local out
  out="$RESULTS_DIR/$LABEL-$(date +%Y%m%d-%H%M%S).tsv"
  log "Measuring $PKG $version on $(dsh getprop ro.product.model) (API $sdk, ${w}x${h}, root=$root)"

  {
    printf 'label\t%s\n' "$LABEL"
    printf 'app_version\t%s\n' "$version"
    printf 'device\t%s\n' "$(dsh getprop ro.product.model)"
    printf 'api\t%s\n' "$sdk"
    printf 'album_images\t%s\n' "$(dsh ls "$DEVICE_DIR" | grep -c '\.jpg$' || true)"
  } > "$out"

  # 1. Cold start
  log "Cold start x$RUNS"
  local i t samples=()
  for ((i = 0; i < RUNS; i++)); do
    dsh am force-stop "$PKG"; sleep 1
    t=$(dsh am start -W -n "$PKG/.MainActivity" | awk -F': ' '/TotalTime/ {print $2}')
    [[ -n "$t" ]] && samples+=("$t")
    sleep 2
  done
  printf 'cold_start_ms\t%s\n' "$(printf '%s\n' "${samples[@]}" | median)" >> "$out"

  # 2. Folder open (first one after a fresh start: index already warm, folder not)
  log "Opening the $ALBUM folder"
  dsh am force-stop "$PKG"; sleep 1
  dsh am start -W -n "$PKG/.MainActivity" >/dev/null; sleep 3
  printf 'folder_open_ms\t%s\n' "$(open_folder "$root")" >> "$out"
  sleep 2

  # 3. Scroll test: fast flings down, then back up
  log "Scroll test: $FLINGS flings down and $FLINGS up"
  local x=$((w / 2)) y1=$((h * 3 / 4)) y2=$((h / 4))
  dsh dumpsys gfxinfo "$PKG" reset >/dev/null
  for ((i = 0; i < FLINGS; i++)); do dsh input swipe "$x" "$y1" "$x" "$y2" 60; sleep 0.3; done
  for ((i = 0; i < FLINGS; i++)); do dsh input swipe "$x" "$y2" "$x" "$y1" 60; sleep 0.3; done
  sleep 1
  # "Janky frames (legacy)" follows "Janky frames" on newer Android: keep the first of each.
  dsh dumpsys gfxinfo "$PKG" | awk -F': ' '
    /^[ \t]*Total frames rendered/ {print "scroll_frames\t" $2}
    /^[ \t]*Janky frames/          {split($2, a, " "); gsub(/[()%]/, "", a[2]); print "scroll_janky_frames\t" a[1]; print "scroll_janky_pct\t" a[2]}
    /^[ \t]*50th percentile/       {sub(/ms/, "", $2); print "scroll_p50_ms\t" $2}
    /^[ \t]*90th percentile/       {sub(/ms/, "", $2); print "scroll_p90_ms\t" $2}
    /^[ \t]*95th percentile/       {sub(/ms/, "", $2); print "scroll_p95_ms\t" $2}
    /^[ \t]*99th percentile/       {sub(/ms/, "", $2); print "scroll_p99_ms\t" $2}
  ' | awk -F'\t' '!seen[$1]++' >> "$out"

  # 4. Memory after scrolling
  local pss
  pss=$(dsh dumpsys meminfo "$PKG" | awk '/TOTAL PSS:/ {print $3; exit} /^ *TOTAL / {print $2; exit}')
  printf 'pss_kb\t%s\n' "${pss:-NA}" >> "$out"

  # 5. Viewer open from the grid
  local tx=$((w / 2)) ty=$((h / 2))
  if [[ -n "$THUMB_TAP" ]]; then tx=${THUMB_TAP%,*}; ty=${THUMB_TAP#*,}; fi
  log "Viewer open x$RUNS (tap at $tx,$ty)"
  samples=()
  local fully_drawn_samples=()
  local log_dump line drawn_line
  for ((i = 0; i < RUNS; i++)); do
    adb logcat -c
    dsh input tap "$tx" "$ty"; sleep 3
    log_dump=$(adb logcat -d -s ActivityTaskManager:I ActivityManager:I | tr -d '\r')
    line=$(grep "Displayed $PKG/.MediaViewerActivity" <<< "$log_dump" | tail -1 || true)
    [[ -n "$line" ]] && samples+=("$(displayed_ms <<< "$line")")
    drawn_line=$(grep "Fully drawn $PKG/.MediaViewerActivity" <<< "$log_dump" | tail -1 || true)
    [[ -n "$drawn_line" ]] && fully_drawn_samples+=("$(displayed_ms <<< "$drawn_line")")
    dsh input keyevent BACK; sleep 2
  done
  if (( ${#samples[@]} > 0 )); then
    printf 'viewer_open_ms\t%s\n' "$(printf '%s\n' "${samples[@]}" | median)" >> "$out"
  else
    warn "The tap did not open the viewer; pass --thumb-tap X,Y on a thumbnail."
    printf 'viewer_open_ms\tNA\n' >> "$out"
  fi
  if (( ${#fully_drawn_samples[@]} > 0 )); then
    printf 'viewer_fully_drawn_ms\t%s\n' "$(printf '%s\n' "${fully_drawn_samples[@]}" | median)" >> "$out"
  else
    printf 'viewer_fully_drawn_ms\tNA\n' >> "$out"
  fi

  log "Results: $out"
  column -t -s $'\t' "$out" 2>/dev/null || cat "$out"
}

# ------------------------------------------------------------ compare ----

cmd_compare() {
  [[ ${#POSITIONAL[@]} -eq 2 ]] || die "Usage: $0 compare RESULTS_A RESULTS_B"
  awk -F'\t' '
    NR == FNR { a[$1] = $2; order[++n] = $1; next }
    { b[$1] = $2; if (!($1 in a)) order[++n] = $1 }
    END {
      printf "%-22s %14s %14s %9s\n", "metric", "A", "B", "change"
      for (i = 1; i <= n; i++) {
        k = order[i]; va = a[k]; vb = b[k]; ch = ""
        if (va ~ /^[0-9.]+$/ && vb ~ /^[0-9.]+$/ && va + 0 != 0) ch = sprintf("%+.1f%%", (vb - va) * 100 / va)
        printf "%-22s %14s %14s %9s\n", k, va, vb, ch
      }
    }' "${POSITIONAL[0]}" "${POSITIONAL[1]}"
}

# -------------------------------------------------------------- clean ----

cmd_clean() {
  need_device
  log "Deleting $DEVICE_DIR and $DEVICE_TMP"
  dsh rm -rf "$DEVICE_DIR" "$DEVICE_TMP"
  dsh content delete --uri content://media/external/images/media \
    --where "_data LIKE '$DEVICE_PATH/%'" >/dev/null 2>&1 || true
}

case "$CMD" in
  seed) cmd_seed ;;
  push) mkdir -p "$RESULTS_DIR"; cmd_push ;;
  run) cmd_run ;;
  compare) cmd_compare ;;
  clean) cmd_clean ;;
  *) echo "Unknown subcommand: $CMD" >&2; usage 1 ;;
esac
