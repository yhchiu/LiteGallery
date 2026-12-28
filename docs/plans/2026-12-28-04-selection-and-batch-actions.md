# 04 · P1　多選與批次操作

2026-12-28 ・ [Roadmap 與共用驗收](2026-12-28-roadmap.md) ・ 依賴 [01 授權與身分](2026-12-28-01-stability-and-security.md)、[03 收藏與檔案變更](2026-12-28-03-favorites.md) ・ 後續 [05 智慧與虛擬相簿](2026-12-28-05-smart-and-virtual-albums.md)

**首版支援本機相簿、搜尋結果及我的最愛。全選範圍是使用者確認時、已完整載入的篩選結果。** 首版做分享、加入／移出最愛及移至垃圾桶。排除永久刪除、NAS、跨頁長期保留選取，以及直接對尚未載入的結果執行操作。複製、移動與批次改名另交付。

## 現況與選案

- [MediaAdapter](../../app/src/main/java/org/iurl/litegallery/MediaAdapter.kt) 已有長按、選取判斷和局部更新，但 `notifySelectionChanged` 會使用延遲建立的全列表路徑索引。[GroupedMediaAdapter](../../app/src/main/java/org/iurl/litegallery/GroupedMediaAdapter.kt) 點擊會轉成實際 `mediaIndex`，仍缺等效多選。標題、快速捲動位置和媒體序號不能混用。
- [TrashBinActivity](../../app/src/main/java/org/iurl/litegallery/TrashBinActivity.kt) 全選收集所有路徑，執行時再篩選出清單。沿用簡單，卻讓全選成本隨媒體總數增加。[FolderDisplayBuilder](../../app/src/main/java/org/iurl/litegallery/FolderDisplayBuilder.kt) 已有篩選後的媒體序列及數量、容量和影片統計，可避免重算。
- 直接對 SQL 條件批次寫入適合單庫操作，但無法涵蓋顯示層過濾、系統授權、外部檔案和中途變動。**推薦既有畫面快照加選取狀態**。代價是資料重排或失效時要處理選取範圍，超大集合仍需時間逐批執行。

## 互動與狀態

1. 長按一項進入選取模式並選中。提供選單及 TalkBack 等效操作。點擊切換，選取框不遮蔽影片資訊。顯示選取數量、已知容量及未知項數。零選取停用動作，取消全選留在模式，返回先退出。離開來源清除選取。
2. 預覽或分批載入中仍可單張開圖，選取入口提示「完整載入後可選取」。只有完成授權核對、排序、分組及統計的同一版本才可進入。錯誤或部分載入不得顯示「全選所有結果」。
3. 工具列提供全選、取消全選、分享、收藏選單、移至垃圾桶。顯示「已選取目前搜尋結果中的 N 項」。不得跨入未命中、無權限、分組標題或隨後新增的項目。
4. 模式內鎖定會改變成員或順序的操作，換條件前提示清空。僅欄數或外觀改變可保留。組態重建只在原快照仍存活時接回。程序死亡不重建先前全選。撤權、抽卡或來源異動立即停止並提示重選。

### 建議模型

快照識別含來源、查詢、存取範圍世代、已發布索引／集合版本、排序分組和畫面序列版本。持有既有不可變的 `sortedMediaItems` 參照，不能拷貝整份清單。若來源會就地修改，先改為操作期間延遲套用或使快照失效。序號只在該快照內有效，執行時解析實際 `MediaRef`。

| 模式 | 成員判定 | 計數與容量 |
| --- | --- | --- |
| 個別選取 | `mediaIndex` 在選入集合中 | 增減該項的 1、已知 bytes 或未知項數 |
| 全選 | `mediaIndex` 不在排除集合中 | 以完整統計扣除例外，單次切換只更新差額 |
| 全選／取消全選指令 | 換模式並換成空集合，放棄原集合參照 | 直接使用總數或零，禁止逐列建立鍵、URI 或選取物件 |

- 稀疏狀態只存變動序號。大量離散點選可比較 `BitSet` 與稀疏集合，按量測決定切換，避免大量裝箱。全選本身為常數時間。重繪只處理可見列，離屏項重綁時依現況判斷。
- 在原本 `buildStats` 一次走訪中增加未知項數，沿用搜尋的 `size > 0` 規則。容量用 Long 累加並防溢位。例「已選 12 項，至少 1.3 GB，2 項大小未知」。不為了顯示總容量讀取檔案或解碼。
- 動作開始後凍結狀態。個別選取只走選入序號，全選在背景走原序列跳過例外。操作造成的已知變更以事件對照並延後更新畫面，外部未預期變更則停在下一個安全點，禁止對新集合重算全選。

## 執行、授權與失敗處理

單一工作按上限取小批，起始實驗值每批 100 項，依動作和 URI 大小調低。逐批重驗存取、身分、檔案狀態與動作能力。先展示範圍、可執行數、略過原因和預期系統確認次數。若需要預檢，僅累計摘要，執行前再核對。授權畫面和檔案 IO 均在資料庫交易外。進度標示已確認、失敗、略過、待核對及未開始數。

| 動作 | 執行方式 | 限制與中止 |
| --- | --- | --- |
| 分享 | 抽用 [Viewer](../../app/src/main/java/org/iurl/litegallery/MediaViewerActivity.kt) 的 `shareCurrent` 與 `buildSecureUriForItem`。單項沿用原流程，多項用 [ACTION_SEND_MULTIPLE](https://developer.android.com/develop/ui/compose/sharing/send)，依內容選 MIME、帶 ClipData 和[臨時讀權](https://developer.android.com/training/secure-file-sharing/share-file)。現有 [file_paths.xml](../../app/src/main/res/xml/file_paths.xml) 涵蓋整個外部儲存、應用檔案及快取根目錄，分享前要驗證每個 URI 屬於已選且有權讀取的媒體，不能接受任意傳入路徑 | 以件數與序列化後大小雙限，按最長 URI、[Binder 限制](https://developer.android.com/reference/android/os/TransactionTooLargeException)及接收端實測保留餘裕。過大時請縮小或逐批明確選擇分享，不靜默截斷或自動連發。開啟分享面板不能算送達 |
| 收藏 | 使用 03 DAO 明確指定「加入」或「移出」，已符合者略過。每批短交易，成功後局部更新。從收藏頁移出時等操作結束才重排 | 禁用逐筆 toggle，重試不反轉已成功項。取消保留已提交批次 |
| 移至垃圾桶 | 先確認數量、不可處理項及還原方式。依來源分為系統 MediaStore 與有權限的本機可還原操作。沿用 `performDelete` 中可還原分支及 `deleteUserActionLauncher`，每次只等一個系統回傳，逐批核實後交給 03 | [createTrashRequest](https://developer.android.com/reference/android/provider/MediaStore) 適用 API 30 起。[目前 targetSdk 為 36](../../app/build.gradle)，Android 16 上每次至多 2,000 個 URI，實際依較小安全批次。大量提示需先讓使用者縮小範圍或確認繼續。拒絕即停止，無還原能力者略過，禁止改為永久刪除 |

**首版無新增 Room 表或索引。** 操作 ID、目前批次及須核對的檔案結果沿用 03。避免把海量路徑塞進 `Bundle`、Intent 或 `applyViewerResultDeltas`。小批用精簡差異，大批結束僅失效受影響來源、合併一次重載，恢復到最近仍存在的錨點。取消只停止未發出的操作。程序中斷後先核對在途批次，不自動重送確認。失敗詳情分頁或限量並保留總數，只有能確認原目標的失敗項可重試，其他請重新選取。

## 實作清單與測試

- [ ] **A　選取核心**。新增 `MediaSelection.kt`、`SelectionScope.kt`、`MediaSelectionTest.kt`。用小清單窮舉與亂數比對參考集合，覆蓋重複切換、全選例外、未知大小、全排除及超過 4 GiB。以十萬項驗證全選不遍歷清單。
- [ ] **B　共用 UI**。修改 `FolderDisplayBuilder.kt`、兩個 Adapter、`FolderViewActivity.kt`、`GlobalSearchResultsActivity.kt` 及三種 item 版面。沿用 03 的 presenter，新增 `GridSelectionController.kt`、`GridFastScrollController.kt` 及操作選單。測有無分組、快捲、旋轉、篩選、返回、快照到期和讀屏。檢查選取更新不啟動縮圖重載或全量路徑索引。
- [ ] **C　分享與收藏**。從 `MediaViewerActivity.kt` 抽 `MediaShareRequestBuilder.kt`，新增 `BatchActionRunner.kt`。測混合媒體、URI 過長、無接收端、取消、重複加入和收藏頁移出全選。單張 Viewer 流程不得退步。
- [ ] **D　垃圾桶最後接入**。抽 `MediaTrashExecutor.kt`，串接 `TrashBinStore.kt`、03 變更流程及授權。新增 `BatchActionsTest.kt`。在可拋棄資料測額外插入、改名、撤權、部分成功、第二批拒絕、程序中斷及還原。核對每項身分與磁碟，誤刪和重複動作均為 0。
- [ ] **E　容量與回退**。對 1k 至 100k 記錄全選至首個正確畫面時間、主執行緒分配、PSS、GC、每批耗時與峰值 URI 數。固定可見列時全選不新增隨 N 線性成長的物件，未用功能符合[共用門檻](2026-12-28-roadmap.md)。異常可分別停用批次動作或整個模式，保留單張入口和已成功紀錄。

## 後續交付　複製、移動與重新命名

- [ ] 先做複製。選擇有寫權的目的地，估算所需空間、列出衝突，預設略過，可選保留兩份。暫存後核對完整性再發布，取消只清自己的未完成輸出。
- [ ] 再做移動。能同區改名就使用已驗證流程。跨區先複製驗證再請求刪除原檔。若後者失敗，明示兩份都保留，重試只處理未完成步驟。
- [ ] 最後做改名。預覽範本、序號和副檔名，檢查非法字元、重名、大小寫及循環互換。無安全暫名與復原路徑時拒絕衝突。每一項成功都通知 03。
- [ ] 補檔案與 bytes 進度、取消點、按原因重試及故障注入。若需跨程序續作，另案設計有限的作業紀錄及遷移，驗證空間、清理與版本升級。未能重建原選取時只核對在途結果，禁止重跑整次全選。
