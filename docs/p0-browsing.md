# P0 大型相簿與本機影片驗證

2026-12-28 ・ [穩定性與安全性](plans/2026-12-28-01-stability-and-security.md) ・ [純瀏覽與搜尋等長對照](p0-memory-and-sources.md)

## 兩種長測各在驗證什麼

[SearchSoakTest](../app/src/androidTest/java/org/iurl/litegallery/SearchSoakTest.kt) 透過首頁已綁定的相簿格開啟資料夾。兩種模式都從第二個媒體格進入實際 Viewer，完成一輪才記次。測試程式隨 Android 測試 APK 安裝，正式 App 沒有新增計時器、記憶體取樣或 GC 呼叫。

- **跨相簿 `cross`**　每輪依序打開 `LiteGalleryBench`、`LiteCrossB`、`LiteCrossC`。三個相簿超過兩份快照的上限。每次進入前確認沒有該資料夾的完整快照，等可見縮圖就點開，核對所選路徑、Viewer 筆數和位置。切到第三張，確認圖像可見、路徑不同且仍在同一相簿。返回相簿時核對當下快照的筆數與原檔案，回首頁後再確認完整快照。`early` 是點擊當下網格列數還不到相簿筆數的次數。`recreated` 記錄返回時相簿 Activity 已更換的次數。這項測試能檢查清單與導覽，沒有逐像素比對圖片內容。
- **本機影片 `video`**　每輪進入 `LiteVideoP0`，[LocalVideoSoak](../app/src/androidTest/java/org/iurl/litegallery/LocalVideoSoak.kt) 依序播放第二支、第三支、第二支。核對檔案 URI、同一 Viewer 共用播放器、解碼器已有輸出，按播放鍵，播放至少半秒後跳到第五秒。必須收到跳轉後的首幀事件、仍在播放且進度已達 5.5 秒才算一次 `plays`。前兩次暫停再翻頁，最後一次播放中退出，確認原播放器執行緒結束才回首頁。`livePlayers` 是仍能透過弱參照取得的舊播放器數量。`early` 不用於影片。

### 返回時 Android 已重建相簿

第一次跨相簿長測約 331 秒時，Android 同時以 `low-mem` 銷毀已停止的首頁及相簿頁。Viewer 重新取得十萬筆，原圖和鄰圖都通過核對。測試一回到新相簿就離開，回首頁後斷言快照完整時失敗。這輪不算通過。

[Viewer 復原](../app/src/main/java/org/iurl/litegallery/ViewerPageRecovery.kt)只替翻頁器補回遺失的清單。新相簿需要自己完成載入。現在用弱參照辨認原相簿，若 Activity 已更換，先等正確資料夾的網格可見、媒體數達標，再核對快照。保留離開後的筆數檢查與原有逾時，不將 Viewer 的私人清單發佈到共享快取。

[強制銷毀測試](first-screen-performance.md)增加同一項重建驗證。只寫入系統設定，或設定還沒保存就重啟 Android，都沒有成功啟用「不保留活動」。等設定保存、重啟 Android 並確認生效後，`recoverAfterFolderOwnerIsDestroyed` 通過。驗證原分頁工作取消、Viewer 復原、位置與鄰圖正確、新相簿完整。還原原設定及重啟後才開始常規重測。

## 重測長時間瀏覽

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
