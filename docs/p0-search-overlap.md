# P0 續測 · 首頁搜尋、首次建索引與相簿捲動

2026-12-28 ・ [第一階段計畫](plans/2026-12-28-01-stability-and-security.md) ・ [前次驗證](p0-validation.md) ・ [量測定義](plans/2026-12-28-roadmap.md)

後續[首屏繪製與捲動實測](first-screen-performance.md)以這份報告的 focus 版為對照，另外測試網格圓角與單格版面。以下為修改網格之前的數據。

**結論**　保留四頁緩衝及結果頁接手鍵盤焦點的版本。十萬張照片另加 160 支影片，首頁到首批中位數為 `IMG` **186.5 ms**、僅影片 **186 ms**，兩案都在 200 ms 內。另一組追蹤中，首張可點縮圖對應的系統顯示幀仍需約 1.3–1.4 秒。圖片的最長主執行緒幀變長，需要在實機複測。

## 對照設計

遠端 KVM 內單台 Android 14 x86_64 模擬器，4 vCPU、4 GiB RAM，系統回報 MemTotal 4,016,092 KiB、應用 heap 上限 192 MiB，720 × 1280、320 dpi。一次只跑一項測試。停止編譯後才量測，使用相同裝置、完整圖片與影片讀權、日期降冪及相同的合成媒體。Debug 時間包含測試開銷，不能推論 2 GiB 實機或正式版的絕對速度。

| 代號 | Plus Debug 版本 | 用途 |
| --- | --- | --- |
| `previous` | 上一版搜尋功能，尚未加入 P0 修正 | 未使用搜尋的相簿基準 |
| `base` | 前次 P0 結束時，包含授權、身分與 Viewer 恢復修正。搜尋在介面設定完啟動 | 和 previous 比相簿，和 overlap 比搜尋 |
| `overlap` | 第一輪實驗，結果頁提前啟動查詢，通道容量零 | 已建索引的首頁搜尋 |
| `control`、`four`、`focus` | 第二輪，分別為與 base 完全相同的 APK、提前啟動並限制四頁緩衝、再調整鍵盤關閉時機 | 同條件比較完整載入與首頁送出 |

兩組比較的版本與資料各不相同。前次報告的 A、B 另有定義。未追蹤的 Debug 測試各版各案先暖身一輪（CSV 的 0），之後以輪次交錯順序，保留離群值。表格除另註外都是有效輪的中位數。

## 首次建索引與一般相簿

[逐輪結果](p0-album-regression.csv)使用純 JPEG 的 `Pictures/LiteGalleryBench` 共 100,000 張。使用同一份 [P0RegressionTest](../app/src/androidTest/java/org/iurl/litegallery/P0RegressionTest.kt)，每案重啟測試程序。奇數輪 base 先，偶數輪 previous 先。

- `firstIndex` 每次用唯一檔名建立空的磁碟 Room 資料庫，從準備開庫量到 `getFolders()` 回傳。計時後核對唯一相簿、路徑、相片數和發布列數，關閉並刪除本次測試資料庫。沒有清除應用程式的資料庫、媒體或作業系統檔案快取。這是資料層首次建庫，不含安裝和授權對話框。
- `indexedScroll` 先同步既有索引，開啟實際相簿。等待完整清單及兩秒穩定期，確認網格代表十萬筆媒體，清除 `gfxinfo` 計數。依[相簿報告](large-album-performance.md)的短滑座標，x=360、y=1040 → 922，60 ms，一次間隔 300 ms，十次後反向十次。透過 UiAutomation 逐次送手勢，等一秒讀取計數及累計捲動距離。等待完整清單的時間不在計時內。P95、P99 先取每輪的系統值，再跨輪取中位數，慢幀比率也先按輪計算。
- 暖身時發現預設相簿可含日期標題列，直接比對 adapter 總列數會誤判。分組模式改讀末張媒體的序號並比對完整清單。修正後重跑暖身，保留先前已通過的首次建庫暖身。

| 量測 | previous | base | 變化 |
| --- | ---: | ---: | ---: |
| 首次建庫，5 輪 | 13,983 ms | 13,805 ms | −1.27% |
| 首次建庫範圍 | 13,554–14,157 ms | 13,618–13,987 ms | |
| 短滑 P95，10 輪 | 48 ms | 48 ms | 0% |
| 短滑 P95 範圍 | 44–61 ms | 46–57 ms | |
| 短滑 P99 | 113 ms | 115 ms | +1.77% |
| 每輪幀數 | 404 | 402 | |
| 慢幀佔比 | 8.05% | 8.48% | 約 +0.42 個百分點 |
| 總捲動距離 | 6,305 px | 6,461 px | |

首次建庫中位數與短滑 P95 符合 5% 上限。仍有個別輪次較慢，手勢造成的實際總捲動距離也有波動。這十輪無法證明長滑或掉幀有所改善。首次索引的 P95 依 Roadmap 至少需要每版 20 輪，不能用五次的最大值替代。這組相簿測試在修改搜尋排程與鍵盤交接之前完成。最終版只改兩個 Activity 的搜尋分支，尚未另跑整套相簿對照。

在專用裝置安裝對應 App 與配對測試 APK，預先授權，依[相簿測試說明](large-album-performance.md)建立相同素材。以下可重跑單輪。第六輪起只需執行捲動。

```sh
pkg=org.iurl.litegallery
runner="$pkg.test/androidx.test.runner.AndroidJUnitRunner"
for task in firstIndex indexedScroll; do
    adb shell am instrument -w -e p0Images 100000 \
        -e class "$pkg.P0RegressionTest#$task" "$runner"
    adb logcat -d -s P0Bench:I | tail -1
done
```

## 首頁送出至首批提交

[GlobalSearchResultsActivity](../app/src/main/java/org/iurl/litegallery/GlobalSearchResultsActivity.kt) 在使用者送出且首次開啟結果頁時，先還原條件和排序，在 IO 啟動既有查詢，讓來源核對及首批 SQL 和介面建立重疊。維持同一份 Room 索引、同一條查詢與同一套時間起點。首頁輸入、未送出搜尋、冷啟動及一般瀏覽不啟動這條工作。

- 使用由 Activity 管理的 `produceIn`。第一輪用零容量，生產端必須等每批被接手才能繼續。第二輪改為最多四個待取事件，加上 IO 正在處理的一批。首批最多 128 筆，其餘每批最多 5,000 筆。緩衝限制只改新查詢的排程，媒體物件會交給同一份結果，沒有另建常駐清單。接收端使用 `consumeAsFlow`，換條件、清除或銷毀頁面時取消原查詢，並保留原有的版本核對。
- 空條件、部分授權、拒絕和畫面重建不走提前啟動。接手時再核對授權範圍，若有變化就取消暫存結果，回到一般流程。資料層仍驗證來源、發布修訂與分頁。沒有新增 SQL 索引、套件、背景工作、媒體掃描或權限。
- 若只有輸入法行為異常，先恢復 [MainActivity](../app/src/main/java/org/iurl/litegallery/MainActivity.kt) 送出後的 `clearFocus()`。若特定裝置出現錯圖、取消失效或完整載入顯著變慢，將建立畫面的首次送出改回介面設定完成後呼叫 `submitGlobalSearch(scrollToTop = true)`，移除提前啟動及通道分支。保留權限、來源、Viewer 與憑證修正。

[逐輪結果](p0-search-overlap.csv)使用十萬張 JPEG 加 160 支一秒影片，每輪重啟程序並在首頁輸入框已佈局後送出。先測 `IMG`，再測僅影片。奇數輪 overlap 先，偶數輪 base 先。首批 128 筆。沿用[前次重跑指令及計時欄位](p0-validation.md)，從首頁按下送出算起，完整清單使用逐輪 `queryMs + readyMs`。在 overlap 中 `queryMs` 可能早於 `contentMs`。首批提交指清單接手首批資料，尚未保證有可點的縮圖。

### 第一輪，檢查提前啟查是否有效

| 自首頁送出算起 | IMG base | IMG overlap | 僅影片 base | 僅影片 overlap |
| --- | ---: | ---: | ---: | ---: |
| 開始查詢，ms | 163 | 99 | 187.5 | 111 |
| **提交首批，ms** | **411** | **184** | **358** | **207.5** |
| ≤ 200 ms 次數 | 0/8 | 6/8 | 0/8 | 3/8 |
| 第一張可點縮圖 pre-draw，ms | 1,220 | 1,168.5 | 1,306 | 1,167.5 |
| 完整清單就緒，ms | 2,770 | 3,176.5 | 1,049 | 1,110 |
| 快捲同步回呼，ms | 2,786 | 3,193 | 1,154.5 | 1,293.5 |

**淘汰零緩衝版。** 圖片首批改善，但影片仍高於目標 7.5 ms。圖片完整清單慢了 406.5 ms（14.7%），八輪全都比 base 最慢一輪更久。第三輪圖片首批 564 ms，其中 461 ms 在結果頁進入 `onCreate` 之前。這筆也列入統計。兩案的首批 SQL 中位數都只有 10–13 ms。優先重測 IO 等待主執行緒接收，以及首頁送出到結果頁開始建立的成本。

### 第二輪，確認完整載入與鍵盤交接

[逐輪結果](p0-search-schedule.csv)沿用相同媒體與啟動流程。每版每案暖身一次，六個有效輪次分別使用三版的六種排列，讓每版在每個位置各出現兩次。只比較同輪三版，不合併前組數值。四頁是控制暫存數量的候選上限，尚未逐一測所有容量。

- `control` 使用 base 的同一個 APK。
- `four` 沿用 overlap 的提前啟查，允許四頁排隊，降低第一個畫面忙碌時 IO 等待接手的時間。
- `focus` 在 four 基礎上，只有成功開啟全庫搜尋時，由結果頁既有的鍵盤處理接手。首頁不再於送出後立刻要求原輸入框清除焦點。返回首頁仍收起搜尋，留在首頁的資料夾篩選及空條件仍清焦點。

| 從首頁送出開始 | IMG control | IMG four | IMG focus | 僅影片 control | 僅影片 four | 僅影片 focus |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 結果頁進入 onCreate，ms | 83 | 83 | 78.5 | 108.5 | 109 | 71.5 |
| **提交首批，ms** | **405** | **188** | **186.5** | **353** | **217.5** | **186** |
| 首批範圍，ms | 230–566 | 164–198 | 168–194 | 337–373 | 184–599 | 168–201 |
| ≤ 200 ms 次數 | 0/6 | 6/6 | 6/6 | 0/6 | 1/6 | 5/6 |
| 第一張可點縮圖 pre-draw，ms | 1,234.5 | 1,223.5 | 1,261.5 | 1,284 | 1,148.5 | 1,159.5 |
| 完整清單就緒，ms | 2,758 | 2,743.5 | 2,754.5 | 1,070 | 931.5 | 214.5 |
| 快捲同步回呼，ms | 2,768 | 2,763 | 2,768.5 | 1,173.5 | 1,093.5 | 1,064 |

**保留 focus。** 相較同輪 control，首批中位數分別縮短 54.0% 及 47.3%，達到兩項中位數目標。圖片完整時間差 3.5 ms，不足以判定變快。圖片 pre-draw 慢 27 ms（+2.2%），影片快 124.5 ms（−9.7%）。不能據此推論所有縮圖變快。四頁緩衝單獨使用仍未讓僅影片達標，第六輪影片 599 ms，其中 483 ms 在結果頁建立前。

影片只命中 160 筆，最後一批有時趕在第一個耗時幀之前完成。focus 的六輪完整清單有四輪為 199–215 ms，其餘兩輪為 949、1,022 ms。快捲同步及可點縮圖仍約一秒，不能宣稱影片在 214.5 ms 即可操作。兩組數據均未開啟 Perfetto。

## 首張縮圖與畫面合成

依 [Perfetto 系統追蹤](https://perfetto.dev/docs/getting-started/system-tracing)錄製，在同一測試 VM 使用 [Trace Processor](https://perfetto.dev/docs/analysis/trace-processor) v60.0 離線分析。[FrameTimeline](https://perfetto.dev/docs/data-sources/frametimeline) 的 App 幀與顯示幀必須分開。原始系統追蹤含裝置活動，只在測試 VM 處理，存入專案的是匿名數值。

- 另開追蹤，不混入前面的 A/B。從 `SearchPerf` 的可點縮圖 pre-draw 紀錄，定位當時主執行緒的 `Choreographer#doFrame`。依程序、surface frame token 及結果頁圖層核對同一幀，排除同時更新的首頁圖層與丟棄幀，再以 display frame token 取得 SurfaceFlinger 顯示幀終點。這是模擬器的系統呈現時間，無法測出實體螢幕像素何時發光。
- [FirstThumbnailProbe](../app/src/androidTest/java/org/iurl/litegallery/FirstThumbnailProbe.kt) 在按鈕送出前啟表，記錄第一格掛載與佈局、可見圖片的 Glide 回呼及提交回呼。這些數字與首頁送出時間有少量起點差，回呼還會等待主執行緒。第一格不一定最先完成。不能把 Glide 回呼前的時間全部算成解碼，也不能將回呼視為上屏。
- [分析 SQL](../scripts/search-frames.sql) 的時間窗從首頁送出到 pre-draw 紀錄，以切片開始時間選取。最長幀取該切片完整長度，含可能跨過 pre-draw 的部分。`RV CreateView`、`RV OnBindView` 及 `shader_compile` 各自加總。主執行緒和 RenderThread 可以同時工作，巢狀區段不能與外層耗時相加。SQL 用奈秒相減再截取整毫秒，和兩個已截斷欄位相減可能差 1 ms。

[15 筆逐輪追蹤](p0-search-frames.csv)使用上面量過的暖快取，圖片兩版交替先後各五次，另在 focus 圖片後執行影片。每個案例單開測試程序，沒有另排追蹤暖身。每個 trace 均對應到唯一結果頁顯示幀。單位為毫秒。

| 量測 | IMG control | IMG focus | 僅影片 focus |
| --- | ---: | ---: | ---: |
| 首批交給清單 | 382 | 182 | 182 |
| 第一格掛載／佈局 | 457／465 | 299／308 | 286／293 |
| 可見縮圖的 Glide 回呼 | 1,214 | 1,208 | 1,154 |
| 首張可點縮圖 pre-draw | 1,258 | 1,281 | 1,199 |
| 提交回呼 | 1,400 | 1,367 | 1,289 |
| **對應的系統顯示幀終點** | **1,411** | **1,379** | **1,303** |
| 從 pre-draw 到顯示幀終點 | 164 | 108 | 110 |
| 最長主執行緒 doFrame／其中的 CPU 時間 | 662／193 | 769／224 | 709／189 |
| 從首頁送出至 pre-draw 的主執行緒 CPU 時間 | 610 | 625 | 582 |
| 最長 RV OnLayout | 131 | 161 | 139 |
| 建立／綁定列的累計時間 | 64／19 | 80／22 | 70／20 |
| 最長 RenderThread DrawFrames | 479 | 517 | 491 |
| RenderThread 著色器編譯累計 | 348 | 377 | 348 |

CPU 時間只加總 `sched_slice` 中主執行緒實際被排程且落在該時間窗的部分。不能把最長幀的全部時間歸因於 Kotlin 程式。各欄獨立取中位數。提交回呼可能比顯示更晚才被主執行緒處理。

**圖片的第一格較早掛載，但呈現時間改善有限。** 圖片幀終點差 32 ms，兩版範圍 1,317–1,463 與 1,344–1,411 ms 有重疊。最長主執行緒幀增加 107 ms，其中主執行緒 CPU 中位數多 31 ms。第一張縮圖所在的 App 幀 15 次都被標成 Late Present，關聯的 SurfaceFlinger 顯示幀有一次被標成 Late Present。未追蹤的首批目標達成，仍需追查第一幀停頓，不能以這組小樣本宣稱首屏已變流暢。

本組 Glide 回報全部為 `RESOURCE_DISK_CACHE`，尚未測量原始影片擷取或冷解碼。下一步先在實機比較首幀內建立網格項目、等待 RenderThread 和快取未命中時的成本。模擬器花數百毫秒編譯著色器，暫不據此改縮圖尺寸、預載量或新增快取。

在 Android 14 測試機上，每份 trace 只執行一次案例。下例由專案根目錄執行，需要安裝 Trace Processor 命令列工具。確認輸出僅一筆，若查不到或出現多筆，檢查裝置的幀標籤、追蹤時間窗和圖層名稱。較慢裝置可能需要延長[追蹤設定](../scripts/search-frames.pbtxt)的時間。

```sh
pkg=org.iurl.litegallery
mode=images  # 另跑 videos
trace="/data/misc/perfetto-traces/lg-$mode-$$.pftrace"
adb shell -T perfetto --txt -c - -o "$trace" <scripts/search-frames.pbtxt &
capture=$!
sleep 1
adb shell am instrument -w -e homeCase "$mode" -e traceThumb true \
    -e searchImages 100000 -e searchVideos 160 \
    -e class "$pkg.SearchPerformanceTest#homeSubmissionToFirstResults" \
    "$pkg.test/androidx.test.runner.AndroidJUnitRunner"
wait "$capture"
adb pull "$trace" "/tmp/lg-$mode-$$.pftrace" && adb shell rm "$trace"
trace_processor query -f scripts/search-frames.sql "/tmp/lg-$mode-$$.pftrace"
```

## 正確性與穩定性

- Core 275 項、Plus 362 項單元測試全數通過，無略過。兩者 Debug 與測試 APK 均成功建立。重建後的 Plus Debug SHA-256 與第二輪 focus 相同。
- [搜尋裝置測試](../app/src/androidTest/java/org/iurl/litegallery/SearchPerformanceTest.kt)六項通過。新測試在收到 128 筆後暫停續載，再換成只命中一筆的查詢。核對舊工作確實取消、沒有再次執行原查詢且結果正確。另一項先確認首頁螢幕鍵盤已開、點選搜尋、核對結果頁只有指定一筆且鍵盤收起，再確認返回首頁時搜尋列與鍵盤都收起。另四項涵蓋提前開第二張、重建後第一次送出、複合篩選替換和首頁資料夾篩選。
- [撤權測試](../app/src/androidTest/java/org/iurl/litegallery/SearchIndexTest.kt)改以 `NONE` 判定完全拒絕，與 `LIMITED` 分開。已建 100,160 筆後撤銷媒體權限，確認舊相簿與中繼資料不可讀、`IMG_` 不送出舊列、索引清空。重新授予讀取後用 `MediaAccessRegressionTest` 核對恢復 100,160 筆。
- [新版短測](p0-schedule-soak.csv)使用 `bash scripts/search-soak.sh search 120 100000 60`。同一程序完成 30 輪搜尋及回相簿，30 次都能提前開圖。暖身、結束、靜置 45 秒及最後一次要求 GC 後的 PSS 分別為 180.6、204.1、200.9、171.5 MiB。結束及靜置時仍有 3 個已關閉 Activity 的弱參照可取得，最後 GC 後為 0。測試期間未發生 OOM、ANR 或重啟。僅有兩分鐘，無法排除長期累積。前版的 [30 分鐘結果](p0-validation.md)使用不同 AVD 容量與排程，不合併比較。

在 Android 14 測試裝置開啟軟體鍵盤，授予完整讀取權限。以下重跑兩個新案例。撤權測試需另在已建庫的專用裝置撤銷圖片、影片、已選媒體權限並關閉所有檔案存取後，指定 `-e searchRevoked true` 與 `SearchIndexTest#revokedAccessCannotReadThePreviousIndex`。這會清空測試裝置的媒體索引，測後要恢復授權及建庫。

```sh
pkg=org.iurl.litegallery
runner="$pkg.test/androidx.test.runner.AndroidJUnitRunner"
for task in replacingInitialSearchCancelsItsProducerAndCannotPublishOldResults \
    homeSearchTransfersFocusAndCollapsesOnReturn; do
    adb shell am instrument -w -e searchImages 100000 -e searchIme true \
        -e class "$pkg.SearchPerformanceTest#$task" "$runner"
done
```

## Release 冷啟動

[冷啟動逐輪數據](p0-schedule-cold.csv)沿用[前次報告](p0-validation.md)的 Plus Release 測法，以測試金鑰簽署。B 為加入 P0 前的搜尋版，Focus 為本次包含兩個搜尋改動的最終版。相同裝置、已建索引及混合媒體，依 B、Focus、Focus、B 四區塊交錯，每區塊先暖身一次後有效五次。每次執行 `am force-stop` 再用 `am start -W`，只採用確定為 COLD 的 TotalTime。

| 版本 | 有效次數 | 範圍，ms | 中位數，ms |
| --- | ---: | ---: | ---: |
| B | 10 | 658–891 | 698.5 |
| Focus | 10 | 668–880 | 693.5 |

第一組中位數減少 5 ms（−0.72%）。前兩區塊有多次超過 790 ms，因此再做[反向複測](p0-schedule-cold-mirror.csv)。相同 APK，改以 Focus、B、B、Focus 排序。B 十次範圍 644–765 ms，中位數 688 ms。Focus 十次範圍 653–712 ms，中位數 679.5 ms（−1.24%）。兩組均符合 3% 上限，差距小於逐輪波動，不推論啟動速度有穩定提升。

Core、Plus 的 Debug、Android 測試 APK 與 Release 均建置成功。檢查合併後的兩版 APK，只有 Plus 宣告網路及網路狀態權限。未新增相依套件。

## 測試環境復原

測後移除本次產生的 160 支影片，確認 MediaStore 回到 100,000 張照片、0 支影片。復原後首次核對誤用了要求同時含相片與影片的 `MediaAccessRegressionTest`，在素材前置條件失敗。保留該條件，改用適合純相片的 [IndexedAlbumTest](../app/src/androidTest/java/org/iurl/litegallery/IndexedAlbumTest.kt)。以最終版重新同步索引，逐筆核對十萬筆分頁與 MediaStore，通過。完成匿名數值匯出後移除本輪原始系統追蹤。

## 後續驗收

- 同裝置的 `IMG` 與僅影片都命中多頁，影片只有 160 支。補測高比例影片、冷縮圖、低階實機和 1k／10k／50k 各規模，核對單筆、零筆及完整身分與排序。現階段沒有新增資料庫索引或更換縮圖引擎的依據。
- 保留同程序部分授權切換、SAF、真實抽卡與異動中 Viewer 的驗收。還需更低頻率的長時間記憶體取樣、首次建庫 P95 及一般相簿長滑。未宣告 P0 全面完成。
