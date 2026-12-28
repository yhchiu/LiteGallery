# 01 · P0　穩定性、安全性與搜尋驗收

2026-12-28 ・ [總體 Roadmap 與共用驗收](2026-12-28-roadmap.md) ・ 下一階段 [日常操作](2026-12-28-02-everyday-browsing.md)

**交付決策**　先獨立修補 Plus 憑證儲存。搜尋驗收、權限矩陣與首屏量測可以並行。P0 的輸出是可重現的基準、實際缺陷修正與身分使用規則，不預先承諾改資料庫主鍵、換圖庫或全面調整載入批次。

## 1　Plus 憑證寫入與舊資料遷移

### 現況與選案

[ServerPasswordCipher](../../app/src/plus/java/org/iurl/litegallery/ServerPasswordCipher.kt) 已使用 Android Keystore 與 AES-GCM。問題在 [NetworkConfigStore](../../app/src/plus/java/org/iurl/litegallery/NetworkConfigStore.kt) 的失敗處理。`serializeServer` 加密失敗會寫 `password`，`extractPassword` 解密失敗回空字串，`getAllServers` 發現舊格式就重寫整份 JSON。更新另一台主機也可能洗掉原本無法解密的密文。解析失敗回空清單及 `apply()` 無法回報落盤失敗，對「儲存成功」提示也有影響。

| 方案 | 好處 | 代價與結論 |
| --- | --- | --- |
| 永不保存密碼 | 無靜態密碼遷移需求 | 每次連線重輸，現有用戶失去記住密碼功能。保留為使用者選項 |
| 沿用現有 Keystore，分離儲存格式與連線狀態 | 相容既有密文、測試替身與書籤，不增加依賴 | 要處理舊明文、金鑰遺失和交易失敗。**推薦** |
| 更換儲存框架或另建憑證庫 | 可改良交易介面 | 仍要處理金鑰遺失與格式轉換。只有實測現有寫入方式無法滿足可靠性時才另案 |

參考 Android 的 [Keystore](https://developer.android.com/privacy-and-security/keystore)、[加密建議](https://developer.android.com/privacy-and-security/cryptography)及 [SharedPreferences.Editor](https://developer.android.com/reference/android/content/SharedPreferences.Editor)。沿用既有演算法及密文格式。儲存工作放在 IO，顯示成功前等待可驗證的寫入結果。

### 儲存規則與操作流程

- 連線設定仍以 `smb_servers/servers_json` 的 `id` 對應。保存模型區分「未記住／明確空密碼」、「已加密」、「需要重輸」和「暫時不能存取」。編輯畫面另分保留、替換及清除。訪客和 NFS 不需要 SMB 密碼。清單只需描述資料，不預填解密後的文字。
- 使用者按「測試並儲存」後，分開回報連線結果與永久儲存結果。新密碼加密失敗時不寫入明文、不覆蓋舊項目，提供重試、取消或「僅本次使用」。若提供「只存書籤」須明示下次重輸。暫存只限本次連線，斷線、刪除及切換帳號時清除。不放入 Intent、Bundle、日誌或設定匯出。
- 編輯、刪除與加星號要走相同寫入規則。密碼未改的紀錄保留原密文，解密失敗不拿空密碼、其他帳號或訪客試連。主機、帳號或授權範圍改變時須重新確認。換密碼後失效對應 session、縮圖身分及連線快取。
- 現有 [備份排除規則](../../app/src/main/res/xml/backup_rules.xml)和[裝置移轉規則](../../app/src/main/res/xml/data_extraction_rules.xml)已排除 shared preferences、database 和 file。保留排除並測合併結果及手動匯出，避免可還原的連線資料和明文進入備份。

| 遷移輸入 | 在首次使用 Plus 網路設定時的處理 | 例外及回退 |
| --- | --- | --- |
| 僅舊明文 | 在記憶體逐筆加密、驗證後產生只含密文的新格式。成功後才替換舊資料 | 加密不可用時只保留書籤，移除舊秘密並明示需重輸。不建立明文備份或自動重存舊格式 |
| 已有密文或兩欄並存 | 保留密文並移除舊欄。讀取既有密文只取現存金鑰，建立金鑰只供加密 | 解密失敗保留原密文，提示重輸或稍後再試。不可回讀明文或把空字串寫回 |
| 損毀 JSON、重複 ID、部分無法解析 | 封鎖整批自動改寫，提示設定需修復，允許明確重設 | 不以空清單覆寫。若無法安全清除既有明文，標示仍未完成遷移，停止該設定的使用與其他寫入 |
| 寫入失敗或中斷 | 以單一寫入鎖涵蓋讀取、驗證、修改、提交。IO 執行 `commit()` 並檢查回傳，成功才發布新快取 | 失敗時清應用層快取，區分記憶體與已落盤資料，暫停寫入並重開驗證。不得聲稱舊明文已消除，重啟可冪等重跑 |

新版本禁止產生含舊明文欄位的輸出，無論密碼是否為空。舊版本中已存在、尚未開啟遷移或因儲存損毀無法清除的資料是殘餘風險。此處選擇首次進入網路功能才遷移，以免所有 Plus 使用者開機都啟用 Keystore。若需更早清除，另比較針對已使用 NAS 者的單次升級作業及啟動成本。

### 實作順序與驗收

2026-12-28 第一批紀錄見 [Plus 憑證與首頁搜尋驗證](../p0-validation.md)。持久化使用 Android 既有的 `SharedPreferences` 介面，測試以 `ContextWrapper` 注入寫入失敗。無須新增儲存框架。

- [x] 先修改 `NetworkConfigStoreTest` 中斷言明文回退及解密為空字串的測試。補上新建、更新其他設定、混合格式、金鑰遺失、不可用、損毀、空值、寫入失敗、重啟及併發修改。
- [x] 新增 `StoredServerRecord.kt`、`ServerCredentialState.kt` 與可注入的持久化介面。讓 `NetworkConfigStore` 與 `ServerPasswordCipher` 區隔讀取和建立，驗證一次寫入不會連帶重加密所有紀錄。禁止把原始 JSON 當長期快取鍵。
- [ ] 修改 [NetworkBrowseActivity](../../app/src/plus/java/org/iurl/litegallery/NetworkBrowseActivity.kt)、`NetworkServerConfig.kt`、`SmbClient.kt`、`dialog_network_connect.xml` 及 Plus 三語資源。涵蓋儲存、編輯、收藏路徑、連線測試與重輸。檢查 `toString`、Glide 錯誤與例外訊息，移除密碼、帳號、主機、搜尋字和路徑。
- [x] 新增 Plus `CredentialMigrationTest.kt`，用專用假資料及實際 Keystore 驗證重開。測試只輸出結果、狀態與次數，檢查持久化內容不含測試秘密或舊明文欄位。回歸 `ServerPasswordCipherTest`、`SmbClientCacheKeyTest`、SMB／NFS 播放及目錄搜尋。
- [x] 驗證網路頁面以外無新增 Keystore 存取。失敗時關閉「記住密碼」並保留可讀密文與書籤，禁止降回明文分支。安全修補可單獨交付。

## 2　權限、來源與後續功能的檔案身分

[LocalMediaAccess](../../app/src/main/java/org/iurl/litegallery/LocalMediaAccess.kt) 只有 ALL_FILES、MEDIA、LIMITED。相同 LIMITED 值可能代表兩批完全不同的檔案。[MediaIndexRepository](../../app/src/main/java/org/iurl/litegallery/MediaIndexRepository.kt) 僅單一主儲存區可重用 generation，合併來源另組版本。`media_items` 與 `pending_media` 沒有逐列儲存區欄位，`RELATIVE_PATH` 回推有使用主儲存根目錄的分支。[MediaMetadataCache](../../app/src/main/java/org/iurl/litegallery/MediaMetadataCache.kt) 用 Long ID 當鍵。這是待驗證的碰撞風險，尚無實測證明一定發生。

**2026-12-28 實作進度**　已拆出只供單次操作使用的 `MediaRef` 與 `MediaRefResolver`，首頁新增單一媒體類型和拒絕狀態。缺少 DATA 的列改以具體儲存區 URI 開啟，詳細資料以既有路徑索引分批讀取。模擬重複 ID 與兩個儲存區的測試通過。Android 14 已驗證六種權限狀態與三組等量但內容不同的系統選取，詳見[裝置紀錄](../p0-validation.md)。同程序切換、實際抽卡、SAF 及各 API 組合尚未全數驗收。以下清單只勾整項通過者。

**同日續測**　[部分授權與多儲存區驗證](../p0-memory-and-sources.md)涵蓋兩個系統版本及一個真實掛載的虛擬公用儲存區。以下分列完成的情境，實體裝置及完整版本矩陣仍保留待驗。

- [x] API 34 驗證追加授權及只觸發暫停的系統選擇器。API 36 在同一 PID 下驗證同筆數互斥、共用一張、零張及恢復完整讀權。首頁、相簿、Viewer、搜尋首批後切換均有覆蓋。降權若系統終止程序，另從保留的資料庫重開比對可讀兩張。
- [x] API 34 使用相同相對路徑、同名不同色的圖檔，核對兩個儲存區的 URI 及解碼結果。卸載、重新掛載及部分授權下重新讀取均通過。已修正首頁未更新及搜尋恢復時顯示舊列的問題。

依 [Android 部分授權指南](https://developer.android.com/about/versions/14/changes/partial-photo-video-access)另驗證本機資料的存取範圍。

**建議先驗證來源，再決定 schema。** 單用路徑便宜但改名會失聯，單用 ID 無法證明跨來源和重建後的身分。新增只在保存、操作或可見列需要時建立的 `MediaRef`，不擴充每一筆六欄骨架。建議本機鍵包含來源、具體儲存區、媒體類型及該區 ID，另保存版本、可取得的 generationAdded、最後已知 URI／路徑和必要的檔案提示。版本改變須重驗，大小與時間只供輔助。舊版系統或無法取得穩定 ID 的文件單獨驗證可持久存取的 URI，無法驗證就只允許當次瀏覽。參考 [MediaStore 版本與世代規則](https://developer.android.com/reference/android/provider/MediaStore)。

- [ ] 新增 `MediaRef.kt`、`MediaRefResolver.kt`、`MediaAccessRegressionTest.kt`。針對 API 24–28、29、30–32、33、34–36 分組，覆蓋拒絕、圖片或影片單一類型、完整、部分、所有檔案及 SAF 撤權。沒有對應實機就保留待驗。
- [ ] 在首頁、相簿、搜尋中途、Viewer 停在選取項目和返回前景時切換完整 → 部分 A → 部分 B → 零張 → 完整。A、B 同筆數且互斥，另測共用一張。比較系統目前可讀 URI 與畫面、總數、封面、索引、快照、Glide 重綁及詳細資料。切換時先隱去舊結果、取消載入、清無效參照和播放器，再查新範圍。確認無未授權的舊畫面一閃而過。
- [ ] 測主儲存區與可移除卡同名相簿、相同相對路徑及模擬同 ID。測缺 DATA、抽卡、重新掛載、重建、權限縮小。檢查 `MediaScanner.kt`、`MediaIndexDao.kt` 的 ID 查詢、`MediaItemSkeleton.thumbnailModel`、`MediaMetadataCache` 和 Viewer 定位。
- [ ] 進行中索引只讀已發布資料。核對同版同權限共用同步、改名／刪除造成 `publishedRevision` 改變、來源變更捨棄舊頁重新查詢、舊結果晚到不可覆蓋。不能用 `publishedRevision` 充當跨程序檔案身分。
- [ ] 若無法唯一解析，暫停該來源的持久標記與批次修改，改用已授權的來源 URI 即時瀏覽或明示不可用，不猜主儲存路徑。若證實索引漏列或錯圖，先修正該來源，不得只靠關閉新功能通過 P0。
- [ ] 必要時獨立提案逐列 volume 與主鍵遷移。同時更新正式／暫存表、續建游標、增量刪除、聚合、縮圖及 DAO。無法推斷來源的衍生列重新建置，不把所有舊列指派給主儲存區。先驗證正確性，再比較空間和每次寫入成本。

## 3　完成搜尋計畫剩餘七項

2026-12-28 已增加首頁送出計時、真實結果頁暫停續載、重建後首次送出與系統回收來源頁後的 Viewer 接手測試。第一輪 30 分鐘長測已通過，低頻重測發現一般相簿提前開圖時的記憶體不足。完整條件及不同裝置仍待驗，以下分項記錄。詳見[本輪驗證](../p0-validation.md)。

同日[排程與相簿續測](../p0-search-overlap.md)記錄兩次對照、未採用版本與原始數值。以下僅列這次完成的子項目。

- [x] Android 14、4 GiB 模擬器，十萬張 JPEG 加 160 支影片，首頁到首批中位數 `IMG` 186.5 ms、僅影片 186 ms。六輪中分別有六輪及五輪在 200 ms 內。
- [x] 實際搜尋頁卡住首批後續讀取再提交單筆條件，確認舊工作被取消、第一筆正確且沒有重複發出舊查詢。驗證首頁鍵盤、結果頁及返回首頁的焦點交接。
- [x] 十萬張純 JPEG、完整授權，前次搜尋版與 P0 版各五輪首次建庫、十輪短滑。首次建庫中位數及每輪短滑 P95 的中位數均符合 5% 上限。
- [x] 以 [Perfetto 設定](../../scripts/search-frames.pbtxt)和[幀分析 SQL](../../scripts/search-frames.sql)對齊結果頁可點縮圖的 pre-draw、主執行緒、RenderThread 和 SurfaceFlinger。完成暖快取圖片兩版與新版影片各五次，保留圖片最長幀變長的結果。
- [x] 完整授權十萬張與 160 支影片後撤銷全部媒體讀權，驗證舊索引不可讀及重新授權後正確恢復。新版另跑兩分鐘 30 輪搜尋短測。
- [x] [網格首屏與捲動](../first-screen-performance.md)在相同裝置、相同圖片下比較原版、只改圓角、再簡化單格版面。確認五輪 Perfetto 的實際顯示幀與主執行緒 CPU，另做六輪不開追蹤的首頁查詢。
- [x] 修改網格前後各十輪短滑、十輪長滑。十萬張 JPEG 的短滑 P95 中位數持平，長滑 53 → 48 ms。另記 P99、慢幀、距離、PSS、索引及資料夾重載計數。
- [x] 搜尋網格的照片和影片各五組 Glide 冷暖快取測量。保留實際命中記憶體的例外樣本。驗證主題圓角、左右書寫方向、選取框、影片格重用與硬體裁切。
- [x] [本次最終版本回歸](../p0-memory-and-sources.md#效能回歸與建置)採用兩種交錯順序，每版 20 次 Release 冷啟動，中位數 528 → 531.5 ms。十萬張 `IMG` 首批提交中位數 185 → 180.5 ms，新版六輪均在 200 ms 內。
- [x] [十萬張首次建庫](../p0-browsing.md#首次建立索引)每版 20 輪，P95 14,613 → 14,350 ms。[長滑 P95 中位數](../p0-browsing.md#捲動)每版十輪，均為 48 ms。
- [ ] [短滑回歸](../p0-browsing.md#同版對照與短滑追蹤)首組 46 → 48 ms。交換順序測量後，兩組合併每版 20 輪為 44 → 48 ms，增加 9.09%，超出 5% 門檻。已做同版對照與各五輪 Perfetto。待實機固定路徑重測及定位原因，不與開追蹤的結果混算。
- [ ] 補齊其他規模、手動授權及實機回歸。

依[原計畫](2026-12-27-search-performance-and-filters.md)未勾選項目追蹤。每項附對照報告與原始紀錄後，才回填原計畫對應項目。保留[既有報告](../search-performance.md)的失敗樣本和短測結果。

- [ ] **1　計時**　從首頁送出帶一次性測試編號與單調時鐘至結果頁，記同步、首批 SQL、提交、首張可點縮圖、最後批次、排序分組、快捲、空狀態。點擊後核對實際照片或影片首幀。共用起點不可加總。
- [ ] **2　資源**　每案記 SQL 次數、候選與命中數、系統查詢／建索引次數、PSS、GC 和幀時間。只記匿名案例與數字，量測版和無追蹤版分開。
- [ ] **3　授權與版本**　執行第 2 節矩陣，逐批驗證同一快照和最後發布。完整授權正常搜尋不可逐頁查 MediaStore。
- [ ] **4　提早開圖與異動**　在實際結果頁暫停第二批，點第二張，先顯示正確媒體，續載後位置相同。交錯排序、換條件、旋轉、返回、改名、移動、刪除、移入垃圾桶與還原。確認無錯圖、重複與失效快照。
- [ ] **5　同條件比較**　還原 1k／10k／50k／100k 資料及快取。原版、效能版、含篩選版兩兩交替，搜尋各至少 5 輪，冷啟動和捲動各至少 10 輪，首次索引至少 5 輪。首次索引、已建索引與部分授權分開測。找不到中間版時標註無法重建，不以現版冒充。
- [ ] **6　查詢與長測**　真實 MediaStore 測 `IMG`、`IMG*`、`*.jpg`、台北、單筆、零筆、僅影片、日期＋大小與快速切換。完整混合資料和純 JPEG 分開。已建十萬筆的 `IMG` 與僅影片分別檢查首頁到首批 ≤ 200 ms 目標。大量命中完整讀取須比原版快，稀少與零命中分別量到首批與空畫面。
- [ ] **7　放行**　對照完整身分、路徑、排序、統計與 Viewer。更新報告、CSV、原計畫與 README 的搜尋說明和 Roadmap。單筆與零命中既有的 3–4 ms 差異分開報告。若重現退步，先查 SQL 與來源驗證次數，保留授權檢查。

### 低記憶體、首屏與回退

先追蹤使用者真正等候的區段。既有十萬張 `IMG_` 案例，結果頁提交首批中位數為 183 ms，首張縮圖可見為 1,014 ms，啟動結果頁到點擊第二張為 1,923 ms，點擊到照片顯示另需 664 ms。這四項起點不同，不能把差額全部歸給解碼。大型相簿計畫先前未找到值得延後的百毫秒級初始化工作，現階段優先追蹤資料綁定、解碼與呈現。

- [ ] 擴充 `SearchPerformanceTest`、`SearchIndexTest`、`FirstBrowseTest`、`IndexedAlbumTest`、`LargeFolderTest`，新增 `SearchSoakTest.kt` 及 `scripts/search-soak.sh`。在遠端建立約 2 GiB 低記憶體 AVD，與 4 GiB 及可用實機分開。記錄 heap 上限、可用 RAM、程序重啟和系統回收。停止同機編譯。
- [x] 同程序連跑至少 30 分鐘。每輪從首頁搜尋、提前開圖、滑動、返回、清除、換稀少或零命中，再開相簿。暖機後每五分鐘與結束靜置 45 秒取樣。另跑無搜尋的相同瀏覽對照，避免過密取樣干擾 GC。已完成[搜尋 507 輪與純瀏覽 91 輪](../p0-validation.md)，對照為 5 分鐘短測。
- [x] [低記憶體下提早開圖](../first-screen-performance.md#低記憶體下提早開圖)記錄約第 635 秒的 OOM，將一般相簿失去快照後的復原改為輕量分頁。分別強制銷毀資料夾頁和搜尋頁，驗證原工作取消、位置及相鄰翻頁。
- [x] 約 2.5 GiB 模擬器、192 MiB heap、十萬張，全程同一個 PID。[每十分鐘取樣重測](../p0-grid-soak.csv)完成 514 輪，未再發生 OOM。另終止背景程序再從啟動器恢復，核對新 PID、相同檔名及滑到鄰圖。
- [x] [Release 冷啟動](../p0-grid-cold.csv)各十輪，網格修改前與含復原修正的版本中位數為 539 和 529 ms。
- [x] [獨立 24 輪弱參照診斷](../first-screen-performance.md#弱參照診斷)在第一次 GC 後未見舊搜尋清單、網格或 Viewer 清單殘留。相簿保留一份快照。後續已分析可重現的壓力，無法追溯該次 157.3 MiB 的完整持有者。
- [x] [新一輪快照及等長測試](../p0-memory-and-sources.md)記錄純瀏覽約 1,106 秒 OOM，已修正相同資料重複配置及畫面關閉後持有清單的情況。使用相同 APK 各測 30 分鐘，純瀏覽 764 輪、搜尋 571 輪。高水位仍需監測。
- [x] [跨相簿與本機影片各 30 分鐘](../p0-browsing.md#三十萬張照片環境下的記憶體)。三個十萬張相簿輪替 378 輪，完成 1,134 次開圖與 107 次相簿重建。影片 305 輪、915 次播放及跳轉。分別重做短測快照，保留跨相簿首輪中斷原因及重測結果。
- [ ] 檢查 PSS 趨勢、Java／Native、GC、舊 Activity、取消的 Job、快照、Glide 請求與播放器。若最後三個等長區間持續升高且靜置後仍超出對照波動，抓取保留鏈並重測。跨相簿長測一次 GC 後仍有 148.1 MiB Java heap，需補連續 GC、配置速率及實機對照。不得有可重現的舊搜尋物件累積、OOM、ANR 或未解釋的重啟。一般相簿已驗證程序重建，另測搜尋虛擬資料夾及授權改變時不沿用失效快照。
- [ ] 擴充 `BrowseTiming.kt`、`FolderAdapter.kt`、`MediaThumbnails.kt` 與網格綁定的 Debug 計時。本輪先在測試 APK 使用 `FirstThumbnailProbe` 量測五種情境，避免在正式版本的每列綁定加監聽器。分離資料就緒、首次 bind、快取來源、解碼就緒、佈局、首個可見且可點的 pre-draw 與實際呈現。以 Perfetto 對齊主執行緒、RenderThread 和幀時間，不能把 pre-draw 當已上屏或把 Glide 請求總耗時當純解碼。
- [ ] 分別量冷／暖縮圖、照片／影片、首頁封面／相簿／搜尋。對照[既有慢幀與啟動研究](../large-album-performance.md)。僅針對已定位瓶頸，一次調一項顯示尺寸、預載距離或重綁。檢查首屏、捲動 P95／P99、PSS 及錯圖。關閉追蹤後重測。無可重現收益就維持現值。
- [ ] 建議輸出 `docs/search-acceptance.md`、`docs/first-screen-performance.md` 與去識別化數據。若提早開圖失效，局部退回等待完整結果。若換頁有誤，退回同樣六欄的 OFFSET。不得回退授權防護或安全儲存。
