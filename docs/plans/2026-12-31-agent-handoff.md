# LiteGallery handoff for the next AI agent

2026-12-31, Asia/Taipei. Continue in Traditional Chinese with the user. This document is in English by request.

**Follow-up after the original handoff.** The user chose to proceed with implementation and schedule longer validation by Git revision. Read the [revision matrix](performance-validation-backlog.md), [selection report](../media-selection.md) and [system trash report](../media-trash.md) first. Phase 04 includes selection, bounded sharing, batch favorites and system trash (04D1). The [local App Trash report](../private-trash.md) covers single-file recovery (04D2a). Private batch actions remain off. Test real storage and interrupted moves before considering expansion. Keep this path separate from Android consent. **Never install the older app over a v3 trash database.** The old helper would drop the table on downgrade. Restore independent pre-upgrade snapshots. Room stayed at v9 through Phase 04. Use disposable media for all mutation tests. Run the exact 100,000-item regressions **before** adding trash fixtures, then discard the emulator overlay. Phase 03 and 04 performance acceptance remains open. An earlier bundle, APK or remote tracking branch can predate these commits. Check the latest code hash in the matrix before resuming.

**Phase 05 update.** [Saved searches](../saved-searches.md) now use Room v10. The app can save and reopen local filters from the results screen or a folder. A date preset keeps its original interval and time zone. Do not install a v9 build over a v10 database. Recreate an independent pre-upgrade fixture for comparisons. [Smart albums](../smart-albums.md) use the same row and the existing `showAsAlbum` flag. Observe a bounded page only while My albums is in the foreground. Removing a shortcut keeps the rule. Next implement 05C1, a large-file filter from the home storage tile. The current “> 100 MB” filter actually includes 100 MiB. Keep the inclusive byte boundary and fix its label when adding presets. Leave membership tables to 05D. Run the saved-search device cases on the 100,000-photo fixture with the permission change last. No performance gate was closed by these functional tests.

## Recover the correct checkout first

The working branch was `master`, **56 commits ahead of the local tracking ref `origin/master` before this handoff**. The tracked base was `ac67ff589696e982fd7e2e8249c01fe037d17dbc`. No push was performed. A fresh clone from the server alone may miss these commits. Transfer the repository including `.git` or use a verified Git bundle. Keep the original checkout until the new one is verified.

If you received the bundle, run the following from its directory with an unused destination. Skip this step if the complete working tree and Git history were already transferred.

```sh
git clone -b master ./LiteGallery-master.bundle LiteGallery
cd LiteGallery
git bundle verify ../LiteGallery-master.bundle
```

The bundle carries the committed history of `master`. It excludes untracked files, local SDK configuration, SSH credentials and VM state. A clone from the bundle points `origin` at the bundle file. Confirm the intended upstream with the user before changing remotes.

```sh
git status -sb
git log -4 --oneline
git merge-base --is-ancestor 0de76e5 HEAD
git merge-base --is-ancestor 8ac73c2 HEAD
git merge-base --is-ancestor dc4bb73 HEAD
git merge-base --is-ancestor f2f542c HEAD
test -f docs/favorite-grid-performance.csv
```

If any ancestry check fails, locate the transferred checkout before changing code. Avoid resetting to the remote branch. The user authorized local commits when ready. Keep pushes separate unless requested.

| Commit | What to inspect |
| --- | --- |
| `cb938f0` | Viewer favorite controls and Home collection |
| `fe63041` | Pre-grid reference revision and performance report |
| `0de76e5` | Local album and search badges, menu, undo and regression tests |
| `8ac73c2` | Grid acceptance notes, raw measurements and updated plans |
| `4541429` | Phase 04 selection, verified sharing and batch favorites including follow-up safeguards |
| `dc4bb73` | Phase 04D1 batch trash, including the MediaStore generation and activity recreation fixes. Compare against `4541429`. The intermediate commit `c1029ce` has no UI |
| `d4453f3` | Same app as `dc4bb73`. Use this revision to rerun the device suite with the Favorites dialog matcher fix |
| `f2f542c` | Phase 04D2a local App Trash journal, v1/v2 migration, restore and expiry safeguards. Compare with `d4453f3` on independent snapshots |
| `69e0bed` | Same app as `f2f542c`. Use the updated MediaStore stability check for system trash device tests |
| `2859ae2` | Phase 05A, Room v10 and versioned search rules. Compare with `69e0bed` |
| `b887450` | Phase 05B1, save, preview, reopen, edit, rename, delete and manage unavailable scopes. Compare with `2859ae2` |
| `f6db4b3` | Phase 05B2, paged shortcut query and guarded visibility updates. Room remains v10 |
| `9e116a2` | Phase 05B2, smart album library and device tests. Compare with `b887450` for the complete feature |

## Deferred Phase 03 acceptance, item 4C

Start with the [roadmap and shared gates](2026-12-28-roadmap.md), [Favorites checklist](2026-12-28-03-favorites.md), [latest report](../favorite-grid.md) and [91 raw samples including warmups](../favorite-grid-performance.csv). Items 1, 2A, 2B, 3A, 3B, 4A and 4B are complete. **4C remains open.** Source expansion in 2C, backup evaluation and rollback checks also remain open.

1. [ ] Verify the checkout, test host, device serial, fixture counts, permissions and matching app/test APKs. Run the two grid smoke tests below before a long run.
2. [ ] Compare sustained browsing and search for equal durations with 0, 100, 10,000 and 100,000 favorites on 100,000 local photos. Start with a short rehearsal. Repeat with a 30-minute observation window per workload and a low-memory profile. Record PSS, Java/native heap, GC, descriptors, retained activities and snapshots during use and after leaving. Track wrong thumbnails, stale stars, crashes, ANRs and OOMs. Investigate growth across repeated cycles. Keep forced GC and heap dumps outside timed scrolling.
3. [ ] Repeat Home Favorites opening for all four sizes. Report distributions of first submission, first usable thumbnail and final sorted list separately. The previous collection-size check was one sample per size. Recheck short and long normal album scrolling on a physical device where available. Keep the mixed 10,000-favorite finding visible.
4. [ ] Compare first index creation against `fe63041` from equivalent clean snapshots. Separate pre-granted and interactive permission flows. The isolated `firstIndex` test builds its own Room instance and bypasses the production singleton open callback. Include a real fresh-install run to capture that cost. Collect at least five runs per condition for median and at least twenty for formal P95.
5. [ ] Cover real video favorites through Viewer, album, search, Home, undo, playback return, rename, trash, restore and permanent deletion. Check the database, file identity and UI after each operation. Run video-only Home search separately. Exercise permission narrowing and recovery, multiple volumes and provider-specific restore IDs without broadening the current identity rules.
6. [ ] Update the reports, raw samples and checklist with commands, revision, fixture, failures and limitations. Keep gates open where evidence is missing. Commit independently verified changes.

## Machine and test environment

The previous development machine had only 2 GB RAM. Check the new machine's limits. The user authorized editing locally, syncing source to the designated remote host, compiling and testing there, and using KVM VMs and emulators. The user also authorized full memory snapshots for this investigation. Use synthetic media and keep dumps and credentials out of Git.

The previously authorized SSH command was `ssh -i /root/.ssh/id_ed2551_temp root@146.71.113.26`. The key may be absent on the new machine. Use the user's provisioned credentials. No private key is stored here. The host offered `kvm-vm` and a guest helper. Inspect the environment before reuse.

```sh
# On the remote host, if this existing helper is present
/root/lg-search/guest 'source ~/env; cat ~/p1-change-root; adb devices; emulator -list-avds'
```

The previous guest was `lg-search`. Guest setup used `~/env`, `~/functions.sh` and a scratch directory named by `~/p1-change-root`. Its `build/` directory was a source copy. Treat these as historical hints. Verify source hashes and prefer a new scratch directory over overwriting an existing run. The old read-only AVD was stopped and the existing VM was left in place. No emulator needs to be resumed. Previous AVD settings were `lg`, Android 14, 4 cores, 4 GiB, 720 × 1280, 320 dpi with animations off. Use a dedicated disposable emulator, select its serial explicitly and verify it before changing permissions or data.

Run from the project root on the build machine. Use `--offline` only when dependencies are cached. Keep compilation separate from timed runs.

```sh
bash ./gradlew --max-workers=3 --console=plain \
  :app:testCoreDebugUnitTest :app:testPlusDebugUnitTest \
  :app:assembleCoreDebug :app:assembleCoreDebugAndroidTest \
  :app:assemblePlusDebug :app:assemblePlusDebugAndroidTest \
  :app:assembleCoreRelease :app:assemblePlusRelease
```

For the following Plus Debug smoke tests, install the matching app and androidTest APKs. Use an empty favorites table, full image and video access, and exactly one indexed album at `/storage/emulated/0/Pictures/LiteGalleryBench` with 100,000 synthetic JPEGs. The tests modify disposable fixture state. Keep video and multi-album soak fixtures separate. Verify the runner output and logs because opt-in tests can be skipped.

```sh
pkg=org.iurl.litegallery
runner="$pkg.test/androidx.test.runner.AndroidJUnitRunner"
for method in badgesFollowRowsAcrossAlbumSearchAndUndo fastDragOnlyMarksTheSettledSearchWindow; do
  adb shell am instrument -w -e favoriteFlow 100000 \
    -e class "$pkg.FavoriteFlowTest#$method" "$runner"
done
adb shell am instrument -w -e p0Images 100000 -e p0Motion fixed \
  -e class "$pkg.P0RegressionTest#indexedScroll" "$runner"
adb logcat -d -s FavoriteBadges:D P0Bench:I FavoritePerf:I
```

Use `p0Motion=fixedLong` for a longer fixed path and `-e p0Memory true` for a separate post-scroll memory diagnostic. See [browsing fixtures](../p0-browsing.md), [soak harness](../../scripts/search-soak.sh), [search measurements](../search-performance.md) and [large-album measurements](../large-album-performance.md). Inspect harness prerequisites before using `bash scripts/search-soak.sh pair 1800 100000 300`. The harness alone does not seed favorites or exercise every Favorites screen. Follow the [grid report](../favorite-grid.md) for controlled seeding. Never clear a user's library or database to satisfy a test precondition.

## Results and pitfalls to preserve

- Core 412 and Plus 507 unit tests passed. Both variants built Debug, Release and instrumentation APKs. Core Debug and Release had neither INTERNET nor ACCESS_NETWORK_STATE. Device tests used Plus Debug on the photo emulator.
- Matched streamed Release installs measured 567.5 ms before and 581 ms after, +2.38% against the 3% cold-start median limit. Use `adb install --no-incremental -r -t` on both signed test builds. Automatic installation chose different modes and produced a misleading 557 versus 719.5 ms comparison. Alternate build order, warm up each block and measure at least ten cold launches per variant.
- The first-index and normal-scroll regression limit is 5%. Fixed 7,200 px scrolling with no favorites stayed at 32 ms median of run P95s. The first 10,000-favorite group measured 36 ms versus the empty baseline of 32 ms, +12.5%. Repeating with identical 10,000-favorite data in old/new/new/old order gave 34 versus 33 ms over six runs each. Janky frames increased by 0.13 percentage points. Preserve both findings. Run at least ten short and ten long trials per variant under matched conditions.
- Home `IMG` search on 100,000 photos submitted 128 rows in 161 ms median, maximum 200 ms across ten runs. Target median is at most 200 ms for both common photo and video-only searches. First submission and thumbnail rendering are separate measurements.
- System trash cleanup can advance MediaStore generation several seconds after the operation returns. Two immediate follow-up runs failed to resolve a star. Room was at 5316 while MediaStore was at 5319. The favorite survived. Reopening and synchronizing restored it. A separate observation showed 5373 advancing to 5376. Wait for a stable source before independent tests and verify the generation again. Avoid hard-coded sleeps in production. The deterministic regression `FavoriteChangesDeviceTest#unrelatedChangeBlocksStaleEditsUntilIndexRefresh` uses `-e favoriteChanges true`. It passed, as did the grid and drag tests after synchronization. Recovery during a live screen can still require an explicit refresh.

## Code boundaries

Start in [GridFavorites](../../app/src/main/java/org/iurl/litegallery/GridFavorites.kt), [MediaGridPresenter](../../app/src/main/java/org/iurl/litegallery/MediaGridPresenter.kt) and [FavoriteRepository](../../app/src/main/java/org/iurl/litegallery/FavoriteRepository.kt). See [data model](../favorites.md), [file changes](../favorite-changes.md) and [Viewer](../favorite-viewer.md). Room stores favorites independently of the rebuildable index. Preserve source, generation, identity and permission checks. Unverifiable items stay hidden and their records survive. Current support is local, API 30+, one primary volume, and verified media access. NAS, partial selection and ambiguous volumes remain excluded.

Room checks for any favorites once at open. Empty collections issue zero viewport reads. The grid waits 220 ms after motion, batches at most 128 visible rows and refreshes an idle grid immediately after edits. The Favorites collection reuses verified results. Avoid per-bind queries, background scans, a second resident library, new indexes or dependencies without measurements, and network permissions in Core. If badge rendering causes a confirmed regression, disable the two grid entry points first and preserve Viewer, Home and all user data.
