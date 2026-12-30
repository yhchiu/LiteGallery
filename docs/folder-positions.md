# P1 02C　記住資料夾瀏覽位置

2026-12-30 ・ [日常操作計畫](plans/2026-12-28-02-everyday-browsing.md) ・ [共用驗收條件](plans/2026-12-28-roadmap.md)

**本次只完成資料層和位置換算。** 首頁、相簿、Viewer 和設定頁都維持原行為。安裝後不會自動儲存或還原位置。現有的 `savedListState` 繼續負責清除搜尋時回到原處。

## 如何認出同一個項目

1. 沿用 [Room 分頁](../app/src/main/java/org/iurl/litegallery/MediaIndexRepository.kt) 在完成來源核對後附上的 `FolderIndexStamp`。使用最後一批的原始憑證，因為 Viewer 快照刻意只在日期降冪時保留憑證。不要為還原位置改動快照重用條件。
2. [FolderPositionGrid](../app/src/main/java/org/iurl/litegallery/FolderAnchorResolver.kt) 要求相簿完整、未篩選、筆數符合最後一批，且排序與畫面參數有效。只借用當次顯示結果，沒有複製清單。
3. [FolderPositionStore](../app/src/main/java/org/iurl/litegallery/FolderPositionStore.kt) 以完整本機資料夾鍵、來源版本、媒體類型、MediaStore ID 和建立世代辨識項目。來源版本含授權範圍及主儲存區版本。資料夾路徑保留大小寫，沒有另存媒體檔名、完整檔案路徑或圖片。這是媒體列身分，原地編輯而身分不變時仍可定位。
4. 還原時以當次完整畫面、授權、發布序號和 [Room 單次聯查](../app/src/main/java/org/iurl/litegallery/FolderPositionDao.kt) 驗證。當次索引世代必須符合這次載入的憑證。可以接受上次離開後新增照片或重新建庫，前提是原本那筆媒體仍符合身分條件。結果僅包含 adapter 位置和偏移量。

**支援邊界**　目前只有 Android 11 以上、單一主儲存區、可重用已發布索引的本機相簿能取得這種憑證。圖片或影片單項授權限對應媒體。部分選取、無權限、舊系統、多儲存區、虛擬資料夾、手動刷新走即時來源、預覽、搜尋和 NAS 均不記錄或還原。沿用原本載入流程，不為補足憑證再查 MediaStore。未來如要支援這些來源，需先解決各自的驗證方式。只靠列號或路徑會把替換過的檔案視為原項目。

## 儲存、清除與還原

| 時機 | 資料層行為 |
| --- | --- |
| 功能關閉 | `open` 回傳空值，無位置讀寫。明確清除仍可執行 |
| 每次進入 | 每次開啟只建立一次 `Visit`。傳入便宜的啟用狀態判斷和當下 `LocalMediaAccess.scope`，避免保留 Activity |
| 使用者捲動停止 | `remember` 只保留一筆候選。若第一列是標題，取下一個仍可見的媒體與該列自己的相對偏移。沒有可見媒體時不猜測位置 |
| 離開或背景化 | `flush` 在 IO 執行，交易內再查最新發布狀態及同一筆媒體，寫入最後的候選。正常提交後移除候選。SQLite 寫入錯誤向上傳遞，保留舊紀錄及候選，可重試 |
| 讀回 | 每次進入最多嘗試一次 `restore`。排序或分組改變就不跳轉。欄數、寬度、檢視模式、密度不同或像素超出可視高度時，只對準媒體 |
| 改名、新增、重排 | 同資料夾改名且身分保留時可追蹤。舊列號只作提示，命中也要驗證。移出、刪除、同路徑換檔、索引不一致或失去權限時放棄定位 |
| 清除目前／全部 | 只刪 `folder_positions` 的指定列或全部列，取消受影響畫面的待寫及還原操作。以弱參照追蹤活動中的 `Visit`。不影響釘選、隱藏、封面、順位或其他資料夾的待寫 |

### 位置換算成本

- 提示命中時只取該列驗證。失效才在背景尋找同一筆，最壞情況走過當前相簿一次，每 512 筆檢查協程取消。沒有另一份全庫列表、逐筆 SQL、逐格監聽或長期保存的反查表。
- 一般分組可能重排媒體，直接檢查既有顯示列。日期有序時，[DateGroupedRows](../app/src/main/java/org/iurl/litegallery/DateGroupedRows.kt) 會按需建立每一列。先找媒體序號，再用既有分組標頭二分查找。從零起算的第 k 個標頭，其首筆媒體序號等於標頭位置減 k。定位到最後一張也不用實體化中間十萬列。
- 還原使用一條 SQL 讀取一致的資料。Android 14 在 10 萬筆測試庫執行 `EXPLAIN QUERY PLAN`，對 `folder_positions`、`media_items`、`folder_index`、`media_sync_state` 都是主鍵 `SEARCH`。媒體使用既有的類型及 ID 複合主鍵，沒有新增次要索引。查找畫面位置時已離開資料庫。

## Room v5 → v6

[遷移](../app/src/main/java/org/iurl/litegallery/MediaIndexDatabase.kt)只建立空的 `folder_positions`。每個資料夾至多一列，另存提示位置、相對偏移、排序、分組、檢視模式、欄數、寬度、密度與更新時間。無媒體回填、無外鍵級聯。未使用功能仍有一次建表和 Room 結構驗證的成本。首次建立索引與重建索引不寫入位置。

- [v5 差異樣本](../app/src/test/resources/room/media-index-v5-additions.sql)套在既有 v4 測試資料後。[升級測試](../app/src/test/java/org/iurl/litegallery/MediaIndexV4Test.kt)涵蓋空庫、有資料、交易中斷後重試與再次開啟，核對發布列、續建進度及所有資料夾偏好。另測 [v2 跨版升級](../app/src/test/java/org/iurl/litegallery/MediaIndexRepositoryMaintenanceTest.kt)。
- 現有[備份規則](../app/src/main/res/xml/backup_rules.xml)與[資料轉移規則](../app/src/main/res/xml/data_extraction_rules.xml)排除資料庫。手動設定匯出沒有包含位置。未改第三方依賴或權限。
- 回退時保留 v6 結構，以相容版本關閉入口。不要直接以僅支援 v5 的 APK 開啟 v6 資料庫，也不可刪除整個媒體庫檔案解決版本差異。

## 測試與觀察

`16561b4` 的 Core 和 Plus 已在遠端建置 Debug、Release 及 Android 測試 APK。兩個 Core APK 均未宣告 `INTERNET` 和 `ACCESS_NETWORK_STATE`。兩版 Release 的 R8 移除清單都包含 `FolderPositionStore`、`FolderPositionGrid` 及 `FolderAnchorResolver`。資料庫仍有 v6 建表與驗證程式。

單元測試 Core 355、Plus 443 項，全數通過，無略過。兩版各含 12 項[位置儲存](../app/src/test/java/org/iurl/litegallery/FolderPositionStoreTest.kt)及[分組換算](../app/src/test/java/org/iurl/litegallery/FolderAnchorResolverTest.kt)測試，另有遷移測試。涵蓋圖片和影片 ID 相同、改名、移出、同路徑換檔、索引未發布、合併 30 次停止事件、清除與寫入競態、SQLite 強制中止、撤權、延遲讀取期間取消和顯示參數變更。混合媒體測試在六種排序 × 五種分組下逐列比對。10 萬筆的日期分組另核對尾端定位讀取次數及取消。

### 10 萬張的位置還原

測試使用遠端 Android 14 x86_64 唯讀模擬器，4 vCPU、720 × 1280、320 dpi、應用程式 heap 成長上限 192 MiB。索引為 `Pictures/LiteGalleryBench` 的 100,000 張合成照片，沒有影片。使用 Debug APK，完整授權。

- 用舊版 `8ffba46` 的 [FolderCoverAccessTest](../app/src/androidTest/java/org/iurl/litegallery/FolderCoverAccessTest.kt) 執行 `coverAccess=seed` 和唯一的 `coverRun` UUID。在獨立的 v5 測試庫留下已發布索引和一筆封面。只在隔離測試環境安裝相同簽章的新版，保留 App 資料。每次執行使用獨立測試庫或其副本。
- 新版 [FolderPositionDeviceTest](../app/src/androidTest/java/org/iurl/litegallery/FolderPositionDeviceTest.kt) 核對 v5、升級、保留索引及原封面。每次從 Room 正常讀完整相簿一次，21 次分頁查詢共 100,000 筆，未重新掃描。使用現有顯示模型，六種排序 × 五種分組 × 頭中尾共 90 次。每次先按原列號還原，再刻意把提示移到相鄰列並重測。兩次都核對位置、偏移及不會重複還原。最後重開驗證持久化及清除不影響既有封面與索引，成功後刪除該測試庫。
- 測試命令中的 `$run` 為上一步同組 UUID。驗證實際執行記號 `:.`、`OK (1 test)`、`IndexPerf` 的 `source=room` 和 `PositionBench` 訊息。

```sh
adb shell am instrument -w -e positionRun "$run" \
  -e class org.iurl.litegallery.FolderPositionDeviceTest \
  org.iurl.litegallery.test/androidx.test.runner.AndroidJUnitRunner
```

每次計時從呼叫 `restore` 到取得目標為止，包含切換執行緒、權限檢查及 Room 查詢。預先建立的相簿顯示模型、寫入、實際捲動及繪製都在計時之外。每格為中位數／P95，單位 ms，P95 取 90 筆中的第 86 筆。

| 版本 | 提示命中，90 次 | 提示失效，90 次 | 首次開庫至讀到封面，單次 |
| --- | ---: | ---: | ---: |
| Core 初版，多次讀取 | 5.326／6.983 | 8.943／33.212 | 54 |
| Core 最終，單次聯查 | 3.982／6.021 | 7.431／27.424 | 54 |
| Plus 最終，單次聯查 | 3.970／5.083 | 6.141／21.842 | 56 |

每版最終 180 次定位皆符合預期。初版與最終版各跑一輪，調整了 SQL 和分組查找，無法單獨歸因。提示失效時仍可能耗費數十毫秒，要留在背景。首次開庫含 Room 啟動、結構驗證和第一次偏好讀取，無法由此推算單獨遷移耗時。

### 已建索引的冷啟動

[逐次樣本](folder-position-cold.csv)取自同一台模擬器的 Plus Release，使用測試簽章。停止 Gradle 後，依序安裝舊、新、新、舊版。每組先暖身一次（`iteration=0`），再以 `am force-stop` 和 `am start -W` 測五次。每次確認 `Status: ok`、`LaunchState: COLD` 和啟動後程序仍在。兩版各使用一份源自同一個 v5 測試庫的副本，新版在第一次暖身升到 v6。每組結束核對資料庫版本、10 萬筆媒體、一筆資料夾偏好、索引世代及同步時間。四組的世代和同步時間相同。

| 程式碼版本 | 測試 APK 的 SHA-256 前 12 碼 | 正式次數 | TotalTime 中位數 | P95 |
| --- | --- | ---: | ---: | ---: |
| 8ffba46，Room v5 | `12c9f0cf694c` | 10 | 528 ms | 559 ms |
| 16561b4，Room v6 | `2dba95ba6e10` | 10 | 528.5 ms | 553 ms |

中位數增加 **0.09%**，本次未啟用時的對照符合 3% 門檻。每組樣本少，每版 P95 等於最大值。正式樣本不含首次遷移，`TotalTime` 也不代表首張縮圖可點或實機顯示時間。

## 接上相簿前的檢查表

- [ ] 加入預設關閉的設定與清除入口。關閉時停止擷取、取消在途工作，提供清除全部。清除失敗須可重試。沒有明確啟用前不要建立 Visit、讀位置表或新增捲動監聽。
- [ ] 把最後一批憑證、完整清單、排序、分組及顯示世代綁在同一次提交。先顯示正常首屏，不等還原。只在該次提交仍有效時使用 `scrollToPositionWithOffset`。
- [ ] 旋轉、指定目標、返回 Viewer、開始手動或快速捲動、變更排序分組、搜尋及刷新的優先權較高。呼叫 `cancelRestore` 並取消對應工作。套用結果前再次核對生命週期、顯示世代及授權。不要將自動定位或搜尋結果當成新的捲動候選。
- [ ] 只擷取第一個可見媒體相對內容區域的頂端偏移。離開時用能完成最後提交的工作範圍處理寫入，協調同一相簿跨畫面重開與寫入的順序。另測強制結束、磁碟滿與清除競態。
- [ ] 量測開關兩種狀態的首屏、實際定位幀、首次建庫、冷啟動、搜尋及長短滑。保留[固定短滑及首屏等待的實機待驗項目](order-performance-check.md)。本輪未重跑首次建庫 P95、一般相簿捲動、搜尋或長時間記憶體測試。
