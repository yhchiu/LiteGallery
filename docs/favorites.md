# P1 03　我的最愛資料層與清單共用

2026-12-31 ・ [實作計畫](plans/2026-12-28-03-favorites.md) ・ [Roadmap](plans/2026-12-28-roadmap.md)

已完成相簿與搜尋清單共用、Room v8 收藏資料層，以及 [v9 檔案異動與程序中斷驗收](favorite-changes.md)。[Viewer 加星與首頁收藏頁](favorite-viewer.md)已接入。一般相簿與搜尋網格沒有新增收藏查詢或背景工作。顯示 Viewer 操作、開啟收藏頁，以及主動改名、刪除、移入與還原垃圾桶時才按需讀取。下列清單、收藏讀寫與量測保留 2026-12-30 的 v8 基準。

## 共用清單

[MediaGridPresenter](../app/src/main/java/org/iurl/litegallery/MediaGridPresenter.kt) 負責平面及分組清單切換、佈局、縮圖預載、快捲位置與區段、清單提交後恢復及銷毀時釋放。分組標題沒有媒體身分。切換時釋放不再顯示的清單和路徑索引。沿用 [FolderDisplayBuilder](../app/src/main/java/org/iurl/litegallery/FolderDisplayBuilder.kt) 的排序、分組和位置映射。

相簿仍管理位置還原、篩選和增量預覽，搜尋仍管理查詢取消、首批提早開圖及 Viewer 快照。兩頁沒有新增常駐的媒體清單。測試原本把分組標題算成媒體，對應的兩項小型結果驗證現在會核對實際媒體數，並限制檢查範圍。

在已升級的 Plus Debug 上，[相簿瀏覽位置](../app/src/androidTest/java/org/iurl/litegallery/FolderPositionUiTest.kt) 的五個流程都通過，包括十萬筆快捲、延遲還原、旋轉及從 Viewer 返回。[搜尋回歸](../app/src/androidTest/java/org/iurl/litegallery/SearchPerformanceTest.kt) 通過首批提早開圖、相簿內篩選後開圖和清除。複合條件重建、舊查詢取消、開圖三項也各跑過日期分組與無分組。兩種模式另各測一次快捲到十萬筆結果中段，點擊第一個可見的媒體列，核對 Viewer 的媒體索引、路徑與筆數，返回時原列仍在可視範圍。

[P0 清單回歸](../app/src/androidTest/java/org/iurl/litegallery/P0RegressionTest.kt) 檢查切換分組時首尾媒體一致，已卸下的 Adapter 持有 0 筆。另在畫面銷毀後保留 RecyclerView 的強參照，移除快照後觸發三次回收，原顯示清單與來源清單的弱參照均已失效。這項測試不涵蓋長時間 PSS 變化。

## 收藏的身分與寫入

- [Room v8](../app/src/main/java/org/iurl/litegallery/MediaIndexDatabase.kt) 只增加 [favorites](../app/src/main/java/org/iurl/litegallery/FavoriteEntity.kt)。主鍵由具體儲存區、MediaStore 版本、媒體類型、ID 與建立世代組成。另存大小、修改時間、加入時間、狀態及可空的垃圾桶對照鍵。沒有檔名、一般路徑、縮圖、逐筆回填、次要索引或指向重建表的外鍵。
- [FavoriteRepository](../app/src/main/java/org/iurl/litegallery/FavoriteRepository.kt) 只接受已發布且可核對的單一主儲存區索引。現有索引的媒體主鍵沒有儲存區，多區也沒有共用的世代水位，不能對未識別的列猜儲存區。API 30 以下、部分選取、無權、掛載多區、來源過期、無穩定 ID 或僅有 URI 的列暫停操作。沒有因收藏而同步或重掃。
- 授權範圍參與當次索引驗證。收藏鍵只存來源本身的版本。縮減為僅照片時隱藏影片，取得相符授權和索引後可再看到原收藏。資料版本、建立世代、大小或修改時間不符則隔離原標記，避免誤配。不自動刪除暫時不可見的列。
- 寫入時對照選取時的身分，經 [MediaRefResolver](../app/src/main/java/org/iurl/litegallery/MediaRefResolver.kt) 單筆查核目前可讀檔案，在短交易內再確認已發布索引。重送相同目標不重設加入時間。只有實際更動並提交才更新收藏變更序號，不影響一般搜尋快照。
- 同一身分、大小和修改時間的改名／移動，索引發布後可自動找到新路徑。換 ID、覆寫、跨區、檔案系統與垃圾桶的跨程序異動仍需核對紀錄。現階段只允許有效列顯示或寫入，沒有將「查不到」當成永久刪除。

## 查詢與時間

[FavoriteDao](../app/src/main/java/org/iurl/litegallery/FavoriteDao.kt) 有兩種查詢方向。Android 14 模擬器的 `EXPLAIN QUERY PLAN` 皆顯示兩次索引查找。

| 情境 | 第一步 | 第二步 |
| --- | --- | --- |
| 可見範圍，最多 128 筆 | 以路徑唯一索引找已發布媒體 | 以收藏完整主鍵驗證，回傳前再比對輸入骨架 |
| 收藏頁資料 | 以收藏主鍵在指定類型從上次 ID 往後讀 | 以媒體類型和 ID 查現有主鍵，核對世代、大小與時間 |

分頁先列照片，再列影片。每頁只交付六欄骨架與下一頁游標。跨頁遇到來源、已發布版本或收藏序號改變會回傳無效，呼叫端應捨棄本次結果。空清單則表示已核對且沒有符合的收藏。這個順序供資料讀取使用，正式畫面的排序、首次顯示與提早開圖還要另驗。

Plus Debug 在 720 × 1280、API 34 模擬器，以十萬張測試照片建立獨立 Room 資料庫。每組先跑 3 次，再計 20 次。下表首批至多 256 筆，星標測試主動查詢 48 筆，時間包括來源驗證，單位為 ms。最後一欄是另一次逐頁核對所有 ID 及數量的單次耗時，不保留完整結果。

| 收藏數 | 首批中位數 | 首批 P95 | 48 筆中位數 | 48 筆 P95 | 逐頁讀完 |
| ---: | ---: | ---: | ---: | ---: | ---: |
| 0 | 11.13 | 12.76 | 11.79 | 12.64 | 10 |
| 100 | 12.83 | 14.36 | 12.38 | 13.92 | 14 |
| 10,000 | 13.16 | 13.87 | 12.62 | 14.01 | 167 |
| 100,000 | 13.73 | 14.28 | 13.17 | 14.29 | 1,363 |

對一張照片交替加入及移除 20 次，含單筆 MediaStore 核對的寫入中位數為 17.91 ms，P95 為 19.00 ms。使用固定 256 筆讀十萬筆時，需要核對 391 批，單次耗時 5,579 ms。後續採用現有相簿的 5,000 筆上限，保留 256 筆首批和每批驗證，共 21 批。兩次為先後試跑，不能推算所有裝置的改善幅度。

零筆也強制呼叫查詢以測成本。正式接入時，未啟用者應跳過，已啟用者只在可見範圍穩定後合併查詢，不可逐格讀取。數據不含正式收藏畫面的排序、繪製及解碼。

## v8 遷移與測試

Core 396 項、Plus 491 項單元測試通過，兩版本各含 10 項收藏 Repository 測試。兩版 Debug、Release 與 Debug 測試 APK 均可建置。檢查 Core Debug 和 Release 的 APK 均無網路及網路狀態權限。Release 的 R8 移除清單包含目前尚無正式畫面呼叫的 `FavoriteRepository`，Room 遷移仍隨版執行。

[升級測試](../app/src/test/java/org/iurl/litegallery/MediaIndexV4Test.kt) 以 v4 至 v7 舊版結構驗證空庫、有資料、升級中斷、重試和重新開啟。逐項核對已發布與暫存媒體、續建游標、資料夾偏好、位置及播放紀錄。[資料層測試](../app/src/test/java/org/iurl/litegallery/FavoriteRepositoryTest.kt) 涵蓋重建交錯、同 ID 不同類型、同路徑替換、授權與版本變化、無效列和跨頁變更。另在十萬筆的 Plus Debug v7 模擬器上原地安裝 v8，首次開庫到確認收藏空表共 129 ms，保留資料夾數量、媒體筆數、來源版本、世代及同步時間。這是單次開庫測量。

僅使用拋棄式、授予完整圖片與影片權限的測試模擬器。準備 [十萬張照片](large-album-performance.md) 及 Plus Debug 測試 APK。[裝置測試](../app/src/androidTest/java/org/iurl/litegallery/FavoriteDeviceTest.kt) 的升級案例需要已完成索引的 v7 並保留 App 資料安裝新版，在其他測試開庫前先執行。目前分支從 v7 升至 v9，若要重現上述 v8 數據須使用原版程式與測試 APK。量測案例可獨立執行，只寫新建的測試資料庫，結束後刪除該庫。

```sh
pkg=org.iurl.litegallery
runner="$pkg.test/androidx.test.runner.AndroidJUnitRunner"
adb shell am instrument -w -e favoriteUpgrade 7 -e class "$pkg.FavoriteDeviceTest#upgradePublishedIndex" "$runner"
adb shell am instrument -w -e favoriteImages 100000 -e class "$pkg.FavoriteDeviceTest#verifyAndMeasure" "$runner"
adb logcat -d -s FavoriteBench:I
```

若要重跑搜尋快捲，使用同一批已建索引的照片，分別將預設分組設成日期和不分組，執行下列測試。

```sh
adb shell am instrument -w -e searchImages 100000 \
    -e class "$pkg.SearchPerformanceTest#fastScrollOpensTheCorrectResultAndReturnsToItsRow" "$runner"
```

## 首頁搜尋回歸

在已建索引的十萬張照片上，使用預設日期降冪、不分組，從首頁送出 `IMG` 至提交首批 128 筆。每輪都等到完整結果、統計和第一張縮圖出現。[量測程式](../app/src/androidTest/java/org/iurl/litegallery/SearchPerformanceTest.kt) 分別記錄 `homeFirstMs` 及結果頁內部的 `firstMs`，200 ms 門檻使用前者。

先暖身一次，十次正式樣本依序為 239、206、217、214、213、197、201、366、210、223 ms。中位數 213.5 ms，9 次超過目標。結果頁內部中位數為 106 ms。雖然本批編譯已結束，但每兩秒記錄程序時發現遠端 VM 仍有其他 Gradle 作業，這組列為共用主機負載下的結果，無法推斷改版前後的差異。另等待約 165 秒，仍未能取得無其他 Gradle 作業的複測樣本。[v9 隔離編譯後的複測](favorite-changes.md)另列，不混算這批樣本。本批未重測影片搜尋、Release 冷啟動、首次完整索引及短滑／長滑的相對退步幅度。

```sh
adb shell am instrument -w -e searchImages 100000 -e homeCase images \
    -e class "$pkg.SearchPerformanceTest#homeSubmissionToFirstResults" "$runner"
adb logcat -d -s SearchPerf:I
```

## 後續與回退

[檔案異動紀錄](favorite-changes.md)涵蓋現有可驗證來源。目前先提供 Viewer 與收藏頁，網格星標另行量測。需重測已啟用與未啟用時的完整效能門檻、低記憶體、實機與多儲存區。若有誤配或升級問題，保留 v9 及個人資料，以相容版本修正，不清空資料庫或直接降回舊版。
