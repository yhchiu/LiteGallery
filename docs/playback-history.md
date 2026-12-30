# P1 02D　影片續播與播放紀錄

2026-12-30 ・ [日常操作計畫](plans/2026-12-28-02-everyday-browsing.md) ・ [共用驗收條件](plans/2026-12-28-roadmap.md)

## 操作方式

Android 11 以上可在「設定 → 影片設定 → 影片續播與播放紀錄」選擇模式。預設為「不記錄」。只適用於從相簿、搜尋結果或播放紀錄開啟，來源和身分均能核對的本機影片。

| 模式 | 開啟影片時的行為 |
| --- | --- |
| 不記錄 | 不建立紀錄工作，不查位置，不附加紀錄用的播放器監聽器 |
| 詢問續播 | 有有效位置時顯示時間。可選「繼續觀看」或「從頭開始」 |
| 自動定位 | 直接跳到上次的位置。保持暫停，等使用者按播放 |

只在實際播放過、儲存位置至少 5 秒、距片尾超過 10 秒、前後兩次播放器回報的片長相等時提供定位。這是影片時間軸上的位置，沒有另外累計觀看秒數。播畢、片長未知、短片及不支援定位的影片不跳轉。

「清除播放紀錄」保留原模式。選擇「不記錄」會先要求確認，取消則維持原設定。確認後關閉並清除所有紀錄，不動影片檔案。下次從關閉狀態啟用前會再清除一次，避免上次關閉時因程序中斷或寫入失敗而留下的資料重新出現。這次清除若失敗就維持關閉。

## 管理紀錄

從「設定 → 影片設定 → 播放紀錄」進入。頁面只顯示檔名、上次播放時間、進度或「已看完」，不讀取影片縮圖。每頁 20 筆，按最近播放時間和 ID 降冪排列。清單查詢多取一筆判定是否有下一頁，沒有額外總數查詢。

- 選取紀錄後先核對目前授權、已發布索引、原紀錄、單筆 MediaStore 影片及檔案可讀性。若項目已刪除、被替換、移入垃圾桶或仍在寫入，取消開啟。開啟成功時保留使用者選擇的詢問／自動定位模式。
- 點選該列右側的移除按鈕，確認後只刪這部影片的紀錄和進度。取消會保留原資料。刪除末頁最後一筆會回到前一頁。工具列的「清除」可一次移除所有紀錄，保留原設定。兩者都不會刪掉影片。
- [管理頁](../app/src/main/java/org/iurl/litegallery/PlaybackHistoryActivity.kt)只允許 App 內部開啟。記錄模式啟用、已授權且畫面在前景時，才監聽播放紀錄表與 MediaStore 影片異動。離開前景即取消查詢、解除監聽、清掉可見清單及單筆確認對話框。重新進入再查當頁。
- 儲存區或影片來源變動時，先隱藏舊清單。「重新整理」只重驗索引，沒有權限或索引尚未追上時會顯示原因。可回首頁更新相簿再重試。資料庫中的過期列仍受 100 筆上限約束，使用者仍可清除全部。
- Viewer 沿用既有的虛擬清單交接，只傳入一次性的隨機鍵，沒有把路徑或整個資料夾塞入 Intent。左右滑動不會進入其他歷史影片。若快照因程序重啟而消失，Viewer 結束並回到前一頁，不以舊路徑重建媒體清單。

## 播放與寫入時序

1. [VideoViewHolder](../app/src/main/java/org/iurl/litegallery/VideoViewHolder.kt) 繼續使用單一播放器。只有目前擁有者能綁定 [ViewerPlaybackHistory](../app/src/main/java/org/iurl/litegallery/ViewerPlaybackHistory.kt)。切換影片、重試、交接及釋放前，先結束舊綁定。相同路徑的 ID、大小或修改時間改變時重新準備影片。
2. 每次綁定有獨立的 [PlaybackSessionController](../app/src/main/java/org/iurl/litegallery/PlaybackSessionController.kt)。播放器準備與紀錄讀取並行。等播放器就緒且確認已輸出過第一幀，才核對授權、模式、前景、當前頁和播放狀態。此順序避免在首次解碼前跳轉，導致緩衝完整仍無畫面。已操作播放、開始拖曳、發生跳轉或已結束的綁定不接收延遲讀回的位置。快速翻過未播放的頁面會取消未完成的查詢。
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

使用額外的 21 支測試影片驗證管理頁時，見[裝置與量測步驟](playback-history-performance.md)。另可在 `save` 和 `restore` 之間驗證權限縮減，限拋棄式 Android 14 模擬器。

```sh
adb shell am force-stop "$pkg"
adb shell pm revoke "$pkg" android.permission.READ_MEDIA_VIDEO
adb shell pm grant "$pkg" android.permission.READ_MEDIA_VISUAL_USER_SELECTED
adb shell am instrument -w -e playbackCase restricted \
    -e class "$pkg.PlaybackHistoryUiTest#restricted" \
    "$pkg.test/androidx.test.runner.AndroidJUnitRunner"
adb shell pm grant "$pkg" android.permission.READ_MEDIA_VIDEO
```

Core、Plus 均確認縮減權限後不顯示媒體列或頁碼，保留清空入口。還原影片授權後再執行 `restore`，能重新核對並還原原進度。此項測試跨程序執行。可見頁面收到 MediaStore 異動時的測試另以 `notifyChange` 觸發，不代表實際掛載第二個儲存區。

[管理頁裝置測試](../app/src/androidTest/java/org/iurl/litegallery/PlaybackHistoryUiTest.kt)涵蓋設定入口、兩頁切換、重建、取消和確認移除、僅剩一頁時隱藏頁碼、播放位置、清除後保留模式及關閉紀錄。最後用 360 dp 寬的英文介面檢查標題、檔名、短日期、進度與移除按鈕。管理頁沿用 v7 和既有主鍵，沒有新增資料表、權限或依賴。

管理頁完成版 `8f5788d` 與遠端測試源碼雜湊一致。Core 374 項、Plus 462 項單元測試全部通過，無略過。Debug、Release 與 Debug AndroidTest 均建置成功。兩版 Release APK 都確認管理頁為 `android:exported="false"`，Core 的 Debug 和 Release 都沒有網路權限。相對 `0ea8a95`，未簽署 Release APK 的 Core 由 4,830,889 增至 4,850,457 bytes（增加 19,568），Plus 由 8,186,738 增至 8,207,642 bytes（增加 20,904）。

## 續播功能初版驗證（管理頁加入前）

Core 與 Plus 均在遠端以 Gradle 離線建置 Debug、Release 和 Debug AndroidTest，Core 371 項、Plus 459 項單元測試皆通過，無略過。兩版各含 12 項播放狀態與儲存測試，另含遷移與匯入匯出測試。Core 的 Debug、Release APK 權限清單皆沒有 `INTERNET` 或 `ACCESS_NETWORK_STATE`。

| 未簽署 Release APK | `7891aac`（bytes） | 本輪（bytes） | 增量 |
| --- | ---: | ---: | ---: |
| Core | 4,814,881 | 4,830,889 | 16,008（0.33%） |
| Plus | 8,170,878 | 8,186,738 | 15,860（0.19%） |

- 遠端 Android 14 x86_64 唯讀模擬器使用 720 × 1280、320 dpi、SwiftShader，應用程式一般堆積上限 192 MiB。測試資料為 100,000 張照片及兩支 640 × 360、24 fps、30 秒的無聲 H.264 測試影片。
- Core 與 Plus Debug 各完成 `save`、`restore` 兩個獨立程序。先確認預設關閉時實播不留紀錄，再經影片設定啟用、播放、暫停、換頁共用播放器，驗證第二部只跳轉不會被寫入。重開與 Activity 重建都精確回到前次毫秒位置且保持暫停。另驗證詢問後確認定位、播畢回零、保存完成狀態，以及從設定關閉並清除。Activity 重建未涵蓋實際螢幕旋轉。
- 裝置上的 Room v7 資料庫在關閉後仍有 100,002 筆媒體，播放紀錄為 0 筆。對該資料庫複本執行近期查詢的 `EXPLAIN QUERY PLAN`，SQLite 以主鍵找 `media_sync_state`，掃描上限 100 筆的 `playback_history`，再以 `sqlite_autoindex_media_items_1 (mediaType, mediaStoreId)` 查影片。排序使用暫存 B-tree。沒有額外播放紀錄索引。這項驗證只確認查詢路徑，未量測載入時間。
- Plus Debug 的 [SMB／NFS 回歸](network-playback.md)沿用本機回環唯讀分享，未加限速或額外延遲。首次 SMB 與 Release 編譯同時執行，連播 12,053 ms 只前進 10,624 ms，掉 29 幀，未通過 500 ms 容許差。編譯結束後同一 APK 單獨執行原測試，SMB、NFS 各通過一次。兩者連播段分別為 12,005／11,973 ms 和 12,001／11,954 ms（經過時間／播放前進時間），該段都未掉幀。首輪失敗仍列為資源競爭下的觀察值，尚未與前版做同負載對照。

## 空間不足與程序中斷

關閉並確認後，立即阻擋新的播放紀錄查詢和未執行的保存。透過現有寫入佇列，在 IO 執行緒用 `commit()` 確認關閉設定的寫入結果，再嘗試清除資料庫。設定寫入回傳失敗也會嘗試清除。兩者都完成才顯示成功。再次啟用前仍先清除舊資料，確認清除後才保存啟用設定。這兩項資料分屬 SharedPreferences 和 Room，無法一起提交。若裝置連偏好都無法寫入，必須先釋放空間並在重開後核對設定。沒有新增每秒落盤、掃描或啟動時檢查。

[PlaybackRecoveryTest](../app/src/androidTest/java/org/iurl/litegallery/PlaybackRecoveryTest.kt) 在唯讀 Android 14 測試模擬器使用與續播測試相同的兩支 30 秒影片。每個步驟獨立啟動 instrumentation。只在沒有私人資料或既有紀錄的拋棄式模擬器執行。Core、Plus 各依序驗證以下狀況。

| 步驟 | 操作與結果 |
| --- | --- |
| `full` | 先保存 6 秒，在 SQLite 寫入連線將 TEMP 的頁數上限固定於目前用量。用暫存觸發器讓紀錄異動在同一交易內收到 `SQLITE_FULL`。嘗試更新為 11 秒後仍保留 6 秒。關閉時刪除失敗，功能維持關閉。未釋放空間前再次啟用也失敗，查不到舊紀錄 |
| `recover` | 新程序確認關閉狀態已持久化，資料庫仍有舊列但不可見。重新啟用會先清除，再成功保存 7 秒 |
| `interrupt` | 開啟外層 Room 交易，在交易內透過正式保存流程改為 14 秒並讀回。輸出 `UNCOMMITTED_14000` 後、交易提交前，由主機執行 `am force-stop`。這一步預期 instrumentation 中斷 |
| `restart` | 新程序讀回最後提交的 7 秒，Viewer 定位至 7 秒並保持暫停。再次保存 9 秒，關閉及清空成功 |

```sh
pkg=org.iurl.litegallery
runner="$pkg.test/androidx.test.runner.AndroidJUnitRunner"
recovery_phase() {
    adb shell am instrument -w -e playbackRecovery "$1" \
        -e class "$pkg.PlaybackRecoveryTest#verify" "$runner"
}
recovery_phase full
recovery_phase recover
recovery_phase interrupt
# After the marker and force-stop from the other terminal, run the last phase.
recovery_phase restart
```

第三步前在另一個終端執行 `adb logcat -T 1 -s PlaybackRecovery:I`。看到本次標記後，在 30 秒內於同一模擬器執行 `adb shell am force-stop org.iurl.litegallery`。確認標記出現和重啟結果，不能把任意程序死亡算作通過。SQLite 空間限制只作用於測試用 TEMP，結束時移除暫存物件並恢復限制。未填滿 Android 資料分割區，尚未模擬偏好檔寫入失敗、整機斷電或系統低空間回收。

## 待驗證

後續[手勢與播放驗證](viewer-gestures.md)已補測實際旋轉、暫停與停止、兩種拖曳路徑及短片的播放紀錄表寫入次數。長片中途檢查點、實機首幀、實機長測及共用效能門檻仍待驗證。02C 的深層定位實機追蹤也保留。
