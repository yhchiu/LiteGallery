# 05F　最佳化版本驗證

[計畫](plans/2026-12-31-05f-release-validation.md) · [前次驗收](phase05-performance.md)

## 建置與 APK 檢查

使用 JDK 17、Android SDK 36、Build Tools 36.0.0。先檢查主機的記憶體、swap 及磁碟。低記憶體環境請依序建置，完成後再啟動模擬器。Core、Plus 共用套件名稱，只能一次安裝其中一版。

```sh
bash gradlew --max-workers=2 :app:assembleCoreBenchmark :app:assemblePlusBenchmark \
  :app:assembleCoreRelease :app:assemblePlusRelease :benchmark:assembleBenchmark
bash scripts/check-optimized-apks.sh
bash scripts/test-05f-run.sh
```

[Benchmark](../app/build.gradle) 繼承 Release 的 R8、資源縮減與各版保留規則，使用測試簽章且不可除錯。只有 Benchmark 的 [Manifest](../app/src/benchmark/AndroidManifest.xml) 開放 shell 效能分析。獨立的 [UI Automator 測試 APK](../benchmark/build.gradle) 在自己的程序內執行，能操作使用不同簽章的 App，無需在 Release 中暴露測試入口或套用額外保留規則。

## Release 黑箱驗收

在沒有安裝 LiteGallery、沒有其他媒體的可丟棄英文 Android 14 模擬器執行。使用 720 × 1280、320 dpi、直向、關閉動畫、解鎖，主機安裝 adb、FFmpeg、GNU coreutils。將 ANDROID_SERIAL 設為該模擬器，傳入已簽署的 APK。測完丟棄覆層，勿在個人手機執行。

```sh
driver=benchmark/build/outputs/apk/benchmark/benchmark-benchmark.apk
bash scripts/release-05f.sh "$driver" "$CORE_APK" "$PLUS_APK" "$OLD_CORE_APK" "$OLD_PLUS_APK"
```

- 最後兩個引數一起省略時僅測新裝。升級測試使用有儲存搜尋、收藏與智慧相簿的 v10 版，例如提交 `1aa50b4`。在另一個建置目錄編譯，兩個版本使用相同測試簽章，舊版 versionCode 不得高於新版。透過 UI 在舊版新增收藏與搜尋捷徑，再覆蓋安裝新版驗證保留。新版另跑一次全新安裝。
- [ReleaseJourney](../benchmark/src/main/java/org/iurl/litegallery/benchmark/ReleaseJourney.kt) 使用合成 JPEG、H.264 影片各一。從權限對話框開始，核對兩類數量、名稱搜尋、智慧相簿、重新啟動後的收藏、開圖、資料夾、僅影片篩選、播放時間前進、手動相簿新增與移除成員、系統垃圾桶及還原。結束後核對兩個檔案的 SHA-256。測試工具只解除安裝這次安裝的 App。
- 完整 Plus 測試需在執行前設定 LG_FIXTURE_HOST，指向只供這部測試模擬器存取的唯讀服務。SMB 的訪客分享名稱為 `lg`，NFSv3 匯出 `/srv/lg`，兩者都有 `videos/fast.mp4` 合成長片。測試各自建立連線、選取資料夾、開啟影片並確認時間前進。未提供主機時只跑本機流程。不可將含帳密的網址傳給測試工具。
- 每個指定方法均須完成一項測試。[執行器](../scripts/05f-run.sh) 會拒絕傳輸失敗、零項、略過、未完成及斷言失敗。失敗後先檢查測試畫面，再從新的覆層執行，以免截圖被掃描成額外媒體。
