#!/usr/bin/env bash
# Shared entry point. am instrument can exit successfully on test failure or skip.
set -euo pipefail
: "${ANDROID_SERIAL:?Select the dedicated test device}"
pkg=org.iurl.litegallery
driver=$pkg.benchmark
run_case() {
    local method=$1 result
    shift
    echo "Running $method"
    result=$(timeout 600 adb shell am instrument -w -r "$@" -e class "$driver.$method" \
        "$driver/androidx.test.runner.AndroidJUnitRunner" | tr -d '\r') || return 1
    if ! grep -qx 'OK (1 test)' <<<"$result" ||
       [[ $(grep -c '^INSTRUMENTATION_STATUS_CODE: 0$' <<<"$result") != 1 ]] ||
       grep -q '^INSTRUMENTATION_STATUS_CODE: -' <<<"$result"; then
        grep -E 'stack=|\.kt:[0-9]+\)|^FAILURES|^Tests run|INSTRUMENTATION_(CODE|RESULT)' <<<"$result" | head -20 >&2 || true
        return 1
    fi
    if [[ -n ${GALLERY_SAMPLES:-} ]]; then
        sed -n "s/^INSTRUMENTATION_STATUS: gallerySample=//p" <<<"$result" >> "$GALLERY_SAMPLES"
    fi
    echo "Passed $method"
}
