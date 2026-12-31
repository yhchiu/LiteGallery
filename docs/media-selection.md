# 本機媒體多選、分享與批次收藏

2026-12-31 · [04 實作計畫](plans/2026-12-28-04-selection-and-batch-actions.md) · [按提交驗收](plans/performance-validation-backlog.md) · [收藏身分與異動](favorite-changes.md)

## 怎麼操作

1. 在本機相簿、搜尋結果或我的最愛長按媒體，或從選單進入「選取項目」。等待完整結果期間仍可開圖，不能選取預覽頁。
2. 點媒體或右上角選取框切換。分組標題不計入。工具列顯示選取數／目前範圍總數及容量。大小未知時另列筆數，容量只包含已知部分。
3. 全選只涵蓋這次篩選結果。取消全選後仍可繼續點選。模式內暫停調整搜尋、分組、排序及下拉更新，仍可快速捲動。按返回或關閉離開。
4. 透過分享或更多選單執行動作。批次收藏先確認件數，再逐批更新進度。取消確認保留選取。執行中按返回或關閉可停止後續批次，已提交結果保留。在我的最愛頁可移出收藏，操作結束後再更新整頁。
5. 切到背景、離開頁面或旋轉重建會清除選取。App 不會在新清單上重播全選。若操作時偵測到授權或媒體版本改變，重新整理後再選取。

後續已支援[分批移至系統垃圾桶](media-trash.md)。批次永久刪除、複製、移動、重新命名及 NAS 多選仍未開放。原有單張操作仍可使用。

## 成本和界線

- [MediaSelection](../app/src/main/java/org/iurl/litegallery/MediaSelection.kt) 持有已排序媒體序列的參照。個別選取存選入序號，全選則存排除序號。全選和取消全選只換集合、模式和統計。單次點選依一筆大小加減。沿用原有統計走訪計算未知筆數，只有超出 Long 時才保留精確大數。大量離散點選的集合仍隨例外數成長。
- [GridSelectionController](../app/src/main/java/org/iurl/litegallery/GridSelectionController.kt) 只在首次進入建立工具列。重用每個項目的收藏按鈕及既有快速捲動邏輯，依媒體序號處理分組。全選只重畫可見項，離屏項重新顯示時再套用狀態。未使用時沒有新增掃描、資料表、索引、第三方依賴或排程。
- [分享](../app/src/main/java/org/iurl/litegallery/MediaShareRequestBuilder.kt) 暫定最多 100 項且完整系統選擇器序列化後 ≤ 128 KiB。兩個上限都涵蓋一次操作，超限須縮小選取。背景逐項比對 MediaStore ID、完整實體路徑、大小與修改時間。API 30 起另核對 Room 項目與建立世代。身分無法確認時整次停止。單項用 ACTION_SEND，多項用 ACTION_SEND_MULTIPLE。使用 ClipData 及暫時讀權。開啟系統分享面板無法證明接收端已收到。Viewer 保留原本單張 URI 取得方式。
- [批次收藏](../app/src/main/java/org/iurl/litegallery/BatchActionRunner.kt) 沿用 Room v9 和單張收藏限制，支援 API 30 起可驗證的單一主要儲存區。部分選取授權和多儲存區不開放收藏。每批最多 100 筆，背景查索引，依影像、影片各查至多一次實際媒體列，核對發佈版本和來源。交易內再次檢查索引同步狀態與收藏版本，僅對確定需要更動的項目寫入。無法驗證、待處理或已在垃圾桶的收藏會略過。來源失效、交易失敗時停止。顯示變更、原已符合、略過及未處理筆數。重試應重新選取並指定同一目標。
- 批次收藏只有選取數和上限的事前確認。逐批執行才知道哪些項目可處理。避免為了預覽筆數額外遍歷全選結果。取消可等已進入的短交易完成。程序中斷不會自動續作，目前沒有逐項錯誤清單。

## 驗證紀錄

測試程式碼為 `4541429`。本機只編輯、檢查和提交，遠端 Linux VM 以 JDK 17、Gradle Wrapper、離線快取及最多 3 個 worker 建置。本機與遠端的 `app/src` 逐檔 SHA-256 清單雜湊相符。Core、Plus 均建置 Debug、Debug AndroidTest 及未簽署 Release。兩版 Core 都查過合併 manifest、APK 權限和 Gradle 執行期依賴，沒有 INTERNET、ACCESS_NETWORK_STATE、SMBJ 或 NFS client。英文、繁中、簡中新增 16 個字串，格式參數一致。

| 版本 | Debug 單元測試 | Android 14 模擬器 Debug 功能測試 | Debug APK SHA-256 |
| --- | --- | --- | --- |
| Core | 423 通過，無跳過 | 13 通過 | `cff673045897f32952cfc7a50433d6c5924202060f626217b98a5b69a3ecf153` |
| Plus | 518 通過，無跳過 | 13 通過 | `88287a28a2adfae5f42fe89c2fc02e0b4f8d28f5f0a77f383d708f3e01ead509` |

兩個版本有共用測試。裝置使用可拋棄的唯讀 AVD、完整媒體權限和十萬張合成 JPEG。測試可寫入當次模擬器的暫存層。檢查 720 × 1280 預設字級時，十萬筆全選數量及容量可完整顯示。此處只驗功能，未進行正式效能比較。

| 檢查 | 已驗證行為 |
| --- | --- |
| MediaSelectionTest | 小集合窮舉、固定種子亂數、容量溢位與未知大小、快照不相容。十萬筆清單重複全選、檢查上限與取消共 100 次，讀取元素 0 次，排除一筆只讀取該筆 |
| FavoriteRepositoryTest | 在 205 筆中排除一筆，第一批完成後取消。重試略過已加入 100 筆，新增 104 筆。撤權、待處理、身分無法核對和 SQL 交易中斷均有測試 |
| MediaShareRequestTest、MediaRefResolverTest | 單項與多項、影片與混合 MIME、唯讀權限、重複與偽造來源、超量、過長 URI、缺少媒體資訊 |
| MediaSelectionFlowTest | 十萬筆日期分組、全選後排除和快捲往返、篩選後列表、旋轉、回 Viewer、未完整載入、索引版本改變、離屏預取列無殘留勾選。三選二的分享請求只包含預期兩筆且 URI 可讀，錯誤 ID 被拒絕，未啟動接收端 |
| FavoriteFlowTest | 詳細列表選取不改收藏。取消確認後仍有 205 筆，再確認移出 204 筆，原先排除的 1 筆仍在。搜尋加入收藏後星標更新。回歸單項復原、捲動及快速拖曳 |
| SearchPerformanceTest、P0RegressionTest | 首批提早開圖、快捲開圖和返回、切換分組後順序與舊資料釋放。只確認功能 |

### 重跑裝置檢查

僅在可拋棄的模擬器，已安裝同一提交與 flavor 的 Debug、AndroidTest APK，授予完整圖片與影片讀權，有且僅有 LiteGalleryBench 的十萬張合成 JPEG，起始收藏為空。收藏測試會在該 App 的資料庫新增、刪除測試收藏。每個方法分開執行，確認 instrumentation 回報實際執行 1 個測試且成功。

```sh
pkg=org.iurl.litegallery
runner="$pkg.test/androidx.test.runner.AndroidJUnitRunner"
run_case() {
    adb shell am instrument -w -e "$1" 100000 -e class "$pkg.$2#$3" "$runner"
}
for method in newIndexInvalidatesBothSelectionAndOldAlbum preparesVerifiedShareWithoutLaunchingARecipient \
    groupedAllExceptAndBack filteredListMenuAndRecreation provisionalResultCannotBeSelected; do
    run_case selectionFlow MediaSelectionFlowTest "$method"
done
for method in batchRemoveKeepsExceptionAndRefreshesCollection batchAddFromSearchRefreshesVisibleStar \
    selectionInFavoritesDoesNotChangeMembership badgesFollowRowsAcrossAlbumSearchAndUndo \
    fastDragOnlyMarksTheSettledSearchWindow; do
    run_case favoriteFlow FavoriteFlowTest "$method"
done
run_case searchImages SearchPerformanceTest openFromGridBeforeSecondPage
run_case searchImages SearchPerformanceTest fastScrollOpensTheCorrectResultAndReturnsToItsRow
run_case p0Images P0RegressionTest switchingGroupingDropsInactiveRowsAndPreservesOrder
```

### 待驗與回退

- [ ] 真機 TalkBack、大字體、窄螢幕與混合影片。檢查實際接收端讀取、無接收端、分享面板取消和單張 Viewer 分享。
- [ ] 補多儲存區、撤權、執行中切背景、批次進行時取消與低空間的裝置驗證。現有取消和回滾證據主要來自資料層。
- [ ] 按[提交對照](plans/performance-validation-backlog.md)驗收未啟用成本、全選畫面時間、配置、記憶體及批次上限。現有證據不能判定冷啟動、索引、捲動和搜尋門檻已通過。
- 若有資料安全問題，先關閉相應批次入口。選取模式本身回歸時可在兩個 Activity 停止接入 `enableSelection`，保留原始分享、收藏及已提交資料。無 schema 降版需求。
