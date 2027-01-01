#!/usr/bin/env bash
# Usage on a fresh, disposable English Android 14 emulator:
# bash scripts/release-05f.sh DRIVER.apk CORE.apk PLUS.apk [OLD_CORE.apk OLD_PLUS.apk]
source "$(dirname "$0")/05f-run.sh"
[[ $# == 3 || $# == 5 ]]
[[ $ANDROID_SERIAL == emulator-* && $(adb shell getprop ro.kernel.qemu) == 1 ]]
[[ $(adb shell getprop ro.build.version.sdk) == 34 ]]
for file in "$@"; do test -s "$file"; done
if adb shell pm list packages | grep -Fx "package:$pkg"; then
    echo 'Use a fresh emulator with no LiteGallery install.' >&2
    exit 1
fi
dest=/sdcard/Pictures/LGSmoke
adb shell "test ! -e $dest && mkdir -p $dest"
tmp=$(mktemp -d)
trap 'rm -f "$tmp/LGProbe.jpg" "$tmp/LGMove.mp4"; rmdir "$tmp"' EXIT
ffmpeg -loglevel error -f lavfi -i color=green:s=320x240 -frames:v 1 -threads 1 "$tmp/LGProbe.jpg"
ffmpeg -loglevel error -f lavfi -i testsrc2=s=240x160:r=12 -t 16 -c:v libx264 -pix_fmt yuv420p -movflags +faststart "$tmp/LGMove.mp4"
adb push "$tmp/LGProbe.jpg" "$tmp/LGMove.mp4" "$dest/"
adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///storage/emulated/0/Pictures/LGSmoke
adb install --no-incremental -t -r "$1"
case_ui() {
    local method=$1
    shift
    run_case "ReleaseJourney#$method" -e fixture LGSmoke -e edition "$edition" "$@"
}
for edition in core plus; do
    if [[ $edition == core ]]; then apk=$2; old=${4:-}; else apk=$3; old=${5:-}; fi
    echo "Checking $edition"
    if [[ -n $old ]]; then
        adb install --no-incremental "$old"
        case_ui seed -e fresh true
        adb install --no-incremental -r "$apk"
        case_ui persisted
        adb uninstall "$pkg"
    fi
    adb install --no-incremental "$apk"
    case_ui seed -e fresh true
    case_ui persisted
    case_ui playback
    case_ui manualAlbum
    case_ui trashAndRestore
    case_ui settings
    for media in LGProbe.jpg LGMove.mp4; do
        [[ $(adb shell sha256sum "$dest/$media" | cut -d' ' -f1) == $(sha256sum "$tmp/$media" | cut -d' ' -f1) ]]
    done
    if [[ $edition == plus && -n ${LG_FIXTURE_HOST:-} ]]; then
        [[ $LG_FIXTURE_HOST =~ ^[a-zA-Z0-9.-]+$ ]]
        for protocol in smb nfs; do
            case_ui networkPlayback -e protocol "$protocol" -e fixtureHost "$LG_FIXTURE_HOST"
        done
    fi
    adb uninstall "$pkg"
done
