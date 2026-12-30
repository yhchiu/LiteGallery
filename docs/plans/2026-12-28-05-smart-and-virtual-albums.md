# 05 · P2　儲存搜尋、智慧相簿與虛擬相簿

2026-12-28 ・ [Roadmap 與共用驗收](2026-12-28-roadmap.md) ・ 依賴 [01 搜尋驗收](2026-12-28-01-stability-and-security.md)、[03 結果來源](2026-12-28-03-favorites.md)、[04 多選](2026-12-28-04-selection-and-batch-actions.md) ・ 後續 [06 NAS 體驗](2026-12-28-06-nas-reliability.md)

**儲存條件與智慧相簿共用一份規則，手動虛擬相簿才記錄成員。** 先交付儲存搜尋、首頁捷徑、大檔和修改日期時間軸。手動相簿接在多選與檔案事件穩定後，不依賴批次改名。首版只支援已有本機索引的媒體，不新增背景更新、AI、全文引擎、遠端查詢、跨裝置同步、任意 SQL 或無限巢狀條件。

## 現況與技術取捨

[SearchFilters](../../app/src/main/java/org/iurl/litegallery/SearchFilters.kt) 已把類型、日期、容量、資料夾、格式、影片長度、畫素及方向存到 Bundle，檔名另處理。這套狀態適合畫面重建，但缺少長期格式版本、顯示名稱及範圍失效規則。[MediaIndexSearchSql](../../app/src/main/java/org/iurl/litegallery/MediaIndexSearchSql.kt) 可直接篩選這些欄位。[FolderDisplayBuilder](../../app/src/main/java/org/iurl/litegallery/FolderDisplayBuilder.kt) 亦已有日期分組與快速捲動區段。

| 選案 | 收益 | 成本與建議 |
| --- | --- | --- |
| 記住條件，打開才查 | 與一般搜尋共用語意，媒體更新後自然反映，保存成本固定 | 每次開啟都要查，無即時首頁數量。**採用** |
| 預先物化命中清單 | 熱門規則重開快 | 媒體異動、授權、日期改變都要更新，多本相簿成倍增加寫入。暫不採用 |
| 手動成員關聯 | 允許任意跨資料夾整理，不複製照片 | 需維護還原與移動對照。**只用於手動相簿**，共用 03 的驗證規則 |

## UI 與操作流程

1. **已儲存搜尋**。全域結果頁選「儲存條件」，預覽檔名、篩選籤、資料夾範圍及排序，命名後可重新套用、編輯、另存、刪除。資料夾內儲存時須把該資料夾固定為範圍。空白且無條件不可存，名稱空白拒絕，同名提示改名或明確覆寫。
2. **智慧相簿**。允許把已儲存搜尋「顯示為智慧相簿」。首頁一個「我的相簿」入口，進入才列出規則與手動相簿，列表顯示名稱和條件摘要。移除捷徑保留搜尋，刪除規則連同捷徑移除。臨時調整不改原規則，另按儲存才覆寫。自動命中項無「移出」動作，提供修改條件。
3. **大型檔案**。由 02 的容量卡及分類頁進入，提供可編輯門檻，初始候選為 ≥ 100 MiB 和 ≥ 1 GiB，確認單位與既有輸入一致。顯示「大小未知未列入」。預設依修改時間降冪，手動選「最大優先」才付出額外排序成本。禁止自動清理。
4. **日期時間軸**。年／月選擇器產生日期條件，月內沿用日期分組，已完成資料可快捲到日。明示依「修改日期」，不讀 EXIF 推算拍攝日。無結果可回上月或修改範圍。未知日期排除於有界時間查詢之外。一般分組若有這類項目，標示為「未提供日期」，避免錯列在 1970 年。先不做全庫每日張數與封面牆。
5. **手動虛擬相簿**。在相簿管理頁建立，或由選取工具列「加入相簿」建立。允許同檔屬於多本，同一本重加略過。項目選單「移出本相簿」只解除關聯。刪相簿前明示原檔與收藏均保留。實際移至垃圾桶走 04 的獨立確認流程。

## 儲存與一致性

02C 已使用 Room v6。待收藏及批次作業的資料表確定後，從 04 完成時的版本往上遞增。三表起初為空，不把歷史搜尋或資料夾自動轉入。

| 資料表 | 欄位及操作 |
| --- | --- |
| `saved_searches` | id 主鍵、name、definitionVersion、definitionJson、showAsAlbum、rank、updatedAt。只按 ID 或少數設定列讀取，不對 JSON 欄建索引 |
| `virtual_albums` | id 主鍵、name、rank、createdAt、updatedAt。以 ID 連結，不依名稱重連 |
| `virtual_album_members` | 主鍵 `(albumId, mediaKey)`、必要 `MediaRef` 欄位、addedAt、狀態與垃圾桶對照。刪除相簿在同一交易只清該本關聯。無媒體列級聯、無縮圖副本 |

- **規則格式**　存原輸入檔名、穩定代碼、規範化數值、資料夾鍵、時間語意、排序及分組。沿用現有 JSON 能力，不保存 Bundle、SQL、枚舉序號、顯示翻譯或查詢結果。讀入先驗範圍與相依性，例如影片長度限定影片。遇到舊格式先在記憶體轉換，通過往返比對後才提交。缺少必要欄位、未知版本或無效規則停用並保留原始資料，不能靜默放寬為全庫搜尋。
- **時間與單位**　固定日期保存原選日期及儲存時的時區，依 [SearchDateRangeConverter](../../app/src/main/java/org/iurl/litegallery/SearchDateRangeConverter.kt) 還原含起日、不含次日上界的區間。若支援「最近 30 個日曆日」，每次開啟依當地日期含今天重算並凍結，不設午夜工作。跨午夜或切換時區後重開才更新。大小存 bytes，含兩端，未知排除。
- **檔案變更**　明確資料夾改名才更新指定範圍。資料夾遺失、抽卡及撤權提示重新指定或授權，隱去無權限路徑。規則結果依目前權限查詢。手動成員套用 03 的改名、移動、垃圾桶、還原、永久刪除與重建矩陣。只有建立過手動相簿才啟用反向查找，先量測跨相簿更新成本，再決定是否提案額外索引。
- **結果一致**　規則版本、實際日期界線、存取世代與已發布索引一同識別本次查詢。過時批次捨棄。手動成員沿用收藏的有界分頁聯查，依相簿 ID 限定。全選沿用 04 完整快照，規則編輯、撤權或外部變動使選取失效。

## 查詢成本與限制

照 [MediaIndexRepository](../../app/src/main/java/org/iurl/litegallery/MediaIndexRepository.kt) 現有流程將條件轉成 `MediaSearchQuery`。傳入綁定參數，保留 [NameMatcher](../../app/src/main/java/org/iurl/litegallery/NameMatcher.kt) 的包含、星號及 SQL 特殊字元跳脫語意。沿用六欄投影，未命中首批前一次 128 個候選，之後每批 5,000。日期降冪依時間、`name COLLATE NOCASE` 與路徑續查，從最後一筆 SQL 候選推進，避免 Kotlin 再過濾造成漏列或重複。其他排序沿用 OFFSET。

容量排序含未知值的 CASE，不能先假定能利用單欄索引。先量門檻加日期降冪、大小降冪、稀有零命中、同時間戳及深頁。日期時間軸先用範圍縮小資料，核對預覽和終態分組。避免為每個月份預查 COUNT。若慢查詢可取消且操作正確，先提供明確載入狀態，保留慢樣本供優化。

## 順序、檔案與驗收

- [ ] **A　格式與 DAO**。新增 `SavedSearchDefinition.kt`、`SavedSearchCodec.kt`、`SavedSearchDao.kt`、`AlbumDao.kt`、`AlbumEntities.kt`。調整 `MediaIndexDatabase.kt`。測新裝、跨版升級、未知版本、損毀、重複編輯及索引重建。驗證 02、03 個人資料完整。
- [ ] **B　儲存與智慧相簿**。新增 `AlbumLibraryActivity.kt`、`activity_album_library.xml`、管理對話框及三語資源，修改 `AndroidManifest.xml`、`MainActivity.kt`、`GlobalSearchResultsActivity.kt`、`SearchFilterUi.kt` 和 03 的 `MediaResultSource.kt`。以 `SavedSearchRoundTripTest.kt` 對照即時搜尋與重開規則的身分、次序、統計及 Viewer。
- [ ] **C　大檔與時間軸**。修改 `HomeOverviewAdapter.kt`、`SearchDateRangeConverter.kt`、`FolderDisplayBuilder.kt` 和快捲入口。測界線前後一單位、未知大小、閏日、夏令時間、跨月年、時區變更、中文、大小寫、星號、百分號、底線及反斜線。
- [ ] **D　手動相簿**。新增 `VirtualAlbumRepository.kt`、`VirtualAlbumFlowTest.kt`。修改 03 的變更協調器及 04 的動作選單，測跨相簿重複加入、同檔多本、移出全部、刪相簿、檔案還原及中途中止。原檔不得因移出或刪相簿而被改動。
- [ ] **E　效能與回退**。十萬筆下比較 0、10、100 條規則及小／大手動相簿，未開啟時規則執行與成員查詢均為 0。開一本只跑該本，對照直接搜尋首批、完成、取消、PSS 與 SQL 次數。跑[共用門檻](2026-12-28-roadmap.md)及[原搜尋案例](../search-performance.md)。失敗可獨立停用捷徑、大檔排序或成員異動，保留定義和成員，退回一般搜尋。
