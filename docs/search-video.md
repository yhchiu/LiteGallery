# 影片搜尋首張縮圖的顯示時間

2026-12-29 ・ [上次手動搜尋](search-submission.md) ・ [逐次搜尋計時](search-video.csv) ・ [逐幀對照](search-video-trace.csv) ・ [02A 計畫](plans/2026-12-28-02-everyday-browsing.md)

**保留查詢送出後、首次佈局前顯示篩選列的版本。** 在第二次暖快取對照中，每版 20 次，從首頁送出到首張可點縮圖進入 pre-draw 的中位數由 750 降至 702.5 ms，P95 由 954 降至 742 ms。獨立追蹤每版十次，對應的系統顯示幀中位數從 814.5 降至 759.5 ms，十對中九對較早，最慢一筆卻由 891 增至 938 ms。首輪小樣本方向不一，尚不能保證實機的慢幀也改善。

## 先重現上次的問題

沿用同一台 Android 14 x86_64 唯讀 AVD，4 vCPU、2,560 MiB RAM、一般 Java heap 192 MiB、SwiftShader、720 × 1280、320 dpi，關閉動畫。完整授權下，確認 100,000 張合成 JPEG 與 160 支內容相同、檔名不同的 640 × 360、24 fps、一秒無聲 H.264 測試片。各次重新啟動程序並沿用建好的索引。測量時停止建置。

沿用 Plus Debug 與同一個測試 APK。以下為本報告的版本代號及 APK SHA-256 前 12 碼。before 和 target 均直接沿用上次量測的 APK，row 和 move 各自只改 target 的一處時機。

| 代號 | APK | 說明 |
| --- | --- | --- |
| before | `cffcc46b79f7` | `1f2da4f`，結果頁佈局含四個篩選按鈕 |
| target | `f58c80e2739f` | `dfff11e`，先送出首批，建立選單時才展開篩選列 |
| row | `1ad45f0d5626` | 結果頁送出初始查詢後立刻展開篩選列 |
| move | `42be07e42b13` | 只有網格實際移動時才把捲動事件傳給 Glide 預載器，未採用 |

先前兩版各 20 次的影片 pre-draw P95 是 764 → 850 ms。這次分兩組各做 24 對。以下所有時間單位都是 ms。P95 取排序後第 ⌈0.95 × n⌉ 筆。樣本不足 20 次只報中位數和最慢值。

| before → target | 首批中位數 | 首批超過 200 ms 次數 | 縮圖預繪中位數 | 預繪 P95 | 完整就緒中位數 |
| --- | ---: | ---: | ---: | ---: | ---: |
| warm，開啟縮圖探針 | 204.5 → 188 | 14 → 7 | 717.5 → 738 | 919 → 962 | 481 → 192 |
| verify，關閉探針，反轉安裝順序 | 202.5 → 184.5 | 13 → 7 | 730 → 734.5 | 875 → 815 | 477 → 189 |

兩次都重現首批及完整結果提早、首張縮圖預繪中位數略晚。P95 變動方向不同，無法把 86 ms 視為固定退步。warm 的 48 次計時都命中 `RESOURCE_DISK_CACHE`。verify 沒有額外探針，無法逐筆確認來源。兩組同時改了探針和執行順序，無法拆出純探針成本。

## 解碼與主執行緒

另外錄製 Perfetto，每版 16 次暖快取（disk），前八輪另做空快取（empty）。每列分別取中位數。

| before → target | 首批 | 首格佈局 | Glide 回呼 | 縮圖預繪 | 系統顯示幀終點 |
| --- | ---: | ---: | ---: | ---: | ---: |
| disk | 213.5 → 191.5 | 321 → 301 | 720.5 → 722.5 | 758 → 771 | 810.5 → 831.5 |
| empty | 210.5 → 204.5 | 322.5 → 308.5 | 792 → 806 | 832 → 861.5 | 890.5 → 931.5 |

- 暖快取的 Glide 磁碟執行緒在網格開始綁定後記錄到 68 個 `decodeBitmap` 區段（中位數），含尺寸讀取和畫面外預載。同一輪合計中位數 23 → 21.5，最後一段結束時間 471.5 → 452。從最後一段結束到探針觀察到主執行緒回呼，逐輪相減的中位數仍有 255 → 259.5。單張解碼無法解釋整段等待。
- 空快取均為 `LOCAL`。首次觀察到系統 AVC 解碼器完成工作的時間 408.5 → 378.5，Glide 來源執行緒最長已結束 Binder 呼叫為 259 → 260。系統事件可能包含其他影片的取幀。不能把這些數字當作第一張圖的獨立取幀耗時。
- target 在網格開始綁定後仍建立篩選列。從開始綁定到預繪前，Material Chip 建立時間合計中位數在 disk 由 5.5 增至 33，empty 由 6.5 增至 43.5。兩版第一輪都先綁定 15 格，之後才套用展開的篩選列高度。這讓我們優先驗證控制項何時參與佈局。

## 哪個改動值得保留

第一輪輪替三版測試。pilot 為沒有錄 Perfetto 的暖快取，每版 12 次。hot 和 local 是另外每版六次的暖、空快取追蹤。下面三欄依序為 target、row、move。

| 中位數 | target | row | move |
| --- | ---: | ---: | ---: |
| pilot 首批 | 186 | 193.5 | 191 |
| pilot 預繪 | 716.5 | 731 | 743.5 |
| pilot 幀提交回呼 | 766.5 | 768.5 | 798 |
| hot 系統顯示幀終點 | 857 | 759.5 | 906.5 |
| local 系統顯示幀終點 | 933.5 | 849 | 887 |

move 的暖快取解碼區段由 68 減至 30，合計時間由 21 減至 11，暖快取的預繪和顯示卻都較晚。保留既有 20 個位置的預載策略。row 在兩種追蹤都較早顯示，但 pilot 的 12 對中只有五對預繪較快，故追加獨立對照。

| target → row | 每版次數 | 首批中位數 | 首批超過 200 ms 次數 | 預繪中位數 | 幀提交回呼中位數 | 預繪較快 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| check 暖快取影片 | 20 | 187 → 180.5 | 5 → 4 | 750 → 702.5 | 787 → 743.5 | 16 對 |
| cold 空快取影片 | 10 | 190 → 179.5 | 2 → 0 | 806 → 752 | 859 → 789.5 | 8 對 |
| photo 暖快取照片 `IMG` | 10 | 188.5 → 191.5 | 4 → 3 | 808 → 764.5 | 849 → 798.5 | 7 對 |

screen 是另十對有 Perfetto 的暖快取影片。首次綁定由 15 減至 12 格，首格佈局由 296 延至 332.5，但主執行緒在縮圖預繪前實際使用 CPU 的中位數從 546.5 減至 528.5。系統顯示幀終點有九對較早，逐對差值中位數為 −70。追蹤下的首批中位數由 187.5 增至 200.5。兩版 App 幀十次均標記 Late Present，系統顯示幀各一次 Late Present。追蹤值和未追蹤的首批門檻分開報告。

**取捨**　[結果頁](../app/src/main/java/org/iurl/litegallery/GlobalSearchResultsActivity.kt)已知有初始查詢時，先送出查詢再建立篩選列。選單仍負責編輯器焦點，重複展開時沿用控制項。這會拉長部分 Activity 建立時間，換來第一次佈局就按可見高度建立網格。首頁、一般相簿仍然按需建立按鈕。沒有增加解碼、預查、背景任務、快取容量或依賴。若小螢幕、字級、分割畫面或實機鍵盤有回歸，可獨立回退這項結果頁改動。

## 測法與限制

- [Android 測試](../app/src/androidTest/java/org/iurl/litegallery/SearchPerformanceTest.kt)用 [ThumbPerf 探針](../app/src/androidTest/java/org/iurl/litegallery/FirstThumbnailProbe.kt)判斷可見、可點且已有 Bitmap 的縮圖。每次核對首批 128 筆，完整影片 160 筆或照片 100,000 筆。每組內交錯安裝，兩版每輪交換先後，三版依六種排列輪替。第 0 輪若有列出只做暖身。各組獨立計算，未剔除慢樣本。
- warm、verify、pilot、check、cold、photo 沒有錄製系統追蹤。disk、empty、hot、local、screen 獨立量測。空快取僅在合成資料的專用唯讀 AVD 停止 App，暫移 Glide 的 `cache/image_manager_disk_cache`，測後停止程序並恢復原快取。檔案系統及系統解碼器仍可能已暖機。
- CSV 的 `firstMs` 與 `completeMs` 分別是從首頁送出到首批和整批就緒，對應[前次報告](search-submission.md)的 `homeFirstMs` 及 `queryMs + readyMs`。本報告的 `readyMs` 專指 Glide 回呼。`createdMs`、`attachedMs`、`layoutMs`、`readyMs`、`preDrawMs` 和 `commitMs` 從探針啟動計時，稍早於首頁送出。預繪比較用 App 的 `homePreDrawMs`。幀提交回呼可能較晚才由主執行緒執行。
- [追蹤設定](../scripts/search-video.pbtxt)每次只錄一個動作。[SQL](../scripts/search-video.sql)把結果頁 `Choreographer#doFrame` 與該圖層的 Surface Frame、Display Frame 配對，排除丟棄幀。CSV 的 `preDrawLogMs` 來自 Android 日誌的時間戳，`displayMs` 取 SurfaceFlinger 關聯幀的結束時間。這是模擬器 FrameTimeline 的呈現估計，實體面板仍待驗證。空值用 `na`，如 row 在網格綁定後沒有 Chip 建立區段。
- 可在相同資料集的專用裝置上跑下列命令。每次使用不同檔名，等 Perfetto 結束後再讀取。純計時只跑 instrumentation 和 logcat，verify 另移除 `-e traceThumb true`。在慢速設備應延長錄製視窗。

```bash
pkg=org.iurl.litegallery
adb shell perfetto --txt -c - -o /data/misc/perfetto-traces/video.pftrace < scripts/search-video.pbtxt &
recorder=$!
sleep 0.5
adb shell am instrument -w -e searchImages 100000 -e searchVideos 160 \
  -e homeCase videos -e traceThumb true \
  -e class "$pkg.SearchPerformanceTest#homeSubmissionToFirstResults" \
  "$pkg.test/androidx.test.runner.AndroidJUnitRunner"
wait "$recorder"
adb logcat -d -s SearchPerf:I QuickFilterTest:I ThumbPerf:I
adb pull /data/misc/perfetto-traces/video.pftrace
trace_processor_shell query -f scripts/search-video.sql video.pftrace
```

測量使用 Trace Processor v60.0。每次需確認 `OK (1 test)`、程序和查詢起點一致，並核對 SQL 只輸出一行。共核對 104 份追蹤。接下來優先在低記憶體實機驗證較長及高解析影片、冷快取和快速捲動。
