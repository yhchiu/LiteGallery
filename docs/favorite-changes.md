# P1 03　收藏與檔案異動

2026-12-31 ・ [實作計畫](plans/2026-12-28-03-favorites.md) ・ [收藏資料層與 v8 基準](favorites.md)

**現有 Viewer 及系統垃圾桶已接入收藏異動。** 本批量測時尚無加星入口。後續已接入 [Viewer 操作與首頁收藏頁](favorite-viewer.md)。以下裝置測試透過收藏 Repository 建立測試資料，接著實際操作畫面。支援範圍沿用單一主儲存區、API 30 以上、可驗證的本機路徑與媒體權限。外部暫時 URI、部分授權、掛載多區與 NAS 暫不建立對照。

## 何時改動資料

[Room v9](../app/src/main/java/org/iurl/litegallery/MediaIndexDatabase.kt) 新增空表 [pending_media_changes](../app/src/main/java/org/iurl/litegallery/MediaChangeDao.kt)。每列只有操作識別碼、動作、建立時間、可空的系統請求識別碼及原收藏身分。沒有路徑、檔案內容、縮圖、Intent、次要索引或媒體回填。垃圾桶對照鍵仍在收藏列。無新依賴、權限或工作排程。

1. 使用者明確操作檔案時才檢查現有資料庫及收藏是否存在。無收藏時最多一次 `EXISTS`，不為收藏讀取 MediaStore。檔案異動紀錄不參與一般啟動、捲動、搜尋和索引流程。垃圾桶沿用既有選取清單，按最多 128 個 URI 分批找候選，再對有候選的項目查實際儲存區、版本、類型、ID、建立世代、大小、修改時間及垃圾桶狀態。
2. [MediaChangeCoordinator](../app/src/main/java/org/iurl/litegallery/MediaChangeCoordinator.kt) 用短交易寫入操作並暫時隱藏收藏。檔案與系統操作在交易之外進行。若需要系統確認，只把該次送出的待核對項目綁到同一個隨機請求識別碼。Activity 儲存識別碼供重建後接收結果。
3. [FavoriteMediaChanges](../app/src/main/java/org/iurl/litegallery/FavoriteMediaChanges.kt) 收到回覆後，每批讀取最多 64 筆。交易內比對完整操作與原收藏，異動和結案一起提交，提交後才更新變更序號。取消或已確認失敗還原原狀，重複回覆和舊回覆不能套到後續操作。有些檔案可直接操作、有些須等待同意，取消只影響後者。
4. 程序中斷後，下次明確讀取收藏第一頁時，才核對舊程序留下的紀錄。只讀來源狀態，永不重做改名、刪除或還原。不碰當前程序尚未結案的操作，以免與正在顯示的系統視窗競爭。查詢遭拒、來源改變或證據不足時保留待核對列。沒有啟動掃描或定時重試。

| 操作 | 判定與處理 |
| --- | --- |
| [Viewer 本機改名](../app/src/main/java/org/iurl/litegallery/ViewerLocalFiles.kt) | 同資料夾改名，沿用原本兩條路徑的媒體通知。收藏先立即核對新路徑，尚未發布時在 IO 等待掃描回呼，最多 2 秒。若 ID 或建立世代改變，還要能比對改名前持有的檔案描述符與目的檔案的裝置號、inode 及大小。核對成功才換鍵，若目的已收藏，保留較早加入時間。 |
| 移入系統垃圾桶 | 確認原媒體已在垃圾桶，保留加入時間並隱藏。 |
| [垃圾桶還原](../app/src/main/java/org/iurl/litegallery/TrashBinActivity.kt) | 確認原身分已離開垃圾桶，索引發布後依原身分顯示。原檔名被占用也不依名稱配對。 |
| 直接刪除或永久刪除 | 直接操作成功，或對應的系統刪除請求獲准且在可驗證的來源查無原列，才清除該筆。用儲存區集合與 ID 條件查詢，避免把單筆 URI 被拒絕存取誤當成已刪除。 |
| 相關個人資料 | 僅在已追蹤的收藏換鍵或永久刪除時，於同一交易處理符合原身分的封面、資料夾位置及播放紀錄。保留已被其他檔案取代的設定。 |

## 驗收與重跑

Core 409 項、Plus 504 項單元測試全數通過，兩版各含 10 項收藏資料層及 9 項檔案異動交易測試。兩版 Debug、Release 與 Debug 測試 APK 均可建置。以 `aapt dump permissions` 檢查 Core Debug 和 Release，均無 `INTERNET`、`ACCESS_NETWORK_STATE`。裝置流程使用 Plus Debug。

[遷移測試](../app/src/test/java/org/iurl/litegallery/MediaIndexV4Test.kt) 覆蓋 v4 至 v8 的升級，含 v8 空庫、既有收藏、建表中斷、重試及未完成系統請求重新開庫。[交易測試](../app/src/test/java/org/iurl/litegallery/MediaChangeCoordinatorTest.kt) 涵蓋無收藏、取消、延遲重送、70 筆分組、身分不符、換鍵合併、封面與位置、播放歷史，以及故意讓交易在結案時失敗後重試。

另以乾淨的 Android 14 模擬器安裝先前的 Plus Debug v8 資料庫版本。確認媒體庫只有 `Pictures/LiteGalleryBench` 的十萬張測試照片且收藏表為空，停止 App 後，用裝置內的 SQLite 按一筆已發布媒體與來源版本寫入一筆有效測試收藏。保留 App 資料安裝 v9，啟動首頁再停止。比對下表的查詢結果，確認 v9 首次開庫後沒有改寫發布水位。

| 檢查 | 升級前 | 升級後 |
| --- | --- | --- |
| `PRAGMA user_version` | 8 | 9 |
| 媒體列數、資料夾數、資料夾媒體總數 | 100,000、1、100,000 | 100,000、1、100,000 |
| `media_sync_state` 的 external 列、`favorites` 的唯一一列 | 儲存所有欄位的查詢輸出 | 逐位元組相同 |
| `pending_media_changes` | 無此表 | 0 筆 |
| `PRAGMA quick_check` | ok | ok |

### 操作測試

於無個人資料的 Android 14 拋棄式模擬器安裝 Plus Debug 與測試 APK，授予圖片及影片讀權，不授予所有檔案存取權。使用預設勾選「移至垃圾桶」且沒有收藏或 App 垃圾桶資料的環境。[測試](../app/src/androidTest/java/org/iurl/litegallery/FavoriteChangesDeviceTest.kt) 會在隨機資料夾產生 JPEG 並執行永久刪除。系統確認案例透過測試用 shell 建立一張 App 不擁有的照片，只對驗證過待核對 ID、動作、系統媒體供應者套件與按鈕的視窗操作。測完丟棄模擬器覆寫層。

```sh
pkg=org.iurl.litegallery
runner="$pkg.test/androidx.test.runner.AndroidJUnitRunner"
testClass="$pkg.FavoriteChangesDeviceTest"
adb shell am instrument -w -e favoriteChanges true \
    -e class "$testClass#renameTrashRestoreAndPurge" "$runner"
token=$(cat /proc/sys/kernel/random/uuid)
for step in seed verify; do
    adb shell am force-stop "$pkg"
    adb shell am instrument -w -e recoveryToken "$token" -e recoveryStep "$step" \
        -e class "$testClass#interruptedChanges" "$runner"
done
adb shell am instrument -w -e favoriteConsent true \
    -e class "$testClass#systemConfirmation" "$runner"
```

### 裝置結果

在 `c927fa2` 上，四次 instrumentation 都回報 `OK (1 test)`。每次皆檢查 Room 與對應的檔案或 MediaStore 狀態。

| 流程 | 已確認結果 |
| --- | --- |
| 改名、垃圾桶及同名還原 | Viewer 將測試照片改名後保留加入時間。模擬取消和遲到的成功回覆後仍為有效收藏。移入垃圾桶，再建立同名照片，還原時收藏跟隨原 ID 和實際新路徑。再次移入並永久刪除，只清除原收藏，新照片仍在。 |
| 中斷前建樣本 | 同時準備三項待核對紀錄，分別保留原檔、實際移至系統垃圾桶、刪除但未收到請求結果。結束測試並強制停止 App。 |
| 重啟後核對 | 新程序先確認三列仍在，索引同步也沒有消耗這些紀錄。首次讀取收藏後，三列依序為有效、垃圾桶中、待核對。再模擬送達相符的成功回覆，只有第三列被清除。 |
| 真實系統確認 | 實際出現六次 MediaProvider 確認視窗。先拒絕再同意移入，混合兩張照片批次還原時拒絕非自有照片。自有照片已還原，清單只移除成功的項目。再從 Viewer 直接刪除已還原的自有照片，對另一張依序同意還原、再次移入及永久刪除。最後沒有收藏或待核對列。 |

## 十萬筆首頁搜尋複測

對照 `19219ab` 與 `c927fa2` 的 Plus Debug。每版從同一個唯讀 API 34 模擬器映像重新開機，720 × 1280、320 dpi、4 核、4 GiB，只有十萬張基準照片。使用已建索引、日期降冪、不分組，先啟動首頁再停止 App。兩組都避開編譯，先測舊版再測新版。每版各暖身一次，再跑十次 [homeSubmissionToFirstResults](../app/src/androidTest/java/org/iurl/litegallery/SearchPerformanceTest.kt)，每次皆確認首批 128 筆、完整結果、統計及第一張縮圖。指令見[首頁搜尋回歸](favorites.md#首頁搜尋回歸)。

| 從首頁送出 `IMG` 至首批提交 | 十次正式樣本，ms | 中位數 | 最大值 | 超過 200 ms |
| --- | --- | ---: | ---: | ---: |
| v8 | 144、147、157、173、187、166、167、167、148、143 | 161.5 | 187 | 0 |
| v9 | 159、154、141、163、155、155、143、172、153、161 | 155 | 172 | 0 |

兩組的 `homeFirstMs` 均在目標內。結果頁內部 `firstMs` 中位數依序為 75.5、76.5 ms。新版十次測試期間 VM 兩個 Java 程序的累計 CPU 時間在秒級讀值沒有增加。先前共用主機有其他編譯時量到的 213.5 ms 另列。這次只有一組先後對照，不能據此認定新版加速或將先前超標全歸因於負載。尚未量測影片／混合搜尋、Release 冷啟動、初次建庫及一般捲動 P95。

## 尚未覆蓋與回退

- 這批未新增移動、複製入口。外部改名或同區移動可在原身分不變、索引重新發布後顯示。跨區、覆寫、換 ID 還原，以及換鍵改名完成前程序中斷，缺少可驗證對照時不轉移。換鍵合併有交易測試，尚需不同實機供應者的檔案層驗證。
- [TrashBinStore](../app/src/main/java/org/iurl/litegallery/TrashBinStore.kt) 的私有隱藏檔、舊版與文件紀錄缺少這套身分。現有可收藏來源由 Viewer 走系統垃圾桶。[私有垃圾桶到期清理](private-trash.md)只處理能核對身分的本機檔案，不以路徑猜收藏。系統自動到期或其他程式刪除無獨立成功回覆，可能留下不可見標記。
- 同一程序內若在操作成功後失去核對所需權限，該列可能持續待核對至重開程序。尚無手動解除隔離的介面。實機授權切換、系統確認途中旋轉／終止、影片檔案操作、部分授權與多區仍需單獨驗證。
- 若發現誤配，停止開放收藏寫入，保留 v9、原收藏和未結案紀錄，發布相容修正版。不可清庫、重新送出破壞性操作或直接安裝只認得 v8 的版本。
