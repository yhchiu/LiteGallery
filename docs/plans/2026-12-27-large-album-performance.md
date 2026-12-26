# 大型本機相簿效能改善計畫

日期 2026-12-27 ・ 狀態為待執行 ・ 適用 Core 與 Plus

優先讓使用者在十萬張照片的首次索引期間就能看圖，並縮短日後每次開啟相簿時等待完整排序、分組與快速捲動的時間。捲動偶發卡頓與冷啟動先量測，能重現且找到原因才改程式。記憶體列入穩定性驗收。SMB、NFS 沿用原有資料來源，只做相容性回歸測試。

| 優先序 | 建議投入 | 預期交付 |
| --- | ---: | --- |
| P1 首次索引與再次開啟相簿 | 50% | 首頁可提早操作、索引可恢復、有效索引可直接供相簿讀取 |
| P2 捲動時最慢的畫面 | 30% | 五萬張複測結果、Perfetto 分析及有實測收益的修正 |
| P3 冷啟動 | 10% | Release 量測與是否繼續投入的決定 |
| 穩定性驗收 | 10% | 低記憶體、長時間瀏覽和更新期間的正確性測試 |

## 量測依據與成功條件

依據[上輪大型相簿測試](../large-album-performance.md)。十萬張採用修正下拉更新後的最終 Plus Debug APK 數據。其餘規模仍是前一版結果。下表右欄是**下一輪的建議目標**，先在相同環境重建基準，再用同輪 A/B 判定成效。

| 情境 | 已有證據 | 建議驗收方式 |
| --- | --- | --- |
| 首次啟動，十萬張，App 索引為空 | 約每秒查一次資料庫，第 15 次才讀到全部筆數。尚未量到何時可操作 | 預先授權，啟動至首張可點擊的真實相簿封面中位數 ≤ 2 秒。立即點進相簿並開圖，確認完整索引完成前已能看到選中的照片 |
| 已建索引，十萬張 | 相簿首批 500 筆 307 ms，最後一批 4,030 ms，完整清單提交 4,499 ms | 首批中位數 ≤ 350 ms，完整提交中位數比同輪基準快 ≥ 30%（按歷史數據約 3.15 秒內），八個遠距跳轉全部正確 |
| 五萬張捲動 | P99 從 113 升至 150 ms，P95 從 61 降至 53 ms，卡頓比例從 15.24% 降至 9.83%。改版後該輪僅 356 幀 | 若可重現，目標為每輪 P99 的中位數降低 ≥ 15%，且 P95、卡頓比例與縮圖顯示時間未持續退步 |
| 已建索引，十萬張，停止程序後再啟動 | Debug 首頁啟動 1,055 → 1,062 ms | 另建 Release 基準。只有可重現且可歸因的延遲才排入開發 |
| 十萬張，重新整理時點圖 | 修正後照片完整顯示從 4,079 降至 482 ms | 保留完整快照。刻意在更新中點圖，逐次核對照片與位置，3 秒內成功率 100% |

### 第 0 步　補齊基準與量測

- [ ] 將目前含下拉更新修正的 APK 定為 A，單一改動的候選 APK 定為 B。記錄原始碼版本、APK 雜湊、AVD 設定、檔案數、權限、手勢及執行順序。兩版使用相同計時點。
- [ ] 在 `MainActivity.kt`、`MediaIndexRepository.kt` 與測試程式加入單調時鐘記錄。分別記下啟動、第一個真實封面可見且可點、相簿首張縮圖可見、點圖至照片繪出、索引交易提交。拆出 MediaStore 讀取、Room 寫入及相簿統計耗時，統計每個資料來源的查詢次數與讀取列數。
- [ ] 分開跑「首次索引」與「已有索引」兩組。前者每次還原到 MediaStore 已完成、App 無資料且權限已授予的專用 AVD 快照，另測首次手動授權。後者保留完整 Room 資料庫，只停止程序。兩組各跑至少五次，交替 A/B 順序，保留原始值、中位數、範圍、成功數及逾時數。
- [ ] 沿用 `FolderPerf` 的 `firstMs`、`scanMs`、`readyMs`。三者都從相簿開始載入起算，不能相加。另量縮圖實際出現及快速捲動首次可操作時間，避免只改善清單提交數字。

## P1　首次就能瀏覽，已有索引時省下重掃

### 1. 讓首頁與看圖流程先可用

目前 `MainActivity` 透過 `MediaScanner.scanMediaFolders()` 呼叫 `MediaIndexRepository.getFolders()`，會等 `synchronizeIfNeeded()` 完成。首次同步先收集全部照片和影片，再以一筆交易寫入並重建相簿統計。只將查詢移到背景執行緒，首頁仍會等到最後。

- [ ] 先加測試，用可暫停的索引工作驗證「索引未完成仍能點進相簿、開啟正確照片」。補上空相簿、只有影片、分散在多個相簿、首頁有隱藏或篩選條件的案例。
- [ ] 讓首頁接收分階段結果。有有效的 `getCachedFolders()` 就先顯示。無索引時，從掃描首批可見媒體提取相簿與封面，隨後限頻合併新增相簿。保留首頁排序、篩選與 Plus 網路入口，統計完成前顯示索引進度，避免顯示錯誤總數或空白頁。
- [ ] 在 `MediaIndexRepository` 現有 `syncMutex` 基礎上共用進行中的同步工作。首頁、相簿與搜尋可觀察同一次進度。切換畫面時解除訂閱，避免重啟全庫掃描。使用者開啟特定相簿時優先取其首批資料。
- [ ] 調整 `FolderViewActivity.openMediaViewer()`、`FolderMediaRepository` 與 `MediaViewerActivity.scanFolderMediaForViewer()`。初次載入尚無完整快照時，先依點選項目的識別資訊顯示照片，完整清單就緒後再對準目前項目。不得把首批當成整本相簿，或讓看圖再次等待十萬筆掃描。
- [ ] 比對索引完成時間及掃描次數。若提早顯示造成第二次全庫掃描，或索引總耗時中位數增加超過 10%，先修正重複工作與資源競爭再合併。

### 2. 讓再次開啟的相簿直接讀有效索引

`FolderMediaRepository.loadFolderStreamed()` 的本機分支目前固定走 `MediaScanner.scanMediaInFolderStreamed()`，即使 Room 已有完整資料，仍查詢 MediaStore。上輪十萬張有約 4 秒花在收到最後一批之前，值得先以小型實驗比較兩條讀取路徑。

- [ ] 僅在本機相簿、索引已完整、儲存區及授權範圍相符、MediaStore 版本與 generation 可確認未變時試用 Room。遇到手動更新、外接儲存裝置變更、部分照片授權變更或無法可靠判斷時，重新驗證或走原掃描流程。授權縮減時先撤下失效內容與快照。
- [ ] 在 `MediaIndexDao.kt` 增加只讀取 `MediaItemSkeleton` 所需欄位的查詢。先比較現有 `loadWindow()` 與依最後一筆排序鍵接續分批讀取的成本。用 `EXPLAIN QUERY PLAN` 檢查既有索引。只有實測必要才新增複合索引，並重測首次寫入成本與 Room 升級。
- [ ] 保留 `FirstScreen`、`Progress` 和完成事件，沿用 `FolderDisplayBuilder` 的排序分組。確認同時間、同名、大小寫相近的項目跨批次時順序穩定且無遺漏。載入期間若發生編輯或索引版本變更，取消舊結果再重載，禁止混合兩個版本。
- [ ] 對同一資料集比較兩條路徑的完整項目、順序、分組、封面、搜尋結果和看圖位置。驗證新增、刪除、搬移、改名、垃圾桶及子目錄排除。若 Room 收益不足，保留原掃描路徑，依分段耗時決定下一步。

### 3. 分批寫入並支援中斷續建

- [ ] 依第 0 步的耗時比較每批 500、2,000、5,000 筆的讀寫、尖峰記憶體與前景操作延遲。優先移除全量暫存及重複統計，每批只更新受影響的相簿。
- [ ] 將建置進度與已完成的 `media_sync_state` 分開。每批在同一交易保存資料和續建位置，直到照片、影片和相簿統計核對完成才發布完整版本。重建期間保留仍有權限的上一版，搜尋和相簿讀取不得誤用半成品。
- [ ] 在建置約 10%、50%、90% 時停止程序並重開。來源未變時由最後成功批次續建，來源或權限已變時捨棄失效進度並重新同步。比對一次完成的資料，確認零重複、零遺漏。若需變更目前 Room v3 結構，補上升級與中斷復原測試。

## P2　查明五萬張捲動的偶發慢幀

- [ ] 用含下拉更新修正的版本重測五萬及十萬張。每版每種手勢至少獨立執行十輪，固定螢幕、動畫、快取預熱與起點。短滑動、長滑動及刻意下拉更新分開統計，記錄有無觸發第二次載入。
- [ ] 每輪保存總幀數、卡頓幀數與比例、P50、P95、P99，報告各輪中位數和四分位距。若慢幀只在觸發更新時出現，單獨追查更新流程。若差異落在輪間波動內且無可重現卡頓，保留基準並結束此項。
- [ ] 對可重現的操作另錄 Perfetto，對齊慢幀與主執行緒、RecyclerView 排版及繫結、Glide 解碼與快取、GC、RenderThread 和 SwiftShader。只有追蹤指出瓶頸才改 `MediaAdapter`、`GroupedMediaAdapter`、`MediaGridSpanLookup` 或縮圖流程，一次驗證一個假設。
- [ ] 關閉追蹤後重跑 A/B，確認快速滑動不出現錯圖、空白格或延遲補圖。有實機時以真實相機照片和影片複驗。只有模擬器數據時，結論限於該環境。

## P3　先量 Release 冷啟動

- [ ] 使用啟用正式版縮減設定、僅供測試簽署的 Plus Release，在已有索引的 1,000 張及十萬張資料集各做至少十次停止程序後的啟動。分開記錄 `am start -W` 的 `TotalTime` 和首頁可操作時間。Release 使用外部 UI 測試確認封面與點擊，不依賴 Debug 日誌。
- [ ] 若十萬張相較於小相簿多出至少 100 ms，或追蹤找到至少 100 ms 可延後的主執行緒工作，再評估延後非必要初始化。保留權限檢查及首屏所需工作。若無穩定收益，記錄結果後停止。

## 穩定性與合併條件

- [ ] 十萬張捲動後 PSS 單次從 131.6 增至 134.5 MiB，暫不為這 2.9 MiB 調小快取。另在遠端低記憶體 AVD 連續瀏覽 30 分鐘，重複進出相簿、看圖、播放影片、拖曳進度條、下拉更新、切換前背景。每輪回首頁靜置後記錄 PSS、堆積用量及 GC。若持續上升、發生 OOM 或 ANR，先定位保留物件再修正。
- [ ] 每個 P1 變更獨立驗收，跑 Core、Plus 測試及 1,000、10,000、50,000、100,000 張回歸。擴充 `MediaIndexRepositoryMaintenanceTest`、`MediaScannerStreamedLoadTest`、`FolderMediaRepositoryTest`、`FolderDisplayBuilderTest` 與 `LargeFolderTest`。另以混合照片／影片、多相簿和相同時間戳資料驗證正確性。
- [ ] 保留更新中可看圖的行為，測試更新期間點圖、切換排序、編輯後返回及八個遠距跳轉。Plus 依[網路播放測試](../network-playback.md)抽測 SMB、NFS 開圖、影片首幀與拖曳，確認不經本機 Room 分支。
- [ ] 授權外內容、漏圖、重複、錯圖、索引不一致或崩潰均阻擋合併。新讀取路徑可獨立切回原 MediaStore 掃描。保留原始 TSV、追蹤檔與失敗樣本，在[效能報告](../large-album-performance.md)補上實際收益、未達標項目及停止投入的理由。

## 遠端複測指令

本機只有 2 GiB 記憶體，編譯和大規模測試放在遠端 KVM 主機。沿用上輪 Android 14 AOSP x86_64、4 vCPU、4 GiB RAM、32 GiB 資料分割區、720 × 1280、320 dpi、SwiftShader、關閉動畫的專用 AVD。以下指令從專案根目錄執行，`push` 會替換 `Pictures/LiteGalleryBench` 內的測試資料。

```sh
bash gradlew testCoreDebugUnitTest testPlusDebugUnitTest assembleCoreDebug assemblePlusDebug
bash gradlew installPlusDebug installPlusDebugAndroidTest
scripts/perf-bench.sh seed
scripts/perf-bench.sh push --count 100000
```

開啟首頁，確認 MediaStore、App 索引及相簿筆數一致後再執行以下**已建索引**範例。更換 APK 後重新確認索引，並更新標籤和輪次。

```sh
scripts/perf-bench.sh run --label base100k-short-01 --runs 5 --flings 10 \
  --thumb-tap 360,912 --swipe-y 1040,922 --no-prompt --verify-folder
adb shell am instrument -w -e albumImages 100000 \
  -e class org.iurl.litegallery.LargeFolderTest \
  org.iurl.litegallery.test/androidx.test.runner.AndroidJUnitRunner
```

`--no-prompt` 需要 root adb，`--verify-folder` 依賴 Debug 的 `FolderPerf`。`--runs 5` 會重複啟動、相簿及看圖量測，每次 `run` 只產生一組捲動與 PSS 樣本。長滑動另用 `--flings 30 --swipe-y 1090,816`。刻意下拉更新沿用上輪報告的獨立步驟。首次索引及 Release 可操作時間需要第 0 步新增的量測。
