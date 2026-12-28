# Large local albums

The [grid rendering follow-up](first-screen-performance.md) compares the later thumbnail changes on 100,000 photos using the short and long gestures below. It reports scrolling distance, frame times and memory separately from the earlier indexing experiments.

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

## Local index experiment

The [next optimization plan](plans/2026-12-27-large-album-performance.md) uses `9b4094c` as its Android baseline. The candidate adds a first batch of 128 entries for album covers, stages later batches separately from the published index, and lets a photo open while its folder finishes loading. The viewer then inserts neighboring items around the selected page. Room v4 stores the last committed image and video IDs with each batch. Publication replaces the list, folder aggregates and sync state in one transaction.

The local grid can read a narrow projection from Room when the app has full media access and the single primary volume, access scope, version and generation match. It reads 500 entries followed by pages of 5,000, ordered by modification time and file ID. Manual refresh and unverified sources use the live scan. A change detected before the final page forces a fresh scan. Network sources retain their own loading path.

### Host SQL checks

These results cover SQL executed with Python and SQLite 3.46.1 on the development host. They exclude Android, Room code generation, MediaStore, UI rendering and thumbnail decoding. The two queries below both read SQLite. The baseline Android grid reads MediaStore, so the table cannot predict the end-to-end speedup.

The fixture used the migration test schema with the v3 folder/date index, the v4 migration SQL and the queries from `MediaIndexDao`. Five alternating runs read 100,000 rows including videos. Files shared timestamps in groups of 17 and names were numbered in ID order. The measurements include Python row materialization.

| Query | Median | Range |
| --- | ---: | ---: |
| Existing `loadWindow`, all columns with offset | 1,336 ms | 1,302–3,165 ms |
| Candidate `skeletonPage`, six columns with last date and ID | 206 ms | 202–228 ms |

Both query plans used `index_media_items_folderPath_dateModifiedMs` and a temporary B-tree for the last sort term. No new read index was added. A separate check compared every returned ID against the expected order with only 13 distinct timestamps, mixed image/video rows, similar names and an excluded subfolder. The 1,000, 10,000, 50,000 and 100,000 row cases completed in 2, 3, 11 and 21 pages respectively. SQLite reported a clean integrity check.

The schema upgrade preserved an existing row. Closing and reopening the database at 10%, 50% and 90% kept the staged count and checkpoint consistent and the old published data visible. Rolling back a replacement preserved the original row. A subsequent publication produced 85,715 images and 14,285 videos. One pass each with 500, 2,000 and 5,000 rows per transaction took 6.98, 3.22 and 2.38 seconds for staging including fixture generation. These sequential, single-sample results only informed the initial batch size. Repeat the comparison on Android, including final publication and peak memory.

### Reproducing the Android checks

Use a dedicated emulator with the display settings above. Install matching debug and instrumentation APKs. Seed the benchmark album and wait until MediaStore lists exactly the expected number of files. Before each first-index trial, restore an empty app state and grant both media permissions. The commands below assume 100,000 images. Include the same `FirstBrowseTest` source in the baseline test APK and omit `-e requireEarly true` for that version.

```sh
adb logcat -c
adb shell am instrument -w -e firstBrowseImages 100000 -e requireEarly true \
  -e class org.iurl.litegallery.FirstBrowseTest \
  org.iurl.litegallery.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -d -s FirstBrowse:I IndexPerf:I FolderPerf:I
```

`FirstBrowseTest` starts the home activity inside an existing instrumentation process. It clicks the first decoded benchmark cover and a decoded grid thumbnail, verifies that the viewer displays the selected file, checks whether a completed index already exists, and verifies the selected path again once all neighbors are present. Its polling interval is 16 ms. The test also checks the final Room count. The test process startup is excluded. Use `-e skipFirst true` to exercise insertion of pages before the tapped photo. For a separate cold launch on the candidate, use a fresh app state, `adb shell am start -W -n org.iurl.litegallery/.MainActivity` and the Debug `IndexPerf` cover event. Its `processMs` starts at process creation and ends at pre-draw of a visible bitmap on a clickable row. Check real taps separately.

For a populated index, keep app data, stop the process and run the benchmark and jump checks above. Confirm `source=room` for a valid local index and `source=folderStore` on manual refresh. The following checks require a stable primary volume with full access. The first compares the indexed rows with an independent MediaStore scan, including order, media type, identity, path, name, size and modification date. It also checks the album totals and cover. The second waits for a complete grid, swipes down, taps a photo during refresh and checks its path and position after the replacement grid is ready.

```sh
adb shell am instrument -w -e indexedAlbumItems 100000 \
  -e class org.iurl.litegallery.IndexedAlbumTest \
  org.iurl.litegallery.test/androidx.test.runner.AndroidJUnitRunner
adb shell am instrument -w -e refreshImages 100000 \
  -e class org.iurl.litegallery.FirstBrowseTest \
  org.iurl.litegallery.test/androidx.test.runner.AndroidJUnitRunner
```

### Android results, 2026-12-27

The dedicated Android 14 AOSP x86_64 emulator used four vCPUs, 4 GiB RAM, 32 GiB of data storage, 720 × 1280 at 320 dpi, SwiftShader and disabled animations. The guest VM had eight vCPUs and 16 GiB RAM. Each album repeated 200 synthetic 1280 × 960 JPEGs from `scripts/perf-bench.sh seed`, with names in ID order and timestamps one minute apart. MediaStore finished indexing before app trials began. Some trials shared host I/O with a second emulator on separate CPU cores. The results apply to this fixture and renderer.

The baseline (A) was Plus Debug at `9b4094c`. B included the preview, viewer handoff, staged index and Room grid together. The 50k build preceded an extra count check for files removed while indexing. The check only runs during reconciliation, which the stable 100k fixture never needed. Both builds used the same first-browse measurement code. These measurements assess the combined change. C adds the targeted refresh optimization described below. The APK SHA-256 values were as follows.

| Build | SHA-256 |
| --- | --- |
| A | `79c26962d05f74893f434aa20e59804e1c06c06fff07560054c71a280d050831` |
| B at 50k | `5af1d3c0e1ff06e93c3c910f0825e483ea19e5371fc453303765f79f598c4083` |
| B at 100k | `5cc5033889b27aa629b5a7f964de21a3b141be35f8ced4349e8833c5eac15607` |
| C | `a504258b55b6d46fe61a4169d1f16fcceec02ec1e47b311360992fbb4f74974b` |
| C, Plus Release with disposable test signature | `a9f5f8ddafa13b44f05419db02b4f5c593c72a8310b5ee1a32baf6e3e940bdaf` |

#### Browsing 100,000 photos

Five paired rounds ran in AB, BA, AB, BA, AB order. Each first browse started with cleared app data and pre-granted permissions on the same MediaStore library. This leaves OS file caches warm. A force-stop then preserved the completed Room database for the indexed trial. Times are medians in milliseconds with the observed range. Each row has five samples per available build. First browse measures successive interactions. Indexed first batch, scan, submission and fast scroll share a common start at folder load.

| Operation | A | B |
| --- | ---: | ---: |
| First browse, launch home activity to decoded clickable cover | 15,496 (15,003–17,100) | 1,461 (1,329–1,591) |
| Tap cover to decoded grid thumbnail | 1,553 (1,473–2,051) | 1,762 (1,601–2,059) |
| Tap thumbnail to selected photo | 3,613 (3,553–4,253) | 753 (710–996) |
| Photo visible before index commit | 0/5 | 5/5 |
| Indexed folder, first 500 rows | 381 (310–477) | 206 (151–290) |
| Indexed folder, last batch | 4,474 (4,256–5,083) | 2,133 (1,892–2,219) |
| Indexed folder, complete sorted and grouped list submitted | 4,976 (4,750–5,623) | 2,677 (2,399–2,743) |
| Indexed folder, decoded thumbnail from activity creation | — | 1,097 (1,049–1,227) |
| Indexed folder, fast scroll enabled | — | 2,779 (2,489–2,840) |
| Viewer fully drawn after a deliberate downward swipe | 571 (490–611) | 591 (570–701) |

The indexed list was submitted 46.2% sooner. The first cover-to-grid interval increased by 209 ms while the full index was being built. The selected photo remained correct after the complete list arrived and appeared a median 11,761 ms before index publication. The separate eight-jump test reached all targets in both builds. Median / worst layout times were 150 / 482 ms for A and 129 / 220 ms for B. For the fixed-coordinate refresh check, all ten taps drew a photo within three seconds. The B logs confirmed a second load in four of the five trials. A swipe alone cannot prove that a refresh started.

The B index build issued two MediaStore queries, streamed 100,000 rows and committed in 15,075 ms (14,378–16,321). Median read and preview time was 4,096 ms, staging 9,200 ms and publication 1,775 ms, including 39 ms for folder aggregates. Opening the selected folder before publication also issued a live folder query. After publication the grid read 21 Room pages. One paired 50k check gave 10,453 → 1,494 ms for the first cover, 2,156 → 688 ms for the photo and 2,904 → 1,815 ms for indexed submission.

Five more cold launches per build ran without instrumentation or clicks. From process creation to bitmap pre-draw, B took 1,670 ms (1,586–1,721). The harness separately timed force-stop and launch until the published row count reached 100,000, polling every 200 ms. A took 15,288 ms (15,001–15,752) and B took 15,768 ms (15,408–15,952). The 3.1% increase stayed within the planned 10% limit.

#### Index correctness and recovery

- Installing B over a populated v3 database preserved the 100,000 rows, rebuilt the access-scoped checkpoint and passed SQLite integrity checking. After force-stopping at 10,128, 50,128 and 90,128 staged rows, the app resumed at exactly those counts. The remaining builds took 12,908, 8,894 and 3,500 ms respectively. Each ended with 100,000 distinct paths, 100,000 distinct IDs and zero pending rows.
- The 100k indexed and live streams matched field for field. On the smaller device, moving a file into a child directory, renaming it, adding same-timestamp media including an MP4 and restoring the original folder produced counts of 10,000, 9,999, 10,003 and 10,000. Each changed generation forced a live load, followed by a successful indexed comparison after synchronization.
- Choosing one JPEG and one MP4 through the Android 14 photo picker left exactly two indexed rows and one item in each local folder. The selected photo folder opened from MediaStore. Shrinking a full 100k grant to an empty selection cleared both media and folder tables. Limited grants disable Room paging and checkpoint reuse.

#### Memory and batch size

A second Android 14 AVD used two vCPUs and a requested 2,048 MiB of RAM. The guest reported 2,534,548 KiB of total memory. During 30 minutes it completed 84 scripted cycles with 10,000 photos and a local MP4, returning home in the same process every time. Gestures included refresh, open, page, scroll, video controls, dragging and backgrounding. The loop checked process and activity state. The separate playback test checks actual seek targets and play state.

The median PSS in consecutive quarters was 139.7, 141.5, 143.1 and 144.1 MiB, with a maximum of 151.4 MiB. The first and last quarter Java heap PSS medians were 59.9 and 60.1 MiB. Native heap PSS went from 30.2 to 32.1 MiB. After the last return home, one activity remained and PSS fell to 96.5 MiB after 45 seconds. Explicit collections left a median 8.25 MiB of managed objects. There was no app ANR, crash, process restart or OOM. These samples provide little reason to reduce the thumbnail cache.

On that AVD, three additional trials per batch size used 10,000 album entries, a few files in other folders and a non-first thumbnail. The order rotated between trials. The table uses periodic `smaps_rollup` samples, so peak PSS is a lower bound. A separate run using frequent `dumpsys meminfo` during compilation triggered explicit collections and was excluded from the comparison.

| Staging batch | Median build, ms | Median cover, ms | Median sampled peak PSS, MiB |
| ---: | ---: | ---: | ---: |
| 500 | 6,523 | 3,989 | 142.6 |
| 2,000 | 7,333 | 5,467 | 136.8 |
| 5,000 | 6,799 | 3,894 | 136.8 |

All nine trials kept the selected file after the complete list arrived. Retain 5,000 for now. A smaller batch saved 276 ms in the fastest group, with higher memory use and no earlier cover. This small sample cannot establish a universal optimum.

#### Repeated scrolling

Each row represents ten independent runs. At 50k, A ran before B. At 100k, B ran before A. Every run force-stopped the process, opened the indexed grid, waited two seconds after the full count appeared and reset `gfxinfo`. The short sequence used ten 60 ms swipes from y=1040 to 922, followed by ten in reverse. The long sequence used 30 each way from 1090 to 816. Both used x=360 and 300 ms pauses. A single device-side shell loop ran each sequence. After one second the harness read frame stats and memory, tapped (360, 912) and waited three seconds. These runs used no tracing.

Values are medians with inclusive interquartile ranges. Jank uses Android's current counter. Reloads count runs with a second completed folder submission in the log window. A pending reload can finish outside this window. Memory is PSS after scrolling. Viewer times use the fully drawn event and show median with minimum and maximum.

| Album, version, motion | Frames | Janky | Jank % | P50 ms | P95 ms | P99 ms | MiB | Reloads | Viewer ms |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 50k A short | 342.5 (314.8–350.5) | 76.5 (68.2–81) | 23.7 (19.9–24.9) | 33 (32–34) | 67 (65–80) | 150 (150–150) | 100 (99.3–102.9) | 0 | 663 (601–711) |
| 50k B short | 346.5 (341–358) | 77 (73–81.8) | 22.4 (20.5–23.8) | 33 (32–34) | 65 (65–65) | 150 (150–150) | 103.2 (102.4–105) | 0 | 654 (588–682) |
| 50k A long | 822 (790.2–856.2) | 327 (309.5–340) | 38.3 (37.8–42.5) | 42 (42–44) | 69 (69–75) | 117 (101–141.8) | 125 (121.8–129.9) | 8 | 705 (652–1,059) |
| 50k B long | 832 (795.5–862.2) | 332.5 (324.8–342) | 40 (39.5–40.5) | 42 (42–44) | 71 (69–73) | 107 (101–116) | 132.6 (126.6–134.9) | 6 | 675.5 (609–1,037) |
| 100k A short | 366.5 (355.8–384.5) | 54 (53.2–61) | 15.1 (14.7–15.9) | 31.5 (30–32) | 53 (53–60) | 150 (137.2–150) | 113.1 (112.1–114.1) | 0 | 624 (595–705) |
| 100k B short | 378 (375.8–389.5) | 56.5 (55–63.8) | 15.3 (14.5–16.8) | 31 (30–32) | 57 (57–60) | 150 (150–150) | 116.7 (115.7–117.4) | 0 | 621 (597–685) |
| 100k A long | 1,002 (979.5–1,039.5) | 291.5 (278–297.8) | 29 (28–29.4) | 38 (38–39.5) | 65 (65–65) | 85 (82–85) | 137.8 (134.8–142.5) | 9 | 650 (592–952) |
| 100k B long | 986 (938–1,001) | 282 (278–288) | 28.8 (27.9–29) | 38 (38–38) | 65 (65–65) | 85 (81–96) | 150.8 (142.1–152.7) | 10 | 648.5 (619–707) |

All 80 taps opened a viewer and reported content within three seconds. The earlier 50k P99 regression did not recur. Long-motion P99 at 50k improved 8.5%, below the 15% target, with slightly higher median jank. At 100k both P99 comparisons were unchanged. Long-motion PSS rose by about 13 MiB at 100k, where returning to the top commonly started another scan. The 50k sequence overlapped the second AVD's stress loop. Compare A and B within each album size.

#### Refreshing an unchanged grid

In a separate 100k Perfetto trace, a long swipe sequence caused a live refresh. The main thread spent 351 ms in `RV FullInvalidate` immediately after the new list was submitted. C still reads the live folder on a pull. For fully accessible local photo grids with no active filter, it compares every row off the main thread. If the data, displayed list, sort order and grouping are unchanged it keeps the grid and fast-scroll sections. Renaming a file and restoring its name both forced a new submission, despite identical album counts.

To isolate that operation, the harness opened an indexed 100k folder, pulled down from (360, 815) to (360, 1170) over 350 ms and recorded `gfxinfo framestats` with tracing off. The order was five B, five C, seven C and seven B attempts. One C gesture produced no refresh event and was excluded. The frame metric takes the maximum time from intended vsync to frame completion for frames starting between 100 ms before and 750 ms after the `FolderPerf` log. Each cell shows the median over confirmed refreshes.

| Metric | B, 12 refreshes | C, 11 refreshes |
| --- | ---: | ---: |
| Load start to list submission or reuse decision | 2,259 ms | 2,448 ms |
| Submission or reuse to fast scroll enabled | 125 ms | 7 ms |
| Worst frame near completion | 154 ms | 36 ms |

The live scan still dominates wall time. C reduced the stall at the end. A separate trace of three confirmed C refreshes contained no full invalidation. It still included a 359 ms UI frame waiting for rendering, with a 191 ms shader compilation on RenderThread. There is insufficient evidence to change grid span calculation or thumbnail caching on this emulator.

The first automated swipe failed Espresso's visibility precondition because the expanded header clipped the grid. The test now swipes within the visible portion. Ten additional C trials explicitly checked that the refresh indicator was active when the second photo was tapped. The selected JPEG appeared in 590 ms (544–686), and all ten retained the same file and position after refresh.

#### Final debug checks

Each build also ran `scripts/perf-bench.sh run` with `--runs 3 --flings 10 --thumb-tap 360,912 --swipe-y 1040,922 --no-prompt --verify-folder` on the 100k album. All nine viewer samples reported fully drawn. This is a separate cross-check of the normal workflow.

| Median, ms | A | B | C |
| --- | ---: | ---: | ---: |
| Cold start TotalTime | 1,084 | 1,097 | 1,078 |
| First batch | 408 | 232 | 273 |
| Complete list submitted | 4,744 | 2,448 | 2,689 |
| Viewer fully drawn | 426 | 422 | 403 |

A fresh 100k run on C with `-e skipFirst true -e requireEarly true` showed a clickable cover at 1,447 ms and displayed the second photo 718 ms after tapping it. It retained the same path after all 100,000 items arrived and passed all eight distant jumps. Both A and C also passed the browse and jump checks on 1k and 10k albums. On those smaller albums indexing completed before the photo appeared. In one paired run per size, indexed submission went from 869 to 784 ms at 1k and from 1,059 to 957 ms at 10k. Both C albums passed the independent live scan comparison.

In a follow-up trace at 50k, the final build refreshed after a long sequence, kept the existing grid and enabled fast scroll 3 ms later. The longest main-thread `postAndWait` slices were 142 ms for the short trace and 197 ms for the long trace. Trace recordings used ten short or fifteen long swipes each way to fit the recording window. The untraced long sequences in the repeated comparison used thirty each way.

Core and Plus debug unit tests passed (254 and 326 respectively). Core retained its network-free permission set. See the [SMB and NFS regression results](network-playback.md#local-index-regression-check-2026-12-27).

#### Release startup

The R8-minified Plus build used a disposable test signature and a populated index. Each size had ten process force-stops and launches. After `am start -W`, an external harness polled screenshots for a match to a previously decoded cover, tapped the cover and verified the foreground folder activity. The wall clock for the cover column began immediately before the launch command and ended when the matching screenshot arrived. It includes ADB and screenshot overhead. A pilot stopped during the transition between activities. The harness subsequently retried the foreground check during that transition.

| Photos | TotalTime, median (range), ms | External cover detection, median (range), ms | Verified clicks |
| ---: | ---: | ---: | ---: |
| 1,000 | 506.5 (491–651) | 1,899 (1,794–3,103) | 10/10 |
| 50,000 | 530 (502–575) | 1,920 (1,777–2,084) | 10/10 |
| 100,000 | 545.5 (514–660) | 2,054.5 (1,888–2,578) | 10/10 |

The 100k minus 1k difference was 39 ms for TotalTime and 155.5 ms for observed cover availability. The second metric triggered a follow-up at 50k. A single screenshot took a median 248 ms over 12 idle samples, plus a 40 ms pause between unsuccessful polls during the benchmark. The two endpoints were measured on opposite sides of an emulator data reset. The apparent cover gap requires finer timing to attribute to library size.

Three additional traced 50k launches spent 32–52 ms in activity creation and 21–49 ms binding the application. Main-thread waits for drawing reached 144–203 ms, and the longest RenderThread frame per launch took 362–381 ms. This did not identify 100 ms of deferrable application initialization. Keep startup behavior unchanged and use frame-level measurements on physical hardware before revisiting it.

The local run archive `perf-results/index/android-results.tar.gz` contains the raw benchmark TSVs, frame stats, logs, test XMLs, traces, failed harness attempts and analysis scripts. This directory is ignored by Git. The scripts inside the archive assume a disposable lab device and can clear app data. Use the instructions above for a new run.
