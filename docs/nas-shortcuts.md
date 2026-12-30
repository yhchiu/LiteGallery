# P1 02E　Plus 常用資料夾

[日常操作計畫](plans/2026-12-28-02-everyday-browsing.md) ・ [網路播放測試](network-playback.md) ・ [Roadmap](plans/2026-12-28-roadmap.md)

## 使用方式

1. 到 Plus 的網路頁，從已儲存的 SMB 分享或 NFS 匯出目錄開啟資料夾。也可以按「＋」新增連線。一次性登入、尚未指定分享的舊 SMB 主機設定、尚未成功載入的路徑都不能加星。
2. 列出目錄後，點網址旁的空心星號，輸入捷徑名稱並儲存。若在網址列改了路徑，須先完成新位置的載入。空目錄也能加入。
3. 回到網路頁頂部的「常用資料夾」，點捷徑才連線。鉛筆選單可以改名、上移、下移或重新指定同協定的連線。變更連線時保留原有的相對路徑，選單會列出主機、分享或匯出根及帳號資訊。指定後仍須點捷徑才會連線。
4. 點實心星號或捷徑旁的移除按鈕，確認後只移除捷徑。移除已儲存的連線要在伺服器清單操作。失去連線的捷徑會提示重新指定，沒有可用的同協定連線時請先新增。離線時可點錯誤提示重試，也可以下拉重新整理。

舊版以伺服器設定保存的含路徑書籤繼續留在伺服器清單。不自動合併或移除，因為同一主機和分享可能有多組帳號或密碼。需要整理時，可從預計保留的登入開啟該資料夾，加星並確認可用，再自行移除多餘的舊連線。

## 資料與身分

- [NasShortcutStore](../app/src/plus/java/org/iurl/litegallery/NasShortcutStore.kt) 僅在 Plus 網路頁讀取私有偏好 `nas_shortcuts_v1`。每列儲存捷徑 ID、連線 ID、協定、位置識別值、相對路徑及名稱。陣列順序就是顯示順序，省去另外維護 rank。寫入前核對上一版內容並檢查重複路徑，IO 執行緒確認提交後才更新清單。損毀資料不會被當成空白覆寫。提交失敗後該程序停止使用可能與磁碟不一致的偏好，重啟後再讀。捷徑名稱和相對路徑屬於 App 私有資料，沒有另行加密。使用者自填的名稱請勿包含密碼。
- [NasShortcut](../app/src/plus/java/org/iurl/litegallery/NasShortcut.kt) 從分享或匯出根計算路徑，不把伺服器的預設子目錄再接一次。儲存時拒絕絕對路徑、點段、空段、反斜線與 NUL。NFS 比對保留大小寫與路徑區段邊界。同一個目錄可分屬不同連線。
- [NetworkServerConfig](../app/src/plus/java/org/iurl/litegallery/NetworkServerConfig.kt) 以連線 ID、協定、端點和登入身分產生穩定的位置識別值。改名稱或密碼不影響捷徑。若改主機、連接埠、分享、帳號、匯出目錄或 UID／GID，須由使用者重新指定。捷徑不複製帳號、密碼、密文或完整登入網址。
- 使用者從已儲存的明確分享開啟目錄時，[NetworkBrowseActivity](../app/src/plus/java/org/iurl/litegallery/NetworkBrowseActivity.kt) 將連線 ID 與目前版本 `accessId` 組合成非機密的內部識別值，附在請求主機位置。可編輯的網址仍顯示原始主機。列目錄傳回的子項目、縮圖、Viewer 的目錄與目標檔案、Media3 讀取都保留此值。只有解析後的伺服器設定提供真正的網路端點及授權。這個值只供查找和區分快取，不能作為驗證憑證。
- [NetworkConfigStore](../app/src/plus/java/org/iurl/litegallery/NetworkConfigStore.kt) 遇到帶識別值的請求，只允許原連線及版本。連線刪除或修改後，舊請求再次開檔會失敗。已取得的檔案控制代碼仍由原有用戶端負責關閉。舊式無識別值網址保留既有處理方式。NFS 明確指定的上層匯出目錄優先於同主機上更深的另一個匯出目錄。
- [NasShortcutPanel](../app/src/plus/java/org/iurl/litegallery/NasShortcutPanel.kt) 沿用伺服器列版面。只有捷徑或連線清單變更時才重建捷徑列，沒有縮圖預載、連線探測、背景同步、遞迴掃描、新的 Room 表或索引。清單沿用既有捲動容器，列數極多時仍需量測首次排版成本。Core 不載入此功能。

## 驗證

- [單元測試](../app/src/testPlus/java/org/iurl/litegallery/NasShortcutTest.kt) 覆蓋相同主機與分享的不同帳號、選取切換、密碼更新、失效連線、巢狀與根目錄 NFS 匯出、相對路徑限制、排序保存、匯出排除、資料損毀和過期清單。另以舊版共用密文的兩筆設定確認可在不存取金鑰的情況下載入，沒有合併。
- [操作測試](../app/src/androidTestPlus/java/org/iurl/litegallery/NasShortcutDeviceTest.kt) 以測試用戶端記錄呼叫。載入首頁、改名、排序、重建畫面、刪除連線及重新指定沒有增加連線測試、目錄或檔案讀取。全程 4 次列目錄分別來自開啟兩個伺服器、點離線捷徑與手動重試。沒有讀取檔案。屬於用戶端呼叫計數，未做封包擷取。
- [從捷徑開啟 Viewer](../app/src/androidTestPlus/java/org/iurl/litegallery/NasShortcutBrowseTest.kt) 在 SMB、NFS 唯讀分享各跑一次。從常用清單點入圖片或影片目錄，確認網址、數量與圖片縮圖。清單出現後切換已選連線，再開啟第一個項目。確認 Viewer 仍使用原連線的目錄及檔案，圖片成功載入，影片解碼並輸出首幀。SMB 使用兩筆同分享的訪客連線，NFS 使用巢狀匯出設定。不同帳號實際存取權限仍需另驗。
- [網路播放](../app/src/androidTestPlus/java/org/iurl/litegallery/NetworkPlaybackTest.kt) 在原有兩組唯讀分享加入 `shortcutRoute=true`。每種協定列出 6 張圖片與 2 支影片，要求每個子項目保留父層請求身分。切換圖片、影片播放、定位、取消及切頁沿用原有條件。測試使用 VM 回環網路，實體 NAS 與 Wi-Fi 延遲另驗。

### 2026-12-30 驗收結果

Core 385 項、Plus 480 項單元測試通過。兩版 Debug、Release 與 Debug 測試 APK 均能建置。Core Debug、Release 的 APK 均無網路及讀取網路狀態權限。兩種協定均通過捷徑開啟 Viewer、連播、取消拖曳及目錄搜尋。這次未重測冷啟動、建索引、相簿捲動與十萬筆搜尋。

每種協定在兩支影片上各拖曳五次，每次送出 21 個事件。下列時間以毫秒計，首幀及就緒時間從放開進度列起算。

| 協定 | 每次拖曳事件 P95 的中位數 | 最慢單一事件 | 定位首幀中位數 | 定位就緒中位數 |
| --- | ---: | ---: | ---: | ---: |
| SMB | 31 | 201 | 601 | 631 |
| NFS | 31 | 236 | 595 | 667 |

快速定位後的 12 秒播放樣本中，SMB 前進 11,944 ms，NFS 前進 11,969 ms，兩者解碼器都沒有回報掉幀。單次事件仍可超過 200 ms，需保留慢事件追蹤。這些數字只代表本輪模擬器測量，沒有同輪舊版對照。

## 重現

使用沒有既有連線、捷徑或私人媒體的拋棄式 Android 模擬器，安裝 Plus Debug 與對應測試 APK。網路檔案依[測試環境](network-playback.md#test-setup)準備。執行每個測試後核對有一項實際執行，沒有跳過。

```sh
pkg=org.iurl.litegallery
runner="$pkg.test/androidx.test.runner.AndroidJUnitRunner"
adb shell am instrument -w -e shortcutUi true -e class "$pkg.NasShortcutDeviceTest#manage" "$runner"
for protocol in smb nfs; do
    adb shell am instrument -w -e shortcutBrowse "$protocol" \
        -e class "$pkg.NasShortcutBrowseTest#openFromShortcut" "$runner"
    adb shell am instrument -w -e share "$protocol" -e shortcutRoute true \
        -e class "$pkg.NetworkPlaybackTest#browseAndPlay" "$runner"
done
```

若須回退，移除常用區及星號入口，保留捷徑偏好供將來重新使用。不要把捷徑轉成新的登入設定。保留請求身分檢查，避免回退後改用同主機的其他帳號。
