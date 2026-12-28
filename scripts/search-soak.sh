#!/usr/bin/env bash
# Usage: scripts/search-soak.sh search|browse [seconds [images [sampleSeconds]]]
# Requires paired debug/test APKs, full image/video grants, default date-descending grid
# and the indexed LiteGalleryBench fixture. Uses ANDROID_SERIAL if set. Does not
# clear app data, logcat, or media. Run on a dedicated test device.
set -euo pipefail

mode=${1:-search}
duration=${2:-1800}
images=${3:-100000}
interval=${4:-300}
pkg=org.iurl.litegallery

if [[ "$mode" != search && "$mode" != browse ]]; then
    echo "Choose search or browse" >&2
    exit 2
fi
for number in "$duration" "$images" "$interval"; do
    if ! [[ "$number" =~ ^[1-9][0-9]{0,6}$ ]]; then
        echo "Use positive decimal integers" >&2
        exit 2
    fi
done
if (( images < 1000 || duration > 86400 || $# > 4 )); then
    echo "Expected 1,000 or more images and up to 86,400 seconds" >&2
    exit 2
fi

out=${SOAK_OUTPUT:-perf-results/soak-$mode-$(date +%Y%m%d-%H%M%S)}
mkdir -p "$(dirname "$out")"
mkdir "$out"
echo "Writing $out"
adb get-state >/dev/null
{
    echo "mode=$mode seconds=$duration images=$images sampleSeconds=$interval"
    adb shell 'head -1 /proc/meminfo; getprop ro.build.version.sdk; getprop dalvik.vm.heapgrowthlimit'
} >"$out/environment.txt"

# Capture only test counters. Do not poll dumpsys meminfo during the timed loop.
adb logcat -v raw -T 1 -s SoakPerf:I >"$out/samples.txt" &
logger_pid=$!
stop_capture() {
    kill "$logger_pid" 2>/dev/null || true
    wait "$logger_pid" 2>/dev/null || true
}
trap stop_capture EXIT
adb shell am instrument -w -e searchImages "$images" -e soakSeconds "$duration" \
    -e sampleSeconds "$interval" -e soakMode "$mode" -e class "$pkg.SearchSoakTest#repeatInOneProcess" \
    "$pkg.test/androidx.test.runner.AndroidJUnitRunner" | tee "$out/test.txt"
grep -q 'OK (1 test)' "$out/test.txt"
sleep 1
stop_capture
trap - EXIT
awk -v seconds="$duration" '
    BEGIN { OFS=","; print "stage,elapsedMs,cycles,early,pid,pssKiB,heapKiB,nativeKiB,maxHeapKiB,gc,liveClosed" }
    /^stage=/ {
        for (i=1; i<=NF; i++) { split($i, pair, "="); v[pair[1]]=pair[2] }
        if (v["stage"] == "start") { active=1; pid=v["pid"]; starts++ }
        if (!active) next
        if (v["pid"] != pid) invalid=1
        if (v["stage"] == "end" && v["elapsedMs"] >= seconds*1000) complete=1
        if (v["stage"] == "idle") idle=1
        if (v["stage"] == "afterGc") done=1
        print v["stage"],v["elapsedMs"],v["cycles"],v["early"],v["pid"],v["pssKiB"],v["heapKiB"],v["nativeKiB"],v["maxHeapKiB"],v["gc"],v["liveClosed"]
    }
    END { if (starts != 1 || invalid || !complete || !idle || !done) exit 1 }
' "$out/samples.txt" >"$out/metrics.csv"
cat "$out/metrics.csv"
