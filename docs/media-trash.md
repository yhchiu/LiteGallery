# 批次移至系統垃圾桶

2026-12-31 · [04 多選與批次操作](plans/2026-12-28-04-selection-and-batch-actions.md) · [選取範圍](media-selection.md) · [收藏與檔案異動](favorite-changes.md) · [按提交驗收](plans/performance-validation-backlog.md)

## 使用方式

1. 在本機相簿、搜尋結果或我的最愛選取媒體。可先全選目前的篩選結果，再點掉例外。在更多選單選「移至垃圾桶」。
2. App 在背景核對本次選取。任一項身分不明就停止。確認畫面顯示總項數、最多會出現幾次 Android 提示和還原方式。這時取消不會移動檔案。
3. 系統每次接收至多 100 項。拒絕時不再送出後續批次。已移入的項目仍留在垃圾桶，可在到期前從「垃圾桶」還原。若想分段確認大型選取，先縮小篩選範圍。
4. 結果分為已在垃圾桶、未移入、待核對、未開始。若有待核對項目，先檢查權限並重新整理垃圾桶和相簿，避免依舊清單重做。收藏仍缺少時，在恢復權限並重啟 App 後開啟「我的最愛」以核對舊程序的日誌。

只開放 Android 11 起能驗證的單一主要儲存區。Android 限定部分相片的授權、多儲存區、NAS、無法對應既有索引的檔案均不適用。只呼叫 `MediaStore.createTrashRequest(..., true)`。沒有批次永久刪除或自動改走 App 私有垃圾桶的路徑。Viewer 原有單張操作保持獨立。

## 操作與一致性

- [MediaTrashExecutor](../app/src/main/java/org/iurl/litegallery/MediaTrashExecutor.kt) 在使用者啟動動作時才建立。預檢依既有選取序號分批讀取 Room 以及 MediaStore。送出每一批前重驗權限、來源版本、索引與收藏修訂、路徑及檔案屬性。不可處理的項目不會被靜默排除。預檢要走過整份選取，成本隨選取數增加。沒有第二份完整清單，未使用時不新增掃描或排程。
- [MediaChangeCoordinator](../app/src/main/java/org/iurl/litegallery/MediaChangeCoordinator.kt) 在短交易中以同一個請求 ID 標記當批符合身分的收藏，沿用 Room v9 的 `pending_media_changes`。不替未收藏媒體新建收藏或日誌。沒有新增權限、資料表、索引或依賴。若在交給 Android 之前取消，回復這批標記。系統確認期間不占用資料庫交易或收藏寫入鎖。
- [GridTrashController](../app/src/main/java/org/iurl/litegallery/GridTrashController.kt) 一次等待一個請求。畫面停止或重建會取消未送出部分。[TrashBatch](../app/src/main/java/org/iurl/litegallery/TrashBatch.kt) 只存當批請求、來源與計數，每項以五個 Long 表示身分，最多 100 項。不保存路徑或整份全選，不重送。只在收到實際回傳後核對。重建前已接到回傳時，可再讀取結果。
- 核對包含垃圾桶的媒體列，以儲存區及版本、媒體類別、ID、建立世代、大小和修改時間確認原項目，再讀取 `IS_TRASHED`。無論 Android 是否回傳成功，收藏和未收藏都依實際可驗證結果計數。依請求和身分逐頁結案，保留原收藏時間。未能辨識的收藏保持待核對，後續沿用既有復原流程。日誌可恢復收藏狀態，無法跨程序重建未收藏項目的報表。
- 只有整批獲准且核對成功、還有下一批時，才檢查可見異動。最多採樣 12 次，間隔 150 ms，需連續兩個間隔世代不變。查詢從前次世代以來的變動，包含垃圾桶和待發佈項目，請求上限為批次大小加一。所有可見異動須恰好符合這批已移入的 ID 和建立世代。若仍在變動、出現其他項目或供應者無法證明，就停止後續批次。這個檢查無法偵測所有不再回傳資料列的外部刪除，也無法撤回已交給系統的請求。每批仍須重新核對原檔。
- 正常流程將畫面更新合併到整次操作結束。沿用索引同步及原篩選條件，嘗試回到附近仍存在的媒體。若 MediaStore 持續變動導致既有索引同步兩次都失敗，需要等媒體狀態穩定後重新整理。避免在背景無限重試。

## 驗證紀錄

以 `4541429` 為對照，`c1029ce` 是資料層中間版本，完整功能用 `dc4bb73` 建置。遠端 Linux VM 使用 Gradle Wrapper、離線快取及最多三個 worker。兩版均建置 Debug、Debug AndroidTest 和未簽署 Release。遠端與本機 `app/src` 的逐檔 SHA-256 清單雜湊一致。檢查 Core 兩個 APK、合併 manifest 與執行期依賴，沒有 INTERNET、ACCESS_NETWORK_STATE、SMBJ 或 NFS client。英文、繁中和簡中的四個新字串格式參數一致。

| 版本 | Debug 單元測試 | Debug APK SHA-256 |
| --- | --- | --- |
| Core | 426 通過，無跳過 | `8ce010e6d0a76940c321245dbf8c1840ef9834255fd273f69a4873424e5c5fdf` |
| Plus | 521 通過，無跳過 | `51126abf323a1fcf218c6c954f225866c3f3e3c544f6046da76b417b5cf02e15` |

[MediaChangeCoordinatorTest](../app/src/test/java/org/iurl/litegallery/MediaChangeCoordinatorTest.kt) 覆蓋跨頁核對、部分可辨識、過期回傳、準備交易失敗回滾、混合類別身分、狀態保存與繼續條件。兩版共用測試程式碼。

### 裝置案例

Core 和 Plus 各通過[十萬張照片的 13 項回歸](media-selection.md)及下表的 8 次裝置檢查。後者包括 5 個獨立案例以及同一個復原案例的 3 次分程序執行。回歸使用 `d4453f3`，垃圾桶案例在 Plus 使用 `dc4bb73`、Core 使用 `d4453f3`。兩個提交的正式程式碼與垃圾桶測試完全相同。通過的測試日誌未見致命例外、LiteGallery ANR 或 OOM。十萬張是瀏覽與搜尋的測試規模，跨批移入用 102 張獨立樣本。

[BatchTrashDeviceTest](../app/src/androidTest/java/org/iurl/litegallery/BatchTrashDeviceTest.kt) 使用 Android 14 可拋棄模擬器。以 UUID 新建獨立 JPEG 樣本。系統確認案例用 shell 建檔，由測試按下 Android 真正的確認或取消按鈕。另有一組 App 自有相片模擬遺失回傳。

| 情境 | 實際檢查 |
| --- | --- |
| 預檢後改名 | 送出前中止，沒有待處理日誌，檔案留在新名稱 |
| 搜尋與收藏 | 取消 App 確認、拒絕第一個系統請求，兩張原檔都在。從我的最愛排除一張，移入另一張，再走垃圾桶還原 |
| 兩次確認 | 相簿 102 張排除第一張。第一批 100 張獲准，第二批 1 張拒絕。兩張留在原處。核對媒體狀態、大小、原路徑及收藏，還原後與操作前一致 |
| 期間新增檔案 | 第一批提示時另插入一張。前 100 張移入後停止。最後一張、排除項及新檔都在 |
| 系統提示期間重建 | 在提示後方重建搜尋畫面，當批含一張已收藏和一張未收藏。確認後兩張都移入，還原後僅原收藏保有收藏紀錄 |
| 三程序復原 | 第一段登記三筆，僅移入一張自有相片後結束程序。第二段撤銷圖片權限，三筆日誌不變。第三段恢復授權後透過收藏頁資料來源核對，一張在垃圾桶、兩張在庫，原收藏時間不變。測試再還原自有相片。這組模擬部分成功，沒有在系統寫檔中途終止供應者 |

### 重跑時需留意

- Core 首輪在取消後再開收藏確認時，Espresso 在主畫面查找對話框按鈕而失敗。重用失敗後的映像時，單一相簿的前置檢查也未通過。改以乾淨映像重跑。`d4453f3` 只修改 FavoriteFlowTest，將確認與取消限定在對話框內，兩版 Debug App APK 雜湊不變。兩版各重複執行移出收藏案例一次，均通過。
- 同批 100 張的世代增量可能達 201，單張也曾是 3。以世代差等於檔案數作為判斷會誤擋下一批。改成等待短暫穩定並對照可見異動。另插入一張的案例曾量到增量 207，正確停止。
- 系統提示後方重建時，Activity 曾短暫進入 resumed。僅憑畫面恢復就結案會把仍在等待使用者的收藏誤標成在庫，已改由 Activity Result 回傳驅動。
- 模擬器剛掛載時曾因來源仍在掃描而預檢中止。Plus 的三程序測試也曾在剛恢復權限時連續觸發索引來源變更。核對檔案後等來源穩定，沿用原請求重跑最後一步成功。另用一組新資料重跑三段也成功。以下延遲只用於分開測試狀態，不能保證所有裝置在固定秒數內完成掃描。

### 後續 04D2a 回歸

[私有垃圾桶](private-trash.md)升版後驗證系統路徑。Plus 的第一輪跨批案例已觀察到 100 張移入、第二次拒絕、原處剩 2 張，但還原後的測試同步遇到兩次來源變更。測試版 `69e0bed` 在建立樣本及還原後，等至少 6.5 秒且最後 1.5 秒來源世代穩定才進行測試同步。若超過 30 秒、授權或版本改變會失敗。沒有變更 App 內部的等待時間或重試上限。修正後兩版各 8 次裝置檢查均通過。下方命令在舊測試版恢復授權後額外等待 12 秒，使用 `69e0bed` 時可省略這段等待。

## 在拋棄式模擬器重跑

只對**不含使用者資料**的 Android 14 SDK 模擬器執行。以唯讀基底啟動，不儲存快照。預先安裝同一提交、同一版別的 Debug 和 AndroidTest APK，授予圖片與影片讀權，勿啟用所有檔案存取。等開機媒體掃描完成，確認只有主要儲存區，垃圾桶、待核對日誌和收藏都是空的。先跑[十萬張相片的 13 項回歸](media-selection.md)，再做以下會新增和移動測試相片、暫時撤銷圖片權限的檢查。完成後捨棄整個暫存層。

```bash
set -euo pipefail
export ANDROID_SERIAL=emulator-5554
test "$(adb shell getprop ro.kernel.qemu)" = 1
test "$(adb shell getprop ro.build.version.sdk)" = 34
pkg=org.iurl.litegallery
runner="$pkg.test/androidx.test.runner.AndroidJUnitRunner"

run_trash_case() {
    local method=$1 report
    shift
    report=$(adb shell am instrument -w -e batchTrash true "$@" \
        -e class "$pkg.BatchTrashDeviceTest#$method" "$runner")
    printf '%s\n' "$report"
    grep -q '^OK (1 test)' <<<"$report"
}
for method in renameAfterPreflightStopsBeforeSystemRequest \
    cancelInSearchAndApproveFromFavorites firstBatchApprovedSecondDeniedAndRestore \
    unrelatedInsertStopsBeforeSecondBatch recreateDuringConsentSettlesFavoritesAndUntrackedFiles
do
    run_trash_case "$method"
done

token=$(cat /proc/sys/kernel/random/uuid)
grant_test_images() {
    adb shell pm grant "$pkg" android.permission.READ_MEDIA_IMAGES
}
trap grant_test_images EXIT
for step in seed denied recover
do
    adb shell am force-stop "$pkg"
    if [ "$step" = denied ]; then
        adb shell pm revoke "$pkg" android.permission.READ_MEDIA_IMAGES
    elif [ "$step" = recover ]; then
        grant_test_images
        sleep 12
    fi
    run_trash_case interruptedBatch -e batchRecovery "$token" -e step "$step"
done
trap - EXIT
```

## 待驗與回退

- [ ] 在真機、其他 API 版本及不同媒體供應者測混合圖片與影片、同名替換、低空間、部分授權、多儲存區及系統確認期間回收程序。若系統確認讓原畫面停止，後續批次需重新選取。
- [ ] 以乾淨的測試映像分組比較冷啟動、索引、捲動、搜尋、全選與預檢。分開記錄系統等待、讀回、重新載入及記憶體。這次功能測試沒有驗收效能門檻。
- [x] 另行驗證[私有垃圾桶單張本機檔案的復原](private-trash.md)。私有批次仍未啟用。
- 若發現資料安全問題，停用選單 `action_trash_selection` 和新請求，保留在途結果接收、收藏日誌與原有還原入口。無須降版 Room，不能自動重送或永久刪除。
