# Large local albums

## How to reproduce the test

Use a dedicated Android device or emulator. The seed and clean commands replace the benchmark files, so keep personal photos outside `Pictures/LiteGalleryBench`. Use the same device, settings, album and build type for both builds. Wait for indexing to finish in MediaStore and in LiteGallery before measuring. Each run grants media permissions, clears logcat and force-stops the app between samples.

The reference device was an Android 14 AOSP x86_64 emulator on a Debian 12 KVM guest with eight virtual CPUs and 16 GiB RAM. The emulator used four cores, 4 GiB RAM, a 32 GiB data partition, a 720 × 1280 display at 320 dpi and SwiftShader. Animation scales were zero. Both APKs were Plus Debug and included identical timing logs. The baseline included the network playback changes. The measurements here cover local photos only.

```sh
bash gradlew installPlusDebug
scripts/perf-bench.sh seed
scripts/perf-bench.sh push --count 50000
# Open the app and wait for the correct album count.
scripts/perf-bench.sh run --label base50000 --runs 3 --flings 10 \
  --thumb-tap 360,912 --swipe-y 1090,816 --no-prompt --verify-folder
# Install the second build and wait for indexing again.
scripts/perf-bench.sh run --label opt50000 --runs 3 --flings 10 \
  --thumb-tap 360,912 --swipe-y 1090,816 --no-prompt --verify-folder
scripts/perf-bench.sh compare perf-results/base50000-*.tsv perf-results/opt50000-*.tsv
```

- The emulator used a root adb shell for direct folder launches. Check the tap and swipe coordinates against the visible grid before using another screen size.
- The test used 200 Pillow-generated 1280 × 960 JPEGs. Each copy had a unique path and a modification time one minute apart. To shorten setup on the disposable emulator, the reference run streamed additional copies in a tar archive and triggered a MediaStore rescan of the album at each size. Both versions read the same files. The test checked the file count against MediaStore and the final displayed item count.
- App data was cleared once per version and album size. The home screen populated the Room index before measurements. The timings exclude the first-ever index build. Cold starts refer to a stopped process with the index already on disk. The OS file cache was left intact.
- The home, folder and viewer times are medians. Each folder opened from a new process. The viewer reopened the same part of the grid three times, so its median can include cached images. Only timings captured within three seconds count towards the viewer medians. The script now includes sample counts to make missing events visible. Scrolling and PSS are one sample per build and size, after ten flings in each direction.
- Android's `Displayed` time only covers the activity's initial display. The Debug `FolderPerf` times start when the folder loader runs. They end when the adapter receives the first batch (up to 500 entries), when the final scan event is consumed and when the sorted and grouped list is submitted. The clocks overlap. Adding them would double-count startup work. Thumbnail decoding can continue after submission.
- The date grid was used throughout. Synthetic images are highly compressible. Real camera images, storage, mobile GPUs and the device's thermal state can substantially affect the result.

## Jumping to distant rows

After installing the matching instrumentation APK on the test emulator, run the following with a fully indexed album in the default date grid.

```sh
bash gradlew installPlusDebugAndroidTest
adb logcat -c
adb shell am instrument -w -e albumImages 100000 \
  -e class org.iurl.litegallery.LargeFolderTest \
  org.iurl.litegallery.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -d -s LargeFolderTest:I
```

The test checks the sorted snapshot size, the order of modification times and the mapping between each selected grid photo and its viewer position. It jumps to 99%, 10%, 90%, 25%, 75%, 50%, 95% and the start of the album. It times layout up to the first pre-draw containing the chosen row. This excludes the final GPU draw and any subsequent thumbnail decode.

## Results

The arrow goes from baseline to the first optimization pass, before the pull-to-refresh fix described below. Time is in milliseconds unless stated. A lower frame time means less time spent per frame. Frame counts vary because the gestures can cover different distances and trigger different animations.

| Metric | 1,000 photos | 10,000 photos | 50,000 photos | 100,000 photos |
| --- | ---: | ---: | ---: | ---: |
| Cold start | 996 → 1029 | 1010 → 999 | 1020 → 1034 | 1055 → 1018 |
| Folder activity displayed | 204 → 223 | 212 → 212 | 201 → 191 | 204 → 206 |
| First batch | 218 → 200 | 243 → 207 | 265 → 234 | 328 → 290 |
| Final scan batch | 253 → 202 | 1002 → 822 | 2545 → 2006 | 5032 → 4095 |
| Sorted and grouped list submitted | 844 → 745 | 1312 → 909 | 3511 → 2269 | 6590 → 4559 |
| Frames during scrolling | 401 → 403 | 336 → 450 | 361 → 356 | 234 → 409 |
| Janky frames (%) | 10.97 → 9.43 | 16.37 → 9.11 | 15.24 → 9.83 | 20.51 → 11.25 |
| Scroll frame P50 | 32 → 31 | 32 → 30 | 32 → 31 | 32 → 31 |
| Scroll frame P95 | 61 → 48 | 65 → 48 | 61 → 53 | 69 → 57 |
| Scroll frame P99 | 125 → 117 | 200 → 150 | 113 → 150 | 300 → 121 |
| PSS after scrolling (MiB) | 112.4 → 114.3 | 130.1 → 118.6 | 144.4 → 129.8 | 131.6 → 133.9 |
| Viewer activity displayed | 249 → 237 | 236 → 249 | 236 → 239 | 254 → 278 |
| Viewer fully drawn | 351 → 330 | 317 → 345 | 338 → 328 | 362 → 385 |

The largest consistent improvement was the time to submit the whole album. It fell by 35.4% at 50,000 images and 30.8% at 100,000. At 100,000 the first 500 items arrived after 290 ms, but the remaining scan still limited when the complete grouped list and the fast-scroll index were ready. The first index build remained expensive. Polling the app database roughly once per second after launching the home activity returned the full count on check 9 for both 50,000-image builds and check 15 for both 100,000-image builds. These are coarse readiness checks.

The cold-start and photo-viewer timings varied in both directions. Viewer fully drawn was 23 ms slower at 100,000 and 10 ms faster at 50,000. The 50,000-image scroll P99 increased by 37 ms despite a lower P95. The single PSS readings do not establish a consistent memory reduction. Android's emulator frame statistics cannot establish a physical device's frame rate.

In the eight-jump test at 100,000 photos, every target passed in both versions. Median time to layout went from 92.5 to 88.5 ms. The first jump to 99% took 217 and 91 ms respectively. The maximum across the eight jumps went from 217 to 100 ms. The first jump also includes warm-up.

## Extra scroll and refresh checks at 100,000 photos

The long return flings could trigger pull-to-refresh. While the refresh was in progress, the grid previously published an incomplete list. Tapping a photo during this period caused the viewer to scan the entire folder again. In one optimized run, Android reported the viewer activity in 278 ms, but only the next two of the three taps reported a fully drawn photo within three seconds. A median of the successful samples alone misses this delay.

Two additional checks used the same populated app index. Each measurement included one viewer tap.

| Vertical swipe coordinates | Repetitions per direction | Janky frames (%) | Scroll P95 (ms) | Scroll P99 (ms) | Viewer fully drawn (ms) |
| --- | ---: | ---: | ---: | ---: | ---: |
| 1040 to 922 and back | 10 | 5.58 → 3.30 | 42 → 36 | 150 → 125 | 458 → 475 |
| 1090 to 816 and back | 30 | 6.50 → 6.28 | 48 → 48 | 69 → 69 | Neither build reported within 3 s |

The short strokes avoided a second folder load. The longer stress run reversed the build order and triggered a second load in both versions. The difference in scroll frame times was small in that run.

## Final APK check

The 100,000-image test was repeated after fixing taps during refresh. The earlier runs at the other three sizes used the first optimization pass. The final APK reported all three viewer draws within the three-second window (503, 321 and 349 ms). In the first sample the viewer drew before the refresh finished.

| 100,000 images | Baseline | Final |
| --- | ---: | ---: |
| Cold start, ms | 1055 | 1062 |
| Folder activity displayed, ms | 204 | 215 |
| First batch, ms | 328 | 307 |
| Final scan batch, ms | 5032 | 4030 |
| Sorted and grouped list submitted, ms | 6590 | 4499 |
| Janky frames after 20 flings | 48 / 234 (20.51%) | 30 / 404 (7.43%) |
| Scroll P95 / P99, ms | 69 / 300 | 48 / 101 |
| PSS after scrolling, MiB | 131.6 | 134.5 |
| Viewer displayed / fully drawn, ms | 254 / 362 | 250 / 349 |
| Median / worst layout time over eight distant jumps, ms | 92.5 / 217 | 86 / 110 |
| Janky frames after 60 flings | 85 / 1308 (6.50%) | 67 / 1424 (4.71%) |
| Scroll P95 / P99 after 60 flings, ms | 48 / 69 | 46 / 65 |
| Viewer fully drawn after 60 flings, ms | No event within 3 s | 511 |
| Viewer fully drawn during a deliberate refresh, ms | 4079 | 482 |

The final run submitted the entire grouped list 31.7% sooner. Initial activity startup was essentially unchanged. The different frame counts and the extra load at the top of the grid make the jank ratios particularly sensitive to the gesture sequence. Use repeated trials on physical hardware for release decisions.

To isolate the refresh delay, open the fully loaded album at the top of the grid on the reference display and run the following once per build. The two runs showed the viewer activity after 342 and 344 ms respectively. Only the final build drew the photo while the background scan still had more than a second to run. The large improvement applies to this specific overlap. A first-ever folder load has no previous complete snapshot to reuse.

```sh
adb logcat -c
adb shell input swipe 360 815 360 1165 350
sleep 1.1
adb shell input tap 360 912
sleep 10
adb logcat -d -s ActivityTaskManager:I FolderPerf:I
```

## Implementation changes

- The folder loader appends batches and publishes one complete snapshot after scanning. It avoids copying all previous items for every batch and releases the temporary flat adapter's items when switching to grouped results.
- The grid calculates positions from header counts and binary-searches the group boundaries. A flat grid uses simple row and column arithmetic. The path index is allocated on first use.
- Photo grids and simple lists skip metadata requests that would lead to redundant thumbnail binds. Videos still load duration, and the detailed view still loads metadata for both types.
- Date sorting reuses already ordered lists. Month grouping reuses local calendar boundaries for nearby timestamps. The row scanner requests fewer columns and avoids unnecessary path allocations.
- A pull-to-refresh keeps the last complete grid available to the viewer until its replacement is ready. If an edit returns during a scan, the activity cancels the stale scan and reloads the updated folder.
