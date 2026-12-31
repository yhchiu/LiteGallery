# LiteGallery

A lightweight, fast, and privacy-first gallery app for Android that helps you browse and manage your photos and videos.

## Screenshots

Light theme

| Home | Folder | Viewer | Settings | Themes |
| :---: | :---: | :---: | :---: | :---: |
| <a href="docs/screenshots/light/01_home.png"><img src="docs/screenshots/light/01_home.png" width="160" alt="Home (light)"></a> | <a href="docs/screenshots/light/02_folder.png"><img src="docs/screenshots/light/02_folder.png" width="160" alt="Folder (light)"></a> | <a href="docs/screenshots/light/03_viewer.png"><img src="docs/screenshots/light/03_viewer.png" width="160" alt="Viewer (light)"></a> | <a href="docs/screenshots/light/04_settings.png"><img src="docs/screenshots/light/04_settings.png" width="160" alt="Settings (light)"></a> | <a href="docs/screenshots/light/05_themes.png"><img src="docs/screenshots/light/05_themes.png" width="160" alt="Themes (light)"></a> |

Dark theme

| Home | Folder | Viewer | Settings | Themes |
| :---: | :---: | :---: | :---: | :---: |
| <a href="docs/screenshots/dark/01_home.png"><img src="docs/screenshots/dark/01_home.png" width="160" alt="Home (dark)"></a> | <a href="docs/screenshots/dark/02_folder.png"><img src="docs/screenshots/dark/02_folder.png" width="160" alt="Folder (dark)"></a> | <a href="docs/screenshots/dark/03_viewer.png"><img src="docs/screenshots/dark/03_viewer.png" width="160" alt="Viewer (dark)"></a> | <a href="docs/screenshots/dark/04_settings.png"><img src="docs/screenshots/dark/04_settings.png" width="160" alt="Settings (dark)"></a> | <a href="docs/screenshots/dark/05_themes.png"><img src="docs/screenshots/dark/05_themes.png" width="160" alt="Themes (dark)"></a> |

Screenshots are generated with [`scripts/screenshots.sh`](scripts/screenshots.sh). Demo photos are from [Pexels](https://www.pexels.com) ([credits](docs/screenshots/CREDITS.md)).

## Editions

LiteGallery builds in two product flavors, so you can choose your own feature/trust trade-off:

| Edition | Network | Use it if |
| --- | --- | --- |
| **Core** (default) | **None** — declares no `INTERNET` permission and bundles no networking code | You want a provably offline, network-free gallery |
| **Plus** | Adds optional **SMB / NFS** network-share browsing/streaming (requests `INTERNET`) | You need to view media from a NAS, Windows share, or NFS NAS export |

Both editions share all local-gallery functionality; only the optional network-share features (SMB and NFS) — and the network permission they require — are exclusive to **Plus**.

## Privacy First

**The Core edition works offline.**
- ✅ **No internet permission** - The Core build declares no `INTERNET` permission, so it cannot make network connections
- ✅ **No background services** - No sneaky background activities
- ✅ **Only storage permissions** - We only access what's necessary to show your media
- ✅ **No ads, no tracking** - 100% ad-free and tracker-free
- ✅ **No data collection** - Your browsing history stays on your device. Settings exports exclude saved positions and the switch that enables them.
- ✅ **Offline-only** - Works completely offline, no server connections ever

When you choose **Share**, Android grants the receiving app temporary read access to the selected media. The receiving app can save a copy or send it elsewhere.

> The **Plus** edition adds opt-in SMB / NFS network-share support and therefore requests the `INTERNET` permission. If a verifiable network-free build matters to you, use **Core**.

## Features

### Media Browsing
- **Folder-based organization** - Browse your media files organized by folders
- **Multiple view modes** - Switch between Grid, List, and Detailed views
- **Flexible sorting** - Sort by date or name, in ascending or descending order
- **Fast media scanning** - Quickly scan and display all your media files

### Select and manage local media
Long-press a photo or video, or choose **Select items** in a local album, search results or Favorites. Once all results load, **Select all** covers the current filtered list. Tap individual items to exclude them. The toolbar shows the count and size. Leaving the screen or rotating clears the selection.

Share up to 100 verified items at once. If Android cannot verify every item or the request is too large, refresh the list or choose fewer items. On Android 11 and later, you can also add or remove favorites in batches on a single primary storage volume with verified access. Cancelling keeps completed batches. Removing favorites leaves the files in place.

On Android 11 and later, choose **Move to Trash** in the selection menu to move verified items on the primary volume to the system trash. Review the item count and the number of possible Android prompts. Each request covers at most 100 items. Declining a prompt stops the remaining requests. Earlier batches stay in **Trash Bin**, where you can restore them before they expire. If the library changes, refresh and select the remaining items again. See the [batch trash checks and limits](docs/media-trash.md).

For a single local file handled by **App Trash**, LiteGallery saves the restore information before renaming the file in its original folder. Open Trash Bin to check an interrupted move. Automatic cleanup applies only to verified local files. Entries from older versions and documents need manual removal. If a storage device is unavailable, reconnect it before opening Trash Bin again. The [App Trash recovery notes](docs/private-trash.md) cover storage limits and database upgrades.

### Remember where you stopped
On Android 11 or later, open **Settings → Display Settings → Remember position in each folder**. This is off by default. It works in indexed local folders on a single primary storage volume with full access to photos or videos. After you scroll and let the view settle, the app saves the first visible item when you leave. Touching the grid cancels a pending jump.

While the feature is on, use the folder's overflow menu to clear its saved position. Turning the feature off keeps existing positions. You can still clear all of them in Display Settings. See [supported folders and test results](docs/folder-positions.md).

### Search and filters
- Tap **Photos** or **Videos** in the home overview to browse everything of that type you can access locally. Tap **Folders** to search the loaded folder names. The shortcuts become available when indexing finishes.
- On the home screen, tap Search and submit a filename or combine filters. Use `*` as a wildcard, for example `IMG*` or `*.jpg`. Tap **All media** to switch to folder names.
- Filter by media type, modified date or size. **More filters** lets you choose one folder, an extension, video length, minimum resolution or orientation. Dimensions and duration come from the existing local index. Unknown values are excluded when a filter requires them.
- Open a photo as soon as it appears. When the rest of the results are ready, swipe through the matches. In a folder, clear search to return to the full album.
- Folder searches update after a short pause for up to 5,000 items. Submit the query manually in larger albums. Resolution, orientation and video length filters in a folder require a verified local index.
- Choose **Save search** from the menu in local search results or a filtered local folder. From the home menu, open **Saved searches** to preview, run, rename or delete a rule. Edit the results and save again under a new name to keep both. Date presets keep their original dates and time zone. A folder rule requires full media access.
- To make a [smart album](docs/smart-albums.md), select a saved search and tap **Show as smart album**. Open **My albums** from the home menu and tap an album to run it. Use the menu beside its name to remove the shortcut and keep the saved search.
- Tap the total size on the home screen to find **Large files**. Open the modification timeline from the menu to browse by month and jump to a day. Both filters can be saved.
- In a local folder or result grid, select items and choose **Add to album**. A [manual album](docs/manual-albums.md) keeps links to verified files on a single primary volume (Android 11 or later). Removing a link or deleting the album keeps the files and their favorite status. Moving items to the trash affects the files themselves.
- In Plus, submit a name to filter the current SMB or NFS listing. Search uses the entries already loaded and does not scan subfolders.

### Media Viewing
- **Image viewer** - View images with smooth zooming and panning
- **Video player** - Play videos with customizable gesture controls
- **Fullscreen mode** - Immersive viewing experience

### Network Shares (Plus edition)
- **SMB browsing** - Browse photos and videos on SMB / Windows network shares
- **NFS browsing** - Browse photos and videos on NFSv3 exports (auto-lists server exports; the NAS must allow connections from non-privileged ports)
- **Streaming playback** - Stream videos directly from a share with seek support
- **Saved servers** - Use a guest or named SMB account, or an NFS export with optional UID/GID.
- **Favorite folders** - Open a saved SMB share or NFS export and tap the star to save the current folder. Rename, reorder, or remove shortcuts without changing the server. If a connection disappears, select a replacement before opening the shortcut.
- **SMB passwords** - Save an encrypted password using Android Keystore, or choose **Connect once** for a share. If saving fails, you can retry or connect just for this visit. Returning to the server list ends a one-time login.
- **Upgrading** - Open Network Shares to migrate older saved passwords. If the device cannot protect an old password, the saved connection is kept and you will be asked to enter the password again. A storage error means migration could not be confirmed. Restart and check the saved servers. Settings exports exclude server credentials.

### File Management
- **Quick rename** - Easily rename files with prefix/suffix shortcuts
- **Rename history** - Access recently used names for faster renaming
- **Settings backup/restore** - Export and import your app settings

### Customization
- **Theme options** - Choose between Light, Dark, or Auto (follow system) themes
- **Color themes** - Multiple color themes to personalize your experience
- **Customizable gestures** - Configure video player gestures for tap, double-tap, and swipe actions
- **Adjustable zoom levels** - Set maximum zoom scale for images
- **Customizable action bar** - Personalize your action bar options

### Privacy & Permissions
**Minimal permissions for maximum privacy:**
- **Core edition — storage permissions only** - No network, camera, microphone, location, or any other invasive permissions
- **Required permissions**:
  - 📷 Read Media Images (Android 13+) - To display your photos
  - 🎥 Read Media Video (Android 13+) - To display your videos
  - 📁 Read External Storage (Android 12 and below) - To access your media files
  - 📂 Manage External Storage (optional) - Only if you want to access non-media folders
- **Plus edition** additionally requests `INTERNET` and `ACCESS_NETWORK_STATE`, used solely for SMB / NFS network shares.

**Core edition: no hidden permissions, no background access, no internet connection.**

## Requirements

- Android 7.0 (API level 24) or higher
- Storage permissions for accessing media files

## Installation

### Build from Source

Build requirements:

| Tool | Version |
| --- | --- |
| JDK | 17 or newer (Android Studio's bundled JDK works) |
| Android SDK | Platform 36 (`compileSdk 36`); Android Gradle Plugin downloads the build tools it needs |
| Gradle | 8.14.3, downloaded by the wrapper (`./gradlew`) |
| Android Gradle Plugin / Kotlin | 8.13.2 / 2.2.21 (set in `build.gradle`) |
| Android Studio | A version that supports Android Gradle Plugin 8.13 |

For command-line builds, point Gradle at the SDK with `ANDROID_HOME` or a
`local.properties` file containing `sdk.dir=/path/to/Android/Sdk`.

1. Clone the repository:
```bash
git clone https://github.com/yhchiu/LiteGallery.git
cd LiteGallery
```

2. Open the project in Android Studio

3. Build the project:
   - Click **Build > Make Project** or press `Ctrl+F9` (Windows/Linux) or `Cmd+F9` (Mac)

4. Run on device/emulator:
   - Click **Run > Run 'app'** or press `Shift+F10` (Windows/Linux) or `Ctrl+R` (Mac)

### Select an Edition in Android Studio

LiteGallery variants combine one product flavor (`core` or `plus`) with one build type (`debug` or `release`):

| Variant | Use it for |
| --- | --- |
| `coreDebug` | Running/debugging the network-free Core edition |
| `plusDebug` | Running/debugging the Plus edition with SMB/NFS support |
| `coreRelease` | Building a release APK/AAB for the network-free Core edition |
| `plusRelease` | Building a release APK/AAB for the Plus edition with SMB/NFS support |

To switch editions in Android Studio:

1. Open **View > Tool Windows > Build Variants**.
2. In the `app` module row, open the **Active Build Variant** dropdown.
3. Choose `coreDebug` or `plusDebug` before clicking **Run**.
4. If the variants are missing, click **Sync Project with Gradle Files** and reopen the Build Variants panel.

### Build APK

LiteGallery has two product flavors: **core** (network-free) and **plus** (adds SMB/NFS).

```bash
# Network-free edition (declares no INTERNET permission)
./gradlew assembleCoreRelease    # -> app/build/outputs/apk/core/release/

# Edition with SMB/NFS network shares
./gradlew assemblePlusRelease    # -> app/build/outputs/apk/plus/release/
```

`./gradlew assembleRelease` builds both flavors at once. In Android Studio, pick
`coreDebug` or `plusDebug` in the **Build Variants** panel to run a specific edition.

## Testing and Coverage

LiteGallery uses JVM and Robolectric tests under `app/src/test` and `app/src/testPlus`. Opt-in instrumentation tests under `app/src/androidTest` and `app/src/androidTestPlus` cover [search](docs/search-performance.md), [large albums](docs/large-album-performance.md) and [network playback](docs/network-playback.md). The [P0 validation report](docs/p0-validation.md) covers credential migration, one-time sign-in, storage permissions, home-to-results timings and the [search soak test](scripts/search-soak.sh).

The [P0 follow-up](docs/p0-search-overlap.md) compares initial search scheduling, first-time indexing and scrolling on the 100,000-photo fixture. It separates the first batch submitted to the grid from the first visible thumbnail.

The [grid rendering report](docs/first-screen-performance.md) covers thumbnail clipping, first-frame timing, short and long scroll checks, and Viewer recovery when Android destroys the folder screen during loading. The [memory and storage report](docs/p0-memory-and-sources.md) compares two 30-minute runs and documents changes to selected photos and removable storage. The [large album and playback report](docs/p0-browsing.md) includes 30-minute album rotation and local video tests, memory diagnostics, and indexing and scrolling measurements. The [album tuning report](docs/p0-album-tuning.md) compares allocations, memory after collection, fixed-distance scrolling, cold starts, and search latency. The [grid sizing report](docs/p0-grid-sizing.md) measures thumbnail preload matches and checks that a closed grid can release an evicted album.

The [home shortcut report](docs/home-quick-filters.md) checks result order, access changes and startup cost on a large library. The [home cover follow-up](docs/home-cover-performance.md) compares first-time indexing and cold starts, with a [single-launch script](scripts/home-cover.sh) for an authorized Debug test device. The [manual search report](docs/search-submission.md) separates the first 128 results, thumbnail pre-draw and complete results on a mixed library.

### Run all unit tests

The project has two flavors (`core`, `plus`), so unit tests run per flavor.
SMB/NFS-related tests live in the `plus` test source set (`app/src/testPlus`) and run
only under `testPlusDebugUnitTest`.

On Windows PowerShell:
```powershell
.\gradlew.bat testCoreDebugUnitTest testPlusDebugUnitTest
```

On macOS/Linux:
```bash
./gradlew testCoreDebugUnitTest testPlusDebugUnitTest
```

HTML test reports are generated per flavor at:
```text
app/build/reports/tests/testCoreDebugUnitTest/index.html
app/build/reports/tests/testPlusDebugUnitTest/index.html
```

Raw JUnit XML files are generated at:
```text
app/build/test-results/testCoreDebugUnitTest/
app/build/test-results/testPlusDebugUnitTest/
```

### Run a single test class or method

Windows PowerShell examples:
```powershell
.\gradlew.bat testPlusDebugUnitTest --tests org.iurl.litegallery.SmbPathTest
.\gradlew.bat testCoreDebugUnitTest --tests "org.iurl.litegallery.MediaUriPathResolverTest.resolveRealPath_returnsFilePathForFileScheme"
```

macOS/Linux examples:
```bash
./gradlew testPlusDebugUnitTest --tests org.iurl.litegallery.SmbPathTest
./gradlew testCoreDebugUnitTest --tests "org.iurl.litegallery.MediaUriPathResolverTest.resolveRealPath_returnsFilePathForFileScheme"
```

### Generate the JaCoCo coverage report

This task builds and covers the `plus` variant (the superset that also includes the SMB/NFS code).

On Windows PowerShell:
```powershell
.\gradlew.bat jacocoTestDebugUnitTestReport
```

On macOS/Linux:
```bash
./gradlew jacocoTestDebugUnitTestReport
```

Coverage outputs:
```text
app/build/reports/jacoco/jacocoTestDebugUnitTestReport/html/index.html
app/build/reports/jacoco/jacocoTestDebugUnitTestReport/jacocoTestDebugUnitTestReport.xml
```

The HTML report is best for local inspection. The XML report is intended for CI systems or coverage dashboards.

### Current unit test focus

The current JVM test suite covers:
- Settings export/import behavior
- Custom theme color resolution and theme helpers
- MediaStore projection builders and URI path resolution
- Trash bin persistence and cleanup behavior
- File-system media scanning helpers
- SMB and NFS path parsing, network server config persistence, NFS export-list RPC encoding, and remote Glide image detection (plus flavor)
- SMB password encryption, per-share logins, and SMB directory listing filters (plus flavor)
- Thumbnail requests (disk cache strategy, preload sizing), adapter position lookups, viewer snapshot hand-off/updates, and path matching (including 50,000-item lists)
- Locale, playback diagnostics, and basic media model behavior

### Remaining test gaps

These areas need additional coverage:
- Activity workflows such as media viewer rename/delete/trash, trash restore/delete selection, settings UI summaries, and folder sorting interactions
- Instrumentation tests for permission flows, Android document/tree URI access, and end-to-end UI behavior on a device or emulator
- MediaStore delete/trash user-action intent flows, especially scoped storage behavior on recent Android versions
- SMB/NFS runtime I/O tests with fakeable client boundaries or a controlled test server
- Larger integration tests around external content URIs, SAF tree grants, and fallback scanning

Some of these gaps can be covered with more Robolectric tests, but the larger Activity and SMB/NFS runtime areas will be easier to test after small production-code refactors that separate UI code from file, MediaStore, and network boundaries.

### Notes

- Robolectric downloads an Android runtime jar the first time the tests run. If that download fails (for example an HTTP 429 from Maven Central), the affected tests fail with `Failed to fetch maven artifact`; run the tests again once it has been cached.
- If Gradle wrapper cache locking fails on Windows with a `.zip.lck` access error, stop Gradle daemons and retry:
```powershell
.\gradlew.bat --stop
.\gradlew.bat testDebugUnitTest
```

### Continuous integration

GitHub Actions workflows in `.github/workflows/`:

| Workflow | Runs | Does |
| --- | --- | --- |
| `unit-tests.yml` | On branch and non-release tag pushes, by hand, or from the release workflow | Runs `testCoreDebugUnitTest` and `testPlusDebugUnitTest` and uploads HTML reports on failure |
| `build-debug-apk.yml` | By hand (**Actions > Build debug APK > Run workflow**; the button appears once the workflow is on the default branch) | Builds the core and plus debug APKs and uploads them as artifacts for 30 days. The optional `ref` input builds another branch, tag, or commit SHA |
| `release.yml` | When a new `vMAJOR.MINOR.PATCH` tag is pushed | Runs unit tests, checks optimized builds, signs both APKs and runs Android 14 smoke tests before publishing the tested files |

Debug APKs from CI are signed with a key generated for each run, so a newer CI
build cannot be installed over an older one: uninstall first.

### Publish a signed release

**One-time setup.** In **Settings > Environments**, create the `release`
environment and add these [environment secrets](https://docs.github.com/en/actions/how-tos/write-workflows/choose-what-workflows-do/use-secrets).
Restrict deployment to version tags and limit who can create those tags.
Use the existing app signing key so users can update installed releases. For a
first release, [create a signing key](https://developer.android.com/studio/publish/app-signing)
and keep a backup outside the repository.

| Secret | Value |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | Base64 of the keystore file, generated with `base64 < /path/to/release.jks \| tr -d '\n'` |
| `ANDROID_KEYSTORE_PASSWORD` | Keystore password |
| `ANDROID_KEY_ALIAS` | Alias of the app signing key |
| `ANDROID_KEY_PASSWORD` | Private key password, even if it equals the keystore password |

**Publish.** From the commit to release, push a new tag with a higher version.
For example, to publish 6.2.0, run

```bash
git tag v6.2.0
git push origin v6.2.0
```

The [Release APKs workflow](.github/workflows/release.yml) publishes
`LiteGallery-core-v6.2.0.apk` and `LiteGallery-plus-v6.2.0.apk` with
automatically generated release notes. If a secret is missing or verification
fails, fix the issue and rerun the failed jobs in Actions.

The signing job has no checkout. The smoke job installs both signed APKs on a
clean Android 14 emulator and drives them with an independent UI Automator
APK. Only the publish job can write a release. It downloads the same artifact
ID that passed the smoke job. Signed candidates are retained for one day.
The workflow stores both R8 mapping files in a separate artifact named
`r8-mapping-<tag>-<commit>` for up to 90 days. Archive it before expiration
if you need to retrace crashes for older versions. Keep each edition's
`mapping.txt` with the exact tag and commit that produced it.

The tag sets `versionName` to `6.2.0-core` or `6.2.0-plus` and `versionCode`
to `60200` (`major * 10000 + minor * 100 + patch`). Use a major version from
1 to 99999 and minor and patch numbers from 0 to 99, without leading zeros.
To check the unsigned build locally, run
`bash gradlew -PreleaseTag=v6.2.0 assembleCoreRelease assemblePlusRelease`.
Omitting `-PreleaseTag` keeps the defaults in `app/build.gradle`.

## Performance Benchmark

See [optimized build validation](docs/phase05-release.md) for the independent
release tests, optional v10 upgrade and read-only share fixtures, and the
100,000-photo Macrobenchmark suite. Run the large fixture on a dedicated
device. Shared CI runners only check build configuration and functional
journeys. Their timings do not enforce the 200 ms search target.

LiteGallery aims to stay smooth with 50,000 photos in one folder.
`scripts/perf-bench.sh` measures that on a real device, so two builds (for
example a baseline commit and a new build) can be compared on the same phone
with the same data.

Requirements:
- `adb` (Android SDK platform-tools) and a device with USB debugging enabled
- ImageMagick (`magick` or `convert`) or Python with Pillow, to make the seed images
- Free storage on the device: roughly 1–2 GB for 50,000 images at the default size (`push` checks before it starts)

```bash
scripts/perf-bench.sh seed                  # 200 seed JPEGs (1280x960) on this computer
scripts/perf-bench.sh push --count 50000    # copy them to Pictures/LiteGalleryBench on the device
scripts/perf-bench.sh run --label baseline  # measure the installed build
# install the other build, then:
scripts/perf-bench.sh run --label fix
scripts/perf-bench.sh compare perf-results/baseline-*.tsv perf-results/fix-*.tsv
scripts/perf-bench.sh clean                 # delete the benchmark album from the device
```

`run` records:

| Metric | Meaning |
| --- | --- |
| `cold_start_ms` | Median `am start -W` TotalTime of the home screen after a force-stop |
| `folder_open_ms` | "Displayed" time of the benchmark folder |
| `folder_first_ms`, `folder_scan_ms`, `folder_ready_ms` | With `--verify-folder`, median times to the first batch, final batch and sorted/grouped list submission |
| `scroll_frames`, `scroll_janky_pct`, `scroll_p50_ms` … `scroll_p99_ms` | `dumpsys gfxinfo` after fast flings down and back up the folder |
| `pss_kb` | Total PSS after the scroll test |
| `viewer_open_ms` | Median "Displayed" time of the viewer, opened from the grid |
| `viewer_fully_drawn_ms` | Median "Fully drawn" time of the viewer after the first photo or video thumbnail renders |
| `viewer_open_samples`, `viewer_fully_drawn_samples` | Number of viewer events captured within the three-second window for each tap |

Notes:
- The folder screen is not exported. With a root shell (an emulator "Google APIs"
  image or a userdebug build) the script opens it directly; on a normal phone it
  asks you to open the `LiteGalleryBench` album and press Enter.
- If the viewer does not open, pass a point on a thumbnail with `--thumb-tap X,Y`.
- Use `--swipe-y 1040,922` for short flings inside the grid on a 720 × 1280
  device at 320 dpi. Longer return flings can trigger pull-to-refresh when the
  grid reaches the first row. Adjust both coordinates for your display.
- On Debug builds with the `FolderPerf` log, `--verify-folder` checks the MediaStore
  count and waits for all expected items before scrolling. It reopens the folder
  on each cold start. See [large-album measurements](docs/large-album-performance.md)
  for the test setup, results and a separate jump-to-row check.
- The seed images are smaller than camera photos. That is fine for comparing two
  builds; use `--size 4000x3000` for a heavier decode test if storage allows.
- Results go to `perf-results/`, which git ignores. See `scripts/perf-bench.sh --help`
  for all options.
- Build a baseline APK with the **Build debug APK** workflow (using an earlier
  commit/tag in `ref`, e.g. `1e3cff7`) or locally from a `git worktree`.

## Roadmap

- [ ] Trash bin functionality
- [ ] Image editing capabilities
- [ ] Slideshow mode
- [ ] Album creation and management

## License

This project is licensed under the GNU General Public License v3 (GPL v3).

Copyright (C) Yu-Hsiung Chiu

## Support

If you find this project helpful, please consider:
- Starring the repository
- Reporting bugs or requesting features via [Issues](https://github.com/yhchiu/LiteGallery/issues)
- Contributing to the project
