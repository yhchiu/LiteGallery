# P1 02B　自訂封面的身分驗證

2026-12-30 ・ [日常操作計畫](plans/2026-12-28-02-everyday-browsing.md) ・ [首頁與捲動效能待驗項目](order-performance-check.md)

**目前只提供資料層與測試。** 首頁、相簿、Viewer、搜尋及縮圖載入都沒有呼叫新介面。畫面仍顯示原本的自動封面，尚無選取／重設入口。這樣可以獨立核對資料一致性，保留原本的首屏效能對照。

## 封面跟隨哪一張照片

- 保留 Room v5 的 `folder_preferences.folderKey` 與 `coverRef`。資料夾使用現有完整路徑或具體儲存區的虛擬鍵，區分大小寫。自動封面仍由 `folder_index` 管理。本次沒有遷移、新增索引、依賴、權限或常駐快取。
- [FolderCoverRef](../app/src/main/java/org/iurl/litegallery/FolderCoverRef.kt) 將圖片參照編成 `image-v1|volume|id|generationAdded|version`。拒絕彙總儲存區、非正數 ID、無建立世代、無法判讀的版本或舊格式。欄位不存圖片路徑、檔名或可直接開啟的 URI。
- 只支援能同時驗證這些欄位的 Android 11 以上本機圖片。[Android 的 GENERATION_ADDED 說明](https://developer.android.com/reference/android/provider/MediaStore.MediaColumns#GENERATION_ADDED)要求先核對 MediaStore 版本。舊系統、來源重建或廠商缺欄時放棄覆寫，避免同路徑或重用 ID 的圖片繼承原設定。App 的最低支援版本不變。
- 此設計辨識同一筆 MediaStore 媒體。若原地編輯甚至覆寫內容仍保留相同身分，來源和已發布索引同步後會繼續指向該筆。沒有讀檔算雜湊。若要追蹤不可變的檔案內容，需要另議成本與語意。

## 按需存取

[FolderCoverStore](../app/src/main/java/org/iurl/litegallery/FolderCoverStore.kt) 在 IO 執行，重用 [MediaIndexRepository](../app/src/main/java/org/iurl/litegallery/MediaIndexRepository.kt) 的來源檢查點及 [MediaRefResolver](../app/src/main/java/org/iurl/litegallery/MediaRefResolver.kt) 的路徑與資料夾規則。

1. `select(folder, image)` 接受可見本機資料夾和使用者點選的既有媒體資料。排除索引預覽、已隱藏、影片、NAS、待發布及垃圾桶項目。向當下權限可查的 MediaStore 圖片集合核對，要求原資料夾、ID、路徑、名稱、大小、修改時間和圖片類型相符，並比對 Room 已發布列與建立世代。沒有 DATA 時只接受具體儲存區的內容 URI 與相符的虛擬資料夾。
2. `resolve(folders)` 只接受呼叫端目前可顯示的資料夾，回傳通過驗證的「資料夾鍵 → 目前路徑或內容 URI」。無結果時，仍可讀的資料夾沿用當前授權下的自動封面。已失去授權的資料夾仍須由來源頁移除。偏好不能用來列出資料夾或直接開圖。
3. `reset(folder)` 可移除已失效或無法解析的參照。選取和重設透過 [FolderPreferenceDao](../app/src/main/java/org/iurl/litegallery/FolderPreferenceDao.kt) 在交易內重讀，僅在舊值相符時改封面，保留釘選、順位及隱藏。全部欄位恢復預設才刪除偏好列。

批次查詢前後比對權限範圍、儲存區版本、世代及 App 索引發布序號。Room 交易內核對已發布狀態、媒體及最新偏好。MediaStore 查詢留在交易外，避免邊等系統回應邊占用 Room 寫入交易。部分授權即使權限旗標或張數不變，也要重查實際可見的 ID。來源異常或資料不符會放棄自訂封面。Room 錯誤及協程取消仍向上傳遞，介面應區分儲存失敗與使用者離開。

| 事件 | 驗證結果 |
| --- | --- |
| 同資料夾改名 | 索引未更新前停用，重驗同身分後回傳新路徑 |
| 移出、刪除、隱藏、撤權、離線 | 略過原設定，移入目標資料夾也不套用它。保留偏好供日後重驗 |
| 移回、還原、重掛、重新授權 | 同一身分、原資料夾且索引一致才恢復。若還原時另建媒體列，需重新指定 |
| 同路徑換檔後身分改變、儲存區或版本改變、查到重複 ID | 拒絕套用。相同批次內其他明確的 ID 仍可使用 |
| 索引暫存、中斷或重建 | 只看已發布資料。待發布列不能授權，也不會刪除偏好 |
| 查詢期間改封面或隱藏 | 在交易內重讀偏好，跳過已失效的選取。寫入失敗由交易回滾 |

## 效能邊界

- 未接入 UI，沒有新增啟動工作、背景掃描、縮圖解碼或逐格查詢。未來接入時，未啟用者必須連偏好讀取也略過，不能直接在首頁每次刷新或列表綁定時呼叫。
- 主動解析時，以 500 個資料夾鍵為一批讀偏好。沒有可用參照就結束，不查 MediaStore。其餘只查去重後的候選 ID，每批最多 500 個，額外取得的具體儲存區版本在該次呼叫中重用。取得當下可見的候選後，才依既有路徑索引查媒體並回讀偏好。成本還包括前後檢查點對已掛載儲存區的查詢。
- 501 筆有效設定的測試觀察到圖片查詢兩次，分別綁定 500 和 1 個 ID。模擬來源另有兩次檢查點與一次具體版本讀取。這是呼叫次數測試。裝置測試的完整建庫由測試主動要求，用於準備或更新索引，封面介面本身不會要求建庫。

## 這次的驗證

測試版本為 `8ffba46`，遠端 Linux VM 成功編譯 Core／Plus Debug、Debug Android 測試 APK 及 Release。Core 342、Plus 430 項單元測試均通過，無略過。兩版各含 14 項封面測試。[參照格式](../app/src/test/java/org/iurl/litegallery/FolderCoverRefTest.kt)與 [Room 測試](../app/src/test/java/org/iurl/litegallery/FolderCoverStoreTest.kt)涵蓋兩個儲存區的同名資料夾、無 DATA、錯誤或重複參照、隱藏與重設競態、SQLite 寫入中止、索引重建及分批查詢。Core Debug 和 Release 的 APK 均未要求網路及網路狀態權限。兩版 Release 的 R8 移除清單（`usage.txt`）都列有 `FolderCoverRef`、`FolderCoverSource`、`MediaStoreCoverSource`、`FolderCoverStore` 及未呼叫的 `changeCover`。

Android 14 x86_64 隔離模擬器，主儲存區有 10 萬張合成照片。各項使用獨立 Room 資料庫。下列 11 次 instrumentation 均實際執行並通過。測試結束後查核 MediaStore 已回到 10 萬張。

| 版本與次數 | 測試步驟 | 觀察 |
| --- | --- | --- |
| Core、Plus 各一次 | [生命週期](../app/src/androidTest/java/org/iurl/litegallery/FolderCoverDeviceTest.kt)新建兩張圖片，選取、重開 Room、改名、移出及移回、使用系統垃圾桶、還原、刪除並同路徑重建、重新指定及重設 | 改名後只接受已同步的新路徑。移出與丟棄時失效，原身分恢復時生效。替代圖片未繼承封面 |
| Plus 六次 | [跨程序授權](../app/src/androidTest/java/org/iurl/litegallery/FolderCoverAccessTest.kt)從完整授權依序切成部分零張、無權限、僅影片、僅照片、完整授權 | 切換後未同步前都不讀出舊封面。只有允許圖片且索引已同步時才恢復。完全撤權時直接拒絕，沒有為此要求重建 |
| Plus 三次 | 同資料夾中額外建立兩張由外部工具寫入的圖片。透過系統選擇器，依序只授權 A、只授權 B、只授權 A | 三次均為 LIMITED，各能看到一張。選 B 時，重建前後均無 A 封面。換回 A 後須等索引同步，才恢復原封面。三次共用一筆不變的設定 |

**重現方式**　限隔離測試裝置，請先安裝同一版本的 Debug 與 Android 測試 APK。指定 `-e class org.iurl.litegallery.FolderCoverDeviceTest -e coverCase lifecycle` 並完整授予相片與影片讀權。此測試僅修改它自己建立的媒體。授權測試使用外部建立的 `Pictures/LiteGalleryBench`，每組產生一個新的 UUID，同組共用。使用下列命令分次執行，每次先調整系統授權。

```sh
adb shell am instrument -w \
  -e class org.iurl.litegallery.FolderCoverAccessTest \
  -e coverRun "$run" -e coverAccess "$mode" \
  org.iurl.litegallery.test/androidx.test.runner.AndroidJUnitRunner
```

- 完整組將 `mode` 依序設為 `seed`、`LIMITED`、`NONE`、`VIDEOS`、`IMAGES`、`restore`。同組保留應用程式資料，第一、末次為完整照片及影片讀權。關閉所有檔案存取權。
- 單張組依序使用 `pickA`、`pickB`、`returnA`。這部 Android 14 再要求選取會追加，因此每次先撤銷媒體讀權和選取權，清除這些權限的使用者決定旗標，再經系統對話框只選一張。每一步分開啟動測試，保留同一份偏好及上一步的 Room 索引。這組驗證跨程序重查，同一程序的畫面切換仍須在接入 UI 後另測。
- 測試沒有預設啟用。檢查 runner 有執行記號 `:.` 和 `OK (1 test)`，避免把略過算成通過。

## 接入首頁之前

1. 保留[自訂順序版的效能待驗項目](order-performance-check.md)。固定短滑每輪重裝仍超過 5%，首屏綁定後等待繪製的疑點仍在。本輪僅驗證資料層，未重跑冷啟動、首次建庫、捲動或搜尋效能，不能據此判定達標。
2. 在硬體加速實機完成固定短滑與首張實際顯示幀對照後，再加入選取及恢復自動的入口。沿用縮圖管線並核對快取識別，畫面返回、權限變更、偏好更新或重新綁定時取消舊請求，丟棄晚到的結果。資料層檢查與實際開圖之間仍可能撤權或刪檔，失敗時要清掉舊圖。
3. 另驗 App 自有垃圾桶、實體卡拔插、舊版系統、寫入時殺程序、磁碟滿、非空部分授權的畫面及大量自訂資料夾。若未啟用時新增讀取、首屏變慢或發生錯圖，先停用覆寫與選取入口，保留偏好供修正後重驗。
