# 05A、05B1　已儲存搜尋

2026-12-31 ・ [階段計畫](plans/2026-12-28-05-smart-and-virtual-albums.md) ・ [版本對照](plans/performance-validation-backlog.md) ・ [原搜尋驗收](search-performance.md)

[05B2 智慧相簿](smart-albums.md)已接上原有規則。[05D 手動相簿](manual-albums.md)採用 Room v11，請依[05E 報告](phase05-performance.md)查看最新量測。下方建置及測試數字保留 05B1 交付時的版本。

## 如何使用

1. 在全域結果頁或本機資料夾套用篩選或送出檔名搜尋，從右上角選單選「儲存搜尋條件」。空白、只有萬用星號且沒有其他條件、正在編輯但尚未生效的文字都不能存。資料夾內搜尋會固定該資料夾。NAS 及「我的最愛」不提供此操作。
2. 確認條件、順序與分組，輸入 1 到 80 個字元的單行名稱。去除前後空白，同名採 SQLite `NOCASE` 比較，英文字母 A–Z 不分大小寫。覆寫前需要再次確認。名稱遇到不支援的舊資料時請另取名稱。
3. 首頁選單選「已儲存搜尋」，點一筆預覽後再開啟。結果依當下的檔案及權限重新查詢。調整條件不會修改原規則。再儲存時沿用原名稱可覆寫，另取名稱可保留兩份。預覽也可改名或確認刪除，刪除不會改動媒體與收藏。
4. 日期是**固定修改日期**。例如今天選「最近 7 天」並儲存，隔週打開仍查原來那七天。預覽列出日期及時區。自訂日期編輯器用原時區顯示已存日期，主動選擇新日期時則採裝置目前的時區。容量存位元組，含兩端，沿用搜尋對未知值的處理。

## 資料安全與成本

- [Room v10](../app/src/main/java/org/iurl/litegallery/MediaIndexDatabase.kt) 從 v9 只新增空白 `saved_searches` 表。沒有新媒體索引、相片副本、背景工作或第三方依賴。規則名稱、檔名及資料夾鍵保存在 App 資料庫，現有備份規則排除資料庫。清除 App 資料會失去規則。這一版未提供匯出、雲端同步及自動改名追蹤。
- [定義與編解碼](../app/src/main/java/org/iurl/litegallery/SavedSearchCodec.kt) 使用平台 JSON、獨立版本、固定代碼、十進位整數字串和日曆日期。只接受可還原的完整定義。未知版本、缺欄、重複鍵、範圍錯誤或違反篩選相依性時不執行、不自動修復、不能覆寫，可經確認刪除。
- [資料操作](../app/src/main/java/org/iurl/litegallery/SavedSearchDao.kt) 在同一交易核對名稱與覆寫對象。改名或確認覆寫時若原列已變，舊操作會失敗。刪除同時比對 ID 和修訂時間。更新不重設 `rank` 和 `showAsAlbum`。媒體索引替換不清除這張表。
- [選單與預覽](../app/src/main/java/org/iurl/litegallery/SavedSearchUi.kt) 只在操作時取得 DAO。首頁不預讀規則或查命中數。打開清單只查 ID 與名稱，預覽讀一條規則。固定資料夾另查索引內的資料夾鍵。重開時直接把條件、排序及分組交給既有搜尋頁，沿用權限、索引世代、分頁、取消和 Viewer 交接。
- 不限定資料夾的搜尋依目前授權執行。固定資料夾的儲存和開啟限完整相片與影片權限。部分授權會隱藏路徑，仍能管理名稱。資料夾不在索引時可檢查儲存裝置、恢復權限或明確改指定其他已索引資料夾。索引落後時可能要先重新整理。規則比對資料夾鍵，同一路徑重新建立可能命中新內容。編輯其他條件不會自動移除失效範圍。

## 驗證紀錄

`2859ae2` 是資料層，`b887450` 接入操作介面與裝置測試。兩版有獨立提交，可分開量測。下表為 `b887450` 的遠端驗證結果。

| 項目 | Core | Plus |
| --- | --- | --- |
| Debug、AndroidTest、未簽署 Release 建置 | 通過 | 通過 |
| Debug 單元測試 | 436 通過，無略過 | 531 通過，無略過 |
| Android 14 裝置流程 | 17 通過 | 17 通過 |

兩種 Core APK 與合併 Manifest 均未宣告 `INTERNET` 或 `ACCESS_NETWORK_STATE`，Debug 和 Release 執行期依賴報告未引入 SMB／NFS 用戶端。核對本機與遠端 `app/src` 逐檔 SHA-256 清單的雜湊一致。

- [規則測試](../app/src/test/java/org/iurl/litegallery/SavedSearchTest.kt) 涵蓋中文與萬用字元、64 位元邊界、跨時區、閏日、23／25 小時的日期、損毀規則、同名競爭及過期操作。[Room 測試](../app/src/test/java/org/iurl/litegallery/MediaIndexV4Test.kt) 使用 [v9 樣本](../app/src/test/resources/room/media-index-v9-additions.sql)，在遷移中途拋錯，重試後核對索引、資料夾偏好、瀏覽位置、播放進度、收藏與未結案操作，替換索引後再重開檢查規則。
- [裝置流程](../app/src/androidTest/java/org/iurl/litegallery/SavedSearchFlowTest.kt) 在 Android 14 唯讀模擬器的 100,000 張 JPEG 測試庫執行。以 `IMG_00010*.jpg` 和類型、大小、副檔名條件，依檔名升冪與類型分組，逐一比對十筆路徑、順序、統計文字及從第二筆開啟的 Viewer。另測覆寫、另存、改名、確認刪除、資料夾搜尋、失效範圍、重新指定與未知版本。初次資料夾測試將分組標題算成媒體，修正測試後改為核對唯一媒體的完整路徑。
- 每版各跑 3 項已儲存搜尋、3 項既有搜尋、5 項多選、5 項收藏與 1 項相簿分組回歸。完成後 MediaStore 仍有十萬張照片。這些案例檢查操作與資料正確性，沒有用測試執行時間推算首批延遲。
- 部分授權案例在只授予 `READ_MEDIA_VISUAL_USER_SELECTED` 的程序內建立測試規則，確認預覽隱藏路徑、不能執行或改指定且原列保留。這個案例沒有模擬實體抽卡、系統挑選照片或跨程序變更同一筆規則。

### 重跑裝置測試

使用可丟棄的 API 34 模擬器，僅有 `Pictures/LiteGalleryBench` 的十萬張既定測試照片、空白的規則表。每次安裝同一版本及同一 flavor 的 Debug 和 AndroidTest APK。授予圖片和影片讀取權限，依序執行下列案例，最後才改為部分授權。只在這個專用模擬器執行權限切換。每次都應看到 `OK (1 test)`。

```sh
pkg=org.iurl.litegallery
runner="$pkg.test/androidx.test.runner.AndroidJUnitRunner"
adb shell pm grant "$pkg" android.permission.READ_MEDIA_IMAGES
adb shell pm grant "$pkg" android.permission.READ_MEDIA_VIDEO
for case_name in saveReopenViewEditAndDelete folderScopeAndUnavailableRules; do
    adb shell am instrument -w -e savedSearch 100000 \
        -e class "$pkg.SavedSearchFlowTest#$case_name" "$runner"
done
adb shell pm revoke "$pkg" android.permission.READ_MEDIA_IMAGES
adb shell pm revoke "$pkg" android.permission.READ_MEDIA_VIDEO
adb shell pm grant "$pkg" android.permission.READ_MEDIA_VISUAL_USER_SELECTED
adb shell am instrument -w -e savedLimited 100000 \
    -e class "$pkg.SavedSearchFlowTest#limitedAccessHidesFolderAndKeepsRule" "$runner"
adb shell pm grant "$pkg" android.permission.READ_MEDIA_IMAGES
adb shell pm grant "$pkg" android.permission.READ_MEDIA_VIDEO
```

## 未結項目與回退

- 這批功能測試與編譯共用主機。冷啟動、首次索引、捲動 P95、十萬筆常見搜尋首批 200 ms、0／10／100 筆規則的閒置與開啟成本，仍按[版本矩陣](plans/performance-validation-backlog.md)驗收。實體抽卡、同名資料夾重建、多儲存區與十萬筆 v9 原地升級另驗。
- 手動相簿已在 05D 增加成員表。停用捷徑時保留 Room v11、遷移、規則列及成員，仍可執行已儲存搜尋。**不要將舊 APK 覆蓋在新版資料庫上，也不要清空使用者資料。** 版本對照還原獨立的升級前映像。
