#!/usr/bin/env bash
# One cold start of an installed, pre-granted Debug build on a dedicated test device.
# This stops the app. It never clears data, grants permissions or resets logcat.
set -euo pipefail

die() { echo "$*" >&2; exit 1; }
if [[ $# != 0 || -z "${ANDROID_SERIAL:-}" ]]; then
  die "Usage: ANDROID_SERIAL=<device> bash scripts/home-cover.sh"
fi
pkg=org.iurl.litegallery
device() { adb -s "$ANDROID_SERIAL" shell "$@" | tr -d '\r'; }
[[ $(device getprop ro.build.version.sdk) -ge 30 ]] || die "Use Android 11 or later."
device am force-stop "$pkg"
sleep 1
# Compare with elapsedRealtime so a reused PID cannot supply a previous launch.
start=$(device cat /proc/uptime | awk '{printf "%.0f", $1 * 1000}')
[[ $start =~ ^[0-9]+$ ]] || die "Missing device uptime."
launch=$(device am start -W -n "$pkg/.MainActivity")
grep -qx 'Status: ok' <<<"$launch" && grep -qx 'LaunchState: COLD' <<<"$launch" ||
  die "Expected a successful cold launch."
total=$(awk '/^TotalTime:/ {print $2}' <<<"$launch")
[[ $total =~ ^[0-9]+$ ]] || die "Missing TotalTime."
pid=$(device pidof "$pkg") || die "App exited during launch."
[[ $pid =~ ^[0-9]+$ ]] || die "Expected one main process."

for ((i=0; i<60; i++)); do
  result=$(device logcat -d -v raw --pid="$pid" -s IndexPerf:I |
    awk -F'[= ]' -v start="$start" '
      /^coverMs=[0-9]+ processMs=[0-9]+ at=[0-9]+$/ && $6 - $4 >= start {
        print $2 "," $4
        exit
      }')
  if [[ -n $result ]]; then
    echo "totalTimeMs,coverMs,processMs"
    echo "$total,$result"
    exit 0
  fi
  [[ $(device pidof "$pkg") == "$pid" ]] || die "App exited before the cover."
  sleep 1
done
die "No cover after 60 checks. Check the Debug build, permissions and visible JPEG folder."
