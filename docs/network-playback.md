# Network playback checks for LiteGallery Plus

`NetworkPlaybackTest` runs the real viewer against read-only SMB and NFSv3 shares. It skips unless the instrumentation argument `share` is set to `smb` or `nfs`. Use a dedicated Android emulator with no existing saved connection for the test protocol on `10.0.2.2`. The test creates a temporary guest or NFS connection and removes it on exit.

Add `-e shortcutRoute true` to exercise folder shortcuts with the same playback checks. This option also verifies that each photo and video retains the selected connection in its path. See the [shortcut checks](nas-shortcuts.md) for the separate UI and identity tests.

## Test setup

The reference run used Plus Debug on Android 14 x86_64 with 3 virtual CPUs, 3 GiB RAM, a 720 × 1280 display at 320 dpi, KVM and SwiftShader. The emulator and both file servers ran in the same Debian 12 VM. Samba served a guest share called `lg`. Linux NFS exported `/srv/lg` with non-privileged client ports allowed. Both shared the same files and were accessible only via loopback. The emulator reaches the host loopback at `10.0.2.2`.

In a new, empty share directory, create the following test files with Python 3, Pillow and FFmpeg.

```sh
mkdir photos videos
python3 - <<'PY'
from PIL import Image
import random
random.seed(153)
for i in range(6):
    w, h = (4032, 3024) if i % 2 == 0 else (3024, 4032)
    image = Image.frombytes("L", (w, h), random.randbytes(w*h))
    image.point(lambda p: p/3+75).convert("RGB").save(f"photos/photo {i}.jpg", quality=89)
PY
ffmpeg -f lavfi -i testsrc2=size=1280x720:rate=30 \
  -f lavfi -i anullsrc=channel_layout=stereo:sample_rate=48000 \
  -t 120 -pix_fmt yuv420p -c:v libx264 -preset ultrafast -threads 3 \
  -b:v 7M -g 60 -c:a aac videos/tail.mp4
ffmpeg -i videos/tail.mp4 -c copy -movflags +faststart videos/fast.mp4
```

The two MP4s have the same streams. The first has its index at the end, the second at the beginning. Keep exactly these two clips in `videos` for the page-switch check. For the constrained profile, apply Linux `tc netem` on the emulator host to TCP responses from ports 445 and 2049 only, with 20 ms delay and a 40 Mbit/s rate limit. Leave portmapper, mountd and adb traffic unaffected. Disable system animation scales and use a fresh app data directory for each cold run.

The reference VM had no existing loopback traffic shaping. On a dedicated VM with this setup, the following commands enable the profile. Remove it with `sudo tc qdisc del dev lo root` after testing.

```sh
sudo tc qdisc add dev lo root handle 1: prio
sudo tc qdisc add dev lo parent 1:3 handle 30: netem delay 20ms rate 40mbit limit 5000
for port in 445 2049; do
  sudo tc filter add dev lo protocol ip parent 1: prio 1 u32 \
    match ip sport "$port" 0xffff flowid 1:3
done
```

## Run

From the project root, with one test emulator connected, run the following for each protocol. Use `share=nfs` for NFS.

```sh
bash gradlew installPlusDebug installPlusDebugAndroidTest
share=smb
adb shell pm grant org.iurl.litegallery android.permission.READ_MEDIA_VIDEO
adb shell pm grant org.iurl.litegallery android.permission.READ_MEDIA_IMAGES
adb logcat -c
adb shell am instrument -w -e share "$share" \
  -e class org.iurl.litegallery.NetworkPlaybackTest \
  org.iurl.litegallery.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -d -s NetworkPlayback:I
```

On the Samba server, use `smbstatus -L` while a video is playing to check for leftover JPEG handles. For offline coverage of short reads, large offsets, EOF and read sizes, run `bash gradlew testPlusDebugUnitTest --tests '*RemoteDataSourceTest'`.

## What the measurements mean

- Folder scans include connection setup on the first access. The viewer receives the scanned list via the normal folder cache. Viewer times exclude the scan and app process launch.
- Photo timing ends when the selected page has a drawable. The pager may already have preloaded an adjacent page. Moving back to the first photo exercises the cache.
- The video opens paused. The test records time to a decoder output frame and to Media3 READY, then shows the controls and clicks play. `playMs` ends when the test can observe playback advancing on the main thread. It includes UI scheduling and rendering delays. The media clock can already be advancing during this interval.
- Each clip gets five 21-event drags, one paused and four playing. The test sends touch events to the actual seek bar and checks the final time and playback state. `dragP95Ms` measures main-thread dispatch and handling per event within one drag. It does not measure screen refresh rate. Seek times start at finger release and end at the first-frame callback or at READY with the expected position and play state.
- Additional checks cover canceling a drag, four quick successive seeks, pausing during buffering, photo and video zoom, a 12-second playback sample and switching between the two videos and back. Performance depends on network conditions, encoding and the emulator renderer.

## Reference results

The constrained profile compares commit `cee3c3b` with the updated player. Each column represents one run with app data cleared. Times are in milliseconds. The first clip in every run was `tail.mp4`, so differences between clips include renderer and decoder warm-up.

| Metric | SMB before | SMB after | NFS before | NFS after |
| --- | ---: | ---: | ---: | ---: |
| Scan six JPEGs, including first connection | 778 | 779 | 2239 | 1688 |
| Open first JPEG, about 6 MB | 3212 | 3282 | 3703 | 2904 |
| Next five photos, median | 1603 | 1633 | 2103 | 1714 |
| Tail index, first frame | 1098 | 1231 | 1336 | 1327 |
| Tail index, READY | 2318 | 1984 | 2720 | 2157 |
| Tail index, play click to observed advancement | 1584 | 1524 | 1018 | 1198 |
| Front index, first frame | 853 | 917 | 1060 | 844 |
| Front index, READY | 2020 | 1267 | 2197 | 1259 |
| Front index, play click to observed advancement | 136 | 492 | 112 | 574 |
| Median of per-drag 95th percentile dispatch times | 45 | 27.5 | 39 | 27 |
| Worst single touch event | 181 | 162 | 209 | 125 |
| Release to first frame, median of ten seeks | 865.5 | 712 | 877.5 | 859 |
| Release to READY, median of ten seeks | 1286 | 772 | 1270 | 901 |
| Release to READY, slowest of ten seeks | 1509 | 996 | 1446 | 1275 |

The updated player reached READY sooner and recovered faster after seeking. First-frame time varied. SMB photo display did not improve in this run. The first play click still coincided with a long renderer stall on SwiftShader. Android reported render times of 1,514 ms for SMB and 1,200 ms for NFS when showing the controls and starting playback. The second play click took longer to observe than in the baseline for both protocols. Individual touch events also exceeded a frame budget. These timings cannot establish smooth 60 Hz interaction on a physical device.

- In the baseline, pausing during a seek left playback enabled for both protocols and both clips. The updated player stayed paused at the requested position. Six JPEG handles remained open on Samba during baseline video playback. After the fixes, one-second samples during sustained playback showed only the current video open, including after interrupting several pending SMB requests.
- In the two short startup samples the baseline reported no decoder drops. The updated run reported zero dropped frames across the two SMB starts and one across the NFS starts. After rapid seeks, the additional 12-second sample advanced 11.947 seconds over SMB and 11.959 seconds over NFS with zero reported drops on either. Reopening the first photo took 200 ms over SMB and 203 ms over NFS.
- The baseline measured the original photo and video sequence with the pause result logged. The updated test also asserts the corrected pause behavior and adds cache, zoom, rapid-seek, sustained-play and page-switch checks. Run repeated trials on target hardware for device-specific performance decisions.

### Unthrottled check

Both protocols passed the additional run without traffic shaping, including cancelling a drag, replaying the previous clip and zooming. Median release to READY was 671.5 ms over SMB and 645.5 ms over NFS. The slowest individual touch event took 316 ms over SMB and 215 ms over NFS. With 1,000 extra text files alongside the six JPEGs, the NFS client found all six photos and the server recorded multiple READDIRPLUS calls. The unthrottled NFS check preceded the last SMB-only handle fixes. Both constrained checks and the unthrottled SMB check used the final APK.

### Local index regression check, 2026-12-27

Both protocols passed `NetworkPlaybackTest` on [build C](large-album-performance.md#android-results-2026-12-27). The primary Android 14 emulator used four virtual CPUs and 4 GiB RAM, with no concurrent compilation, no other running emulator and no traffic shaping. The VM hosted both shares using the fixtures above. Each protocol ran once, with ten seeks across the two clips. Hardware and load differed from the earlier constrained comparison.

| Metric, ms | SMB | NFS |
| --- | ---: | ---: |
| Six-photo scan with first connection | 631 | 1,610 |
| First JPEG / median next five / back to first | 3,500 / 849 / 219 | 2,103 / 732 / 217 |
| First frame, tail / front index | 1,669 / 1,025 | 1,326 / 1,098 |
| READY, tail / front index | 2,400 / 1,029 | 1,571 / 1,248 |
| Play click to observed advancement, tail / front | 1,701 / 617 | 2,013 / 373 |
| Median per-drag dispatch P95 / worst touch | 35.5 / 287 | 37.5 / 228 |
| Median release to first frame | 644.5 | 584 |
| Median / slowest release to READY | 671 / 804 | 598 / 935 |

Paused seeks stayed paused. The test also verified cancel, rapid seeks, zoom and switching clips. During the 12-second playback samples the media clocks advanced 11,975 ms on SMB and 11,984 ms on NFS, with zero reported drops. The shorter startup samples reported one dropped frame across the SMB clips and two across the NFS clips. Individual touch delays still exceeded 200 ms. A separate lower-memory emulator running alongside compilation also passed both protocols, with longer first-frame delays. These emulator runs cannot establish smooth dragging on a phone over Wi-Fi.
