#!/usr/bin/env bash
# Usage: bash scripts/benchmark-05f.sh DRIVER.apk APP.apk benchmark|debug|release OUTPUT [ROUNDS]
source "$(dirname "$0")/05f-run.sh"
variant=${3:?Provide the build type}
out=${4:?Provide a new output directory}
rounds=${5:-5}
[[ $variant =~ ^(benchmark|debug|release)$ && $rounds =~ ^([1-9]|[1-4][0-9]|50)$ ]]
[[ ${LG_BENCH_FIXTURE:-} == LiteGalleryBench && $(adb shell getprop ro.build.version.sdk) -ge 33 ]]
[[ -s $1 && -s $2 ]]
if adb shell pm list packages | grep -Fx "package:$pkg"; then
    echo 'Use a dedicated fixture without an existing app install.' >&2
    exit 1
fi
mkdir "$out"
args=(-e fixture LiteGalleryBench -e variant "$variant" -e rounds "$rounds")
if [[ $(adb shell getprop ro.kernel.qemu) == 1 ]]; then
    echo 'Emulator results are for comparisons only.'
    args+=(-e androidx.benchmark.suppressErrors EMULATOR)
    echo emulator > "$out/device"
else
    echo physical > "$out/device"
fi
adb install -t -r --no-incremental "$1"
adb install -t --no-incremental "$2"
adb shell pm grant "$pkg" android.permission.READ_MEDIA_IMAGES
adb shell pm grant "$pkg" android.permission.READ_MEDIA_VIDEO
macro() {
    local caseName=$1
    run_case "GalleryBenchmark#$caseName" "${args[@]}"
    local dir="/sdcard/Android/media/$driver"
    adb exec-out "cat $dir/*-benchmarkData.json" > "$out/$caseName.json"
    python3 "$(dirname "$0")/metrics-05f.py" "$out/$caseName.json" "$rounds"
    if [[ ${LG_KEEP_TRACES:-} == 1 ]]; then adb pull "$dir" "$out/$caseName-traces"; fi
}
if [[ $variant == benchmark ]]; then
    macro firstIndex
    for test in cold images videos shortScroll longScroll; do macro "$test"; done
fi
adb shell cmd package compile -f -m speed "$pkg" | grep -Fx Success
GALLERY_SAMPLES="$out/samples.csv" run_case 'InstalledApkSample#coldAndMemory' "${args[@]}"
python3 "$(dirname "$0")/metrics-05f.py" "$out/samples.csv" "$rounds"
adb uninstall "$pkg"
