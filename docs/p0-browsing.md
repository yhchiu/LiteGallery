# P0 大型相簿與本機影片驗證

2026-12-28 ・ [穩定性與安全性](plans/2026-12-28-01-stability-and-security.md) ・ [純瀏覽與搜尋等長對照](p0-memory-and-sources.md)

後續的[大型相簿配置量與捲動複測](p0-album-tuning.md)新增兩相簿對照、三次回收及固定距離捲動，並記錄修改後的結果。下列數字為修改前的測量。

**結論**　首次建庫及長滑符合 5% 上限。短滑合併兩種安裝順序後的 P95 中位數從 44 變為 48 ms，退步 9.09%，尚未通過。跨相簿和本機影片各完成半小時。跨相簿一次 GC 後 Java heap 仍占上限約 77%，不宜結束 P0。

本輪只改測試、腳本與文件。遠端建置 Core、Plus 的 Debug、Release 及兩個 Android 測試 APK，確認 Core 的 Debug、Release 均沒有網路和網路狀態權限。結束模擬器後以 `--rerun` 重跑 Core 286 項、Plus 373 項單元測試，全部通過，無略過。裝置測試使用 Plus Debug。最後一版測試 APK 在純照片環境重跑搜尋及純瀏覽短測，另確認搜尋來源頁被強制銷毀後能復原。回到原始 AVD，再次確認新增的測試相簿均已移除、系統設定已還原、十萬筆索引與 MediaStore 相符。

## 十萬張照片的效能回歸

沿用前次低記憶體 Android 14 x86_64 AVD，配置 2,560 MiB、四個 vCPU、192 MiB Java heap、SwiftShader、720 × 1280、320 dpi，停用系統動畫。測試期間沒有同機編譯、抓取堆積快照或執行其他模擬器。完整媒體授權、主儲存區、預設日期降冪，只有 `Pictures/LiteGalleryBench` 十萬張 JPEG。先用 [IndexedAlbumTest](../app/src/androidTest/java/org/iurl/litegallery/IndexedAlbumTest.kt) 比對 Room 與 MediaStore，再測捲動，接著測首次建庫。

比較[前次效能回歸](p0-memory-and-sources.md#效能回歸與建置)使用的兩個 Plus Debug APK。CSV 的 `before` 是 Grid，已含縮圖及 Viewer 復原修正，SHA-256 前 12 碼 `88676799562e`。`updated` 是 Access，含清單釋放、快照重用、授權與掛載修正，前 12 碼 `f27db7aadc51`。兩組共用測試 APK `f4cda20bcd07`。每版每項先暖身一次，保留在第 0 輪，不列入統計。之後逐輪交替安裝順序，保留 App 資料，每個測項都重新啟動 instrumentation。

### 首次建立索引

[建庫原始資料](p0-source-index.csv)每版 20 輪。每次建立新名稱的空白 Room 資料庫，從建立實例前計時到 `getFolders()` 返回。事後驗證唯一相簿、圖片數及索引筆數，關閉並刪除測試資料庫。計時不含產生檔案或系統媒體掃描，作業系統檔案快取沒有清除。P95 採最近順位法，20 次依耗時由小到大排序取第 19 次。

| 版本 | 最短，ms | 中位數，ms | P95，ms | 最長，ms |
| --- | ---: | ---: | ---: | ---: |
| Grid | 13,612 | 13,942 | 14,613 | 14,742 |
| Access | 13,660 | 13,892.5 | 14,350 | 14,352 |

中位數減少 0.36%，P95 減少 1.80%。通過 5% 回歸門檻。20 輪只足以做這一組回歸檢查，尾端仍會受個別樣本影響。

### 捲動

[第一組原始資料](p0-source-scroll.csv)每版短滑和長滑各十次有效測量。[P0RegressionTest](../app/src/androidTest/java/org/iurl/litegallery/P0RegressionTest.kt) 等完整清單、兩秒靜置，重設 `gfxinfo`。每次手勢 60 ms，之後等 300 ms。短滑上下各十次，長滑各三十次，結束後等一秒。以每輪幀時間 P95 的中位數判斷 5% 上限。P99 與捲動距離也各取中位數。慢幀率依總幀數加權。

| 手勢 | 版本 | P95，ms | P99，ms | 慢幀／總幀 | 慢幀率 | 捲動距離，px |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| 短滑 | Grid | 46 | 73 | 319 / 4,431 | 7.20% | 7,575 |
| 短滑 | Access | 48 | 83 | 363 / 4,212 | 8.62% | 7,248 |
| 長滑 | Grid | 48 | 65 | 1,355 / 12,640 | 10.72% | 73,336 |
| 長滑 | Access | 48 | 69 | 1,398 / 12,398 | 11.28% | 72,376 |

第一組短滑 P95 增加 4.35%，長滑持平。兩者符合門檻。Access 短滑第 3、6、7 輪的 P99 分別為 200、200、250 ms，三輪捲動距離均低於 6,250 px。所有樣本保留。相同輸入在模擬器上的慣性距離和幀數仍會變動。

[交換順序重測短滑](p0-source-scroll-mirror.csv)在兩組長測完成後，關閉唯讀模擬器再從同一份原始資料啟動。確認新增的三個相簿已消失，重新核對十萬筆。改由 Access 暖身在先，第一輪 Grid 在先，繼續交替。兩組短滑合併時直接對每版全部 20 個有效的 P95 值取中位數。

| 短滑 | 版本 | P95，ms | P99，ms | 慢幀／總幀 | 慢幀率 | 捲動距離，px |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| 交換順序 | Grid | 44 | 81 | 320 / 4,314 | 7.42% | 7,261 |
| 交換順序 | Access | 48 | 87 | 340 / 4,345 | 7.83% | 7,302 |
| 合併 | Grid | 44 | 77 | 639 / 8,745 | 7.31% | 7,365 |
| 合併 | Access | 48 | 85 | 703 / 8,557 | 8.22% | 7,302 |

**短滑回歸門檻未通過。** 第二組有效樣本沒有重現 P99 ≥ 200 ms。Access 暖身的 P99 仍為 250 ms。第二組和合併樣本的 P95 中位數都從 44 變為 48 ms，增加 9.09%。按輪配對，新版 13 輪較慢、3 輪持平、4 輪較快。全部有效測量各有一次 Room 十萬筆讀取，沒有資料夾即時重掃。PSS 中位數約 147 MiB，合併後兩版首張縮圖 pre-draw 中位數分別為 1,326、1,326.5 ms。這些計數不能解釋短滑差異。

### 同版對照與短滑追蹤

[同版對照](p0-scroll-control.csv)用同一份 Access APK 反覆安裝，保持同樣的計時、暖身及交錯規則。兩組各十輪短滑的 P95 中位數為 46 和 45 ms，單輪範圍為 40–53 和 42–53 ms。P99 中位數為 73 和 69 ms。可見模擬器單輪波動很大，但兩組中位數在這次只差 1 ms。沒有足夠依據用量測雜訊解釋前後版的全部差距，也沒有將同版對照併入回歸結果。

以 Android SDK `dexdump -d` 比較兩個 APK 的指令，排除位址與常數池編號。兩版的 `GroupedMediaAdapter.onBindViewHolder`、網格 `bind`、`MediaThumbnails`、`MediaMetadataCache`、`onScrolled`、`prefetchMetadataRange` 和 `syncFastScrollerFromRecyclerView` 的受檢指令一致。兩個媒體 adapter 各新增一個銷毀時才呼叫的 `releaseItems`。這項靜態核對無法排除編譯狀態、背景工作、記憶體配置或排程差異。

[另做五組短滑追蹤](p0-short-trace.csv)，各版先暖身一次。用 [Perfetto SQL](../scripts/album-scroll.sql) 取同一個測試程序從第一次到最後一次 `RV Scroll` 之間重疊的工作區段，將主執行緒與 RenderThread 的區段分別和排程資料相交求出 CPU 執行時間。下表是各輪 P95 的中位數，單位為 ms。不同欄位的 P95 可能來自不同幀，不可相加。

| 版本 | 主執行緒 doFrame | 主執行緒 CPU | RenderThread DrawFrames | RenderThread CPU | RV OnBindView |
| --- | ---: | ---: | ---: | ---: | ---: |
| Grid | 26.955 | 15.196 | 26.571 | 18.091 | 6.106 |
| Access | 25.962 | 15.079 | 27.118 | 18.024 | 5.728 |

兩版每輪綁定次數的中位數都是 59。開追蹤時兩版 `gfxinfo` 的 P95 中位數均為 57 ms，P99 均為 97 ms。主執行緒、繪製執行緒的 CPU 時間及單次綁定耗時未顯示相同方向的退步。追蹤時的短滑距離中位數也較短，不能用這五組結果取代關閉追蹤的回歸測量。

**短滑原因仍未釐清。** 先保留授權與記憶體修正，不增加預載或改寫網格。下一步優先在實機用固定捲動路徑，對照每幀時間、編譯狀態、等待繪製與 GC，再一次只調整一項可歸因的成本。

## 三十萬張照片環境下的記憶體

同一台 AVD，加入兩個各十萬張的相簿和三支合成影片。MediaStore 核對三個照片目錄各十萬筆、影片目錄三筆。索引建完後才開始計時。兩種操作使用相同的 Access 主程式，各用一個新程序連續執行至少半小時。影片測試 APK 前 12 碼為 `333939d4f38b`，跨相簿重測為 `b58d88c871d7`，後者加入[相簿頁重建檢查](#返回時-android-已重建相簿)。每組內 PID 一致，均未觀察到 OOM、ANR 或程序重啟。

| 操作 | 時間 | 累計輪數 | PSS，MiB | Java，MiB | Native，MiB | 舊畫面 | 舊播放器 |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| [跨相簿](p0-cross-album.csv) | 約 10 分 | 124 | 313.1 | 159.1 | 65.5 | 4 | — |
| 跨相簿 | 約 20 分 | 251 | 242.4 | 89.4 | 62.2 | 4 | — |
| 跨相簿 | 1,804.38 秒 | 378 | 306.4 | 154.8 | 60.9 | 17 | — |
| 跨相簿 | 靜置 | 378 | 304.2 | 154.9 | 58.2 | 17 | — |
| 跨相簿 | GC 後 | 378 | 294.5 | 148.1 | 51.2 | 0 | — |
| [影片](p0-local-video.csv) | 約 10 分 | 100 | 139.5 | 15.9 | 29.2 | 2 | 1 |
| 影片 | 約 20 分 | 202 | 156.0 | 20.0 | 39.4 | 18 | 1 |
| 影片 | 1,802.72 秒 | 305 | 156.9 | 22.9 | 35.9 | 8 | 2 |
| 影片 | 靜置 | 305 | 156.6 | 23.0 | 35.9 | 8 | 2 |
| 影片 | GC 後 | 305 | 137.0 | 10.1 | 27.6 | 0 | 0 |

- **跨相簿仍有記憶體壓力。** 1,134 次開圖中 1,132 次在清單載完前點擊。操作期間 GC 計數增加 1,814。系統以 `low-mem` 回收首頁 160 次、相簿頁 107 次，測試辨認出 107 次相簿重建。這裡的舊畫面欄只統計測試主動關閉的 Activity 弱參照，系統回收事件另由事件日誌統計。每十分鐘的樣本無法看見瞬時峰值。一次 GC 後仍用掉 192 MiB 上限的 77.2%，這一項繼續追蹤。
- 相簿重測的同 PID 記錄有 1,207 次 Room 完整讀取、51 次重用快照、56 次 Viewer 分頁復原，沒有 `folderStore`。數字包含系統回收後的額外載入。進入每個相簿前都確認該相簿沒有完整快照。讀取次數不能直接當作使用者點擊次數。
- **影片完成 915 次播放與跳轉。** 每輪離開後都等原播放器執行緒停止。相簿首次從 Room 讀三筆，另有 304 次快照重用。二十分鐘後 PSS 仍有小幅上升，靜置後要求 GC，舊播放器和主動關閉的畫面都已回收。此結果僅涵蓋本機短片、兩支影片間反覆換頁，未測長片、音訊、實機解碼器或 NAS 串流。
- 兩組每輪的工作量不同。這裡檢查各自的記憶體走勢與回收，不用兩組差額推算單一功能成本。

### 另做的完整快照診斷

沿用[前次快照方法](p0-memory-and-sources.md#完整記憶體快照)。在相同 AVD 上另開短測，操作結束後對該 PID 執行 `am dumpheap` 和 `am dumpheap -g`。取樣會暫停程序並引發額外回收，和長測分開。以 `hprof-conv` 轉換後只保留[類別統計](p0-browsing-heap.csv)，已核對 AVD 與 VM 均無本輪原始或轉換檔。

- 跨相簿先跑 20 輪，結束時 98.4 MiB。預先設定結束樣本超過 112,000 KiB 或第三次才抓取，第二次 19 輪、156.8 MiB 即達門檻。首份快照含 80 萬個媒體骨架、80 萬個分組媒體列。沿根物件、靜態欄位和強參照遍歷，只找到其中 20 萬個骨架，來自快取的首尾兩份清單，分組媒體列未找到可達者。要求 GC 後只剩這 20 萬個骨架，舊相簿和 Viewer 均未出現在統計中。此短測最後的 Java 用量為 36.2 MiB。
- 影片另跑 15 輪、45 次播放。首份快照有兩個 `ExoPlayerImpl`、六個 Viewer、三個 `MediaCodec`，遍歷未找到可達者。要求 GC 後上述類別均為零，首頁仍有一個實例。這裡只計算 App 內的 Java 物件。
- CSV 的 `count` 包含尚未回收的物件，`reached` 為略過 `referent` 的輔助遍歷。跨相簿列只列出有實例且符合輸出篩選的類別。結果支持短時間內反覆配置造成壓力，無法從事後短測還原半小時結束時 148.1 MiB 的所有持有者。

**建議先量相同跨相簿流程的連續 GC 與配置速率。** 同時比對兩個和三個相簿輪替時的重讀次數、系統回收與首圖時間。第三份常駐清單會加大記憶體需求，縮減到一份又會讓常用兩個相簿來回切換時增加重讀。現階段保留原快取上限及正常 GC 行為。

## 兩種長測各在驗證什麼

[SearchSoakTest](../app/src/androidTest/java/org/iurl/litegallery/SearchSoakTest.kt) 透過首頁已綁定的相簿格開啟資料夾。兩種模式都從第二個媒體格進入實際 Viewer，完成一輪才記次。測試程式隨 Android 測試 APK 安裝，正式 App 沒有新增計時器、記憶體取樣或 GC 呼叫。

- **跨相簿 `cross`**　每輪依序打開 `LiteGalleryBench`、`LiteCrossB`、`LiteCrossC`。三個相簿超過兩份快照的上限。每次進入前確認沒有該資料夾的完整快照，等可見縮圖就點開，核對所選路徑、Viewer 筆數和位置。切到第三張，確認圖像可見、路徑不同且仍在同一相簿。返回相簿時核對當下快照的筆數與原檔案，回首頁後再確認完整快照。`early` 是點擊當下網格列數還不到相簿筆數的次數。`recreated` 記錄返回時相簿 Activity 已更換的次數。這項測試能檢查清單與導覽，沒有逐像素比對圖片內容。
- **本機影片 `video`**　每輪進入 `LiteVideoP0`，[LocalVideoSoak](../app/src/androidTest/java/org/iurl/litegallery/LocalVideoSoak.kt) 依序播放第二支、第三支、第二支。核對檔案 URI、同一 Viewer 共用播放器、解碼器已有輸出，按播放鍵，播放至少半秒後跳到第五秒。必須收到跳轉後的首幀事件、仍在播放且進度已達 5.5 秒才算一次 `plays`。前兩次暫停再翻頁，最後一次播放中退出，確認原播放器執行緒結束才回首頁。`livePlayers` 是仍能透過弱參照取得的舊播放器數量。`early` 不用於影片。

### 返回時 Android 已重建相簿

第一次跨相簿長測約 331 秒時，Android 同時以 `low-mem` 銷毀已停止的首頁及相簿頁。Viewer 重新取得十萬筆，原圖和鄰圖都通過核對。測試一回到新相簿就離開，回首頁後斷言快照完整時失敗。這輪不算通過。

[Viewer 復原](../app/src/main/java/org/iurl/litegallery/ViewerPageRecovery.kt)只替翻頁器補回遺失的清單。新相簿需要自己完成載入。現在用弱參照辨認原相簿，若 Activity 已更換，先等正確資料夾的網格可見、媒體數達標，再核對快照。保留離開後的筆數檢查與原有逾時，不將 Viewer 的私人清單發佈到共享快取。

[強制銷毀測試](first-screen-performance.md)增加同一項重建驗證。只寫入系統設定，或設定還沒保存就重啟 Android，都沒有成功啟用「不保留活動」。等設定保存、重啟 Android 並確認生效後，`recoverAfterFolderOwnerIsDestroyed` 通過。驗證原分頁工作取消、Viewer 復原、位置與鄰圖正確、新相簿完整。還原原設定及重啟後才開始常規重測。

## 重測方式

### 重測效能

在純照片狀態安裝各版與對應測試 APK，授予完整讀權，使用相同的資料和顯示設定。每次替換版本都要保持資料並確認權限。以下命令各執行一輪。首次建庫需每版至少 20 輪才評估 P95。

```sh
pkg=org.iurl.litegallery
runner=$pkg.test/androidx.test.runner.AndroidJUnitRunner
adb shell am instrument -w -e indexedAlbumItems 100000 -e class "$pkg.IndexedAlbumTest" "$runner"
for motion in short long; do
    adb shell am instrument -w -e p0Images 100000 -e p0Motion "$motion" \
        -e class "$pkg.P0RegressionTest#indexedScroll" "$runner"
done
adb shell am instrument -w -e p0Images 100000 -e class "$pkg.P0RegressionTest#firstIndex" "$runner"
adb logcat -d -s P0Bench:I IndexPerf:I
```

若要診斷短滑，可使用[相簿捲動的 Perfetto 設定](../scripts/album-scroll.pbtxt)，緩衝 65,536 KiB，錄製 22,000 ms，Android log 只保留 `P0Bench`。錄製開始一秒後單獨執行一次 `indexedScroll` 短滑。每次各產生一份追蹤，待所有計時結束再以 `trace_processor_shell query -f scripts/album-scroll.sql <trace>` 匯出資料。追蹤會改變執行時序，驗收用的短滑與長滑須關閉追蹤。

### 重測長時間瀏覽

使用可拋棄的 Android 模擬器，預設日期降冪、停用「不保留活動」，授予完整圖片和影片讀取權，安裝配對的 Debug 和 Android 測試 APK。只用合成資料。若有多台裝置，請先設定 `ANDROID_SERIAL`。

1. 依[大型相簿基準](large-album-performance.md)製作種子及十萬張照片的 `LiteGalleryBench`。先在這份純照片資料上完成上述效能測試。前次等長對照使用的 `search` 和 `browse` 模式也需要這份資料。
2. 關閉模擬器，使用同一 AVD 加 `-read-only -no-snapshot` 重新啟動，保留原始資料。[準備腳本](../scripts/prepare-browse-soak.sh)需要 adb、Python 3 和含 libx264 的 FFmpeg。預設取 `perf-results/seeds` 的 JPEG，也可以指定 `SEED_DIR`。腳本會檢查模擬器、原相簿筆數、目標資料夾與剩餘空間，拒絕覆寫已存在的目錄。
3. 新增兩個各十萬筆的資料夾，共用 200 張種子，每筆有獨立檔名、路徑和修改時間。分批傳送約 128 MiB 的 tar 檔並解開。另建三支 12 秒、1280 × 720、24 fps、H.264 無聲影片。腳本會比對各目錄的 MediaStore 筆數。若中斷，關閉唯讀模擬器，從原始資料再開一輪。
4. 確認索引已完成後依序跑兩組，每組使用新的程序。不要同時編譯或執行其他計時。預設輸出到 `perf-results/`，提交時僅取匿名計數 CSV。測完關閉唯讀模擬器即可丟棄新增檔案。

```sh
bash scripts/prepare-browse-soak.sh 100000
pkg=org.iurl.litegallery
adb shell am instrument -w -e indexedAlbumItems 100000 -e class "$pkg.IndexedAlbumTest" \
    "$pkg.test/androidx.test.runner.AndroidJUnitRunner"
bash scripts/search-soak.sh cross 1800 100000 600
bash scripts/search-soak.sh video 1800 3 600
```

[長測腳本](../scripts/search-soak.sh)的參數依序為模式、最低操作秒數、每個測試相簿的項目數和取樣秒數。每隔十分鐘於完整一輪結束時取樣，若已超過半小時，末次週期及結束樣本會非常接近。另取啟動、第一輪、首頁靜置 45 秒、要求一次 GC 並等 1.5 秒的樣本。計時區間內不強迫 GC。弱參照只用於辨識仍未回收的物件，單一時間點的存活數無法單獨證實洩漏。PSS 來自程序自身，無法涵蓋所有系統解碼服務或 GPU 配置。
