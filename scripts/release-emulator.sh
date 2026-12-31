#!/usr/bin/env bash
# Boot one isolated English Android 14 emulator on an ephemeral Linux runner.
set -euo pipefail
: "${ANDROID_HOME:?Set ANDROID_HOME}"
: "${RUNNER_TEMP:?Use an ephemeral runner directory}"
export PATH="$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/emulator:$ANDROID_HOME/platform-tools:$PATH"
test -r /dev/kvm
test -w /dev/kvm
free -h
cat /proc/swaps
adb start-server
if adb devices | grep -q '^emulator-'; then
    echo 'An isolated runner with no other emulator is required.' >&2
    exit 1
fi
ANDROID_AVD_HOME=$(mktemp -d "$RUNNER_TEMP/lg-avd.XXXXXXXX")
export ANDROID_AVD_HOME
echo no | avdmanager create avd --name releaseTest --device pixel_3a \
    --package 'system-images;android-34;default;x86_64'
emulator -avd releaseTest -no-window -no-boot-anim -no-audio -no-snapshot -no-metrics \
    -cores 2 -memory 2048 -gpu swiftshader_indirect -camera-back none -camera-front none \
    > "$ANDROID_AVD_HOME/boot.log" 2>&1 &
pid=$!
trap 'kill "$pid" 2>/dev/null || true; wait "$pid" || true' EXIT
timeout 150 adb -e wait-for-device
ANDROID_SERIAL=$(adb -e get-serialno)
export ANDROID_SERIAL
# shellcheck disable=SC2016
timeout 180 bash -c 'until [[ $(adb shell getprop sys.boot_completed) == 1 ]]; do sleep 2; done'
kill -0 "$pid"
[[ $(adb emu avd name | head -1 | tr -d '\r') == releaseTest ]]
adb shell 'wm size 720x1280; wm density 320; input keyevent 82;
    settings put global window_animation_scale 0;
    settings put global transition_animation_scale 0;
    settings put global animator_duration_scale 0;
    settings put secure show_ime_with_hard_keyboard 0;
    settings put system screen_off_timeout 2147483647'
bash "$(dirname "$0")/release-05f.sh" "$@"
