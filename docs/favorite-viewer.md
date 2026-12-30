# P1 03　Viewer 收藏操作與首頁入口

2026-12-31 ・ [實作計畫](plans/2026-12-28-03-favorites.md) ・ [收藏資料層](favorites.md) ・ [檔案一致性](favorite-changes.md)

從本機相簿或搜尋結果開啟照片或影片，點一下畫面顯示工具列，再點星號加入收藏。首頁頂端的星號開啟「我的最愛」。取消收藏時可在同一張照片上按「復原」。這些操作只更動 App 的收藏表，沒有寫入照片、影片或系統相簿的收藏欄位。

## 操作與資料範圍

- [ViewerFavorites](../app/src/main/java/org/iurl/litegallery/ViewerFavorites.kt) 只在工具列可見、頁面停穩且按鈕已啟用，或開啟更多選單時，讀取目前這一列。切頁先撤掉上一張的狀態，取消尚未完成的查詢。新安裝預設將星號放在重新命名之後。舊的自訂顯示清單、隱藏全部和自訂排序仍生效。隱藏按鈕後仍有更多選單和設定頁入口。選取狀態、圖示、文字和讀屏名稱一起更新，支援英文、繁體及簡體中文。
- 點擊帶入已核對的媒體身分，連按時合併同一列尚未寫入的意圖。明確點擊的短寫入可跨越離開畫面的瞬間，新的收藏查詢會先等待已送出的寫入。失敗時重新核對當前照片。查不到可靠身分時只提供重試。Viewer 移出收藏後保留目前畫面，切到下一頁才移出原列。直接返回則由收藏頁重新載入並盡量保留位置。移除收藏不發送媒體刪除結果。
- 限 API 30 以上、單一主儲存區及能逐項驗證的本機媒體。僅有照片或影片的完整授權時只顯示對應類別。部分選取與無權限會隱藏結果並顯示權限說明。來源異動、索引未就緒或查詢失效可重試。外部開啟、NAS 與無可靠身分的檔案不提供寫入。換鍵還原、跨區移動及系統清理的限制延續上一批。
- 首頁按鈕沒有數字或封面，不查收藏表。一般相簿、搜尋網格和縮圖綁定沒有加入星標查詢。沒有新增資料庫結構、索引、第三方依賴、背景工作或額外的媒體庫常駐清單。

## 收藏頁與效能取捨

[GlobalSearchResultsActivity](../app/src/main/java/org/iurl/litegallery/GlobalSearchResultsActivity.kt) 接受明確的收藏來源，停用搜尋編輯器和清除條件功能。[FavoriteResults](../app/src/main/java/org/iurl/litegallery/FavoriteResults.kt) 先確認授權與來源。沒有收藏時不觸發索引同步，已有收藏且索引過期才走現有同步。讀取期間逐批驗證來源版本、發布序號及收藏序號，提交前再確認。返回時若來源未變，直接重用結果。

首批最多 256 筆，後續每次最多 5,000 筆。首批按收藏主鍵順序供提早開圖，最終排序後位置可能改變。載入中只將首批交給 Adapter，避免對尚未排序的每個批次重新佈局。沿用 [SearchPage](../app/src/main/java/org/iurl/litegallery/SearchPage.kt) 與 [MediaGridPresenter](../app/src/main/java/org/iurl/litegallery/MediaGridPresenter.kt) 的分組、檢視方式、快捲及排序。完整顯示仍需讀完符合的收藏骨架。未建立另一份常駐的完整收藏鍵集合。

提早開圖時先交付目標照片，排完序後再按路徑、ID、媒體類型接回完整 Viewer 清單。交接期間暫停加星。收藏使用獨立虛擬鍵，過期後安全返回，禁止掃描虛擬目錄。移出後返回，以第一個可見媒體和偏移量為基準，在原位置前後各 128 列內找回原項目，找不到就靠近原位置。相簿與搜尋結果的星標見[後續實作及量測](favorite-grid.md)。

## 裝置驗收與重跑

[FavoriteFlowTest](../app/src/androidTest/java/org/iurl/litegallery/FavoriteFlowTest.kt) 限空收藏、單一 `Pictures/LiteGalleryBench` 十萬張照片的拋棄式測試模擬器。使用 Android 14、720 × 1280、320 dpi、4 核、4 GiB、Plus Debug，預設日期降冪、不分組，授予完整圖片和影片權限。量測案例只為合成媒體批次寫入測試收藏，結束後依來源及該批時間戳清理。授權案例需依序執行，測試前後不清除 App 資料。

```sh
pkg=org.iurl.litegallery
runner="$pkg.test/androidx.test.runner.AndroidJUnitRunner"
favorite_case() {
    adb shell am instrument -w -e favoriteFlow 100000 \
        -e class "$pkg.FavoriteFlowTest#$1" "$runner"
}
favorite_case fromViewerToHomeUndoAndReturn
favorite_case customToolbarStillAllowsMenu
favorite_case seedForPermissionChange
adb shell pm revoke "$pkg" android.permission.READ_MEDIA_IMAGES
adb shell pm revoke "$pkg" android.permission.READ_MEDIA_VIDEO
adb shell pm grant "$pkg" android.permission.READ_MEDIA_VISUAL_USER_SELECTED
favorite_case limitedAccessDoesNotDisplayCollection
adb shell pm grant "$pkg" android.permission.READ_MEDIA_IMAGES
adb shell pm grant "$pkg" android.permission.READ_MEDIA_VIDEO
favorite_case restoredAccessDisplaysFavorite
favorite_case collectionSizes
favorite_case earlyViewerAndGroupedReturn
adb logcat -d -s FavoritePerf:I FavoriteFlow:I
```

### 驗證結果

`cb938f0` 的 Core 410 項、Plus 505 項單元測試均通過，沒有跳過。兩版均完成 Debug、Release 與 Debug 測試 APK 建置。Core 兩個 APK 的權限表均沒有 `INTERNET`、`ACCESS_NETWORK_STATE`。

Plus Debug 共七次收藏與四次既有流程測試，各回報 `OK (1 test)`。依序核對三次連按、切頁、首頁入口、移出與復原、翻頁後清單縮減、移出最後一張立即返回、舊自訂工具列的更多選單、完整授權降為部分再恢復、四種數量、首批點第二張後接回十萬筆、排序、分組與 Activity 重建。另驗證搜尋提早開圖、快捲開圖返回、一般相簿切換分組及收藏改名／同名還原／永久刪除。720 × 1280 直向畫面上，首頁星號緊鄰搜尋。Viewer 固定寬度的工具列可水平捲動，右側按鈕可能需要滑動才完整可見。

下表來自單次 `collectionSizes`，順序與表格一致。前兩欄時間從收藏頁開始排程起計。首批是交給 Adapter 的時間，空集合仍須等最終核對。完整提交包含排序及統計。最後一欄從測試呼叫 ActivityScenario 開啟畫面開始，等到清單與統計或空狀態可見，含測試框架及畫面生命週期。單位為 ms。

| 收藏數 | 首批筆數 | 首批提交 | 完整提交 | 測試觀察到完整畫面 |
| ---: | ---: | ---: | ---: | ---: |
| 0 | 0 | 178 | 201 | 1,061 |
| 100 | 100 | 61 | 104 | 880 |
| 10,000 | 256 | 239 | 569 | 713 |
| 100,000 | 256 | 71 | 2,249 | 2,361 |

另一輪十萬筆進入即開圖，首批提交 217 ms，含開圖競爭的完整提交 3,307 ms，重建後首批 51 ms。這些單次結果有明顯差異，不足以推算 P95 或宣稱收藏頁每次都在 200 ms 內。首頁搜尋另以 `homeFirstMs` 驗收。

## 新舊版對照

對照本批前的 `b7d0c14` 與本批 `cb938f0`。兩版使用相同遠端 Android 14 模擬器設定和十萬張基準照片。分開編譯與量測，沒有在量測期間執行 Gradle。除收藏專屬測試外，資料庫均無收藏。

### 首頁 `IMG` 搜尋

Plus Debug 各從相同唯讀映像重開模擬器，已建索引，預設日期降冪、不分組。使用[首頁搜尋測試](favorites.md#首頁搜尋回歸)，每版先暖身一次再跑十次。全數確認首批 128 筆，以下為從首頁送出到首次提交的 `homeFirstMs`。

| 版本 | 十次正式樣本，ms | 中位數 | 最慢 | 超過 200 ms |
| --- | --- | ---: | ---: | ---: |
| 修改前 | 178、147、141、170、155、166、153、148、159、162 | 157 | 178 | 0 |
| 修改後 | 193、146、152、155、171、146、168、164、150、153 | 154 | 193 | 0 |

中位數差 3 ms，兩版均在目標內。新版最慢樣本距離上限 7 ms。這組只涵蓋照片查詢。另記結果頁內部 `firstMs` 中位數 84.5、82 ms。

### 已建索引冷啟動

Plus Release 使用測試機的除錯憑證簽署，僅安裝至拋棄式模擬器。保留資料，按舊、新、新、舊順序分四區塊安裝。每區塊暖身一次後，每輪先停止程序，執行 `am start -W` 並記錄 `TotalTime`，共五次。這個指標不包含首張可點封面。

| 版本 | 十次正式樣本，ms | 中位數 |
| --- | --- | ---: |
| 修改前 | 738、694、693、704、850、699、740、880、752、711 | 724.5 |
| 修改後 | 719、706、767、709、693、871、689、698、705、726 | 707.5 |

中位數下降 2.35%，符合不增加超過 3% 的門檻。本次沒有測量全新安裝、手動授權或實機冷啟動。

### 首次建庫與一般相簿捲動

使用 Plus Debug 的 [P0RegressionTest](../app/src/androidTest/java/org/iurl/litegallery/P0RegressionTest.kt)。[逐輪數據](favorite-viewer-performance.csv) 共 88 筆，包含 8 次滑動暖身。第 1 至 4 區塊依序為新、舊、舊、新，每區塊安裝一次，各做短滑和長滑暖身一次、正式測量五次，另做三次獨立建庫。第 1 區塊在短滑暖身後因解析日誌時少算一個空格而重新安裝同版，保留原暖身，正式測量沒有刪除任何樣本。第 5 至 8 區塊按舊、新、新、舊各補七次獨立建庫。

`firstIndex` 每輪用全新 Room 資料庫，完整讀取已授權的十萬張照片，核對一個相簿及已發布筆數後刪除該測試庫。各 20 次按耗時排序，P95 取第 19 筆。這裡量的是預先授權的首次完整建庫，不含系統授權交互或首次安裝體驗。

| 首次建庫 | 修改前 | 修改後 | 相對變化 |
| --- | ---: | ---: | ---: |
| 中位數 | 13,871.5 ms | 13,922 ms | +0.36% |
| P95 | 14,196 ms | 14,370 ms | +1.23% |

`indexedScroll` 每輪等候相簿載入十萬筆後才執行相同手勢。按每版每種手勢十次計算，幀時間、實際距離、配置量及 PSS 均取各輪中位數。卡頓幀占比以每組卡頓幀總數除以同組總幀數。PSS 是測量當下的程序取樣，無法代表長時間保留量。

| 手勢與版本 | P95 | P99 | 卡頓幀占比 | 實際距離 px | 配置 MiB | PSS MiB |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 短滑，修改前 | 47 ms | 83 ms | 6.58% | 7,300 | 4.12 | 142.97 |
| 短滑，修改後 | 47 ms | 85 ms | 7.51% | 7,979 | 4.32 | 143.23 |
| 長滑，修改前 | 47 ms | 65 ms | 7.83% | 71,814 | 34.18 | 157.81 |
| 長滑，修改後 | 46 ms | 65 ms | 7.73% | 75,267.5 | 32.76 | 154.36 |

首次建庫和兩種滑動均在相對退步 5% 的門檻內。短滑卡頓幀占比上升 0.93 個百分點，最差一輪 P95 從 53 到 65 ms。相同手勢下的實際距離中位數也增加 9.3%，不能據此隔離收藏功能的影響。47 ms 的絕對幀時間仍有改善空間。建議網格接入前以 `p0Motion=fixed` 補固定距離基準，再與啟用星標的結果配對。

```sh
adb shell am instrument -w -e p0Images 100000 \
    -e class "$pkg.P0RegressionTest#firstIndex" "$runner"
for motion in short long; do
    adb shell am instrument -w -e p0Images 100000 -e p0Motion "$motion" \
        -e class "$pkg.P0RegressionTest#indexedScroll" "$runner"
done
adb logcat -d -s P0Bench:I
```

## 限制與回退

本輪裝置操作使用合成照片。影片星號、不同廠牌的授權視窗、低記憶體實機與多儲存區仍要獨立驗收。部分授權測試切換 App 權限並重開畫面，沒有模擬使用者在系統選取器反覆更改同一批可見檔案。若發現誤配，先從首頁、Viewer 與選單撤下入口，保留 v9 以及待核對紀錄，避免清庫。若網格星標對捲動有顯著成本，保留本批的單項操作與收藏頁。
