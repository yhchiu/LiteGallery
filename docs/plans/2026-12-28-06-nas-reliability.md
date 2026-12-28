# 06 · P2　Plus NAS 瀏覽、播放與下載可靠性

2026-12-28 ・ [Roadmap 與共用驗收](2026-12-28-roadmap.md) ・ 排在 [05](2026-12-28-05-smart-and-virtual-albums.md) 後 ・ 實際依賴 [01 憑證安全](2026-12-28-01-stability-and-security.md) 與 [02 播放及連線身分](2026-12-28-02-everyday-browsing.md)

**先修復錯誤判斷、連線隔離和取消，再做重連、播放復原、手動下載與縮圖容量控制。** 若確認有誤改檔案或跨帳號取圖，提前列 P0。僅 Plus 啟用。無 NAS 自動遞迴掃描、常駐連線探測、遠端全文索引、自動同步、離線鏡像、上傳、背景下載服務或遠端影片縮圖預解碼。

## 目前資料流與問題

| 程式位置 | 現況與影響 |
| --- | --- |
| [NetworkBrowseActivity](../../app/src/plus/java/org/iurl/litegallery/NetworkBrowseActivity.kt)、[RemoteMediaScanner](../../app/src/plus/java/org/iurl/litegallery/RemoteMediaScanner.kt) | 瀏覽有 `isLoading` 和路徑判斷，目錄搜尋沿用當前清單並限制只讀快取。`listDirectory` 會傳出錯誤，`scanMediaInFolder` 捕捉後仍可回傳清單，可能讓失敗看似空目錄。串流入口先組完整媒體再轉骨架，對大目錄有峰值成本 |
| [SmbClient](../../app/src/plus/java/org/iurl/litegallery/SmbClient.kt)、[NfsFileClient](../../app/src/plus/java/org/iurl/litegallery/NfsFileClient.kt) | SMB 設 60 秒 timeout，依錯誤文字判斷斷線後重試，改名也經過 `executeWithRetry`，`disconnect(host)` 影響範圍大。NFS 的 `withFile` 對部分 IOException 重新掛載一次。再加 UI 或播放器重試可能倍增請求 |
| [RemoteDataSource](../../app/src/plus/java/org/iurl/litegallery/RemoteDataSource.kt) | 已支援 Media3 定位、隨機讀取與有界緩衝，單次讀取從 64 KiB 起，緩衝上限 512 KiB。重新開啟時要避免舊緩衝或前一影片的請求污染新位置 |
| [RemoteModelLoader](../../app/src/plus/java/org/iurl/litegallery/RemoteModelLoader.kt)、[MediaThumbnails](../../app/src/main/java/org/iurl/litegallery/MediaThumbnails.kt) | 遠端圖片以字串 URL 作載入鍵，fetcher 取消目前沒有動作。遠端縮圖用 Glide RESOURCE，本機用 AUTOMATIC。Viewer 另有路徑、時間及大小簽名，同一路徑仍可能跨帳號。現有共享磁碟快取沒有分配給 NAS 的獨立容量 |

## A　錯誤、重連與瀏覽

採用共用錯誤分類與**每次操作單一重試預算**。只靠手動重試容易理解，但短暫斷線就得重新找位置。每層自己重試容易拖長等待和重複寫入。建議協定層回傳可辨識原因，由操作協調器決定是否重試，保留手動按鈕。

| 結果 | 自動處理 | 使用者可見的操作 |
| --- | --- | --- |
| 暫時斷線、逾時、已失效的 session 或 mount | 僅可重入的列目錄、開檔、讀取可在前景重建相應連線。起始提案最多再試一次，短暫退避並可取消 | 保留同帳號的清單、位置及條件，標為「連線中斷」，重試或返回。不可把舊清單當最新結果 |
| 憑證失效、權限拒絕 | 停止，隱去已不可讀的內容，失效相關快取。禁止以空密碼或其他帳號重試 | 重新登入或檢查分享／export 權限。回到 01 的安全儲存流程 |
| 找不到、路徑越界、內容被替換 | 不自動換路徑或帳號，停止讀取 | 回上層或手動刷新。明確成功的空目錄才顯示空狀態 |
| 提前 EOF、零進度、檔案毀損、格式不支援 | 判斷長度、位置及解碼錯誤。可確認為暫時傳輸失敗才套用一次重試，其餘停止 | 分別提示傳輸未完成、檔案已變更或無法播放。不可無限重讀 |
| 使用者取消、頁面切換、未知錯誤 | 取消沿途傳遞。未知錯誤預設不重試，保留去識別化原因 | 取消不報錯，其他提供明確重試。無法確認結果的改名先核對兩端，禁止直接重送 |

- 由 02 的 `RemoteLocation` 帶入連線 ID、設定世代、協定、主機與埠、分享或 export 及相對路徑。驗證正規化後仍在允許範圍。SMB session／share、NFS mount 和影像快取均須隔離。路徑與帳號有歧義就要求重選。日誌不記秘密、帳號、完整 URL 或路徑。
- 依連線身分合併同時重連請求，避免同頁多張圖片一起登入。整合既有 SMB、NFS 及 Media3 重試，對每次操作限制總等待和實際請求數，量測握手、列目錄和讀取後再定各自上限。沒有活動請求時不重連、不定時 ping。
- 每次導覽配置請求序號，處理快速 A → B → A、返回與改帳號。舊請求須釋放資源且不可清掉新載入狀態。重試成功保留原路徑、捲動錨點及篩選。手動輸入目錄搜尋仍保持零額外網路。大目錄先移除中間完整物件清單，僅在協定可以按頁列舉且排序正確時再做真正分頁。

## B　播放復原

沿用現有共用播放器和 02 的工作階段控制器。記錄當前媒體、最近一次有效播放位置、最後一次拖曳目標、播放或暫停意圖及操作序號。只限這次播放，離開後不自動留 NAS 歷史。

1. 斷線後停止舊讀取，關閉控制代碼、釋放舊緩衝，提示「重新連線」與取消。不能關掉其他帳號的播放。
2. 確認仍是相同連線、檔案版本及目前影片。能驗證才依新的 DataSpec 位移和長度重新開啟。無法確認或檔案已替換時提示重新開啟，不能拼接不同版本。若交由播放器重建，從最後有效播放時間或最新拖曳位置定位。
3. 使用者暫停、切換影片、返回或新拖曳優先於重試。暫停時復原仍為暫停。分開量首幀、READY、播放時鐘前進及拖曳放開至恢復。不可只憑播放器狀態宣稱已順播。

## C　手動下載至本機

首版從 Plus 單個媒體選單下載。確認檔名、大小、目的地及撞名選擇，預設保留兩份或取消，禁止覆寫。只在前景提供進度、取消和重試，離開時提示停止。旋轉保留同一工作，不開兩條串流。

- API 29 起優先用 MediaStore 的圖片／影片集合與 [IS_PENDING](https://developer.android.com/reference/android/provider/MediaStore.MediaColumns#IS_PENDING)，完成前不發布。較早版本或自選位置走 [SAF 建立文件](https://developer.android.com/training/data-storage/shared/documents-files)，確認提供者能否取消清理，不能保證隱藏半成品時預先說明。
- 有界緩衝串流，檢查合法檔名、MIME、目的 URI、剩餘空間與來源版本。已知長度須核對實際 bytes，未知時顯示已收量，需可信的完成訊號。失敗、撤權、空間不足或取消只清理由本次建立的未完成檔。無法清理時顯示位置與補救方式。
- 完成後發布一次，更新受影響的本機來源，沿用現有索引同步及授權，不手動全庫重建。區分「下載成功」與「目前相簿可見」。首版失敗重新下載，暫不自動續傳。原 NAS 檔案不變更。
- 不新增 Room 表。Plus 私有資料僅暫存工作 ID、目的 URI、建立階段及清理狀態。下一次進入下載時核對中斷作業，只能清理可確認仍屬自己的半成品。發布成功後即使狀態尚未更新也不能誤刪。禁止儲存密碼或完整來源連線字串。

## D　縮圖快取容量

| 方案 | 取捨 |
| --- | --- |
| 調整共用 Glide 磁碟上限 | 改動較小，卻會影響本機相簿和 Viewer，不能稱為 NAS 專屬容量。只有採全 App 選項並實測本機回歸時才適用 |
| Plus 按需建立遠端縮圖專用目錄 | 可控制計量、淘汰與清理，代價是檔案一致性、編碼 IO 和維護。**建議先原型驗證此案**，只保存已縮小的資源，禁止再讓同一請求寫共用磁碟快取 |

在 Plus 網路設定提供「NAS 縮圖磁碟空間」、停用、已用空間與清除。先量現有用量與命中率再決定預設及可選值。沿用 Glide 解碼與記憶體快取。按需初始化私有目錄，使用不含密碼的連線世代、路徑、修改時間、大小、目標尺寸和轉換版本產生不透明鍵。無法安全區分來源時略過快取。失去權限或登出立即失效，不顯示舊縮圖。

容量只計專用目錄。序列化寫入及淘汰，先預留空間，超大單檔跳過，最久未用者先移除。寫暫檔後原子替換，縮小配額時在 IO 清理並顯示完成結果。明示不含記憶體、Viewer 原圖或已下載檔。舊 Glide 項目使用新鍵隔離並自然淘汰，不能宣稱已清掉所有歷史資料或偷偷清本機快取。新偏好帶版本，無舊值時不在啟動掃目錄。若無法證實配額有效或本機受影響，延後此入口。

## 開發清單、量測與回退

- [ ] **A**　新增 Plus `RemoteFailure.kt`、`RemoteRetryPolicy.kt`、`RemoteSessionCoordinator.kt`。修改 `RemoteFileClient.kt`、`SmbClient.kt`、`NfsFileClient.kt`、`RemoteMediaScanner.kt`、`NetworkBrowseActivity.kt`。用測試客戶端注入分類失敗，再測同主機不同帳號、巢狀 export、伺服器重啟、改名回覆遺失、空目錄及大量非媒體項目。
- [ ] **B**　修改 `RemoteDataSource.kt`、`NetworkMediaSource.kt`、`RemoteModelLoader.kt` 及 02 播放控制介面。測順序／交錯讀取、短讀、超界、重連、取消、切換影片、拖曳和背景切換。擴充 `RemoteDataSourceTest`、`NfsFileClientTest`、`SmbClientCacheKeyTest`、`NetworkPlaybackTest`、`NetworkDirectorySearchTest`。
- [ ] **C**　新增 Plus `RemoteDownloadController.kt`、`LocalDownloadTarget.kt` 和下載介面。以可拋棄檔案比對內容、半成品數、重名、低空間、授權中斷、程序死亡、發布後重啟與本機可見性。來源異動和錯誤不可顯示成功。
- [ ] **D**　新增 Plus `RemoteThumbnailCache.kt`、`RemoteCacheSettings.kt`、設定版面及三語資源。透過 `MediaSourceBootstrap.kt` 與既有載入介面接入。檢查 `MediaThumbnails.kt`、`MediaViewerAdapter.kt` 及瀏覽頁直接呼叫 Glide 的分支，確保快取鍵和容量規則適用於所有遠端縮圖。測停用、冷熱快取、超額、縮容、清除中讀取及同路徑跨帳號，記錄 bytes、命中率、傳輸量、PSS 和誤圖。穩定後用量不超設定上限。
- [ ] **基準**　按[網路播放報告](../network-playback.md)重建兩套環境。12 月 27 日無限速單輪 SMB／NFS 放開到 READY 中位數 671／598 ms，每次拖曳的派送 P95 中位數 35.5／37.5 ms，最差單次觸控 287／228 ms。先前限速環境（延遲 20 ms，40 Mbit/s）放開到 READY 為 772／901 ms，硬體不同，數字不可混用。
- [ ] **驗收**　每協定、每環境至少 5 輪 A/B，各含六張 JPEG、兩種索引位置的 MP4、十次定位及 12 秒連播。另做 Wi-Fi 實機斷線和 30 分鐘反覆切換。記錄首張、後五張、首幀、READY、播放前進、掉幀、觸控、開檔數、重連及取消耗時。建議健康網路下首幀、定位至 READY 和拖曳 P95 中位數各退步 ≤ 5%。零跨帳號內容、重複寫入、失控重試與持續累積的控制代碼。實機未驗不得宣稱順暢。
- [ ] **回退**　按[共用門檻](2026-12-28-roadmap.md)驗證未使用 NAS 的 Plus 與 Core。未開啟時不新增網路活動、工作或快取初始化。可獨立關閉自動重連、播放復原、下載或專用快取，保留手動重試、帳號隔離、取消與安全儲存。禁止退回自動重送寫入或明文憑證。
