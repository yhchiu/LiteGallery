# App 私有垃圾桶的本機檔案安全

2026-12-31 · [04D2 計畫](plans/2026-12-28-04-selection-and-batch-actions.md) · [系統垃圾桶](media-trash.md) · [驗收版本表](plans/performance-validation-backlog.md)

## 支援範圍

Viewer 原有的單張本機檔案路徑在無系統垃圾桶操作時，可由 App 在同一目錄改成隱藏檔名。這裡的「私有」指 App 自行管理還原紀錄。檔案仍在原儲存區，未加密。移除 App 可能同時移除還原紀錄。

這版先解決改名後遺失還原資訊的問題。使用者選了「移至垃圾桶」時，若身分或儲存區無法確認，停止操作。Android 拒絕系統請求時不會轉入此流程。資料夾與搜尋結果中的批次操作維持 04D1 的系統路徑。可收藏的本機 MediaStore 檔案沿用原有收藏日誌。無 MediaStore 身分的項目不以路徑猜測收藏。

文件供應者在改名時可能回傳新 URI。這種單張文件操作仍走原有提供者流程，沒有本機路徑的中斷保證，未納入私有批次。NAS 也不適用。

## 失敗時的行為

[LocalTrash](../app/src/main/java/org/iurl/litegallery/LocalTrash.kt) 只接受支援的圖片或影片格式，且來源必須是一般檔案。核對名稱、大小和修改時間，排除符號連結。檔案識別值來自裝置編號、inode、大小及修改時間，API 27 起納入奈秒。它可以檢出常見替換，不能證明檔案內容相同。沒有讀取整個檔案或計算全檔雜湊。

| 時點 | 處理 |
| --- | --- |
| 寫入前 | 每次產生獨立的隱藏名稱，保留副檔名。先提交原名、原路徑、目標、時間、識別值與待核對狀態。寫入失敗或主鍵衝突就停止 |
| 移入或保留兩份還原 | 排他建立空白目的檔，驗證來源和剛建立的目的檔，再由同一目錄改名。失敗只嘗試清除能辨識的空白預留檔。沒有跨區複製 |
| 改名已成功，最後寫入失敗 | 保留已提交的待核對紀錄，Viewer 提示使用者開啟垃圾桶。原處可能已有新檔，不自動搬回或覆寫 |
| 下次開啟垃圾桶 | 原檔仍在、目的檔不存在時撤銷預留紀錄。目的檔符合原身分且原路徑不再指向該檔時，更新為可還原。其餘保留待核對。只讀取檔案狀態，不重送改名 |
| 檔案暫時無法讀取 | 保留紀錄並顯示提示。恢復權限或掛載後再開啟。若重新掛載導致檔案識別值改變，仍會保留紀錄等待人工處理 |
| 使用者明確選擇覆寫 | 只限單張還原。確認原目的檔從提示到執行期間仍為同一身分後直接改名，避免先刪目的檔再搬移失敗。批次還原遇同名仍採另一個檔名 |

排他建立可阻擋已存在的目的檔。最後一次身分核對和系統改名之間仍有短暫空隙，無法排除其他程序同時置換檔案。若程序在建立空白預留檔後、改名前死亡，可能保留空白檔與待核對紀錄。不能確認時不自動移除。這些限制和不同檔案系統的識別值穩定性仍需實機驗證。

## 資料庫、清理及回退

- [TrashBinDatabase](../app/src/main/java/org/iurl/litegallery/TrashBinDatabase.kt) 的 `trash_bin.db` 由 v2 升至 v3。原表增加可空的 `file_stamp` 與預設為 0 的 `pending`。v1 直接搬入原路徑、檔名和時間。SQLiteOpenHelper 以交易處理遷移，未知版本拒絕開啟。媒體 Room 維持 v9。沒有新增索引、權限、依賴或排程。
- 舊紀錄不足以授權日後自動刪除。舊檔與文件改用手動處理。舊本機檔案只在顯示時暫存身分，還原或刪除前複查。顯示時的觀察值不寫回資料庫。只有具有持久識別值、已結案且過期的檔案才參與自動清理，實際刪除前再核對一次。
- [TrashBinStore](../app/src/main/java/org/iurl/litegallery/TrashBinStore.kt) 沿用既有到期檢查。未使用時不建立垃圾桶資料庫。啟動時不復原待核對紀錄、不走訪媒體目錄。舊版已建庫的首次開啟會付出一次遷移成本。
- **勿把舊版 APK 直接覆蓋到有 v3 資料的裝置。** 舊版 v2 helper 的降版程式會刪表。比對版本請用各自乾淨的映像或同一份升版前快照。若需緊急回退，保留 v3 讀取及復原程式，停用新的私有移入入口。不可自動轉成永久刪除。

## 重跑

只使用可拋棄、空垃圾桶的 Android 14 SDK 模擬器。安裝同版別配對 Debug、AndroidTest APK。使用完整圖片及影片讀權、預設移至垃圾桶選項，勿啟用所有檔案存取。測試寫入 App 內部及外部快取目錄、注入測試用 SQLite 觸發器並寫入垃圾桶資料庫。完成後捨棄模擬器暫存層。切換 Core／Plus 時重新安裝相同簽署金鑰的兩個 APK。

```bash
set -euo pipefail
export ANDROID_SERIAL=emulator-5554
test "$(adb shell getprop ro.kernel.qemu)" = 1
test "$(adb shell getprop ro.build.version.sdk)" = 34
pkg=org.iurl.litegallery
runner="$pkg.test/androidx.test.runner.AndroidJUnitRunner"
run_private_case() {
    local method=$1 report
    shift
    report=$(adb shell am instrument -w -e privateTrash true "$@" \
        -e class "$pkg.LocalTrashDeviceTest#$method" "$runner")
    printf '%s\n' "$report"
    grep -q '^OK (1 test)' <<<"$report"
}
for method in rejectStaleOrUnsupportedFilesAndFailedInsert conflictsAndExpiry \
    emulatedStorage legacyActionsRequireTheSameDisplayedFile
do
    run_private_case "$method"
done
token=$(cat /proc/sys/kernel/random/uuid)
for step in seed recover
do
    adb shell am force-stop "$pkg"
    run_private_case interruptedMoves -e runId "$token" -e step "$step"
done
run_private_case viewerToTrashAndBack
```

## 驗證紀錄

以 `d4453f3` 為對照，程式版 `f2f542c`。遠端 Linux VM 執行 Gradle Wrapper，最多 3 個 worker。Core、Plus 均建置 Debug、配對 AndroidTest APK 和未簽署 Release。本機與遠端的 `app/src` 雜湊相符。Core 合併 manifest 和兩版 APK 未宣告 INTERNET 或 ACCESS_NETWORK_STATE，執行期依賴沒有 SMBJ 或 NFS client。英文、繁中、簡中 7 個異動字串格式參數相符。

| 版別 | Debug 單元測試 | 私有垃圾桶裝置檢查 | 本次 Debug APK SHA-256 |
| --- | --- | --- | --- |
| Core | 430 通過，無跳過 | 7 次通過 | `d2f57146780361f594fccf0cafb35fdb9819eafbec1af20d46c9b21a92fef17a` |
| Plus | 525 通過，無跳過 | 7 次通過 | `44ad7e2919435cbf3d18392ca1aa84f054c6a9c6044c2b066087c85c990e879f` |

- [TrashBinStoreTest](../app/src/test/java/org/iurl/litegallery/TrashBinStoreTest.kt) 共 10 項，包含 v1、v2 遷移、未知新版拒絕降版、重複主鍵、狀態核對及到期邊界。Robolectric 的模擬環境未能提供可用的檔案身分，即使讀到主機 inode 也未能正確判斷 Linux 的一般檔案模式。兩個既有到期測試起初因此失敗。單元測試現以主機暫存檔屬性及模式位元模擬這兩個 API。Android 裝置測試使用原生系統呼叫。
- [LocalTrashDeviceTest](../app/src/androidTest/java/org/iurl/litegallery/LocalTrashDeviceTest.kt) 以 Android 14 唯讀 AVD 的可拋棄暫存層執行。驗證內部與模擬外部快取目錄、原名及異名還原、已有同名檔、覆寫確認後目標再變更、符號連結、不支援的副檔名、舊紀錄遭替換與到期前後的實際檔案。模擬外部快取不代表實體 SD 卡。
- SQLite 觸發器分別中斷插入及最後更新。前者原檔不動，後者保留可恢復的待核對列。跨程序案例在同一份資料庫放入改名前與改名後兩筆待核對紀錄，用 force-stop 分開執行，並在原處建立另一個檔案。重新讀取後只發布已移入的一筆，原檔可異名還原，兩個在庫檔都未被覆寫。這是失敗注入，尚未驗證真實斷電及磁碟用盡。
- Viewer 測試確認顯示的檔案是測試 JPEG，垃圾桶選項已勾選且按鈕文字正確。暫時移開隱藏檔，確認畫面顯示未核對提示且紀錄仍在。放回後實際按還原，逐位元組比對原 JPEG。首輪因按鈕尚未配置尺寸而中止，改為等待可見且完成配置再按。

另以 `69e0bed` 配對測試 APK 重跑[系統垃圾桶的 8 次裝置檢查](media-trash.md)，Core 和 Plus 均通過。只有測試同步時機變更，兩個 Debug App APK 雜湊與上表相同。核對兩版各 15 次通過的測試日誌，未見 LiteGallery ANR、致命例外或記憶體耗盡。

正式效能門檻、實體儲存卡、重啟後裝置編號、舊 Android 版本、真實文件供應者與私有批次仍未驗收。
