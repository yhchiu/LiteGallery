# 2026-12-28　P0 驗證紀錄

[實作計畫](plans/2026-12-28-01-stability-and-security.md) · [前次搜尋量測](search-performance.md) · [本輪逐次原始數據](p0-home-search.csv)

本輪處理 Plus 憑證、搜尋首批提交、部分授權與媒體身分。此版從首頁送出起算，兩種常見查詢都未達 200 ms。既有的 183 ms 是另一個查詢 `IMG_` 在結果頁內的時間，不能直接相減。後續排程修正與相簿回歸另見 [P0 續測](p0-search-overlap.md)。

## Plus 憑證

- 網路首頁入口只讀項目數。開啟網路瀏覽時在 IO 解析舊資料，原本使用 `passwordEnc` 的密文原樣保留。首次連線或測試編輯才解密。讀取金鑰失敗不建立替代金鑰，不向 SMB 嘗試空密碼。伺服器清單和編輯框不預填密碼。
- 新增或變更密碼必須先加密並確認能讀回。失敗時不寫入本次設定。連線測試成功仍可重試儲存、取消，或對指定分享選「僅本次使用」。結束瀏覽、回伺服器清單、斷線或切換帳號清除暫存。編輯時保留、清除和替換有不同操作。改主機、分享、埠或帳號須重新提供憑證或明確選擇空密碼。
- 舊明文若無法轉成可讀密文，遷移成功後只留需重輸的書籤。舊欄與密文並存時不讀回舊欄。尚未開啟網路功能、設定損毀或磁碟寫入失敗時，裝置仍可能留有舊明文。損毀時只允許使用者明確重設。提交失敗後封鎖該偏好物件，須重啟程序核對磁碟狀態。
- 讀取、修改及同步提交共用鎖。以應用程式私有偏好和目前有效的伺服器描述資料快取，重新開啟設定或修改前重新驗證。未新增資料庫、依賴、媒體掃描或常駐工作。原有系統備份排除規則不變。手動匯出不含伺服器設定。
- 相同位置有多組帳號時需明確選擇。SMB 臨時認證限定指定分享，書籤只在同一分享重用密文。舊版同主機任意套用其他分享帳號的行為已移除。變更連線後使用新的快取識別，舊 Glide 資源依原有快取機制淘汰。SMB 改名遇斷線時不重送寫入，後續結果核對介面仍待第六階段。

## 首頁搜尋量測

遠端 KVM 測試 VM，單一 Android 14 x86_64 模擬器，4 vCPU、4 GiB、720 × 1280，Plus Debug。測試資料為 100,000 張 JPEG 及另加 160 支一秒影片，分別命中 100,000 與 160 筆，兩組都須跨頁。首批 128 筆。每次儀器測試重啟程序，使用已建立的索引，非首次完整建庫。編譯和計時分開。

第一版測試 `p0` 在同一個主執行緒回呼內展開輸入框、設定條件、送出。五輪的首頁至提交中位數分別為 906、912 ms。這會混入鍵盤與搜尋欄尚未完成的工作，因此保留原始結果，另做兩版都等待編輯框已佈局且主執行緒閒置後才送出的對照。兩種測法不合併。

- A（`compare-A`）沿用原本的 `binding.root.post` 啟動首次查詢。
- B（`compare-B`）在結果頁建立、清單及篩選器完成設定後立即發出同一查詢，IO 可和初次佈局重疊。沒有在首頁預查。A 和 B 之間另有未配置伺服器時免解析空清單與延後產生遠端快取識別的改動，均在此測試送出前。
- 各版先暖身一輪（CSV 的 0），再依 BA、AB、BA、AB、BA 交替五輪，每次安裝該版後依序跑 `IMG`、僅影片。全部查詢均驗證完整筆數、第一筆類型及首張可見縮圖。表列毫秒中位數。

| 指標 | IMG A | IMG B | 僅影片 A | 僅影片 B |
| --- | ---: | ---: | ---: | ---: |
| 首頁送出至結果頁開始查詢 | 297 | 150 | 347 | 176 |
| 結果頁開始查詢至提交首批 | 197 | 237 | 164 | 155 |
| **首頁送出至提交首批** | **478** | **406** | **489** | **341** |
| 首頁送出至首張可點縮圖 pre-draw | 1,262 | 1,230 | 1,345 | 1,372 |
| 首頁送出至完整清單就緒 | 2,811 | 2,809 | 1,133 | 1,093 |
| 首頁送出至捲動區段同步回呼 | 2,826 | 2,825 | 1,184 | 1,198 |

首批中位數改善 15.1% 及 30.3%，保留 B。完整清單時間相近。圖片查詢的頁內等待增加 40 ms，影片縮圖 pre-draw 增加 27 ms，沒有證據表明解碼變快。B 的首頁至首批各輪範圍為 352–506、306–447 ms。A 的影片第四輪為 883 ms，已保留。樣本少且有波動，仍需實機驗證。優先追蹤 Activity 啟動、主執行緒佈局、首批回傳後等待綁定與 RenderThread。首批 SQL 本身僅約 9–10 ms，這組樣本不支持先加資料庫索引。

### 計時欄位及重跑

僅 Debug 從首頁帶入一次性單調時鐘編號，重新篩選及 Activity 重建不沿用。CSV 的 `createMs`、`contentMs`、`setupMs`、`queryMs`、`homeFirstMs`、`homeThumbPreDrawMs` 和 `scrollSyncedMs` 皆自首頁送出算起。空欄代表當時未量。其餘 `firstMs`、`readMs`、`readyMs` 從結果頁啟查起算。完整清單自首頁的時間是逐輪 `queryMs + readyMs` 後取中位數。`firstSqlMs` 自進入分頁方法起算，`syncMs` 包含來源核對，不能把這些欄位全部加總。pre-draw 尚未代表實際顯示幀。

在專用裝置安裝對應的 Plus Debug 和測試 APK，授予完整媒體讀權，先準備 [JPEG 測試相簿](search-performance.md) 與 160 支名稱不含 IMG 的影片。使用預設日期降冪、無分組。以下兩個案例各執行一次，依需要重複。只保存 `SearchPerf` 的數值紀錄。

```sh
pkg=org.iurl.litegallery
for mode in images videos; do
    adb shell am instrument -w -e homeCase "$mode" -e searchImages 100000 -e searchVideos 160 \
        -e class "$pkg.SearchPerformanceTest#homeSubmissionToFirstResults" \
        "$pkg.test/androidx.test.runner.AndroidJUnitRunner"
done
adb logcat -d -s SearchPerf:I
```

## Release 冷啟動

[逐次原始數據](p0-cold-launch.csv)使用上述同一台 4 GiB 模擬器、同一個已建索引和相同測試簽章。B 為前次搜尋版本，P0 為首批憑證與搜尋計時變更後版本。此處 B 與 Debug 首頁排程實驗的 B 為不同 APK。兩版皆為 Plus Release，以 B、P0、P0、B 四個區塊交錯安裝。每區塊先跑一輪暖身（0），再跑五輪。每輪先 `am force-stop`，取 `am start -W` 且 `LaunchState` 為 `COLD` 的 `TotalTime`。

| 版本 | 有效次數 | 範圍 | 中位數 |
| --- | ---: | ---: | ---: |
| 前次搜尋版 | 10 | 648–699 ms | 680 ms |
| 首批 P0 | 10 | 632–724 ms | 685 ms |

增加 5 ms（約 0.74%），在 3% 上限內。這不是首張縮圖呈現時間。當時尚未加入後續的權限、媒體來源與搜尋框還原修正。

加入後續修正及 Viewer 查詢復原後，以相同裝置配置及四區塊順序[重新量測](p0-cold-launch-final.csv)。此輪 B 的 10 次有效樣本為 647–688 ms，中位數 674.5 ms。P0final 的 10 次有效樣本為 629–738 ms，中位數 677.5 ms。**本輪增加 3 ms（0.44%），符合 3% 上限**。樣本間的波動大於中位數差異，不將兩輪合併或以此宣稱啟動變快。測試 APK 均使用測試主機的除錯金鑰簽名，無正式發佈簽章。

## 授權與媒體來源

- 首頁辨別完整、僅圖片、僅影片、部分選取和拒絕。單一類型有自己的索引版本前綴。部分選取可能在授權旗標相同時變動，重新進入前景會取消舊請求、清快取再載入。這種授權不使用未驗證的建庫預覽。Viewer 從背景返回時會關閉舊的本機檢視，交由來源頁重新查詢。參考 [Android 部分授權指南](https://developer.android.com/about/versions/14/changes/partial-photo-video-access)。
- 依 [MediaColumns 文件](https://developer.android.com/reference/android/provider/MediaStore.MediaColumns#RELATIVE_PATH)，相對路徑只用來分組。API 29 以上缺少 DATA 時，使用具體儲存區和類型組成的媒體 URI。這些列以 `mediastore-folder://` 加上儲存區和相對目錄作為應用程式內部的資料夾鍵。相同目錄如果部分列有 DATA、其餘沒有，可能分成兩組。缺少明確儲存區又沒有 DATA 時略過該列。未增加全庫掃描來改寫舊資料，既有索引中的舊推算路徑須等來源重新索引才會更換。
- 修改前的媒體查詢會接受「相對路徑與檔名一致」或「絕對路徑一致」的第一列。Viewer 刪除有 MediaStore ID 的本機檔案前，現在只接受一筆完整路徑與 ID 相符的結果，並比對可取得的大小和修改時間。找不到或有歧義就停止。單次操作的 `MediaRef` 不寫入資料庫。API 24–28 沒有具體儲存區資訊，跨重建持久身分另待驗證。
- 搜尋及相簿的詳細資料改用現有的唯一路徑索引。合併同一輪畫面請求，每批上限 128 筆，待查最多 512 筆，快取仍最多 1,000 筆。資料回來後比對路徑、ID、媒體類型、修改時間及已知大小。清空快取後，舊請求不能回填。相簿及搜尋用的六欄骨架、Room v4 主鍵、索引數量均未變更。

### Android 14 裝置授權測試

同一台 2,560 MiB 專用模擬器，Plus Debug 的 `MediaAccessRegressionTest` 直接讀取系統目前可查的照片和影片數。小於等於 32 筆時也比對兩種媒體的完整 ID 集合和兩個類型的搜尋結果。對有實體路徑的相簿抽樣解析第一筆，再透過具體 URI 開啟唯讀檔案。所有狀態均保留同一個 App 資料庫，沒有清除索引來避開舊資料。

| 權限 | 驗證結果 |
| --- | --- |
| 拒絕 | 能辨別 NONE，不能讀取先前的快取資料夾或其清單。未以此案驗證系統拒絕對話框 |
| 僅部分選取，零筆 | 首頁、索引及兩類搜尋為零，通過 |
| 僅影片／僅圖片 | 分別 160、100,000 筆，首頁與正式索引的分類及總數均相符 |
| 兩類完整／所有檔案 | 分別 100,160 筆，通過。測試後已還原所有檔案權限設定 |
| 系統選取 A、B、C | 用 Android 相片選擇器各選兩支影片。A 與 B 互斥，C 與 A、B 各交集一筆。每組只顯示當下可讀的兩筆，圖片搜尋為空。最後恢復完整授權，重新驗得 100,160 筆 |

每組間停止程序再更新權限，三組用相同清單的不同格子選取並核對實際交集。這涵蓋相同筆數的授權變動和已持久化的舊索引。尚未覆蓋同一程序內在 Viewer 停留或搜尋續載期間切換選取、未授權畫面短暫閃現、SAF 撤權和實體抽卡。

在專用裝置先配置目標權限再執行。參數 `accessCase` 可用 `NONE`、`LIMITED`、`VIDEOS`、`IMAGES`、`MEDIA`、`ALL_FILES`。例為選取兩支影片。

```sh
pkg=org.iurl.litegallery
adb shell am instrument -w -e accessCase LIMITED -e expectedRows 2 \
    -e class "$pkg.MediaAccessRegressionTest" "$pkg.test/androidx.test.runner.AndroidJUnitRunner"
```

## 低記憶體與長測

專用 Android 14 x86_64 AVD 只啟動一台。要求 2,048 MiB，模擬器自動調高至 2,560 MiB，裝置回報 MemTotal 2,534,116 KiB，應用程式 Java heap 上限 192 MiB。與前面的 4 GiB 冷啟動、首頁計時分開。計時期間沒有同機編譯。

首輪在完成 52 輪後等待單筆結果逾時。日誌顯示系統在 Viewer 前景時回收首頁及搜尋頁，回到新建的搜尋頁後只出現原查詢的十萬筆。舊版搜尋框展開後延遲到下一輪主執行緒才恢復輸入，在此期間忽略送出事件。修正為同步恢復輸入，延後的工作只處理焦點。測試也改為等待真實搜尋框完成佈局才送出，另在重建後第一個可見幀送出新查詢測試還原時序。

第二次在 246 輪後等待 Viewer 補齊結果逾時。回收搜尋頁時尚未讀完後續批次，原本的生命週期工作隨之取消。現在只在提早開圖時交接查詢、排序、存取範圍和當次索引修訂號。若來源 Activity 被系統銷毀且原快照已不存在，Viewer 最多重查一次。原查詢仍有效時不重查。重查前後均須核對授權及索引修訂，交接清單前再檢查選取項目的完整路徑、ID 和位置。部分選取、手動關閉、切換查詢、缺少交接物件和程序重建均不走此路徑。沒有把結果陣列放入 Intent、Bundle 或額外常駐快取。

另在專用模擬器開啟「不保留活動」後重啟，使用 `SearchSoakTest#recoverAfterSearchOwnerIsDestroyed` 暫停第一頁後的續載。此測試刻意不用 AndroidX ActivityScenario，因它會拒絕這項裝置設定。只寫入設定而未重啟的嘗試沒有銷毀來源頁，等待逾時。重啟後確認原工作被取消、`viewerRecovery=1` 出現一次，十萬張完成後仍停在第二張、可滑到鄰圖並返回修改查詢。測後恢復設定並再次重啟。

用 [search-soak.sh](../scripts/search-soak.sh) 在已建索引、授予完整讀取的測試裝置執行。搜尋模式循環進入搜尋頁、提早開圖、等待全部結果、滑到鄰圖、返回、快速換條件、驗證一筆及零筆、清除結果，再回相簿開圖。對照組每輪兩次都從相簿進入 Viewer。腳本只擷取測試計數，不清除媒體、偏好或既有日誌。

```sh
bash scripts/search-soak.sh search 1800 100000 300
bash scripts/search-soak.sh browse 300 100000 60
```

### 長測結果

| 項目 | [搜尋與相簿](p0-search-soak.csv) | [純相簿短對照](p0-browse-soak.csv) |
| --- | ---: | ---: |
| 時間及完成輪數 | 1,802 秒，507 輪 | 303 秒，91 輪 |
| 完整清單前開啟搜尋結果 | 507 次 | 不適用 |
| 活動期間定時取樣的 PSS 範圍 | 214.6–279.3 MiB | 195.6–273.8 MiB |
| 結束時 PSS | 214.6 MiB | 280.2 MiB |
| 靜置 45 秒 PSS | 208.6 MiB | 243.9 MiB |
| 再要求 GC 後 PSS | 199.5 MiB | 236.3 MiB |
| 要求 GC 後 Java／Native 配置 | 60.8／44.8 MiB | 104.3／43.2 MiB |
| 靜置及要求 GC 後的已關閉 Activity 弱參照數 | 5 → 0 | 9 → 0 |
| 結束時 ART 累計 GC 次數 | 1,632 | 353 |

搜尋組每 5 分鐘取樣，對照組每分鐘取樣。搜尋最後三個定時樣本的 PSS 為 279.3、262.7、214.6 MiB。測試中各組 PID 都維持相同，未見 OOM、ANR、錯圖或失效的搜尋快照被沿用。一般設定下的 Logcat 亦觀察到至少五次 Viewer 復原查詢。腳本已指定執行 `repeatInOneProcess`，避免將需強制回收設定的獨立測試一併計入。長測首次收集時跑了整個類別，獨立測試因未設定參數而略過，收集器只接受一項測試，已從該次完整取樣紀錄重新匯出 CSV。

取樣範圍不表示實際峰值。第二次中斷前曾量到 Java heap 179.3 MiB，後續系統回收紀錄曾降回約 64 MiB，192 MiB 上限仍有壓力。弱參照只計測試主動關閉的畫面，不能涵蓋系統回收的所有畫面、Job、Glide 及播放器。長測以圖片為主，兩組長度和取樣頻率不同，無法依兩組結束值判定搜尋比較省記憶體。尚需更低頻取樣、等長對照及實機回歸。

## 首屏縮圖分段

[30 次原始計時](p0-thumbnail.csv)。同一台 2,560 MiB AVD、Plus Debug、已建索引。每個情境重開程序，先暖身一輪再取五輪中位數，未清除磁碟快取。以下單位為毫秒。首頁和一般相簿從 Activity 建立前的測試回呼起算。搜尋從首頁點擊前起算。兩種起點不可直接相比，也不要與上面的 4 GiB 排程 A/B 數據合併。

| 情境 | Activity 建立完成 | 首批提交 | 首列附加 | 首列縮圖佈局 | 可見圖片資源就緒 | pre-draw | 幀提交回呼 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 首頁封面，影片 | 211 | — | 862 | 875 | 1,085 | 1,112 | 1,137 |
| 十萬張圖片相簿 | 245 | — | 1,022 | 1,030 | 1,591 | 1,633 | 1,721 |
| 160 支影片相簿 | 238 | — | 961 | 975 | 1,675 | 1,705 | 1,843 |
| 首頁搜尋 IMG | 179 | 471 | 555 | 566 | 1,188 | 1,231 | 1,382 |
| 首頁僅影片 | 224 | 402 | 505 | 512 | 1,339 | 1,378 | 1,471 |

- `FirstThumbnailProbe` 只在測試 APK 中註冊 Activity、RecyclerView、Glide 和畫面回呼。首列附加在綁定後。就緒時間選首個可見、可點且持有點陣圖的格子，其資源回呼可能屬於另一個格子。幀提交是對應的 `registerFrameCommitCallback` 回呼，不能代替面板實際呈現時間。
- 首頁、圖片相簿和 IMG 的有效輪次皆由 Glide 回報 `RESOURCE_DISK_CACHE`。影片相簿均為 `MEMORY_CACHE`。影片搜尋四次為記憶體快取，一次為資源磁碟快取。即使是記憶體命中，仍包含取得可用尺寸、工作排程、其他格子和主執行緒等待。
- 逐輪算「可見圖片就緒減首列佈局」再取中位數，依序為 218、561、688、680、831 ms。就緒至 pre-draw 為 28、46、30、42、38 ms。接著至幀提交回呼為 26、77、133、139、109 ms。不能把第一段當純解碼時間。建議下一輪用 Perfetto 對齊主執行緒、RenderThread、Glide 執行緒、冷快取和影格呈現，再評估調整首屏請求數。本輪保留原預載距離和縮圖尺寸。

API 29 以上的硬體加速測試裝置，在前述 `homeSubmissionToFirstResults` 指令增加 `-e traceThumb true` 即可重跑搜尋。首頁及相簿組用同一套樣本和以下指令。

```sh
pkg=org.iurl.litegallery
for mode in home albumPhotos albumVideos; do
    adb shell am instrument -w -e thumbCase "$mode" \
        -e class "$pkg.SearchPerformanceTest#homeOrAlbumFirstThumbnail" \
        "$pkg.test/androidx.test.runner.AndroidJUnitRunner"
done
adb logcat -d -s ThumbPerf:I
```

## 驗證範圍與重跑方式

本機只編輯及檢查程式碼，Gradle 與模擬器都在專用遠端 VM 執行。單元測試跑完整的 Core Debug 275 項、Plus Debug 362 項，零失敗、錯誤或略過。兩版 Debug、Release APK 和 Debug Android 測試 APK 建置成功。用 `aapt` 檢查 APK，Core 無 INTERNET 或 ACCESS_NETWORK_STATE，Plus 包含兩者。兩版都引用原有備份規則，雲端備份及裝置移轉均排除私有偏好。

| 裝置測試 | 本輪結果 |
| --- | --- |
| `CredentialMigrationTest` | Android 14 實際 Keystore。獨立假資料先遷移，強制停止程序，再啟動另一輪讀回。磁碟內容無明文密碼欄位、重啟後可解密，兩輪通過 |
| `NetworkCredentialUiTest` | 使用測試客戶端模擬連線成功及無法取得加密金鑰。實際輸入、按儲存、檢查錯誤對話框並選僅本次連線。驗證未改偏好且關閉後失效，通過 |
| `NetworkDirectorySearchTest` | SMB、NFS 各兩案，已載入目錄篩選與未快取結果不產生額外網路讀取，通過 |
| `NetworkPlaybackTest` | 使用[既有播放樣本](network-playback.md)與本機迴路分享，SMB、NFS 各一案通過。僅功能回歸，未重跑限速比較 |
| `SearchPerformanceTest` | `openFromGridBeforeSecondPage` 凍結實際結果頁第二批，首批 128 筆時點第二張。比對 Viewer 路徑及可見圖片後才釋放，補滿十萬張時仍是同一張及位置。另測複合篩選旋轉與新查詢取代，首頁資料夾篩選與重建後第一個可見幀立刻送出新查詢，四案通過 |

新增的單元測試以不同目錄、不同類型、相同 ID 及缺少 DATA 的假資料驗證。另測多筆或失效匹配拒絕操作、快取改名和移除、換頁及授權重設後不接受舊回呼、快速捲動只保留最近待查項目。Room 測試以 `EXPLAIN QUERY PLAN` 核對批次查詢使用現有的 `index_media_items_path`。Robolectric 的無儲存區環境曾使系統的所有檔案權限檢查拋出例外，現已改為只依可驗證的媒體讀取權限判斷。

單元測試另以替身驗證錯誤金鑰、金鑰不可用、兩種密碼欄位並存、重複 ID、併發寫入、舊版編輯覆蓋防護及提交回傳失敗。金鑰失效與實際磁碟故障沒有在真機製造。網路錯誤訊息已縮減為操作類別，第三方元件在各種故障下的完整日誌稽核仍待驗。SMB 的測試伺服器使用訪客分享，需再以有密碼的實際 NAS 確認登入、修改、切換帳號與過期憑證。

```sh
bash gradlew :app:testCoreDebugUnitTest :app:testPlusDebugUnitTest \
    :app:assembleCoreDebug :app:assemblePlusDebug \
    :app:assembleCoreDebugAndroidTest :app:assemblePlusDebugAndroidTest \
    :app:assembleCoreRelease :app:assemblePlusRelease
pkg=org.iurl.litegallery
runner="$pkg.test/androidx.test.runner.AndroidJUnitRunner"
adb shell am instrument -w -e credentials seed -e class "$pkg.CredentialMigrationTest" "$runner"
adb shell am force-stop "$pkg"
adb shell am instrument -w -e credentials reopen -e class "$pkg.CredentialMigrationTest" "$runner"
adb shell am instrument -w -e class "$pkg.NetworkCredentialUiTest" "$runner"
adb shell am instrument -w -e searchImages 100000 \
    -e class "$pkg.SearchPerformanceTest#openFromGridBeforeSecondPage" "$runner"
```

使用無既有網路設定的專用測試裝置，安裝配對的 Plus Debug 及 Android 測試 APK。UI 測試遇到已有伺服器的裝置會略過。單元測試不需連線 NAS。播放及目錄測試另依網路播放文件準備 SMB 與 NFS 樣本並傳入 `-e share smb` 或 `-e share nfs`。

後續的[網格與低記憶體驗證](first-screen-performance.md)保留本輪以後的首屏數據，以及低頻長測發現的一般相簿 OOM 和復原測試。

更新的[記憶體與媒體來源驗證](p0-memory-and-sources.md)另記錄等長純瀏覽和搜尋、Android 14／16 同程序部分授權、降權重啟及虛擬卡掛載測試。

## 此版結束時尚未驗收

- 更低頻的記憶體對照、保留鏈、真實低記憶體裝置、實機首幀、解碼及畫面繪製分解。
- 同程序部分授權內容更換、實際多儲存區與媒體身分，Viewer 真實改名、移動、刪除和還原。
- 完整資料規模矩陣、首次建索引及一般捲動 P95 回歸。兩種從首頁送出的常見搜尋仍超過 200 ms。
- 本輪未變更 Room schema 或啟動後續 P1、P2 功能。若安全修補需先行發布，可獨立取用網路儲存和登入相關變更，保留首頁計時與排程 A/B 的獨立驗收。
