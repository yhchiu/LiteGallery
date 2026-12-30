# P1 02D　影片續播與播放紀錄

2026-12-30 ・ [日常操作計畫](plans/2026-12-28-02-everyday-browsing.md) ・ [共用驗收條件](plans/2026-12-28-roadmap.md)

## 操作方式

Android 11 以上可在「設定 → 影片設定 → 影片續播與播放紀錄」選擇模式。預設為「不記錄」。只適用於從相簿或搜尋結果開啟，來源和身分均能核對的本機影片。

| 模式 | 開啟影片時的行為 |
| --- | --- |
| 不記錄 | 不建立紀錄工作，不查位置，不附加紀錄用的播放器監聽器 |
| 詢問續播 | 有有效位置時顯示時間。可選「繼續觀看」或「從頭開始」 |
| 自動定位 | 直接跳到上次的位置。保持暫停，等使用者按播放 |

只在實際播放過、儲存位置至少 5 秒、距片尾超過 10 秒、前後兩次播放器回報的片長相等時提供定位。這是影片時間軸上的位置，沒有另外累計觀看秒數。播畢、片長未知、短片及不支援定位的影片不跳轉。

「清除播放紀錄」保留原模式。選擇「不記錄」會先要求確認，取消則維持原設定。確認後關閉並清除所有紀錄，不動影片檔案。下次從關閉狀態啟用前會再清除一次，避免上次關閉時因程序中斷或寫入失敗而留下的資料重新出現。這次清除若失敗就維持關閉。

## 播放與寫入時序

1. [VideoViewHolder](../app/src/main/java/org/iurl/litegallery/VideoViewHolder.kt) 繼續使用單一播放器。只有目前擁有者能綁定 [ViewerPlaybackHistory](../app/src/main/java/org/iurl/litegallery/ViewerPlaybackHistory.kt)。切換影片、重試、交接及釋放前，先結束舊綁定。相同路徑的 ID、大小或修改時間改變時重新準備影片。
2. 每次綁定有獨立的 [PlaybackSessionController](../app/src/main/java/org/iurl/litegallery/PlaybackSessionController.kt)。播放器準備與紀錄讀取並行。兩者都完成後再確認授權、模式、前景、當前頁和播放狀態。已操作播放、開始拖曳、發生跳轉或已結束的綁定不接收延遲讀回的位置。快速翻過未播放的頁面會取消未完成的查詢。
3. 只有 Media3 回報實際播放才允許寫入。預載、縮圖、定位、單純拖曳或只顯示第一幀都不計入。暫停、離開或背景化時合併重複通知。播畢先保存完成狀態，再暫停並回零。下一次實際播放才能覆蓋完成狀態。
4. [PlaybackHistoryActions](../app/src/main/java/org/iurl/litegallery/PlaybackHistoryActions.kt) 依序處理提交與清除。寫入只帶應用程式環境、單筆影片及進度，畫面銷毀後仍可完成。重開時先等前一筆寫入。沒有新計時器、每秒寫入、背景掃描或補建索引。若播放中直接終止程序或寫入尚未完成，可能只留下較早的進度。

## 身分驗證與儲存成本

- [Room v7](../app/src/main/java/org/iurl/litegallery/MediaIndexDatabase.kt) 只新增空的 `playback_history`。不回填、不新增媒體索引或第三方依賴。表內只存主儲存區影片 ID、含授權範圍的來源版本、建立世代、修改時間、位元組數、位置、片長、播放時間和完成狀態。檔名和路徑來自目前的媒體索引。
- [PlaybackHistoryStore](../app/src/main/java/org/iurl/litegallery/PlaybackHistoryStore.kt) 核對 MediaStore 憑證和已發布索引。需單一主儲存區、完整影片讀取範圍及有效建立世代。部分授權、多儲存區、索引落後、來源不明、外部 ACTION_VIEW、NAS 及無有效媒體 ID 時不提供續播。任何無法驗證的讀寫直接略過，播放仍可進行。
- 重新開啟時，改名或移動後若原 ID、建立世代、來源版本、大小及修改時間都沒變，仍能沿用。刪除或移至垃圾桶後，索引無對應列便不顯示。還原及重建後重新驗證。修改時間改變時寧可不還原。這些欄位無法辨識保留全部欄位與相同片長的原地覆寫，沒有為此讀取整段影片計算內容摘要。
- [PlaybackHistoryDao](../app/src/main/java/org/iurl/litegallery/PlaybackHistoryDao.kt) 以主鍵讀寫單筆，每次寫入同一交易內只保留最近 100 部。近期查詢由小表出發，按最近播放時間及 ID 降冪，以既有媒體複合主鍵聯查，每頁最多 20 筆。單筆刪除比對完整身分。清除會使舊綁定失效，防止在途寫入回填。清除不需要媒體授權。
- 既有系統備份與裝置轉移規則排除資料庫及共用偏好。[手動設定匯出入測試](../app/src/test/java/org/iurl/litegallery/SettingsExportImportHelperTest.kt)也驗證明列設定鍵的匯入檔無法開啟紀錄。若需回退，保留 v7 表結構並停用入口與讀寫，不降版或刪除整個資料庫。

## 驗證方式

[遷移測試](../app/src/test/java/org/iurl/litegallery/MediaIndexV4Test.kt)以 v4、v5、v6 空庫和有資料的樣本開啟，檢查中斷後重試、已發布列、續建進度、資料夾偏好及位置。另有[播放狀態測試](../app/src/test/java/org/iurl/litegallery/PlaybackSessionControllerTest.kt)和[儲存測試](../app/src/test/java/org/iurl/litegallery/PlaybackHistoryStoreTest.kt)，涵蓋門檻、過期回呼、來源變更、清除競態、交易失敗與分頁裁剪。

[裝置測試](../app/src/androidTest/java/org/iurl/litegallery/PlaybackHistoryDeviceTest.kt)只在明確指定參數的拋棄式模擬器執行。使用沒有現存播放紀錄的測試安裝，授予圖片及影片讀取權限。在 `Movies/LitePlayback` 放入兩部已登錄 MediaStore 的 30 秒本機影片。依序啟動兩次獨立 instrumentation 程序，保留中間的應用程式資料。

```sh
pkg=org.iurl.litegallery
for phase in save restore; do
    adb shell am instrument -w -e playbackCase "$phase" \
        -e class "$pkg.PlaybackHistoryDeviceTest" \
        "$pkg.test/androidx.test.runner.AndroidJUnitRunner"
done
```

## 本輪結果與限制

Core 與 Plus 均在遠端以 Gradle 離線建置 Debug、Release 和 Debug AndroidTest，Core 371 項、Plus 459 項單元測試皆通過，無略過。兩版各含 12 項播放狀態與儲存測試，另含遷移與匯入匯出測試。Core 的 Debug、Release APK 權限清單皆沒有 `INTERNET` 或 `ACCESS_NETWORK_STATE`。

| 未簽署 Release APK | `7891aac`（bytes） | 本輪（bytes） | 增量 |
| --- | ---: | ---: | ---: |
| Core | 4,814,881 | 4,830,889 | 16,008（0.33%） |
| Plus | 8,170,878 | 8,186,738 | 15,860（0.19%） |

- 遠端 Android 14 x86_64 唯讀模擬器使用 720 × 1280、320 dpi、SwiftShader，應用程式一般堆積上限 192 MiB。測試資料為 100,000 張照片及兩支 640 × 360、24 fps、30 秒的無聲 H.264 測試影片。
- Core 與 Plus Debug 各完成 `save`、`restore` 兩個獨立程序。先確認預設關閉時實播不留紀錄，再經影片設定啟用、播放、暫停、換頁共用播放器，驗證第二部只跳轉不會被寫入。重開與 Activity 重建都精確回到前次毫秒位置且保持暫停。另驗證詢問後確認定位、播畢回零、保存完成狀態，以及從設定關閉並清除。Activity 重建未涵蓋實際螢幕旋轉。
- 裝置上的 Room v7 資料庫在關閉後仍有 100,002 筆媒體，播放紀錄為 0 筆。對該資料庫複本執行近期查詢的 `EXPLAIN QUERY PLAN`，SQLite 以主鍵找 `media_sync_state`，掃描上限 100 筆的 `playback_history`，再以 `sqlite_autoindex_media_items_1 (mediaType, mediaStoreId)` 查影片。排序使用暫存 B-tree。沒有額外播放紀錄索引。這項驗證只確認查詢路徑，未量測載入時間。
- Plus Debug 的 [SMB／NFS 回歸](network-playback.md)沿用本機回環唯讀分享，未加限速或額外延遲。首次 SMB 與 Release 編譯同時執行，連播 12,053 ms 只前進 10,624 ms，掉 29 幀，未通過 500 ms 容許差。編譯結束後同一 APK 單獨執行原測試，SMB、NFS 各通過一次。兩者連播段分別為 12,005／11,973 ms 和 12,001／11,954 ms（經過時間／播放前進時間），該段都未掉幀。首輪失敗仍列為資源競爭下的觀察值，尚未與前版做同負載對照。
- 近期紀錄分頁及單筆移除已完成資料層，尚無管理頁。下一步在非匯出的頁面接上清單、單筆刪除及開啟前重驗。手勢抽取、長片中途檢查點、實機首幀與寫入次數、長時間記憶體及共用效能門檻仍待驗證。02C 的深層定位實機追蹤也保留。
