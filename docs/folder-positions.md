# P1 02C　記住資料夾瀏覽位置

2026-12-30 ・ [日常操作計畫](plans/2026-12-28-02-everyday-browsing.md) ・ [共用驗收條件](plans/2026-12-28-roadmap.md)

**預設關閉。** 在 Android 11 以上的「設定 → 顯示設定」啟用「記住各資料夾的瀏覽位置」。在符合條件的本機相簿捲動並停下來，離開時會記住第一個可見媒體。下次開啟同一相簿，等完整清單就緒且身分核對成功才定位。若先碰觸網格或開始快捲，就留在使用者選的位置。

- 在已啟用的本機相簿開啟更多選單，確認「清除此資料夾的瀏覽位置」後，當前畫面留在原處。再捲動並離開才會留下新紀錄。
- 關閉功能後停止跨次記錄及還原，舊資料保留。隨時可從「顯示設定」確認「清除所有資料夾的瀏覽位置」。兩種清除都不會刪除媒體或改動資料夾偏好。
- 既有系統備份與裝置轉移規則排除資料庫及共用偏好。手動設定匯出也排除開關與位置。[匯入測試](../app/src/test/java/org/iurl/litegallery/SettingsExportImportHelperTest.kt)驗證即使設定檔明列啟用，匯入仍會略過。

## 相簿畫面的處理順序

1. [FolderViewActivity](../app/src/main/java/org/iurl/litegallery/FolderViewActivity.kt) 建立時檢查本機路徑、系統版本和開關。功能關閉時不建立控制器、不增加捲動監聽、不查位置表。沒有新增首頁工作、媒體掃描或背景排程。
2. [FolderPositionController](../app/src/main/java/org/iurl/litegallery/FolderPositionController.kt) 只保留最後一批的憑證與筆數，去掉可能參照整個來源的 `deltaItems`。等同一次提交完成，且畫面仍在前景、沒有搜尋或更新時才非同步讀取。清單顯示不等資料庫。讀取完成再核對顯示內容、配置、索引發布序號和畫面狀態。使用者觸碰、開始快捲、展開搜尋、變更檢視、排序或分組、刷新、開啟 Viewer 或離開都會取消還原。
3. 計算偏移時，從列頂端扣除外邊距及內容上方留白。快捲若仍在等待排版，下一次預繪才擷取。只有手動捲動停止或快捲結束才更新候選。旋轉與畫面重建優先採用當前畫面的小型狀態，核對來源、世代、位置、類型、ID、排序與分組。驗證失敗不再嘗試較舊的磁碟紀錄。清除搜尋仍用原有 `savedListState`。
4. [FolderPositionActions](../app/src/main/java/org/iurl/litegallery/FolderPositionActions.kt) 依序處理 `onPause` 提交與清除，從應用程式取得資料庫，寫入交易在背景完成。立即重開會在定位前等待前一筆提交。關閉畫面時解除監聽與清單參照。寫入或清除失敗顯示提示，使用者可再操作一次。

**已知限制**　若滑動尚未停下就退出，只會保留上次停穩的候選。若程序在寫入完成前被強制結束，最新位置可能遺失。這項取捨能避免逐幀寫入、離開時阻塞主執行緒或排入常駐工作。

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

- 提示命中時只取該列驗證。自 `72de42d` 起，提示失效時在可隨機存取且維持日期順序的清單二分搜尋目標時間，再核對同時間的候選。其他排序、重排後的顯示列或全相簿時間相同時，最壞情況走過當前相簿一次，每 512 筆檢查協程取消。沒有另一份全庫列表、逐筆 SQL、逐格監聽或長期保存的反查表。
- 一般分組可能重排媒體，直接檢查既有顯示列。日期有序時，[DateGroupedRows](../app/src/main/java/org/iurl/litegallery/DateGroupedRows.kt) 會按需建立每一列。先找媒體序號，再用既有分組標頭二分查找。從零起算的第 k 個標頭，其首筆媒體序號等於標頭位置減 k。定位到最後一張也不用實體化中間十萬列。
- 還原使用一條 SQL 讀取一致的資料。Android 14 在 10 萬筆測試庫執行 `EXPLAIN QUERY PLAN`，對 `folder_positions`、`media_items`、`folder_index`、`media_sync_state` 都是主鍵 `SEARCH`。媒體使用既有的類型及 ID 複合主鍵，沒有新增次要索引。查找畫面位置時已離開資料庫。

## Room v5 → v6

[遷移](../app/src/main/java/org/iurl/litegallery/MediaIndexDatabase.kt)只建立空的 `folder_positions`。每個資料夾至多一列，另存提示位置、相對偏移、排序、分組、檢視模式、欄數、寬度、密度與更新時間。無媒體回填、無外鍵級聯。未使用功能仍有一次建表和 Room 結構驗證的成本。首次建立索引與重建索引不寫入位置。

- [v5 差異樣本](../app/src/test/resources/room/media-index-v5-additions.sql)套在既有 v4 測試資料後。[升級測試](../app/src/test/java/org/iurl/litegallery/MediaIndexV4Test.kt)涵蓋空庫、有資料、交易中斷後重試與再次開啟，核對發布列、續建進度及所有資料夾偏好。另測 [v2 跨版升級](../app/src/test/java/org/iurl/litegallery/MediaIndexRepositoryMaintenanceTest.kt)。
- 現有[備份規則](../app/src/main/res/xml/backup_rules.xml)與[資料轉移規則](../app/src/main/res/xml/data_extraction_rules.xml)排除資料庫。手動設定匯出沒有包含位置。未改第三方依賴或權限。
- 回退時保留 v6 結構，以相容版本關閉入口。不要直接以僅支援 v5 的 APK 開啟 v6 資料庫，也不可刪除整個媒體庫檔案解決版本差異。

## 接上相簿前的資料層測試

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

## 接上相簿後的驗證

`9e9c651` 的 Core 與 Plus 均在遠端建置 Debug、Release 與 Android 測試 APK。兩版單元測試各 356、444 項，全數通過，沒有略過。Core Debug 與 Release 仍無 `INTERNET`、`ACCESS_NETWORK_STATE`。兩版 Release 保留控制器，R8 移除 Debug 專用的還原等待點。

### 實際操作

使用同規格的 Android 14 唯讀模擬器，開啟有完整讀取權限的 10 萬張測試相簿。每個模式分開執行，跨次保留應用程式資料。**只在可丟棄的專用環境執行**，[FolderPositionUiTest](../app/src/androidTest/java/org/iurl/litegallery/FolderPositionUiTest.kt) 會變更開關及清除位置。開始前應使用預設分組、排序、關閉位置開關且無紀錄。確認每次輸出含實際執行標記 `:.` 及 `OK (1 test)`，另核對 `PositionUi` 和 `IndexPerf`。

```sh
pkg=org.iurl.litegallery
for mode in seed fast race rotate resume changes; do
  adb shell am instrument -w -e positionUi "$mode" \
    -e class "$pkg.FolderPositionUiTest" \
    "$pkg.test/androidx.test.runner.AndroidJUnitRunner"
done
```

| 模式 | Core 與 Plus 結果 |
| --- | --- |
| seed | 關閉時捲動不寫入。從設定打開，快捲再手滑，離開前沒有落盤，離開後儲存 adapter 位置 62,165、偏移 −139 px |
| fast | 新程序還原相同位置及偏移。回到頂端後只拖快捲條並放開，記住位置 62,159、偏移 0 |
| race | 刻意暫停讀取後的套用，手滑到位置 7、偏移 −102 px，解除暫停仍留在原處。搜尋 `IMG_0001*` 再清除也留在該處 |
| rotate | 將畫面移到位置 40,000、偏移 −33 px，實際切換橫向再回直向。兩次寬度變更都顯示同一媒體，偏移歸零。取消分組後捲動、改為檔名排序會回頂端，原分組不套用無分組紀錄 |
| resume | 從 Viewer 返回保留位置。畫面重建保留位置 40,000、偏移 −28 px。清除單一資料夾不跳動，重新捲動可再儲存。關閉後從頂端開啟，捲動不覆寫，仍可清除全部 |
| changes | 在獨立測試相簿放入 64 張測試圖。新增 3 張後位置從 7 變為 10，仍是同一個 ID、路徑及 −102 px 偏移。再刪除原圖並寫入同名新圖，ID 已變，畫面留在頂端 |

第一次測新相簿時，日誌顯示 `source=folderStore`。即時清單沒有已驗證的索引憑證，離開不會儲存，測試因此逾時。改由測試等待索引穩定，核對 Room 憑證後再操作。兩版均從 Room 依序讀到 64、67、67 筆，清理後位置表為空，測試資料庫回到原先的 100,001 筆。正式版沒有為此增加等待、重查或重試。**新拍攝或移入照片後的首次開啟，若走即時來源，該次就不會定位。**

另外在開啟功能時執行 [P0RegressionTest](../app/src/androidTest/java/org/iurl/litegallery/P0RegressionTest.kt) 的 `switchingGroupingDropsInactiveRowsAndPreservesOrder` 及 `destroyedAlbumReleasesRows`。兩版都通過。關閉相簿並移除快照後，回收檢查的 `displayRows` 與 `snapshotRows` 都是 0。這項檢查只涵蓋指定的弱參照。

### 十萬張相簿短滑

[逐輪資料](folder-position-scroll.csv)來自同一個 Plus Debug APK（SHA-256 前 12 碼 `6247cf5d9854`），Android 14 x86_64、4 vCPU、SwiftShader、720 × 1280、320 dpi，應用程式 heap 成長上限 192 MiB。測試相簿有 100,000 張圖片，Room 另有一張 App 目錄的圖片。只開啟相簿。停掉 Gradle 後依序關、開、開、關，用 `positionUi disable` 或 `enable` 設定。只安裝一次，沿用同一套縮圖快取。每組暖身 1 次（`iteration=0`）再測 5 次。

每輪強制停止程序，在隔離測試庫中清除該合成相簿的舊位置，讓每次都從相同頂端開始。執行下列測試，完整清單就緒後等待 2 秒。重設 `gfxinfo` 後在 x=360 處由 y=1,040 滑到 922，正反向各 10 次，每次 60 ms，間隔 300 ms。最後等 1 秒，再讀取幀時間。逐輪核對同一程序只從 Room 讀取一次，共 21 次分頁，媒體筆數為 100,000。另在結束後讀取位置表的列數（`after`）。

```sh
adb shell am instrument -w -e p0Images 100000 -e p0Motion short \
  -e class "$pkg.P0RegressionTest#indexedScroll" \
  "$pkg.test/androidx.test.runner.AndroidJUnitRunner"
```

| 中位數 | 關閉，10 次 | 開啟，10 次 | 變化 |
| --- | ---: | ---: | ---: |
| 每輪捲動 P95（ms） | 42 | 42 | 0% |
| 每輪捲動 P99（ms） | 75 | 71 | -5.33% |
| 每輪慢幀比例（%） | 5.53 | 4.17 | -1.36 個百分點 |
| 滑動距離（px） | 7791 | 7943 | +1.95% |
| 首張可見縮圖預繪（ms） | 1323 | 1231 | -6.95% |
| 完整清單提交（ms） | 2187 | 2123.5 | -2.9% |
| 捲動後 PSS（KiB） | 145174 | 145482 | +0.21% |
| 量測區間內配置（bytes） | 4300672 | 4348952 | +1.12% |

**短滑 P95 持平。** 關閉時各輪 P95 為 36–57 ms，開啟時為 36–53 ms。含暖身在內，關閉後各輪位置表均為 0 筆，開啟時離開後均為 1 筆。首張縮圖預繪自畫面建立起算，完整提交自載入起算，兩者都沒有量到最終顯示幀。每輪 PSS 只取相簿開啟中的單點。

這輪只比較同一版開關切換與沒有舊位置時的短滑。手勢產生的慣性距離有差異，單輪首批耗時也介於 38–763 ms，不能從這批數據推論功能加快載入或降低慢幀率。仍須以舊版為基準驗證未啟用的成本，並補測有紀錄的定位幀、長滑和實機。

## 長滑、冷啟動與深層定位

[後續對照與逐幀結果](folder-position-performance.md)在前版、接入位置後關閉和開啟三組各做十輪長滑，P95 中位數分別為 46、45、46 ms。採用日期二分搜尋後，位置提示失效時從完整清單提交到實際看見目標縮圖的中位數由 388.6 降至 324.3 ms。舊列號仍是提示，同時間媒體仍需核對完整身分。提早讀取的實驗只在 7/20 次省下前一批排版，未採用。仍有兩次排版和實機表現待追蹤。

## 後續驗收

- [x] 模擬器比較前版與開關兩種狀態的長滑、已建索引冷啟動，量測已有紀錄時的實際定位幀。
- [ ] 以舊版為基準，量測首次建庫、搜尋、最終版長滑、長時間記憶體與硬體加速實機定位幀。保留[固定短滑及首屏等待的實機待驗項目](order-performance-check.md)。
- [ ] 在裝置上驗證強制結束、磁碟滿及快速清除與重開。資料層已有交易失敗和清除競態測試，畫面層仍需確認錯誤提示及重試。
