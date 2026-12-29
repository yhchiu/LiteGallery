# 首頁首張封面與冷啟動

2026-12-29 ・ [02A 首頁快速分類](home-quick-filters.md) ・ [效能門檻](plans/2026-12-28-roadmap.md) ・ [首屏繪製分析](first-screen-performance.md)

**建議保留首次建庫排程與延後建立篩選按鈕兩項改動。** 十萬張照片的模擬器對照中，首張可點封面進入 pre-draw 的中位數提前 175 ms，P95 提前 306 ms。已建索引的 Release 冷啟動中位數、首次完整建庫與相簿短滑 P95 均符合門檻。

**仍不建議將首頁驗收全部勾選。** 空白安裝的冷啟動首輪增加 3.41%，反序複測增加 2.09%。首次展開搜尋多花 16.5 ms。混合媒體手動搜尋 `IMG` 的首批中位數 218 ms，仍超過 200 ms。下一步先用實機量送出搜尋到結果頁建立的等待，並補測實際顯示時間與啟動慢樣本。

後續的[手動搜尋對照](search-submission.md)另測混合媒體。共用篩選列並調整結果整理時機後，照片與影片的首批中位數均達標，影片首張縮圖的慢樣本仍待驗證。

## 對照與環境

同一台 Android 14 x86_64 唯讀 AVD，4 vCPU、2,560 MiB RAM（要求 2,048 MiB，模擬器自動提高）、192 MiB 一般 Java heap 上限、SwiftShader、720 × 1280、320 dpi，系統動畫關閉。主儲存區 Pictures/LiteGalleryBench 有十萬張合成 JPEG，混合搜尋與授權案例另加 160 支影片。使用遠端 VM，量測時已停止編譯，計時不與其他案例並跑。

每組的 `before` 均為 [02A 首頁入口](home-quick-filters.md) 的 `acc627e`，Plus Debug／Release APK 的 SHA-256 前 12 碼是 `5d4ee6acae0a`／`24578cd45697`。所有成品均為 6.2.0，versionCode 620，Release 用測試簽章。各組 `target` 如下。每組都和當次的原版對照，不跨組計算改善幅度。

| CSV 系列 | 改動與取捨 | Debug | Release |
| --- | --- | --- | --- |
| pilot | 所有首頁都提早查詢。捲動後點擊變慢，縮小範圍 | `6793e4123f7f` | `7d3974ca58ed` |
| newdb | `66aad08`，只提前新資料庫。封面變快，首次啟動稍慢 | `8970936c32d9` | `f1bd0637da48` |
| layout | 新庫等到首次 pre-draw 才開始。首次啟動仍慢，未採用 | `ff104a6795b4` | `81515bba5be3` |
| hidden | 等有資料才顯示整個下拉更新容器。封面變慢，未採用 | `9f91c9b3b442` | `18a24b5a7aea` |
| **chips** | **最終版 `1f2da4f`**，採 newdb 排程，另延後建立搜尋篩選按鈕 | `cffcc46b79f7` | `de3369a4da56` |

layout、hidden 各做五組 Debug 建庫試驗。前者可點封面中位數從 1,227 降至 1,055 ms，後者從 1,254 增至 1,448 ms。兩者的空白安裝 Release 各做二十組。newdb 的封面 P95 從 1,451 降至 1,272 ms，但曾等到 2,086 ms。這些結果保留在原始檔，未併入 chips。

## 首頁排程與搜尋按鈕

[MainActivity](../app/src/main/java/org/iurl/litegallery/MainActivity.kt) 原本先到 IO 讀取來源入口，回主執行緒啟動預覽收集，再從主執行緒切到 IO 讀取本機索引。即使 Core 沒有其他來源，第二段也可能排在首次佈局與繪製之後。Plus 只需從本機設定取得 NAS 伺服器數量。

最終版只在首頁沒有資料、取得完整授權且還沒有資料庫檔案時，讓兩段讀取在同一個 IO 區塊接續執行。[資料庫](../app/src/main/java/org/iurl/litegallery/MediaIndexDatabase.kt)已開啟時直接沿用原排程，否則在上述首頁及授權條件成立時由 IO 檢查一次檔案是否存在。這個檢查只決定排程，既有資料庫即使未建完、已過期或需要遷移，仍會走原來的續建、驗證與修復流程。

完整授權且首頁尚無資料時，在主執行緒收集既有的 `StateFlow`。預覽先到，稍後訂閱仍可讀取最新值。正式清單先完成，直接略過預覽。收集工作隸屬這次載入，查詢結束或失敗時取消，銷毀 Activity 或撤權時一起取消。每次顯示預覽與發布正式資料前都再次核對授權範圍。

[首頁佈局](../app/src/main/res/layout/activity_main.xml)保留原來的搜尋列，用 `ViewStub` 延後建立[四個篩選按鈕](../app/src/main/res/layout/search_filter_chips.xml)。第一次展開時建立並綁定事件，收合後再打開沿用同一組。搜尋列不可見時略過標籤格式化。空畫面的清除按鈕獨立綁定，未使用搜尋時不會觸發建立。這項取捨會將部分啟動成本轉移到首次展開搜尋。

沒有調整 Glide、圖檔尺寸、動畫、索引內容或 Room schema，也沒有加入預掃、常駐資料、背景服務、網路請求或依賴。若其他裝置重現卡頓或預覽錯誤，可分別還原按鈕延後建立或首頁排程，保留權限檢查與測試。既有資料不需遷移。

## 首次建庫與可點封面

[Plus Debug 原始值](home-cover-index.csv) 的 chips 組每版 20 次，奇數輪先新版、偶數輪先原版。每次停止程序，在拋棄式模擬器安裝後只清除本 App 資料，預先授權，重新冷啟動。媒體保持不變。每次按 PID 檢查只有一次完整發布、從 0 建到 100,000 筆、MediaStore 查詢 2 次且未觸發搜尋。關閉追蹤，P95 取每版數值由小到大第 19 筆。

| 指標（ms） | 原版中位 | 新版中位 | 變化 | 原版 P95 | 新版 P95 | 變化 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 首頁建立到開始建庫 | 636 | 243 | −61.79% | 769 | 293 | −61.90% |
| 首頁建立到封面 pre-draw | 1,252 | 1,077 | −13.98% | 1,462 | 1,156 | −20.93% |
| 程序啟動到封面 pre-draw | 1,614 | 1,451 | −10.10% | 1,824 | 1,598 | −12.39% |
| 建庫本身 | 14,075 | 14,244.5 | +1.20% | 14,537 | 14,527 | −0.07% |
| 首頁建立到索引發布 | 14,721 | 14,485 | −1.60% | 15,181 | 14,753 | −2.82% |
| 系統 TotalTime（Debug） | 1,061.5 | 1,077 | +1.46% | 1,200 | 1,147 | −4.42% |

[封面記號](../app/src/main/java/org/iurl/litegallery/BrowseTiming.kt)要求列可點、縮圖已有點陣圖且與畫面相交。`indexPublishedMs` 由 [IndexPerf](../app/src/main/java/org/iurl/litegallery/MediaIndexRepository.kt) 的 `committedAt − (at − coverMs)` 推算，減掉建庫的 `elapsedMs` 就是 `indexStartMs`。均使用裝置的 elapsedRealtime 時基。

20 組有 19 組更早到達封面 pre-draw，配對差值中位數為 −140.5 ms，最差 +211 ms。原版與新版封面最大值分別為 1,549、1,418 ms。建庫本身有 14 組稍慢，P95 仍在 +5% 內。從首頁建立起算，17 組提早發布。前一份報告的 1,677 ms 屬另一次實驗，不能直接相減。

## Release 冷啟動

停止程序後以 `am start -W` 檢查 `Status: ok`、`LaunchState: COLD` 及 `TotalTime`。下表為最終版 chips 與各自的原版，每版每組各 20 次。Release 沒有封面日誌。Roadmap 用已建索引的中位數檢查 +3% 門檻，空白安裝另比照同一標準。

| 條件 | 原版中位與範圍 ms | 新版中位與範圍 ms | 中位變化 | 原版／新版 P95 ms |
| --- | --- | --- | ---: | --- |
| [已建索引](home-cover-cold.csv) | 552（497–693） | 529.5（493–704） | −4.08% | 624／662 |
| [空白安裝](home-cover-fresh.csv) | 528（505–750） | 546（495–697） | +3.41% | 621／598 |
| 空白安裝反序複測 chipsReverse | 550（522–701） | 561.5（504–752） | +2.09% | 582／625 |

已建索引採原版 A、新版 B，依 ABBA、BAAB 安裝八組。每組一次暖身（iteration 0）不列入，再計五次。中位數通過，P95 增加 38 ms。空白安裝每次重設測試 App 資料並預先授權，奇數輪先新版、偶數輪先原版，反序複測交換順序。量到啟動畫面後再等兩秒結束程序，只看啟動，未等完整索引發布。沒有模擬首次授權對話框。

只提前新資料庫的 newdb 兩輪空白安裝分別增加 3.87%、5.87%。layout、hidden 分別增加 3.98%、4.68%。最終版兩輪結果落在門檻兩側，**空白安裝尚未穩定通過**。首幀與可操作封面是不同的里程碑，不能互相抵銷。

## 首頁搜尋與分類入口

[單版測試](home-cover-search.csv)發現，若已有索引也提前取回清單，pilot 在首頁捲動後立即點分類，十次有八次超過 200 ms。因而另以同一資料集進行[交錯安裝對照](home-cover-shortcuts.csv)，並保留原有資料庫的啟動順序。每次以新測試程序執行，按 PID 與 `run` 核對首批及完整結果。首頁送出或點擊到首批 128 筆提交網格使用 `homeFirstMs`，已包含建立結果頁與頁內查詢，尚未等縮圖顯示。

### 分類入口

每個操作每版各五次照片、五次影片，奇數輪先 target、偶數輪先 before。捲動案例在同一個主執行緒回呼捲動 32 px 後立即執行 `performClick()`。返回時檢查首頁頂端位置。可比對的 `coverToTapMs` 記錄從封面 pre-draw 到點擊或送出的間隔，不列入首批耗時。

| 交錯對照 | 操作 | 原版中位 ms | 測試版中位 ms | 原版超過 200 ms | 測試版超過 200 ms |
| --- | --- | ---: | ---: | ---: | ---: |
| pilot | 直接點分類 | 148 | 158 | 0／10 | 1／10 |
| pilot | 捲動後立即點擊 | 171 | 234 | 1／10 | 5／10 |
| newdb | 直接點分類 | 151.5 | 152.5 | 0／10 | 0／10 |
| newdb | 捲動後立即點擊 | 173.5 | 185 | 2／10 | 3／10 |
| chips | 直接點分類 | 150 | 149.5 | 0／10 | 0／10 |
| chips | 捲動後立即點擊 | 169.5 | 167.5 | 1／10 | 0／10 |

最終版直接點照片、影片的中位數為 156、146 ms，捲動後點擊為 181、167 ms。20 次均在 133–188 ms 之間。先前 newdb 的最慢一筆 636 ms，其中 517 ms 在進入結果頁建立流程前。各組對照亦有波動，不宜將這些差異全部歸因於延後建立按鈕。

### 手動搜尋

混合資料的單版測試 chips，`IMG`、僅影片中位數分別為 214、209 ms。以下是另一次交錯對照，混合資料與純照片分組報告。

| 條件 | 每版次數 | 原版中位 ms | 最終版中位 ms | 原版超過 200 ms | 最終版超過 200 ms |
| --- | ---: | ---: | ---: | ---: | ---: |
| chipsManual 混合媒體的 `IMG` | 5 | 219 | 218 | 4 | 5 |
| chipsManual 混合媒體的僅影片 | 5 | 221 | 199 | 3 | 2 |
| chipsJpeg 純照片的 `IMG` | 10 | 185 | 191 | 3 | 2 |

混合媒體 `IMG` 從送出到結果頁開始建立的中位數由 85 增到 109 ms，頁內首批由 126 降到 117 ms。各階段中位數不能直接相加。純照片最慢一次 204 ms。每次均已建索引，兩批資料的測試時段不同。無法據此判定增加影片造成變慢。需再對照實機輸入法、首頁繪製及 Activity 切換。

**首次展開的代價**　用同一支測試 APK 包住 `expandActionView()` 的同步呼叫。上表 20 次合計，原版中位數 37 ms（29–55），新版 53.5 ms（45–69）。這 16.5 ms 差異發生在使用者送出之前，未計入首批時間，也未包含鍵盤變成可見的時間。收合再展開已驗證重用同一個按鈕。只有這兩組手動對照記錄 `expandMs`，其餘留 `na`。

## 一般相簿短滑

沿用[十萬張相簿短滑](home-quick-filters.md)，每組兩版共用同一支 Android 測試 APK，直接開啟 `FolderViewActivity`。各暖身一次，再各十輪交錯安裝，奇數輪原版先。[每組 22 次](home-cover-scroll.csv)均從 Room 讀一次（21 頁），沒有即時重掃。取每輪 `gfxinfo` 的 P95、P99 再算中位數。慢幀率以總幀數加權，PSS 是結束時的中位數。下表為 chips。

| 版本 | P95 ms | P99 ms | 慢幀／總幀 | 慢幀率 | 距離 px | 配置 MiB | PSS MiB |
| --- | ---: | ---: | --- | ---: | ---: | ---: | ---: |
| 原版 | 45 | 77 | 279／4,428 | 6.30% | 7,264 | 3.98 | 139.55 |
| 新版 | 44 | 75 | 289／4,459 | 6.48% | 7,639 | 4.10 | 139.96 |

本次短滑 P95 −2.22%，符合 +5% 上限，慢幀率增加 0.18 個百分點，捲動距離也較長。這條路徑不經首頁，只作回歸檢查。上次入口推出前後兩輪結果方向不一致，仍須在實機補原手勢及固定距離對照。

## 追蹤延遲出現在哪裡

[Perfetto 逐次數值](home-cover-trace.csv)按 iteration 區分五次實驗。每次只有一個本機測試資料夾。清除測試 App 資料，重新授權，錄製 5.4 秒，錄製開始一秒後冷啟動，只分析可見封面附近的工作。此組提前結束程序，不計入完整建庫。

- 第 1–8 次交錯比較入口推出前的 `old`（`ac67ff5`）及加入入口的 `base`（`acc627e`），各四次。`base` 的 Glide `decodeBitmap` 累計只有 3–11 ms，同一時段主執行緒 `postAndWait` 卻佔 403–674 ms。`old` 每次解碼均為 3 ms，等待 340–371 ms。先查主執行緒的等待及送出縮圖工作的時機。
- 第 11–26 次拆開排程與載入動畫的影響。每四次均包含四種組合，每種共四次。下表是中位數，單位 ms。以首頁 `onCreate` 為起點，只有解碼與等待兩欄是累計耗時。

| 組合 | Glide 磁碟執行緒首次工作 | 最後解碼結束 | 解碼合計 | 主執行緒等待 | 封面 pre-draw | 同幀 RenderThread 結束 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| base 原版 | 998.5 | 1,053.5 | 3 | 443.5 | 1,269 | 1,665.5 |
| still 僅移除轉圈動畫 | 989.5 | 1,048.5 | 3 | 435.5 | 1,258.5 | 1,651.5 |
| early 僅調整排程 | 754.5 | 843 | 3 | 281.5 | 1,112 | 1,528.5 |
| both 兩者都改 | 730 | 797.5 | 8.5 | 293.5 | 1,108.5 | 1,501 |

只改排程時 Glide 首次工作提前 244 ms。額外拿掉動畫，pre-draw 再提前 3.5 ms，四次資料不足以判定有額外好處。保留原來的載入回饋。這個實驗顯示調整排程能縮短等待，無法據此斷定上次兩個慢樣本的原因，或把整段等待都算到某個 UI 元件。

第 31–40 次比較 base 與第一版 faster，第 41–50 次比較 base 與 newdb（fresh），第 61–70 次比較 base 與最終版 chips。各版各五次，取中位數，單位 ms，最後一欄另列可配對的樣本數。

| 組合 | Glide 磁碟執行緒首次工作 | 主執行緒等待 | 封面 pre-draw | 同幀 RenderThread 結束 | 顯示幀結束（可配對數） |
| --- | ---: | ---: | ---: | ---: | ---: |
| base（31–40） | 979 | 459 | 1,276 | 1,659 | 1,672（5／5） |
| faster（31–40） | 742 | 299 | 1,109 | 1,516 | 1,535（3／5） |
| base（41–50） | 981 | 438 | 1,254 | 1,650 | 1,707（3／5） |
| fresh（41–50） | 756 | 290 | 1,128 | 1,523 | 1,549.5（4／5） |
| base（61–70） | 1,004 | 441 | 1,279 | 1,664 | 1,690（5／5） |
| chips（61–70） | 747 | 280 | 1,132 | 1,534 | 1,545（3／5） |

`renderEndMs` 以包含封面 pre-draw 的 `Choreographer#doFrame` 序號配對 `RenderThread` 的 `DrawFrames`。`displayMs` 再經首頁圖層與 FrameTimeline 的相同顯示幀序號配對 SurfaceFlinger，排除丟棄幀。缺少對應記錄留作 `na`。幀結束仍無法證明面板像素已可見，也沒有把缺值填成 pre-draw 時間。

## 正確性與取消

- [FirstBrowseTest](../app/src/androidTest/java/org/iurl/litegallery/FirstBrowseTest.kt) 在新安裝的建庫預覽出現後重建首頁。重建前後封面皆可點，總數為「…」，三個入口停用。正式清單發布後，總數和照片數為 100,000，三個入口啟用，預覽為空。Core、Plus 各執行兩次，訂閱數每次均為 1 → 1 → 0。四次均從已寫入的 128 筆續建，補齊 99,872 筆。
- Plus 另驗建庫中提早開圖、下拉更新、[索引與 MediaStore 逐筆比對](../app/src/androidTest/java/org/iurl/litegallery/IndexedAlbumTest.kt)，以及十項[搜尋回歸案例](../app/src/androidTest/java/org/iurl/litegallery/SearchPerformanceTest.kt)。涵蓋取消、條件切換、結果頁重建、Viewer、資料夾順序與鍵盤。
- 混合資料使用 [MediaAccessRegressionTest](../app/src/androidTest/java/org/iurl/litegallery/MediaAccessRegressionTest.kt) 驗證 Plus 的照片與影片授權，依序只授權照片、只授權影片、完全撤權、再恢復完整。單類各核對 100,000、160 筆，恢復後 100,160 筆。Core、Plus 均點擊三個入口，核對結果與排序。Plus 另測帶著舊搜尋草稿點分類。這組沒有重做 Android 部分選取切換，先前的[部分選取及卸載報告](p0-memory-and-sources.md)另列。
- 一次準備純照片集時誤用了同時要求照片與影片的授權案例，因無影片中止。改用 `IndexedAlbumTest` 完成純照片集核對。上述完整授權案例使用混合集，未修改測試門檻。
- 編譯和 Android 測試均在遠端 VM 執行。實機未連線，無法驗證實體面板、低記憶體手機的長尾及 TalkBack。

## 重測與實機驗收

只在已備份的專用測試裝置操作，先準備[十萬張測試相簿](large-album-performance.md)，保持相同授權、顯示尺寸、排序、動畫及電源條件。將 Android 版本、記憶體、GPU、媒體組成及是否已建索引分開記錄。不要在日用手機清除資料。含 NAS 設定的安裝也不要拿來重設。

### 量一次 Debug 冷啟動

選定 Android 11 以上、螢幕已解鎖、完整授權且可見 JPEG 資料夾的測試機。預裝 Debug APK，先完成建庫。執行[單次腳本](../scripts/home-cover.sh)會停止這個 App 並重新開啟，不安裝 APK、不改授權、不清資料或系統日誌。它會檢查冷啟動、PID 與本次程序的起始時間，只輸出毫秒值。若在專用空白安裝只做首次量測，先用測試工具預授權，量完請等建庫完成再進行下一個操作。腳本在 AVD 已跑過，另用模擬輸出核對參數、舊日誌與暖啟動的處理。

```bash
export ANDROID_SERIAL=YOUR_TEST_SERIAL
bash scripts/home-cover.sh
```

Release 沒有 `IndexPerf`。用相同資料集，已建庫狀態下交錯安裝兩版 Release，分別執行 `adb shell am force-stop org.iurl.litegallery` 和 `adb shell am start -W -n org.iurl.litegallery/.MainActivity`，只收 `COLD` 且成功的 `TotalTime`。再依[快速入口報告](home-quick-filters.md)分別重測首次建庫、冷啟動、短滑、捲動後立即點擊。不要混用 Debug 和 Release。

### 釐清繪製等待

每份追蹤只錄一次啟動。以下示例在測試機錄製系統事件，原始檔可能含其他程序資訊，請在受控環境分析，只保留去識別的統計值。將 `tp` 指向 Perfetto trace_processor_shell，本次使用 v60.0。

```bash
mkdir -p perf-results
p=org.iurl.litegallery
out=/data/misc/perfetto-traces/litegallery-home-$$.pftrace
adb shell am force-stop "$p"
sed -e 's/duration_ms: 10000/duration_ms: 5400/' \
    -e 's/SearchPerf/IndexPerf/' -e 's/ThumbPerf/CoverPerf/' \
    scripts/search-frames.pbtxt |
    adb shell perfetto --txt -c - -o "$out" &
capture=$!
sleep 1
adb shell am start -W -n "$p/.MainActivity"
wait "$capture"
adb pull "$out" perf-results/home.pftrace
"$tp" query -f scripts/home-cover.sql perf-results/home.pftrace
```

[SQL](../scripts/home-cover.sql)以 `IndexPerf` 訊息時間減去 `coverMs` 還原起點，時間受日誌寫入延遲與毫秒取整影響。`firstRowMs` 包含標頭，`glideDiskMs` 是首次可觀測的執行緒工作，`decodedMs` 是最後一次解碼切片結束。多個資料夾時無法用它們指認單張照片。`createViewMs`、`bindViewMs`、`decodeMs` 是相關切片總長。`renderWaitMs` 和 `shaderMs` 分別累加 pre-draw 前的 `postAndWait` 及 `shader_compile`。不同執行緒可重疊，不能相加推算總延遲。

### 建庫中重建首頁

使用配對的 Debug 與測試 APK。需全新、已完整授權、僅有十萬張 JPEG 的測試安裝，不能先開首頁。檢查輸出確實執行一個案例，避免把缺少參數時的略過當成通過。

```bash
p=org.iurl.litegallery
adb shell am instrument -w -e recreateIndexImages 100000 \
    -e class "$p.FirstBrowseTest#recreateDuringIndexPreview" \
    "$p.test/androidx.test.runner.AndroidJUnitRunner"
```
