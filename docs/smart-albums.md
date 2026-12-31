# 05B2　智慧相簿

2026-12-31 ・ [已儲存搜尋](saved-searches.md) ・ [階段計畫](plans/2026-12-28-05-smart-and-virtual-albums.md) ・ [效能驗收矩陣](plans/performance-validation-backlog.md)

## 操作

1. 先在本機搜尋結果或資料夾的選單儲存條件。首頁選單進入「已儲存搜尋」，選一筆後按「顯示為智慧相簿」。也可以從「我的相簿」右上角的加號選擇已儲存搜尋。
2. 開啟「我的相簿」，點一列直接用現在的媒體庫查詢。新增的符合項目會在下次查詢反映。排序、分組及固定日期沿用原規則。「最近 7 天」仍是當初選取的七天。
3. 在結果頁修改條件不會自動更新相簿。選「儲存搜尋條件」再確認覆寫，才會更新同一本相簿。另取名稱會建立獨立搜尋，新搜尋預設沒有捷徑。
4. 相簿右側選單可預覽、改名及移除捷徑。**移除相簿捷徑**保留已儲存搜尋。**刪除**經確認後會同時刪除搜尋和捷徑。這兩個操作都不會更動照片、影片或收藏。調整相簿內容應編輯條件，結果頁的垃圾桶仍會實際處理檔案。

智慧相簿限本機已儲存搜尋。[05C、05D](manual-albums.md) 已加入大型檔案、修改日期和手動相簿。Room v11 以 AlbumDao 合併顯示兩種相簿。下列數字和檔案說明保留 05B2 當時的版本。尚未提供自訂相簿排序、相簿封面、動態日期或 NAS 智慧相簿。

## 讀寫與畫面生命週期

- `f6db4b3` 在 [SavedSearchDao](../app/src/main/java/org/iurl/litegallery/SavedSearchDao.kt) 沿用 Room v10 的 `showAsAlbum`。切換捷徑只更新旗標和修訂時間，以 ID、舊修訂時間和現有旗標防止過期寫入。改名和覆寫沿用 ID、排序及捷徑狀態。刪除規則同時移除入口。沒有新增資料表、資料庫索引、媒體成員副本或第三方依賴。
- `9e116a2` 新增非公開的 [AlbumLibraryActivity](../app/src/main/java/org/iurl/litegallery/AlbumLibraryActivity.kt)。首頁只有選單入口。相簿頁在前景才觀察規則表，離開時取消。按 `rank` 升冪、更新時間及 ID 降冪分頁。每批取最多 33 筆，額外一筆用來判斷是否有下一頁，最多解碼 32 筆。摘要在主執行緒以外產生，列表不讀媒體、不算命中數、不取縮圖。最後一頁清空後回到前一頁。加號沿用 B1 的名稱清單，點選後才讀該筆規則。
- [SavedSearchUi](../app/src/main/java/org/iurl/litegallery/SavedSearchUi.kt) 重讀選中的 ID、捷徑狀態及修訂時間。清單一律隱藏資料夾路徑。固定範圍的規則需要完整媒體授權及索引內的資料夾鍵。若資料夾失效，先顯示提示，再由使用者明確重新指定。部分授權不展示路徑或開啟固定範圍。未知版本可移除捷徑，原始定義保留。
- 通過檢查後沿用全域搜尋與 Viewer。若結果頁回報媒體變更，保留通知直到返回首頁，含相簿頁重建。這時不再沿用進入頁面時的媒體總數。

## 驗證

`9e116a2` 在遠端 VM 建置，已核對 `app/src` 逐檔雜湊清單與本機一致。Core、Plus 的 Debug、AndroidTest 和未簽署 Release 均成功建置。兩種 flavor 的 Debug 及 Release 合併 Manifest 均將相簿頁設為非公開，未宣告對外的 Intent Filter。Core 的 APK 與合併 Manifest 均無 `INTERNET` 或 `ACCESS_NETWORK_STATE`，兩個執行期依賴報告均未引入 SMB 或 NFS 用戶端。

| 項目 | Core | Plus |
| --- | --- | --- |
| Debug 單元測試 | 439 通過，無略過 | 534 通過，無略過 |
| Android 14 裝置回歸 | 20 通過 | 20 通過 |

每版包含 6 項已儲存搜尋與智慧相簿、3 項一般搜尋、5 項多選、5 項收藏和 1 項分組回歸。結束時確認 MediaStore 仍有 100,000 張測試照片。

[單元測試](../app/src/test/java/org/iurl/litegallery/SavedSearchTest.kt) 包含 100 個捷徑與一筆未顯示的規則、排序鍵相同、過期操作、覆寫與刪除，以及未知格式移除捷徑後的原文比對。[裝置測試](../app/src/androidTest/java/org/iurl/litegallery/SavedSearchFlowTest.kt) 使用 Android 14 唯讀模擬器及十萬張 JPEG 測試庫。測試中的權限及規則只用於這份可丟棄的映像。

| 裝置案例 | 核對內容 |
| --- | --- |
| `albumShortcutLifecycle` | 從首頁加捷徑、開十筆相符結果、暫時調整、明確覆寫、返回更新摘要、改名、移除、重新加入、確認刪除 |
| `pagedAlbumsSurviveRecreationAndUnreadableRulesCanBeUnpinned` | 32 + 1 筆捷徑和未顯示的搜尋，第二頁重建、未知版本禁止開啟、移除後回第一頁 |
| `albumRechecksScopeAndForwardsResultAcrossRecreation` | 失效範圍不能開啟、明確重新指定、等候修訂更新、核對單一檔案。模擬結果頁送回媒體變更，重建相簿頁後由前景首頁的測試接收器確認通知，未刪改測試照片 |
| `limitedAccessHidesFolderAndKeepsRule` | 只有選定照片授權時，兩個入口都隱藏路徑並保留原規則，不能由捷徑繞過範圍限制 |

最初直接透過 `launchActivityForResult` 測試時，Android 14 擋下測試工具的背景啟動。改由前景首頁的 Activity Result API 開啟，沿用原本的系統限制。

### 重跑方式

使用同一 flavor 的 Debug 及 AndroidTest APK，確認測試用的 `Pictures/LiteGalleryBench` 是唯一資料夾且搜尋規則表為空。先授予圖片與影片讀取權限，執行以下三項，再依 [B1 重跑步驟](saved-searches.md#重跑裝置測試)跑既有搜尋與最後的部分授權案例。逐項確認 `OK (1 test)`。

```sh
pkg=org.iurl.litegallery
runner="$pkg.test/androidx.test.runner.AndroidJUnitRunner"
for test in albumShortcutLifecycle \
    pagedAlbumsSurviveRecreationAndUnreadableRulesCanBeUnpinned \
    albumRechecksScopeAndForwardsResultAcrossRecreation; do
    adb shell am instrument -w -e savedSearch 100000 \
        -e class "$pkg.SavedSearchFlowTest#$test" "$runner"
done
```

### 搜尋觸發檢查

從各案例單獨保留的 Debug logcat 計數。既有 `SearchPerf` 的 `firstSqlMs=` 在每輪搜尋的第一批 SQL 返回時記錄。這個數字可用來核對有沒有啟動媒體搜尋，無法推算所有 SQL 次數、掃描次數或畫面延遲。

| 觸發情境 | Core | Plus |
| --- | --- | --- |
| 翻頁、重建及移除未知版本捷徑 | 0 | 0 |
| 部分授權下嘗試開啟固定資料夾規則 | 0 | 0 |
| 重新指定失效資料夾後開啟 | 1 | 1 |
| 開啟一本再修改一次搜尋，接著覆寫、改名及刪除 | 2 | 2 |

### Android SQLite 查詢計畫

在同一台 API 34 模擬器，用 SQLite 3.39.2 的 `:memory:` 資料庫執行 v10 建表 SQL。插入 100 個捷徑及一筆未顯示的規則，排序鍵相同，定義用佔位文字。只測規則表的查詢計畫與取回筆數。

```sql
EXPLAIN QUERY PLAN SELECT * FROM saved_searches WHERE showAsAlbum = 1
ORDER BY rank, updatedAt DESC, id DESC LIMIT 33 OFFSET 0;
```

結果為 `SCAN saved_searches` 及 `USE TEMP B-TREE FOR ORDER BY`。OFFSET 依次為 0、32、64、96 時，查詢各回傳 33、33、33、4 筆。扣除下一頁提示列後顯示 32、32、32、4 筆。分頁限制解碼和顯示成本，SQLite 仍須掃描規則表並使用暫存排序。先不加索引。若日後規則規模或實測延遲有明顯變化，再比較索引的讀取收益與寫入代價。

## 效能與回退

這批測試與建置共用主機。未據此判定冷啟動、索引、捲動 P95、十萬筆首批延遲及長時間記憶體達標。依[版本矩陣](plans/performance-validation-backlog.md)另測 0、10、100 筆、切頁、反覆開關、取消與權限改變。實體抽卡與多儲存區沿用 B1 待辦。

目前用 [v11 編譯開關](manual-albums.md#回退)隱藏智慧捷徑，保留手動相簿、捷徑旗標與一般已儲存搜尋。不要降版或清空資料庫。
