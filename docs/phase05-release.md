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

## 2026-12-31 驗收結果

版本 `93ecaf7`。Android 14 x86_64 模擬器，KVM、4 核心、4 GiB、720 × 1280、320 dpi、SwiftShader，動畫關閉。十萬張合成 JPEG、160 支影片，全部預先授權。效能測試使用 Plus。Release 是本機測試簽章。正式上架簽章及實體手機尚未驗證。

Core 449 項及 Plus 544 項 Debug 單元測試全部通過，無略過。兩版 Debug AndroidTest 都可建置。Core、Plus 的 Benchmark 與 Release 都通過 APK 檢查，Release 的 DEX 均不含四個追蹤標記。獨立的英文合成媒體模擬器上，最終版通過 16 次黑箱測試，含每版使用 v10 建資料及 v11 升級後重開各一次、每版新裝五項、Plus 唯讀 SMB 和 NFS 連線及影片播放各一次。兩種協定按主機與協定核對，兩版還原後皆驗證原檔雜湊。首次 SMB 連線失敗在 Debug 也能重現，重建網路連線後 Plus Release 的兩種協定均能播放。測完已停止分享。

### 三種 APK 的外部對照

[每輪數據](phase05-builds.csv)中 A 組依序安裝 Benchmark、Debug、Release，B 組反向。每次均重新安裝，排除第 0 輪建庫及暖身，再取五輪。冷啟動與 PSS 均用相同的外部測法。

| Plus | 冷啟動 A／B 中位數 ms | 合併中位數／P95 ms | 總 PSS 中位數 KiB | Java／Native PSS 中位數 KiB |
| --- | ---: | ---: | ---: | ---: |
| Debug | 916／1,010 | 940／1,191 | 92,652.5 | 31,420／28,956 |
| Benchmark | 741／723 | 732／797 | 88,150 | 26,074／29,000 |
| Release | 899／708 | 742.5／1,084 | 87,923.5 | 25,882／28,956 |

Release 比 Debug 的合併冷啟動中位數低 197.5 ms，PSS 低 4,729 KiB。Benchmark 和 Release 的合併中位數相近，但 Release 的兩組冷啟動中位數相差 191 ms。差異包含可除錯設定、日誌與系統負載，無法單獨歸因於 R8。05E 的純照片庫、編譯模式及測量程序不同，不能直接判斷跨版退步幅度。

### 最佳化版本的搜尋與捲動

[Macrobenchmark 每輪數據](phase05-macro.csv)使用兩組各五輪。表中時間均為毫秒，P95 取升冪第 ⌈0.95 × N⌉ 筆。十輪的 P95 即樣本最大值。首次建庫每組只有一筆，分別為 7,145.697、7,400.985 ms，不評估尾端延遲。

| 項目 | 中位數 | P95 |
| --- | ---: | ---: |
| 冷啟動至首次顯示 | 762.2 | 1,159.2 |
| 首頁 IMG 送出至首批 | 91.4 | 112.5 |
| 首頁僅影片送出至首批 | 91.7 | 146.9 |
| IMG 第一張縮圖幀提交 | 537.2 | 749.1 |
| 僅影片第一張縮圖幀提交 | 446.3 | 872.4 |
| 短滑每輪 CPU 幀時間 P95 | 46.6 | 50.7 |
| 短滑每輪 CPU 幀時間 P99 | 162.5 | 186.3 |
| 長滑每輪 CPU 幀時間 P95 | 45.0 | 58.4 |
| 長滑每輪 CPU 幀時間 P99 | 54.6 | 83.0 |

兩種搜尋各 10／10 輪首批落在 200 ms 內。第一張縮圖較晚提交，短滑也有明顯慢幀。以上只涵蓋此測試環境的最佳化版本，保留實機和長測。05E 的 Debug 診斷數據仍獨立保存。

### 試跑與量測干擾

- 首次試跑等 90 秒未看到完整總數，重裝後通過。未確定原因，不將失敗輪當成完成樣本。
- 初版在首頁同步之後才啟動 Perfetto，三輪 IMG 首批中位數 898.2 ms。追蹤中可見媒體服務查詢及最長約 311 ms 的跨程序等待。改成先啟動追蹤再進入首頁，同一 APK、相同送出與首批標記的三輪中位數為 86.5 ms。原三輪在首批區間均有超過 10 ms 的媒體服務切片，後三輪未觀察到。追蹤檔建立在共享儲存區，可能影響 MediaStore 變更判定。未直接證實是哪個檔案引發同步。兩種試跑均不併入正式十輪。

### 建置識別

| 檔案 | SHA-256 |
| --- | --- |
| `app-plus-benchmark.apk` | `f85f64797a54b11f9db85977b57e5d45af56ec823ad8166d88a809f477b75e8a` |
| `app-plus-release-unsigned.apk` | `cd83ffd96c97f42220d3fe734c27697c2b4d0c33ad466acdcb5c896117cb8050` |
| `app-plus-debug.apk` | `92c410534f53947f3e344851a4ac447b737f54f0a9788468829bb16cfac50e09` |
| `app-core-benchmark.apk` | `fd03dc3e69fdcf0672aa23b7cf106bc4e9c18039575a1ce9c50b1b7891eda769` |
| `app-core-release-unsigned.apk` | `4a5d40d39c82eaa6e3f86ddea8cd5a5fc06a9843b85e76e3a53c181280429e27` |
| `benchmark-benchmark.apk` | `b1803f4a8b5fb4871c66085125914b935d638fdbe1a6d40ce4ad8b88fa3d9c63` |

## 發行流程

[標籤工作流程](../.github/workflows/release.yml) 在單元測試後建置兩版 Release、Benchmark 及獨立測試程式，核對 APK 與測試結果解析器。簽署工作不取出原始碼，接著交給沒有簽署密鑰和寫入權的測試工作。它使用[獨立模擬器腳本](../scripts/release-emulator.sh)在全新 Android 14 上對兩版簽署檔各跑五項本機測試。失敗時不發布。發布工作依簽署工作輸出的相同產物 ID 重新下載，無須重建或再次簽署。

兩份 R8 對照表按標籤和提交保存於 Actions 產物，保留設定為 90 天，實際上限依儲存庫設定。需要更久時請及早另行歸檔。對照表不附在 GitHub Release。簽署的候選 APK 留存一天。共享執行環境不以模擬器耗時阻擋發行。舊版升級、唯讀分享及十萬筆效能測量使用前述專用環境，未納入一般標籤的十項本機測試。

在測試 VM 實跑上述模擬器腳本，兩版合計十項通過。新建模擬器曾在收藏時失敗，裝置啟動時的媒體掛載掃描與合成媒體掃描接近操作時間。驅動程式現於新裝啟動前等待至少八秒，確認主儲存區變更序號連續三秒不變，超過 45 秒即失敗。只按一次收藏，不重試寫入。

另以 `-PreleaseTag=v6.2.0` 模擬標籤建置，兩版 versionCode 皆為 60200，分別驗證 `6.2.0-core` 和 `6.2.0-plus`。用獨立臨時測試金鑰簽署 v10 與新版 App，測試 APK 沿用不同簽章。在全新模擬器上加入升級及唯讀分享後，16 次均通過。工作流程經 actionlint 檢查。未觸發 GitHub 上的標籤事件、正式簽署或發布。上方建置識別表保留原效能測試版本的檔案雜湊。
