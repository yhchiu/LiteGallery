# P0 記憶體、部分授權與多儲存區驗證

2026-12-28 ・ [穩定性與安全性](plans/2026-12-28-01-stability-and-security.md) ・ [前次首屏及低記憶體驗證](first-screen-performance.md)

## 純瀏覽也可重現記憶體不足

前次修正 Viewer 失去來源頁面後的全量讀取，搜尋組通過 514 輪，但一次 GC 後仍使用 157.3 MiB Java heap。本次先用與該組完全相同的應用及測試 APK，比對 SHA-256、十萬筆 Room 與 MediaStore、完整圖片和影片讀取權、主儲存區、既有磁碟快取及取樣頻率。每輪從首頁進入相簿兩次，點第二張、等十萬筆齊全、滑到第三張再返回。沒有搜尋。

[首次純瀏覽的取樣](p0-browse-oom.csv)在 600.65 秒已有 195 輪，當時 Java heap 約 50.3 MiB。約第 1,106 秒，`MediaIndexDao_Impl.skeletonPage` 透過 `CursorWindow.getString` 分配 32 bytes 時遇到 OOM，未完成 30 分鐘。ART 在 15:50:13 曾回收到 66 MiB，15:50:22 已達到 192 MiB 上限。這次沒有證據顯示故障需要搜尋或上一版的全量讀取路徑。堆疊裡的字串配置是失敗點，單看這一行無法判斷誰持有其餘物件。

### 完整記憶體快照

在遠端專用 VM 內另外執行約 70 秒的純瀏覽診斷。取得操作結束樣本後，以 `am dumpheap` 取樣，再以 `am dumpheap -g` 要求 GC 後取樣。僅對測試 App 取樣。使用 SDK 的 `hprof-conv` 和離線物件統計，完成後已從模擬器、VM 刪除原始及轉換後的 HPROF。專案只保存[類別計數](p0-browse-heap.csv)，不含圖片、路徑、使用者文字或個別物件內容。

| 診斷 | 原 APK | 清單修正 APK |
| --- | ---: | ---: |
| 操作時間，秒 | 70.72 | 71.98 |
| 完成輪數 | 21 | 23 |
| 取樣前 Java heap，MiB | 154.2 | 39.5 |
| 首份快照中的媒體骨架 | 700,000 | 100,000 |
| 首份快照中的分組媒體列 | 700,000 | 400,000 |
| 首份快照中的字串 | 1,499,541 | 299,478 |
| 要求 GC 後的媒體骨架 | 100,000 | 100,000 |
| 要求 GC 後的舊相簿、Viewer Activity | 0、0 | 0、0 |

- 這是壓力診斷。原版首輪 20 輪、約 89.9 MiB，第二輪才超過取樣門檻 100,000 KiB。修正版直接取第一輪。兩案均有額外 GC 和暫停，不能當作平均用量或峰值的 A/B 估計。修正版快照取自加入磁碟事件處理前的中間版。
- CSV 的 `count` 包括尚未回收的物件。`reached` 由列出的 GC roots 及靜態欄位沿物件引用遍歷，跳過 Reference 的 referent。這是輔助分析，沒有計算精確 retained size。位元組欄位是轉換格式的資料長度，不含 ART 額外開銷。低於輸出門檻且未列出的分組列不填零。
- 原版首份快照的 70 萬個骨架中，這項遍歷只找到十萬個可達。除了 `FolderMediaRepository` 的完整快照，主執行緒訊息佇列中捲軸的回呼也曾透過 View 的 Context 指向 Viewer 及其 adapter 的兩個大型參照陣列。清單修正後兩個陣列不再出現在這條鏈上。兩版要求 GC 後的主要大型清單均只剩可重用的相簿快照。其餘待回收物件不能全算作洩漏，也無法由這組另行重現的快照還原前次長測最後 157.3 MiB 的全部內容。

### 如何降低配置壓力

1. [相簿](../app/src/main/java/org/iurl/litegallery/FolderViewActivity.kt)、[搜尋](../app/src/main/java/org/iurl/litegallery/GlobalSearchResultsActivity.kt)和 [Viewer](../app/src/main/java/org/iurl/litegallery/MediaViewerActivity.kt) 銷毀時卸下 adapter、丟棄其大型陣列和路徑索引，並釋放畫面持有的清單參照。沒有清空其他畫面仍在使用的共享資料。
2. [FolderMediaRepository](../app/src/main/java/org/iurl/litegallery/FolderMediaRepository.kt) 沿用原有兩份快照及五分鐘期限。完整的 Room 讀取才帶來源版本、世代及已發布修訂號。[MediaIndexRepository](../app/src/main/java/org/iurl/litegallery/MediaIndexRepository.kt) 驗證系統檢查點、同步紀錄、資料夾、順序、總數及修訂號，全部相符才重用原來的六欄骨架。Viewer 交接必須是同一個清單物件才保留標記。
3. 僅重用原始日期降冪的完整資料。換排序後仍可套用新的顯示排序。手動重整、部分選取、多儲存區、已修改、刪除及替換的快照不走這個捷徑。授權範圍是來源版本的一部分。未增加常駐媒體庫、資料庫索引、第三方依賴或定時清理，也不在正式 App 強迫 GC。
4. 實際資料夾使用日期分組，前幾個畫面可先用平面網格。暖快照可能讓標題比縮圖先完成。測試改以媒體索引尋找第二張，兩種 adapter 都繼續驗證原檔名、Viewer 位置及鄰圖。分組列仍會在建構畫面時產生，這次只消除重複建立相同檔名、路徑和骨架的主要成本。

## 同版等長對照

使用同一台遠端 KVM Android 14 x86_64 AVD、2,560 MiB RAM、192 MiB heap、四個 vCPU、720 × 1280、320 dpi、SwiftShader 及已建索引的十萬張 JPEG。這兩組使用相同的 Plus Debug APK 及測試 APK，也和授權及掛載修正後的測試版逐位元組比對相同。每輪各啟動 Viewer 兩次。[純瀏覽](p0-matched-browse.csv)兩次都從相簿進入。[搜尋](p0-matched-search.csv)第一次搜尋並提前開圖，回來後快速換條件、比對一筆與零筆、清除，再從相簿開圖一次。

**兩組均通過。** 純瀏覽 1,801.14 秒、764 輪，搜尋 1,801.06 秒、571 輪。共 2,670 次開圖，571 次搜尋開圖皆早於完整清單提交。每組使用獨立且全程相同的 PID，未見 OOM、ANR、重啟或測試斷言失敗。每十分鐘取樣一次，結束後靜置 45 秒，再要求一次 GC。與快照診斷分開執行。

| 組別 | 時間 | 輪數 | PSS，MiB | Java heap，MiB | Native heap，MiB | 累積 GC | 已關閉但弱參照仍可讀的畫面 |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 瀏覽 | 10 分 | 227 | 208.0 | 50.4 | 55.3 | 202 | 19 |
| 瀏覽 | 20 分 | 489 | 390.2 | 175.3 | 132.4 | 450 | 103 |
| 瀏覽 | 30 分 | 764 | 227.7 | 60.3 | 67.0 | 712 | 21 |
| 瀏覽 | 靜置 | 764 | 225.9 | 60.4 | 65.5 | 712 | 21 |
| 瀏覽 | GC 後 | 764 | 205.0 | 50.2 | 46.5 | 713 | 0 |
| 搜尋 | 10 分 | 178 | 360.9 | 129.5 | 144.7 | 366 | 114 |
| 搜尋 | 20 分 | 373 | 218.7 | 55.4 | 59.7 | 775 | 8 |
| 搜尋 | 30 分 | 571 | 244.5 | 70.6 | 74.7 | 1,177 | 28 |
| 搜尋 | 靜置 | 571 | 242.9 | 70.6 | 73.0 | 1,177 | 28 |
| 搜尋 | GC 後 | 571 | 211.4 | 44.7 | 60.3 | 1,178 | 0 |

- 修正前後的前十分鐘瀏覽分別完成 195、227 輪，GC 次數 624、202。修正後觀察到相同來源首次用 Room，後續重開沿用已驗證的快照。以上只涵蓋重複開啟同一個相簿，跨相簿切換及索引頻繁變動時命中率可能低很多。
- 兩組三個定時樣本都沒有連續上升。純瀏覽第 20 分鐘的 Java heap 已佔上限約 91%，期間 ART 曾在一次配置觸發的 GC 後仍使用 183 MiB，約 1.4 秒後再回收 155 MiB、降到 36 MiB。搜尋組曾記到 114 個已關閉的畫面弱參照仍可讀，後續降到 8 個。兩組靜置期間均未觸發 GC，最後要求 GC 後計數均為零。
- 這些數據支持重複配置造成壓力，尚未證明所有峰值都已消除。PSS 還包含 Native、圖形、共享記憶體等，不能用 192 MiB Java heap 上限判斷 PSS 是否超標。兩組時長相等，完成的開圖數、GC 時機、查詢和頁面工作量不同，不能以最終 Java heap 或單次 PSS 判定搜尋比較省記憶體。
- 若快照重用造成一致性問題，停用 [MediaScanner](../app/src/main/java/org/iurl/litegallery/MediaScanner.kt) 傳入的快照，保留來源檢查、分頁載入和畫面釋放。若磁碟事件處理需調整，先隱藏受影響的內容再驗證來源，不以顯示舊結果代替重查。

## 真實授權與儲存區切換

[MediaSourceTransitionTest](../app/src/androidTest/java/org/iurl/litegallery/MediaSourceTransitionTest.kt) 僅在明確給定 `accessScreen` 時執行。兩台獨立測試 AVD，API 34 及 36。主儲存區放六個不同純色的 96 × 96 PNG。API 34 額外掛載由 Android vold 管理的虛擬公用儲存區，放兩個相對目錄和檔名與主儲存區完全相同、像素不同的 PNG。媒體由外部測試工具建立，LiteGallery 不擁有檔案。測試工具從系統選擇器或設定頁操作，App 沒有新增修改授權或掛載的權限。

測試從 App 的 ContentResolver 取得目前可讀集合，比對切換前後的 PID、總數及交集。首頁檢查統計及各資料夾封面路徑，搜尋及相簿核對畫面完整路徑集合、已載入的第一格像素，Viewer 核對所選照片的像素。首頁及搜尋另比對已發布的 Room 列、具體儲存區 URI、縮圖模型 URI 及解碼內容。恢復後記錄 pre-draw 當下可見 adapter 的路徑，檢查是否有已失去存取權的列。這個檢查不包含系統最近任務快照、合成器中的所有像素或不可見列。

### 同一程序下的選取內容

| 系統與操作 | 可讀張數 | 交集 | 結果 |
| --- | ---: | ---: | --- |
| Android 14，首頁首次選取 | 0 → 2 | 0 | 通過 |
| Android 14，Viewer 暫停時再選 | 2 → 3 | 2 | 關閉舊 Viewer，回到原相簿並刷新 |
| Android 14，搜尋首批後追加 | 3 → 4 | 3 | 取消舊工作，完整新搜尋通過 |
| Android 14，資料夾追加 | 4 → 5 | 4 | 通過 |
| Android 14，首頁再加入兩張卡上照片 | 5 → 7 | 5 | 通過，並核對同名檔案 |
| Android 16，首頁首次選取 | 0 → 2 | 0 | 通過 |
| Android 16，搜尋首批後替換全部 | 2 → 2 | 0 | 舊工作取消，舊結果未重新發布 |
| Android 16，資料夾只保留一張 | 2 → 2 | 1 | 通過 |
| Android 16，Viewer 及首頁分別全部替換 | 2 → 2 | 0 | 各自通過 |
| Android 16，搜尋首批後清空 | 2 → 0 | 0 | 顯示空結果且 Room 為零筆 |
| Android 16，恢復照片與影片完整讀權 | 0 → 6 | 0 | 首頁、索引及可開啟項目相符 |

- API 34 的這份系統映像透過 App 重新要求選取時會追加。第一次預期兩張替換為兩張，實測四張且交集兩張，原預期失敗。API 36 透過系統設定中的「有限存取」編輯原選取，才測到同數量且互斥的替換。查詢續載案僅在 Debug 測試將首批設為一筆，暫停真正的生產端。正式版本仍為 128 筆。
- 另一個失敗案例在 Android 14 的權限視窗只觸發 `onPause` 和 `onResume`。原 Viewer 直到手動返回仍未關閉，且當次選擇實際從六張增為八張。現在部分選取的本機 Viewer 於暫停時遮住內容，返回時結束舊檢視，由來源頁重查。代價是部分授權下，即使系統對話框未實際更改選取，也可能回到來源頁。完整授權及 NAS 不走這個分支。
- 降權未必能保持同一 PID。API 34 撤銷所有檔案存取權時，系統退出紀錄為 `KILL UID`，撤銷部分讀權時為 `PERMISSION CHANGE`。API 36 在設定從完整改為有限時也終止程序，原因為 `PERMISSION CHANGE`。測試 runner 顯示程序結束，這幾次不計作同程序通過。API 36 重新選取兩張後以 [MediaAccessRegressionTest](../app/src/androidTest/java/org/iurl/litegallery/MediaAccessRegressionTest.kt) 重新開啟，保留原資料庫，確認沒有繼續顯示先前的六張。

### 多儲存區

舊版在設定頁期間卸載測試卡，系統可讀八張降為六張。首頁雖已把六張寫入 Room，等候畫面更新仍逾時。搜尋最後顯示正確結果，但 pre-draw 檢查見到舊列。兩案均記為失敗。

[LocalVolumeChanges](../app/src/main/java/org/iurl/litegallery/LocalVolumeChanges.kt) 在本機畫面存續期間共用一個動態接收器，最後一頁銷毀時解除註冊。掛載和卸載時清除可能失效的快照及詳細資料，隱去舊內容、取消舊請求。背景畫面等到恢復再讀。一般相簿依來源根目錄或虛擬資料夾的儲存區名稱判斷，避免相同相對目錄誤判。卸載時受影響的本機 Viewer 會退出，跨相簿搜尋的 Viewer 採保守關閉。

| Android 14 真實掛載事件 | 可讀張數 | 結果 |
| --- | ---: | --- |
| 完整媒體讀權，首頁卸載及重掛 | 8 → 6 → 8 | 兩案通過 |
| 完整媒體讀權，搜尋卸載及重掛 | 8 → 6 → 8 | 兩案通過，未見失效路徑進入恢復後的 pre-draw |
| 完整媒體讀權，卡上資料夾及 Viewer 分別卸載 | 8 → 6 | 原卡相簿為空，Viewer 返回相簿 |
| 部分選取，首頁卸載、搜尋重掛 | 7 → 5 → 7 | 可見集合與系統一致 |

此處使用真實 Android 掛載、卸載與 MediaStore 更新，媒體內容為合成測試檔。模擬器的兩個儲存區並未產生相同數字 ID，重複 ID 與缺 DATA 仍只有獨立測試。實體抽卡、壞卡、非正常移除、同時掛多張卡、SAF 撤權及其他 API 版本尚不能從這組結果推論。現階段沒有改 Room 主鍵的實測理由。

## 效能回歸與建置

在同一台十萬張 Android 14 低記憶體 AVD 上，Grid 為前次網格與 Viewer 修正 APK，Access 為本次最終 APK。冷啟動以測試機金鑰簽署 Plus Release，沿用 [am start -W 計時方法](first-screen-performance.md#程序重建與-release-冷啟動)，確認每次均為冷啟動。每次安裝後暖身一次，再取五次有效 `TotalTime`。每組四個安裝區塊，兩版各十輪。

| 冷啟動順序 | Grid 中位數 | Access 中位數 | 變化 |
| --- | ---: | ---: | ---: |
| [Grid → Access → Access → Grid](p0-source-cold.csv) | 553 ms | 525.5 ms | −5.0% |
| [Access → Grid → Grid → Access](p0-source-cold-mirror.csv) | 528 ms | 539.5 ms | +2.2% |
| 每版合併 20 個有效樣本再取中位數 | 528 ms | 531.5 ms | +0.7% |

第一組緊接模擬器重啟，第一區塊較慢。交換順序後方向反轉，兩組均符合退步不超過 3% 的條件。只判定這台裝置上的回歸門檻通過。另確認新版 Release 從首頁可實際點入相簿。

[十萬張首頁搜尋](p0-source-search.csv)使用相同的測試 APK，兩個 Plus Debug 版本先各暖身一次，再交替先後順序測六輪 `IMG`。從首頁送出到結果網格首批提交，原版中位數 185 ms（178–210，4/6 在 200 ms 內），新版 180.5 ms（157–193，6/6 在 200 ms 內）。每次檢查首批 128 筆、最終十萬筆、21 頁與可見縮圖。此指標不代表第一張縮圖已實際上屏。後續已在同一組 APK 上[重測首次建庫與一般捲動 P95](p0-browsing.md#十萬張照片的效能回歸)，並另做三個十萬張相簿輪替及本機影片長測。

- Core 與 Plus 的 Debug、Release、Debug Android 測試 APK 均建置成功。Core 單元測試 286 項、Plus 373 項，全數通過且無略過。兩種 Core APK 都未宣告網路及網路狀態權限。所有 Android 建置與裝置測試均在遠端 VM 執行。
- [快照測試](../app/src/test/java/org/iurl/litegallery/FolderMediaRepositoryTest.kt)檢查來源版本、世代、修訂、順序、筆數、快照交接及異動失效。[磁碟事件測試](../app/src/test/java/org/iurl/litegallery/LocalVolumeChangesTest.kt)檢查目錄邊界、虛擬資料夾、前背景及解除註冊。另測普通與分組 adapter 卸下後清單和索引均為空。
- Plus Debug 七項搜尋操作回歸、硬體縮圖裁切、強制銷毀相簿頁和搜尋頁後的 Viewer 復原均通過。「不保留活動」設定已還原。兩台新增的小型測試 AVD 已刪除，原本的十萬張基準 AVD 保留。

## 重跑方式

### 授權及多儲存區

在專用的乾淨 AVD 安裝相同建置的 Plus Debug 和測試 APK。保持預設的日期降冪網格。由 App 以外的測試工具在 `Pictures/LiteAccess` 建立 6 個不同純色、96 × 96、檔名以 `LG_fixture_` 開頭的 PNG，再讓 MediaStore 收錄。第二個儲存區放同一相對路徑、同名而顏色不同的兩張。測試限制整台裝置最多 24 張圖片，並檢查檔名、位置與尺寸。不要套用到個人相簿。

在 Android 16 先授予其中兩張。以下指令在搜尋顯示首筆後等待，另從系統設定的應用程式權限管理編輯選取，在 100 秒內改選另外兩張、確認並返回。認定通過須有 `OK (1 test)` 及當次程序的 `verified=1`。其他選取案更改 `nextCount` 和 `overlap` 即可。移除 `pausePage` 可檢查完整結果。使用 `-e requestPicker true` 會從測試中的頁面呼叫系統授權視窗，用來重現 Android 14 只暫停 Viewer 的情境。

```sh
pkg=org.iurl.litegallery
runner="$pkg.test/androidx.test.runner.AndroidJUnitRunner"
adb shell am instrument -w -e accessScreen search -e pausePage true \
    -e nextCount 2 -e overlap 0 -e class "$pkg.MediaSourceTransitionTest" "$runner"
adb logcat -d -s SourceCheck:I | tail -3
```

多儲存區用 Android 14 的獨立空白 AVD，以 `sm set-virtual-disk true` 建立測試磁碟，確認新增的磁碟確實是空白虛擬磁碟後，將它設為公用儲存區。使用 `sm list-volumes all` 確認狀態，不硬編碼磁碟或 volume ID。授予完整媒體讀權後執行下例。等到 `SourceCheck` 記錄 `ready`，開系統設定暫停 App，在設定中卸載測試卡，確認系統可讀六張後返回。重掛案在首頁或搜尋使用 `nextCount 8` 及 `overlap 6`。參數是全裝置可讀集合的數量。指定 `folder` 或 `viewer` 時畫面另依所選資料夾過濾。

```sh
pkg=org.iurl.litegallery
runner="$pkg.test/androidx.test.runner.AndroidJUnitRunner"
adb shell am instrument -w -e accessScreen viewer -e accessFolder card \
    -e nextCount 6 -e overlap 6 -e class "$pkg.MediaSourceTransitionTest" "$runner"
```

### 記憶體

依[大型相簿基準](large-album-performance.md)建立十萬張測試 JPEG。執行 [IndexedAlbumTest](../app/src/androidTest/java/org/iurl/litegallery/IndexedAlbumTest.kt) 核對完整性，確認「不保留活動」關閉、圖片與影片完整授權、沒有額外儲存區。每組各用新的 instrumentation 程序，依序執行，不同時編譯、擷取快照或反覆輪詢 dumpsys。

```sh
bash scripts/search-soak.sh browse 1800 100000 600
bash scripts/search-soak.sh search 1800 100000 600
```
