# 02 · P1　日常操作與個人化

2026-12-28 ・ [Roadmap 與共用驗收](2026-12-28-roadmap.md) ・ 前置 [01 穩定性](2026-12-28-01-stability-and-security.md) ・ 後續 [03 我的最愛](2026-12-28-03-favorites.md)

**建議先交付首頁分類，逐步開放資料夾設定、瀏覽位置、影片續播和 NAS 捷徑。** 分成五次可獨立驗收的變更。相簿個人化限本機已授權資料夾，NAS 先做明確指定的捷徑。外部一次性開檔、搜尋結果和 NAS 影片首版不自動留歷史。

## 現況、選案與操作

### A　統計卡片快速入口

[HomeOverviewAdapter](../../app/src/main/java/org/iurl/litegallery/HomeOverviewAdapter.kt) 原先只允許點擊排序。02A 增加照片、影片及資料夾入口，詳見[實作及驗證紀錄](../home-quick-filters.md)。[MainActivity](../../app/src/main/java/org/iurl/litegallery/MainActivity.kt) 已分開本機統計與虛擬入口。[HomeSearchQueryFactory](../../app/src/main/java/org/iurl/litegallery/HomeSearchQueryFactory.kt) 可建立只有類型的查詢，完全空白會回傳 null。

| 點擊 | 目的地及返回行為 |
| --- | --- |
| 照片／影片 | 使用空檔名及 IMAGES／VIDEOS 進入既有全域結果頁，可繼續加條件。返回原首頁位置 |
| 資料夾 | 展開既有資料夾名稱模式，焦點到搜尋框。清除回到原排序 |
| 總數／容量 | 首版維持統計文字。05 有清楚的大檔分級後才加入容量入口，不用空查詢強行列出整庫 |

保留數字外的整塊可點區、按下回饋及讀屏名稱。建立索引時維持 `…`，未知數量不可當成零。數量確定為零時顯示原因，不開無意義結果頁。另建分類頁可做不同排版，代價是多一套快照、排序與 Viewer 邏輯，效益不足。**不預先查任何分類，也不先幫使用者建另一份清單。**

### B　整理首頁

目前 [HomeFolderSorter](../../app/src/main/java/org/iurl/litegallery/HomeFolderSorter.kt) 有日期、名稱與大小各兩方向，網路入口有獨立位置。[FolderAdapter](../../app/src/main/java/org/iurl/litegallery/FolderAdapter.kt) 綁定 `MediaFolder.thumbnail`，索引更新會刷新原始封面。把偏好寫回 `folder_index` 短期簡單，但下一次重建會丟失。採獨立偏好，在顯示層組合。

已提供[本機資料夾釘選](../folder-pins.md)及[從首頁隱藏與復原](../folder-visibility.md)。長按本機資料夾可釘選、取消釘選或從首頁隱藏。更多選單可管理目前可讀的隱藏資料夾。[自訂順序](../folder-order.md)從首頁排序按鈕進入，釘選區和一般區分開調整，完成後一次寫入。[自訂封面](../folder-cover-validation.md)已完成資料層驗證，選取及顯示介面待[固定短滑與首屏慢幀](../order-performance-check.md)實機驗證後再接入。

1. 長按本機資料夾或開啟更多選單，可釘選、取消釘選、從首頁隱藏、設定／重設封面。隱藏後提供復原與「管理隱藏資料夾」，即使全部隱藏仍有入口。
2. **隱藏只改首頁及首頁資料夾搜尋**。全域媒體搜尋、收藏與統計仍涵蓋全部可讀本機媒體。操作前明示這點，不將它描述成保密功能。若要全域排除，須另行評估查詢及統計成本。
3. 排序優先序為授權有效 → 排除首頁隱藏 → 名稱篩選 → 釘選區 → 一般區 → Plus 網路入口。兩區依目前排序。選「自訂」才啟用拖曳，另提供上移／下移。新資料夾置於區尾，同順位按名稱及路徑決定。搜尋或預覽期間禁止拖曳不完整集合。
4. 封面從同一相簿的可見圖片選取，另有恢復自動。使用既有縮圖管線。改名沿用經驗證的新參照，移出、刪除、撤權或離線時先用合法預設封面。不得短暫顯示失效的舊封面。預覽和正式資料均套用已啟用的隱藏規則。

### C　記住每本相簿的位置

[FolderViewActivity](../../app/src/main/java/org/iurl/litegallery/FolderViewActivity.kt) 的 `savedListState` 繼續負責清除篩選後回到原處。[02C 瀏覽位置](../folder-positions.md)已接入設定與相簿，跨次開啟時核對**第一個可見媒體的身分與相對偏移**。新增照片或分組標題會改變序號，因此只將序號當作提示。

- 「顯示設定」提供「記住各資料夾的瀏覽位置」及清除全部。預設關閉，關閉後保留舊紀錄。啟用時可從相簿選單清除單一資料夾。旋轉時現有狀態優先，指定開啟項目、使用者主動捲動和切換排序優先於磁碟紀錄。
- 僅在完整、未篩選的本機網格停止捲動時更新記憶體中的候選錨點，離開／背景化時才合併寫入。不要在每幀、每個 bind 或載入首批時寫入。
- 先顯示正常首屏。目標出現後用既有身分定位與分組映射還原一次。若使用者已操作，禁止晚到的還原搶走位置。佈局、欄數或密度改變時只對準媒體。目標消失時保留預設位置，避免跳向錯誤媒體。不可為定位重新掃描全庫。

### D　影片續播與歷史管理

[VideoViewHolder](../../app/src/main/java/org/iurl/litegallery/VideoViewHolder.kt) 使用單例播放器與 `activeOwner`，播畢會回到零並暫停。`VideoSeekController` 在同一次拖曳內保留原本的播放狀態。跨次續播由 `ViewerPlaybackHistory` 另外管理。使用者可選「不記錄／詢問續播／自動定位」，預設不記錄。自動定位不改變原有自動播放及手動暫停選擇。

- 先抽出播放器綁定、狀態與儲存時機，再抽手勢判定。手勢層只回傳點擊、拖曳、縮放或取消意圖，沿用既有播放器與 ViewPager2 的事件分派。以相同事件序列驗證縮放時不換頁、拖曳取消不跳轉。切頁、暫停、進背景或釋放播放器前，只記錄已實際播放、仍是當前擁有者且位置有效的影片。用 session 序號阻擋舊回呼。長片可在播放中利用既有進度更新做稀疏檢查點，不開新計時器。
- 建議初值為已播放 5 秒以上且距片尾超過 10 秒才提供續播，短片與未知時長不自動跳轉。播畢先標記完成，再處理回零回呼，避免覆蓋為零秒未看完。使用者先拖曳或播放時捨棄延遲讀回的位置。
- 歷史頁按最近播放排序、分頁讀取，支援單筆刪除、清空與關閉時一併清除。建議先保留最近 100 部，寫入時裁剪。撤權時隱去紀錄，重新授權後重驗。只保存實際播放的本機影片，不把預載頁或影片縮圖計入。

### E　Plus 常用資料夾捷徑

[NetworkBrowseActivity](../../app/src/plus/java/org/iurl/litegallery/NetworkBrowseActivity.kt) 原先的星號可以新增或刪除伺服器設定，SMB 也可能複製登入設定到另一條路徑。現在使用[獨立的常用資料夾](../nas-shortcuts.md)，避免改密碼時逐筆修改書籤。同一主機上多個帳號共用分享、NFS 同時存在上層與下層匯出時，請求必須保留使用者指定的連線。

改為「管理連線」和「加入常用資料夾」兩個動作。Plus 網路頁的常用區僅載入本機標籤。捷徑可改名、排序及移除，移除不刪連線。點擊後才用指定 `serverId`、協定和相對路徑建立請求。從列目錄、開圖到播放都要保持該身分。若底層仍只能依主機推測帳號，有歧義時先要求選定，不能默默使用第一筆。NFS 路徑保留大小寫與 export 邊界。離線允許重試，連線被刪時提示重新指定。既有含路徑的設定仍可開啟，首版不自動合併或刪除。

## 資料與遷移

02A 沿用 v4。02B 已在 `MediaIndexDatabase` 做 v4 → v5 的新增表遷移，只加入 `folder_preferences`。02C 在 v5 → v6 新增空的 `folder_positions`。02D 在 v6 → v7 新增空的 `playback_history`。後續表依實作順序遞增版號。`MediaRef` 是 01 定義的少量欄位，`folderKey` 由已驗證來源、儲存區和規範化完整路徑組成。檔案系統路徑不轉小寫。資料夾改名只有明確對照才轉移設定，無證據時保留待使用者重新指定。

| 表或設定 | 最少資料 | 寫入及讀取策略 |
| --- | --- | --- |
| `folder_preferences` | folderKey 主鍵、pinned、customRank、hidden、可空的 coverRef | 只存有偏好的資料夾。拖曳或按箭頭只改草稿，按完成以交易寫變更鍵，順位留間距，擠滿才重排。自動封面仍由原索引管理 |
| `folder_positions` | folderKey 主鍵、來源版本、類型、媒體 ID、建立世代、提示位置、偏移、顯示參數與更新時間 | 以單一資料夾鍵查詢。取消功能後不再讀寫，清除不影響釘選 |
| `playback_history` | 主儲存區影片 ID 主鍵、來源版本、建立世代、修改時間、大小、positionMs、durationMs、lastPlayedAtMs、completed | 只保留最近 100 部，每頁 20 筆。清除時使待寫入的舊工作失效 |
| Plus `nas_shortcuts_v1` | 捷徑 ID、serverId、協定、位置識別值、相對路徑、標籤 | 使用獨立私有偏好，依陣列順序顯示。新增、修改和移除時才寫入。不含密碼、完整登入 URL 或快取縮圖。重新指定時驗證不越出分享根目錄 |

`PlaybackHistoryActivity` 須在主版 `AndroidManifest.xml` 註冊為非匯出頁面。新增表初始空白，不回填每個資料夾或媒體。啟用旗標隨現有設定讀取。若用「曾有自訂」旗標省略首頁查詢，先確認旗標持久化才寫第一筆，清空成功才能關閉，避免誤跳過隱藏設定。啟用後首頁只做一次批量讀取並在背景組合，無逐張／逐資料夾查詢。位置、封面與歷史共用明確的改名、移動、垃圾桶、還原和權限失效事件，03 再擴充同一流程。

## 修改範圍與可交付步驟

| 批次 | 預計修改 | 預計新增 |
| --- | --- | --- |
| A | `MainActivity.kt`、`HomeOverviewAdapter.kt`、`header_home_overview.xml`、`OverviewStats.kt`、三語系字串、`SearchPerformanceTest.kt`、`MediaAccessRegressionTest.kt`。沿用 `HomeSearchQueryFactory.kt` | `HomeQuickFilterTest.kt` |
| B、C | `MediaIndexDatabase.kt`、`FolderAdapter.kt`、`HomeFolderSorter.kt`、`FolderViewActivity.kt`、`SettingsActivity.kt`、`pref_display.xml` | `FolderPreferenceDao.kt`、`HomeFolderPreferences.kt`、`HomeFolderActions.kt`、`FolderOrderDraft.kt`、`FolderOrderAdapter.kt`、`FolderCoverRef.kt`、`FolderCoverStore.kt`、`PersonalMediaChange.kt`、`FolderPositionDao.kt`、`FolderPositionStore.kt`、`FolderAnchorResolver.kt`、`FolderPositionController.kt`、`FolderPositionActions.kt`、`FolderPositionUiTest.kt`、管理與封面選擇介面 |
| D | `MediaViewerActivity.kt`、`VideoViewHolder.kt`、`MediaViewerAdapter.kt`、`pref_video.xml` | `PlaybackSessionController.kt`、`ViewerPlaybackHistory.kt`、`PlaybackHistoryActions.kt`、`PlaybackHistoryStore.kt`、`PlaybackHistoryDao.kt`、`ViewerGestureController.kt`、`PlaybackHistoryActivity.kt`、`PlaybackHistoryAdapter.kt` 與版面 |
| E | Plus `NetworkBrowseActivity.kt`、`NetworkConfigStore.kt`、`SmbClient.kt`、`NfsFileClient.kt`、`activity_network_browse.xml` | Plus `NetworkShortcutStore.kt`、`RemoteLocation.kt`、`NetworkShortcutTest.kt` |

- [x] A　核對照片、影片結果與現有同條件查詢逐筆一致。點擊前新增分類 SQL／掃描均為 0，索引中與無權限不顯示假數字。見[首頁驗證紀錄](../home-quick-filters.md)。
- [x] A　在模擬器追蹤[首頁首張封面](../home-cover-performance.md)，只在首次建立資料庫時接續讀取來源及索引，延後建立搜尋按鈕。核對重建首頁、完整建庫、冷啟動與短滑。每版 20 次首次建庫的封面 pre-draw P95 從 1,462 降至 1,156 ms。
- [x] A　完成[手動搜尋的模擬器對照](../search-submission.md)，共用並延後建立篩選按鈕，最後一頁抵達時在背景整理結果。每版每種查詢 20 次，照片及影片首批中位數分別為 183.5、197.5 ms。已建索引的冷啟動及兩種捲動 P95 均符合門檻。
- [x] A　[追蹤影片首張縮圖及首批慢樣本](../search-video.md)。在初始查詢送出後讓篩選列參與首次佈局，暖快取覆測每版 20 次，預繪 P95 從 954 降至 742 ms，首批仍有 4 次超過 200 ms。另以 Perfetto 觀察主執行緒、解碼與系統顯示幀。
- [ ] A　補驗低記憶體實機的空白安裝冷啟動、首次可點封面、手動搜尋、捲動後立即點擊與短滑 P95。模擬器的短滑首輪超標，獨立複測通過。
- [x] B　長按釘選與取消、六種排序、跨儲存區同名資料夾鍵、空表及有資料的 v4 升級、中斷後重試、重建索引保留釘選。對照[有／無釘選時的首張可點封面](../folder-pins.md)。
- [x] B　Core／Plus 測釘選、取消與重建。Plus 保留一筆釘選，核對部分授權零筆、撤權時的快取、只看影片、只看照片及恢復授權。核對冷啟動、首次建庫、捲動和首頁手動搜尋。
- [x] B　[量測首次開庫、首批預覽與畫面繪製，追蹤影片首批慢樣本](../index-preview.md)。略過未使用的垃圾桶資料庫、按需建立清除按鈕。預設搜尋單次整理統計與快捲月份。最終首批中位數照片 179.5 ms、影片 188 ms，完整照片搜尋提早 82.5 ms。
- [ ] B　實機追蹤首張封面的顯示幀、鍵盤切換和搜尋慢樣本。模擬器覆測的封面 P95 方向不一致，最終照片、影片各 20 次仍有 4、3 次首批超過 200 ms。
- [x] B　Core、Plus 驗證[首頁隱藏與復原](../folder-visibility.md)，含釘選保留、名稱篩選、全隱藏、兩個管理入口及重建畫面。Plus 驗證跨程序、授權切換、預覽、全域搜尋、讀取失敗、重試及重設交易失敗。
- [x] B　[自訂順序](../folder-order.md)支援分區拖曳及上下移、取消與重建中斷、跨程序保留及切換排序。測 1 萬個資料夾的順位運算、跨批次回滾與授權切換保留順位。
- [x] B　[同一 APK 分組對照、前後版覆測與逐幀追蹤](../order-performance-check.md)。完成固定短滑、無索引首張封面的排版與綁定、繪製等待、CPU 及執行緒排程分析。
- [x] B　[自訂封面資料層](../folder-cover-validation.md)沿用 Room v5。驗證選取與重設、同路徑換檔、同資料夾改名、移出與移回、系統垃圾桶還原、索引重建、授權縮減及同資料夾內的部分選取 A → B → A。
- [ ] B　自訂順序版在一般排序時，固定短滑初測兩輪合併增加 6.25%。覆測每輪重裝增加 15.15%，分組安裝增加 3.03%。保留每輪重裝超標紀錄，實機以相同網格測原手勢和固定短滑，分開回報安裝方式。
- [ ] B　無索引的首張封面預繪 P95 在完整建庫、獨立覆測及反向安裝分別變化 +128、+85、−61 ms。兩次追蹤都觀察到新版綁定後等待增加。把自訂封面接入首頁前，確認硬體加速實機的首張可點封面顯示幀。
- [ ] B　補驗大量資料夾的實際繪製、實體記憶卡卸載與重掛、非空部分授權下的實際畫面、寫入中殺程序與磁碟滿。
- [ ] B　加入自訂封面選取／重設介面及首頁顯示。驗證 App 垃圾桶、改名、移除、撤權後不閃現舊圖，未啟用時新增讀取為零，另測已啟用時的首屏與捲動。
- [x] C　[Room v6 與瀏覽位置資料層](../folder-positions.md)驗證中斷遷移與重開、改名、移出、同路徑換檔、清除競態、合併寫入及每次進入至多一次還原。Core、Plus 各測 10 萬張的六種排序、五種分組、頭中尾及提示失效。
- [x] C　預設關閉，提供清除目前與全部。只對有可驗證索引憑證的完整未篩選本機相簿讀寫位置。開關與位置不隨手動備份轉移。已在兩版測試跨程序還原、旋轉、返回 Viewer、快捲、搜尋清除、在途取消、平面與分組切換及離開時寫入。
- [x] C　Core、Plus 實際新增 3 張測試照片後，位置從 7 變成 10，仍顯示原圖。移除後以同名檔取代，不套用舊位置。即時清單無索引憑證時不記錄。
- [x] C　同版 Plus Debug 的[短滑對照](../folder-positions.md)各 10 次，捲動 P95 中位數同為 42 ms，關閉時位置表維持空白。
- [x] C　完成[長滑、已建索引冷啟動與實際定位幀](../folder-position-performance.md)模擬器對照。提示失效時，日期二分搜尋將提交至縮圖呈現中位數由 388.6 降至 324.3 ms。相同日期時間仍驗證完整媒體身分，未新增資料庫索引。
- [ ] C　追蹤深層定位時重複建立網格、最終版長滑、首次建庫、搜尋、長時間記憶體、強制結束、磁碟滿及實機驗收。
- [x] D　[續播與紀錄資料層](../playback-history.md)已接上 Viewer 與影片設定。預設不記錄，可選擇詢問或自動定位。以每次綁定獨立的播放狀態隔離舊回呼，保留手動暫停。只有實際播放才可寫入，關閉時確認清除。匯出入設定不轉移選擇。
- [x] D　驗證 v7 遷移及中斷重試、短片和片尾門檻、延遲回呼、來源異動、重建、撤權、清空競態、分頁、單筆刪除及 100 部上限。
- [x] D　Android 14 模擬器 Core、Plus 以兩個程序驗證預設關閉、切頁、單純跳轉、詢問與自動定位、Activity 重建、播畢回零、保存完成狀態及關閉清除。核對 100,002 筆索引的近期紀錄聯查使用既有主鍵。
- [x] D　Plus Debug 原有 SMB、NFS 播放回歸在編譯結束後各通過一次。首次 SMB 與編譯並行時連播未達門檻，詳見[測試條件與結果](../playback-history.md)。
- [x] D　[播放紀錄頁](../playback-history.md)已註冊為非匯出頁面，支援每頁 20 筆、逐筆移除、清空及開啟前重驗。回到前景重驗，收到影片或儲存區異動通知先隱藏，避免顯示舊清單。
- [x] D　Core、Plus 驗證管理頁切換、移除、撤權隱藏與重授權還原。[首幀與記憶體測試](../playback-history-performance.md)發現首次解碼前跳轉偶發卡住，修正後等就緒與已渲染首幀兩項條件，重跑管理頁連續開啟。
- [x] D　[分離手勢與進度列](../viewer-gestures.md)。Core、Plus 在 Android 14 模擬器驗證精確拖曳、取消、翻頁、放大平移、單雙擊、逐格步進、橫豎旋轉及播放中暫停與停止。可見控制列連播 12 秒，播放紀錄表異動 0 次，暫停 1 次，關閉 0 次。Plus 另測 SMB 與 NFS 播放中及已暫停的取消操作。
- [x] D　[Plus 模擬器等長播放對照](../viewer-gestures.md#等長播放記憶體對照)各 60 輪、600 秒實播，兩版關閉後播放器均可回收。新版回收後 PSS 中位數增加 0.40%，兩版後段原生堆積仍小幅增加。
- [x] D　[播放紀錄異常恢復](../playback-history.md#空間不足與程序中斷)。Core、Plus 觸發 SQLite 空間不足，確認舊位置未被覆寫、關閉後即使清除失敗也無法讀取紀錄。重開後先清除才能啟用。在未提交交易中停止程序，重開可恢復到最後提交的進度。
- [ ] D　保留整機低空間、偏好寫入失敗、實機首幀、長片寫入與長時間記憶體。追蹤首次 NAS 拖曳的慢事件。
- [x] E　[Plus 常用資料夾](../nas-shortcuts.md)完成星號、改名、排序、移除、重新指定及離線重試。以測試用戶端驗證只管理捷徑不增加遠端呼叫。以單元測試核對同主機同分享帳號、巢狀 NFS 匯出、變更密碼與刪除連線。另使用唯讀 SMB、NFS 分享驗證圖片與影片。
- [ ] E　實體 NAS 驗證多帳號存取權限不同、改密碼後重新登入、Wi-Fi 中斷重試及大量捷徑首次排版成本。
- [ ] 以[共用效能條件](2026-12-28-roadmap.md)驗證每批未使用及已啟用兩條路徑。失敗時分別關閉入口、定位或寫入，保留既有紀錄。隱藏規則讀取失敗時提供重試／重設，不自動展示原本隱藏的資料夾。不得因關閉捷徑而刪除連線。
