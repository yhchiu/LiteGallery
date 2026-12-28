#!/usr/bin/env bash
# Usage: scripts/search-soak.sh search|browse|pair|cross|video [seconds [itemsPerAlbum [sampleSeconds]]]
# Requires paired debug/test APKs, full image/video grants, default date-descending grid
# and the indexed fixtures described in docs/p0-browsing.md. Uses ANDROID_SERIAL if set. Does not
# clear app data, logcat, or media. Run on a dedicated test device.
set -euo pipefail

mode=${1:-search}
duration=${2:-1800}
case "$mode" in
    search|browse|pair|cross) key=searchImages; items=${3:-100000}; minimum=1000 ;;
    video) key=soakVideos; items=${3:-3}; minimum=3 ;;
    *) echo "Choose search, browse, pair, cross or video" >&2; exit 2 ;;
esac
interval=${4:-300}
pkg=org.iurl.litegallery

for number in "$duration" "$items" "$interval"; do
    if ! [[ "$number" =~ ^[1-9][0-9]{0,6}$ ]]; then
        echo "Use positive decimal integers" >&2
        exit 2
    fi
done
if (( items < minimum || duration > 86400 || $# > 4 )); then
    echo "Expected at least $minimum items per album and up to 86,400 seconds" >&2
    exit 2
fi

out=${SOAK_OUTPUT:-perf-results/soak-$mode-$(date +%Y%m%d-%H%M%S)}
mkdir -p "$(dirname "$out")"
mkdir "$out"
echo "Writing $out"
adb get-state >/dev/null
{
    echo "mode=$mode seconds=$duration $key=$items sampleSeconds=$interval"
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
adb shell am instrument -w -e "$key" "$items" -e soakSeconds "$duration" \
    -e sampleSeconds "$interval" -e soakMode "$mode" -e class "$pkg.SearchSoakTest#repeatInOneProcess" \
    "$pkg.test/androidx.test.runner.AndroidJUnitRunner" | tee "$out/test.txt"
grep -q 'OK (1 test)' "$out/test.txt"
sleep 1
stop_capture
trap - EXIT
awk -v seconds="$duration" -v mode="$mode" '
    BEGIN {
        header="stage,elapsedMs,cycles,early,pid,pssKiB,heapKiB,nativeKiB,maxHeapKiB,gc,liveClosed"
        if (mode == "video") header=header ",plays,livePlayers"
        rotating=(mode == "pair" || mode == "cross")
        if (rotating) header=header ",recreated,allocatedBytes,gcTimeMs"
        n=split(header, keys, ",")
        print header
    }
    /^stage=/ {
        split("", v)
        for (i=1; i<=NF; i++) { split($i, pair, "="); v[pair[1]]=pair[2] }
        if (v["stage"] == "start") { active=1; pid=v["pid"]; starts++ }
        if (!active) next
        if (v["pid"] != pid) invalid=1
        if (v["stage"] == "end" && v["elapsedMs"] >= seconds*1000) complete=1
        if (v["stage"] == "idle") idle=1
        if (v["stage"] == "afterGc") done=1
        if (v["stage"] == "gc2") second=1
        if (v["stage"] == "gc3") third=1
        if (rotating && (v["allocatedBytes"]+0 < prev || v["early"] > v["cycles"] * (mode == "pair" ? 2 : 3))) invalid=1
        prev=v["allocatedBytes"]+0
        if (mode == "video" && v["plays"] != v["cycles"] * 3) invalid=1
        for (i=1; i<=n; i++) {
            if (i > 1 && v[keys[i]] !~ /^[0-9]+$/) invalid=1
            printf "%s%s", (i == 1 ? "" : ","), v[keys[i]]
        }
        print ""
    }
    END { if (starts != 1 || invalid || !complete || !idle || !done || (rotating && (!second || !third))) exit 1 }
' "$out/samples.txt" >"$out/metrics.csv"
cat "$out/metrics.csv"
