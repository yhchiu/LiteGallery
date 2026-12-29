# 首頁手動搜尋到首批結果

2026-12-29 ・ [首頁快速入口](home-quick-filters.md) ・ [前次混合媒體測試](home-cover-performance.md) ・ [驗收門檻](plans/2026-12-28-roadmap.md)

**建議保留 ready 版。** 在已建索引的十萬張照片及 160 支影片中，每種查詢各跑兩輪，每輪每版十次。新版從首頁送出至首批 128 筆的中位數，照片為 **183.5 ms**，僅影片為 **197.5 ms**。兩輪分開計算也都符合 200 ms 目標。

**影片首張縮圖仍須追蹤。** 中位數多了 6 ms，P95 從 764 增至 850 ms。即使首批已提交，使用者仍要等約 0.7 至 0.8 秒才有可點縮圖準備繪製。未用實機驗證顯示時間。

## 最終版結果

只合併 ready 與 reverse 的同版配對。下表為舊版 → 新版，單位 ms。每次都提交相同數量的首批。照片完整查詢共 21 頁、100,000 筆候選，影片 2 頁、160 筆候選。

| 指標 | 輸入 `IMG` | 只選影片 |
| --- | ---: | ---: |
| 首批中位數，第一輪 | 207.5 → 186 | 204.5 → 195 |
| 首批中位數，反序複測 | 210.5 → 180.5 | 216.5 → 199.5 |
| **首批中位數，合計** | **208.5 → 183.5** | **211 → 197.5** |
| 首批 P95 | 237 → 211 | 244 → 224 |
| 首批超過 200 ms 的次數 | 13 → 2 | 15 → 7 |
| 最慢一次首批 | 259 → 218 | 263 → 233 |
| 首張縮圖 pre-draw 中位數 | 787 → 773.5 | 726.5 → 732.5 |
| 首張縮圖 pre-draw P95 | 851 → 810 | 764 → 850 |
| 送出至全部結果與統計就緒中位數 | 2,664.5 → 2,651.5 | 506 → 202 |

配對比較下，照片 18 對、影片 14 對的新版首批較快。影片最後一頁交給清單到統計就緒的中位數從 292.5 降至 4 ms，至少等 200 ms 的次數從 14 次降到 0 次。舊版在另一組 20 次測量中只出現 5 次這種等待，因此 304 ms 的完整就緒差距不能當作固定收益。照片完整就緒中位數略降，但只有 7 對較快。

| 各段中位數 ms | `IMG` | 只選影片 |
| --- | ---: | ---: |
| 首頁展開搜尋 | 53.5 → 55.5 | 55 → 54.5 |
| 點擊的同步呼叫 | 44.5 → 40.5 | 29.5 → 25 |
| 送出至結果頁 onCreate | 86 → 84 | 83.5 → 80 |
| onCreate 到設好內容 | 110.5 → 86 | 112 → 104.5 |
| 第一頁資料庫查詢 | 10.5 → 12 | 16 → 13.5 |
| 頁內啟查至首批 | 116 → 92 | 116 → 105 |

各段有重疊，每一列獨立計算中位數。直接相加無法還原總時間。

## 調整範圍

1. 首頁送出以前會建立查詢物件和檔名比對器，到了結果頁再建一次。[查詢工廠](../app/src/main/java/org/iurl/litegallery/HomeSearchQueryFactory.kt)現在先檢查是否有篩選條件或有效檔名，讓結果頁編譯比對器。只有檔名時不傳空的篩選 Bundle。重建畫面仍優先還原已儲存的條件。
2. [相簿與結果頁佈局](../app/src/main/res/layout/activity_folder_view.xml)沿用首頁的 `ViewStub`，三個頁面共用[篩選列](../app/src/main/res/layout/search_filter_chips.xml)及[事件綁定](../app/src/main/java/org/iurl/litegallery/SearchFilterUi.kt)。各頁自己處理何時查詢及清除。一般相簿沒有展開就不建立四個按鈕。搜尋結果仍在建立選單時自動展開並填入原條件。延後建立的控制項只在新加入的子樹套用自訂色。
3. [搜尋分頁](../app/src/main/java/org/iurl/litegallery/SearchPage.kt)由同一條讀取流程累積原本在主執行緒維護的清單。每批照常交給網格，只有收到通過驗證的最後一頁且筆數一致，才在 `Dispatchers.Default` 以子協程建立統計、排序和快速捲動區段。短結果可在畫面建立期間完成。預設日期降冪且順序正確時，沿用同一份完整清單。多付的成本是每頁一個包裝物件和每次完成的一個非同步工作，取代主執行緒收齊資料後才切換執行緒計算。
4. 重新收到首批時清掉暫存資料。取消讀取會取消子工作，變更分組時先等舊轉換停止再以同一批資料重算。發布前核對查詢代次、排序和分組，保留授權改變時丟棄預讀的檢查。部分授權仍先重新同步，初次預讀仍限制為四頁。
5. 沒有改動資料庫、索引、批次大小、授權驗證、縮圖快取或依賴。沒有在首頁打字時預查，也沒有為了縮短切換預建或保留另一個 Activity。後兩者都會消耗尚未送出搜尋的資源。

只做第一項的 dispatch 試驗未見穩定改善。`IMG` 首批中位數從 200 到 213 ms，僅影片從 200 到 232 ms。保留這項簡化的理由是減少重複建立與傳遞物件。

第二項加入後，combined 和 repeat 的首批中位數均低於 200 ms，影片完整就緒卻分別從 232 增至 445.5 ms、從 248.5 增至 470.5 ms。兩輪共 20 次影片，舊版和中間版收到最後一頁到統計就緒至少 200 ms 的次數為 5、13 次。這促成第三項調整，保留兩輪原始值以便檢查。

## 怎麼量

沿用[首頁封面測試](home-cover-performance.md)的遠端唯讀 Android 14 x86_64 AVD，4 vCPU、2,560 MiB RAM、192 MiB 一般 Java heap、SwiftShader、720 × 1280、320 dpi，關閉動畫。要求 2,048 MiB 時模擬器會提高配置，仍需低記憶體實機驗證。測前已完整授權、建好索引，使用預設日期降冪。僅有 100,000 張合成 JPEG 和 160 支短影片。編譯和計時分開。

[手動搜尋逐輪資料](search-submission.csv)分五組，每組都用當輪同一個 Android 測試 APK 比較兩個 Plus Debug 版本。用 `adb install -r -t` 保留資料。奇數輪先照片後影片，偶數輪反過來。新舊版本每輪交換順序，dispatch、combined、ready 的奇數輪先新版，repeat 和 reverse 的奇數輪先舊版。各次在新程序開啟首頁，等統計與相簿就緒，展開搜尋、輸入 `IMG` 或將類型切到影片，等編輯列完成佈局，再點搜尋圖示。每次都核對完整筆數、第一筆類型和可見縮圖。保留慢樣本，依程序與本次送出時間匹配日誌。

| 系列 | 每版每種操作 | before | target | 變更 |
| --- | ---: | --- | --- | --- |
| dispatch | 5 | `cffcc46b79f7` | `b7c10f76dc25` | 首頁只驗空值，省略空的篩選參數 |
| combined | 10 | `cffcc46b79f7` | `ff4f740534ea` | 另共用並延後建立篩選按鈕 |
| repeat | 10 | 同上 | 同上 | 反序複測 combined |
| ready | 10 | `cffcc46b79f7` | `f58c80e2739f` | 另在背景接到最後一頁時開始整理顯示資料 |
| reverse | 10 | 同上 | 同上 | 反序複測 ready |

表內是 APK SHA-256 前 12 碼。舊版為 `1f2da4f`，最終版為 `dfff11e`。每組的舊版均重新量測。只合併 APK 相同且新舊版配對的兩輪，不跨版本拼接基準。

- `expandMs` 是展開首頁搜尋的同步呼叫耗時，早於送出。測試另外計算 `dispatchMs`，包含 `performClick()` 及其同步系統呼叫。它和 App 計時重疊。
- 以[首頁](../app/src/main/java/org/iurl/litegallery/MainActivity.kt)進入送出處理為零點。`createMs`、`contentMs`、`setupMs` 依序到[結果頁](../app/src/main/java/org/iurl/litegallery/GlobalSearchResultsActivity.kt)進入 `onCreate`、設好內容、完成主要控制項設定。`contentMs − createMs` 含初始化、讀設定及啟查，不能全歸因於 XML。
- `queryMs` 是送出到啟查，查詢和建立畫面可以重疊。`firstSqlMs` 是進入分頁函式至第一頁 DAO 回傳。`firstMs` 是啟查到首批提交。主要指標 `homeFirstMs` 從送出算到同一次提交。`readMs` 是啟查到畫面收到最後一頁，`readyMs` 包含統計與顯示資料就緒，捲動條的位置同步還會稍後排程。整批完成時間逐筆用 `queryMs + readyMs` 計算，再取中位數。
- [縮圖計時](../app/src/main/java/org/iurl/litegallery/BrowseTiming.kt)的 `homeThumbPreDrawMs` 從送出算到第一次 pre-draw 時已有可點、可見的點陣縮圖。實際顯示還包含之後的繪製與合成。

## 主執行緒在等什麼

[28 份 Perfetto 追蹤的摘要](search-submission-trace.csv)來自獨立測試。每個版本取照片及影片各前三次，共六次，表列中位數。另為舊版和 combined 各補五次影片，專看慢樣本。追蹤開銷會改變排程，以下未納入驗收。時間單位為 ms。

| 版本 | 送出到 onCreate | 期間 Binder | 期間主執行緒使用 CPU | 最長一次 inflate | 首批前 Chip 累計 | 首張縮圖前 Chip 累計 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| base | 71 | 26 | 29.5 | 78 | 44.5 | 51.5 |
| combined | 74 | 25.5 | 29.5 | 62 | 20.5 | 65.5 |
| ready | 85.5 | 27 | 35.5 | 61.5 | 20 | 64.5 |

Binder 與 CPU 時間可能重疊，Chip 含其他 Material 篩選與排序控制項，且與 inflate 重疊。從送出至結果頁開始建立的等待沒有穩定縮短。真正縮短的是建立頁面到提交首批的這一段。結果頁仍須展開篩選列，部分成本移到後面。

例如 combined 第五次影片在 176 ms 記錄首批，主執行緒從 189 到 451 ms 做第一次 traversal，484 ms 才記錄統計就緒。舊版第四次影片也有相同現象。ready 的三次影片都在第一次 traversal 之前記錄完整就緒。這支持主執行緒排程影響結果的解釋，單靠追蹤無法判定整段延遲都是同一原因。

用 [Perfetto 設定](../scripts/search-submission.pbtxt)與 [SQL](../scripts/search-submission.sql)在 Trace Processor v60.0 分析。以 Android 日誌內的 `elapsedRealtime` 起點對齊主執行緒，`firstLogMs`、`thumbLogMs` 和 `readyLogMs` 含日誌時間差。5.3 秒錄製視窗未涵蓋照片完整就緒時以 `na` 表示。

## 一般瀏覽回歸

[Release 冷啟動逐輪資料](search-submission-cold.csv)用測試簽章 Plus，已建索引。舊版 `de3369a4da56`，combined `979dad39c09d`，ready `d6190a34beb8`。分別依 ABBA BAAB 交錯安裝，每段一輪暖身、五輪計時。每次停止程序後等一秒，取 `am start -W` 成功且標記 COLD 的 TotalTime，再等兩秒。各版 20 筆，P95 用排序後第 19 筆。

| 對照 | 冷啟動中位數 ms | 變動 | P95 ms |
| --- | ---: | ---: | ---: |
| 舊版 → combined | 507.5 → 516 | +1.67% | 625 → 571 |
| 舊版 → ready | 524 → 521.5 | −0.48% | 592 → 576 |

[相簿捲動逐輪資料](search-submission-scroll.csv)用兩組各自的 Plus Debug 測試 APK，在同一份已建索引上執行 [P0RegressionTest](../app/src/androidTest/java/org/iurl/litegallery/P0RegressionTest.kt) 的 `indexedScroll`，直接開啟十萬張照片相簿。每種手勢暖身一次後各十輪，奇數輪舊版先。combined 先跑完短滑才測長滑，ready 每輪都先短後長。取各輪 gfxinfo P95 和 P99 的中位數，慢幀率按總幀數加權。結束時 PSS 和實際滑動距離均取中位數。

| 對照 | 手勢 | P95 ms | P99 ms | 慢幀率 | 距離 px | PSS MiB |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| 舊版 → combined | 短滑 | 44 → 43 | 71 → 77 | 6.16% → 6.40% | 7,988 → 7,515 | 140.75 → 140.16 |
| 舊版 → combined | 長滑 | 45 → 46 | 59 → 63 | 7.07% → 6.90% | 75,497 → 74,005 | 150.63 → 154.73 |
| 舊版 → ready | 短滑 | 42 → 40 | 77 → 69 | 5.75% → 5.35% | 8,047 → 7,652 | 140.85 → 139.96 |
| 舊版 → ready | 長滑 | 46 → 46 | 65 → 63 | 7.35% → 7.46% | 75,249 → 73,482 | 155.35 → 154.00 |

最終版短滑 P95 −4.76%，長滑持平，均符合 +5% 上限。長滑慢幀率增加 0.11 個百分點。新舊版使用相同輸入手勢，實際距離不同，無法精確歸因。新版短滑前的相簿首張縮圖中位數持平在 1,296 ms，但有一次達 2,189 ms。含暖身的 88 次都只讀取一次 Room 相簿快照（21 頁），未觸發即時媒體庫重讀。

## 驗證與重跑

- 遠端編譯 Core、Plus 的 Debug、Release 與 Debug Android 測試 APK。JVM 測試 Core 305 項、Plus 392 項均通過，無跳過。用 `aapt dump permissions` 確認兩種 Core APK 都沒有 `INTERNET` 或 `ACCESS_NETWORK_STATE`。
- [驗空值測試](../app/src/test/java/org/iurl/litegallery/HomeSearchQueryFactoryTest.kt)用 42 組輸入比對正式查詢，包含空白、星號、檔名、日期、大小及進階條件。[自訂色測試](../app/src/test/java/org/iurl/litegallery/CustomThemeColorResolutionTest.kt)核對只處理新加入的檢視。[分頁測試](../app/src/test/java/org/iurl/litegallery/SearchPageTest.kt)驗證重新收到首批、清單重用、排序及分組變更、不完整結果、首批可先取得及中途取消。
- [Android 功能測試](../app/src/androidTest/java/org/iurl/litegallery/SearchPerformanceTest.kt)通過 Plus 15 例、Core 7 例。兩版都驗證三個首頁入口、鍵盤與返回操作、重建後條件顯示、相簿搜尋前未建立按鈕及查詢後的 Viewer 順序。Plus 另測提前開圖、查詢取消與晚到結果、連續送出、保留草稿及捲動後點擊。Core 另測完整授權資料筆數。
- Plus 另跑 5 次[權限測試](../app/src/androidTest/java/org/iurl/litegallery/MediaAccessRegressionTest.kt)，同一份資料庫依序為有限授權零筆、完全撤權、僅影片 160 筆、僅照片 100,000 筆、恢復完整 100,160 筆。有限授權時核對兩種搜尋的空結果，完全撤權時核對沒有讀出舊快取。合計 27 次功能測試均通過。
- 沿用[首頁測試資料](home-quick-filters.md)及對應 Debug 測試 APK，在專用裝置上執行以下命令。另跑一次改用 `-e homeCase videos`。確認測試有實際執行。計時採未開 Perfetto 的輪次。

```bash
pkg=org.iurl.litegallery
adb shell am instrument -w -e searchImages 100000 -e searchVideos 160 \
  -e homeCase images -e class "$pkg.SearchPerformanceTest#homeSubmissionToFirstResults" \
  "$pkg.test/androidx.test.runner.AndroidJUnitRunner"
adb logcat -d -s SearchPerf:I QuickFilterTest:I
```

追蹤另開終端，執行第一行後約半秒啟動上述測試，每份只錄一次送出。等 Perfetto 結束後讀回，逐份分析。若裝置較慢，延長設定中的 `duration_ms` 以涵蓋完整操作。每次用新的檔名，只在合成資料的專用裝置保留原始追蹤。

```bash
adb shell perfetto --txt -c - -o /data/misc/perfetto-traces/submit.pftrace < scripts/search-submission.pbtxt
adb pull /data/misc/perfetto-traces/submit.pftrace
trace_processor_shell query -f scripts/search-submission.sql submit.pftrace
```

## 後續與回退

- 仍需低記憶體實機核對影片縮圖、首批慢樣本、鍵盤及真正上屏時間。首批提交已達模擬器中位數目標，優先用相同影片與快取條件追蹤解碼、繪製和合成。現有數據不支持新增資料庫索引或預先掃描。
- 本輪專注已建索引後的搜尋及一般瀏覽。未重測空白安裝、首次完整建庫、長時間搜尋記憶體、多儲存區及系統選擇器互換照片。既有[建庫](home-cover-performance.md)及[記憶體和授權測試](p0-memory-and-sources.md)另列，保留實機驗收項目。
- 若出現舊結果覆蓋、分組不一致或持續記憶體成長，先回退本次搜尋變更，恢復原本由畫面收齊資料後再建立顯示結果的流程。無需資料庫降版或清除使用者資料。
