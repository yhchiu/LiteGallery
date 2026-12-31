#!/usr/bin/env bash
# Run only on a disposable, pre-indexed 100k JPEG emulator. Install matching
# Debug and test APKs first. Requires no existing albums or saved searches.
set -euo pipefail
rounds=${1:-5}
[[ $rounds =~ ^[1-9][0-9]?$ && $# -le 1 ]] || { echo "Expected 1 to 99 rounds" >&2; exit 2; }
[[ ${ANDROID_SERIAL:-} == emulator-* && $(adb shell getprop ro.kernel.qemu) == 1 ]] ||
    { echo "Select a disposable Android emulator with ANDROID_SERIAL" >&2; exit 2; }

out=${ALBUM_OUTPUT:-perf-results/phase05-$(date +%Y%m%d-%H%M%S)}
mkdir -p "$(dirname "$out")"
mkdir "$out"
pkg=org.iurl.litegallery
runner="$pkg.test/androidx.test.runner.AndroidJUnitRunner"

measure() {
    local label=$1 mode=$2
    shift 2
    local start
    start=$(adb shell 'date "+%m-%d %H:%M:%S.%3N"' | tr -d '\r')
    adb shell am instrument -w -r -e phase05 100000 -e phaseMode "$mode" "$@" \
        -e class "$pkg.Phase05PerformanceTest#measure" "$runner" >"$out/$label.ins"
    adb logcat -d -T "$start" -s Phase05:I SearchPerf:I FavoritePerf:I ThumbPerf:I >"$out/$label.log"
    if ! grep -q '^OK (1 test)' "$out/$label.ins" ||
        ! grep -q '^INSTRUMENTATION_STATUS_CODE: 0' "$out/$label.ins"; then
        echo "Failed or skipped $label. Inspect $out/$label.ins and discard the overlay." >&2
        exit 1
    fi
    echo "Passed $label"
}

for count in 0 10 100; do
    if (( count )); then measure "seed$count" seed -e ruleCount "$count"; fi
    measure "idle$count-1" idle -e ruleCount "$count"
done
measure populate manual
measure idle-all-1 idle -e ruleCount 100
for ((i=0; i<=rounds; i++)); do
    order=(direct saved small large canceldirect cancelsaved cancellarge)
    if (( i % 2 )); then order=(saved direct large small cancelsaved canceldirect cancellarge); fi
    for mode in "${order[@]}"; do measure "$mode-$i" "$mode"; done
done
measure categories-1 categories
measure release release
measure clear clear
measure cleared idle -e ruleCount 0
