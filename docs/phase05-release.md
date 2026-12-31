# 05F　最佳化版本驗證

[計畫](plans/2026-12-31-05f-release-validation.md) · [前次驗收](phase05-performance.md)

## 建置與 APK 檢查

使用 JDK 17、Android SDK 36、Build Tools 36.0.0。先檢查主機的記憶體、swap 及磁碟。低記憶體環境請依序建置，完成後再啟動模擬器。Core、Plus 共用套件名稱，只能一次安裝其中一版。

```sh
bash gradlew --max-workers=2 :app:assembleCoreBenchmark :app:assemblePlusBenchmark \
  :app:assembleCoreRelease :app:assemblePlusRelease :benchmark:assembleBenchmark
bash scripts/check-optimized-apks.sh
bash scripts/test-05f-run.sh
```

[Benchmark](../app/build.gradle) 繼承 Release 的 R8、資源縮減與各版保留規則，使用測試簽章且不可除錯。只有 Benchmark 的 [Manifest](../app/src/benchmark/AndroidManifest.xml) 開放 shell 效能分析。獨立的 [UI Automator 測試 APK](../benchmark/build.gradle) 在自己的程序內執行，能操作使用不同簽章的 App，無需在 Release 中暴露測試入口或套用額外保留規則。

## Release 黑箱驗收

在沒有安裝 LiteGallery、沒有其他媒體的可丟棄英文 Android 14 模擬器執行。使用 720 × 1280、320 dpi、直向、關閉動畫、解鎖，主機安裝 adb、FFmpeg、GNU coreutils。將 ANDROID_SERIAL 設為該模擬器，傳入已簽署的 APK。測完丟棄覆層，勿在個人手機執行。

```sh
driver=benchmark/build/outputs/apk/benchmark/benchmark-benchmark.apk
bash scripts/release-05f.sh "$driver" "$CORE_APK" "$PLUS_APK" "$OLD_CORE_APK" "$OLD_PLUS_APK"
```

- 最後兩個引數一起省略時僅測新裝。升級測試使用有儲存搜尋、收藏與智慧相簿的 v10 版，例如提交 `1aa50b4`。在另一個建置目錄編譯，兩個版本使用相同測試簽章，舊版 versionCode 不得高於新版。透過 UI 在舊版新增收藏與搜尋捷徑，再覆蓋安裝新版驗證保留。新版另跑一次全新安裝。
- [ReleaseJourney](../benchmark/src/main/java/org/iurl/litegallery/benchmark/ReleaseJourney.kt) 使用合成 JPEG、H.264 影片各一。從權限對話框開始，核對兩類數量、名稱搜尋、智慧相簿、重新啟動後的收藏、開圖、資料夾、僅影片篩選、播放時間前進、手動相簿新增與移除成員、系統垃圾桶及還原。結束後核對兩個檔案的 SHA-256。測試工具只解除安裝這次安裝的 App。
- 完整 Plus 測試需在執行前設定 LG_FIXTURE_HOST，指向只供這部測試模擬器存取的唯讀服務。SMB 的訪客分享名稱為 `lg`，NFSv3 匯出 `/srv/lg`，兩者都有 `videos/fast.mp4` 合成長片。測試各自建立連線、選取資料夾、開啟影片並確認時間前進。未提供主機時只跑本機流程。不可將含帳密的網址傳給測試工具。
- 每個指定方法均須完成一項測試。[執行器](../scripts/05f-run.sh) 會拒絕傳輸失敗、零項、略過、未完成及斷言失敗。失敗後先檢查測試畫面，再從新的覆層執行，以免截圖被掃描成額外媒體。

## 效能基準與實機操作

使用專用、解鎖、沒有安裝 LiteGallery 的英文 Android 13 以上測試裝置。依照[合成媒體庫](p0-browsing.md)準備 Pictures/LiteGalleryBench 的十萬張 IMG 照片，另在 Movies/LiteGalleryP0Bench 放 160 支副檔名為 mp4 的合成影片。確認 MediaStore 掃描已完成，等候背景作業穩定。不要在個人手機執行。腳本會安裝指定版本、授予圖片與影片讀取權，成功後解除安裝該 App。若測試失敗，會保留現場供檢查。

```sh
export LG_BENCH_FIXTURE=LiteGalleryBench
driver=benchmark/build/outputs/apk/benchmark/benchmark-benchmark.apk
mkdir -p perf-results
bash scripts/benchmark-05f.sh "$driver" app/build/outputs/apk/plus/benchmark/app-plus-benchmark.apk benchmark perf-results/optimized 5
bash scripts/benchmark-05f.sh "$driver" "$PLUS_APK" release perf-results/release 5
bash scripts/benchmark-05f.sh "$driver" app/build/outputs/apk/plus/debug/app-plus-debug.apk debug perf-results/debug 5
```

請先設定 ANDROID_SERIAL，並以 `bash gradlew :app:assemblePlusDebug` 準備 Debug。輸出目錄每輪使用新名稱。要保留 Perfetto 檔時設定 `LG_KEEP_TRACES=1`，在下一個測試開始前複製到該次輸出目錄。原始 JSON 和追蹤檔含裝置資訊，只留在測試環境。用 `python3 scripts/metrics-05f.py 檔名 輪數` 重新統計。

- [Macrobenchmark](../benchmark/src/main/java/org/iurl/litegallery/benchmark/GalleryBenchmark.kt) 使用完整 ART 編譯。首次索引每次全新安裝量一次，從開始建庫到發布。冷啟動用 StartupTimingMetric 的初次顯示時間。短滑、長滑每輪在十萬張相簿分別連滑兩次、八次，核對首列改變。每輪計算 FrameTimingMetric 的 CPU 幀時間 P95／P99，再取跨輪中位數。這個時間不等於整個畫面顯示間隔。
- 首頁搜尋每輪重新啟動程序，先啟動追蹤才進入首頁，等待總數及照片、影片數符合，再輸入 IMG 或選擇僅影片，檢查結果數量與檔名。[非同步區段](../app/src/main/java/org/iurl/litegallery/GalleryTrace.kt) 只從送出計時到首批提交、第一張可點且在可見範圍內的點陣圖所在幀提交。後者不保證面板已顯示。200 ms 目標只適用首批。每個區段每輪必須恰有一筆正值。Debug、Benchmark 在系統追蹤啟用時可記錄區段。封裝檢查會拒絕含這些標記的 Release。
- 三版共同對照以 Android 的 speed 編譯模式執行。每輪停止程序，讀取 `am start -W` 的冷啟動 TotalTime，從首頁打開十萬張相簿，等統計及縮圖列出現、UI 閒置後一秒讀取 dumpsys meminfo 的 PSS。第 0 輪暖身不計。PSS 會受共享頁分攤及 GC 影響，不能據此推斷物件洩漏。
- 實機請固定同部手機、系統版本、解析度、更新率、動畫、電量與散熱條件。關閉同步及背景下載，避免充電升溫與降頻。記錄通用硬體規格與 Android API，不記錄裝置 ID。交替新舊版本的執行順序，各至少兩組，保留每輪值和異常輪。只有模擬器會明確略過 EMULATOR 警告。實機不可放寬檢查或與模擬器合併統計。
