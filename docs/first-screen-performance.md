# P0 · 網格首屏繪製、縮圖及捲動

2026-12-28 ・ [第一階段計畫](plans/2026-12-28-01-stability-and-security.md) ・ [前次搜尋排程與首屏追蹤](p0-search-overlap.md) ・ [相簿基準](large-album-performance.md)

**保留系統圓角裁切及簡化的網格版面。** 十萬張純 JPEG、縮圖磁碟快取已暖。從首頁按下搜尋到首張可點縮圖所在的系統顯示幀終點，中位數從 1,340 降至 827 ms（−38.3%）。未追蹤的首批清單提交仍為 186 ms。舊版與新版的第一張可點縮圖所在的 App 幀都曾錯過預期時間，還不能宣稱已解決所有首屏停頓。

## 程式變更與範圍

[前次追蹤](p0-search-overlap.md)發現結果頁雖然提早收到首批，繪製最長幀仍要數百毫秒。原本的每格都有一個 `ShapeableImageView` 和一個 `ConstraintLayout`。實際版面只有固定高度、置中的播放圖示、右下時長和左上來源標記，後兩者隨書寫方向換邊。現有主題的中型元件都使用一致半徑的圓角或直角。

| 代號 | 單一變因 | 實作 |
| --- | --- | --- |
| `before` | 前次最後保留的 focus APK | 使用原有搜尋排程、Material 圓角遮罩及約束版面 |
| `outline` | 只改網格縮圖繪製 | [GridThumbnailView](../app/src/main/java/org/iurl/litegallery/GridThumbnailView.kt)讀取主題的 `shapeAppearanceMediumComponent` 與 `cornerSize`，透過 `ViewOutlineProvider` 裁切，半徑零時略過裁切。選取時才建立前景邊框 |
| `frame` | 以上一版為基礎簡化網格單格 | [item_media.xml](../app/src/main/res/layout/item_media.xml)使用固定高度 120 dp 的 `FrameLayout`，保留邊距、縮圖填滿方式、圖示順序及來源標記 |

[MediaAdapter](../app/src/main/java/org/iurl/litegallery/MediaAdapter.kt)及分組清單共用這份網格。一般清單及詳細清單維持原本的 Material 圖片元件。未調整 Glide 模型、尺寸策略、磁碟快取策略、預載距離、Room、權限、媒體掃描、搜尋批次或背景工作。沒有新增套件。首頁資料夾封面與 Viewer 大圖未替換。

**適用限制**　這個元件只處理目前所有主題都能表示的同半徑圓角。新增非對稱、切角或相對百分比主題前，要補上相容處理或改回原元件。若版面出現偏移，可單獨退回 outline 的約束版面。若圓角或硬體裁切出錯，將網格的圖片元件及 [MediaAdapter](../app/src/main/java/org/iurl/litegallery/MediaAdapter.kt) 選取框處理一起回退。搜尋排程、權限防護與 NAS 憑證修補互相獨立。

## 測試設計

遠端 KVM 測試 VM，單一 Android 14 x86_64 模擬器、四個 vCPU、SwiftShader、720 × 1280、320 dpi、停用動畫。除另註外，使用 4 GiB RAM、Java heap 上限 192 MiB、完整媒體讀權、Plus Debug。量測時不在同一 VM 編譯。起始資料為 `Pictures/LiteGalleryBench` 100,000 張 JPEG，已用 [IndexedAlbumTest](../app/src/androidTest/java/org/iurl/litegallery/IndexedAlbumTest.kt) 核對 Room 和 MediaStore。測試機重啟後先安裝配對 APK。實機 GPU、原始相片及低記憶體裝置的絕對時間不能從這裡推算。

- 首頁輸入框佈局完成後才送出 `IMG`，預設日期降冪，未分組。每案重新啟動測試程序，檢查完整結果及第一張已顯示的縮圖。每次命中十萬筆、21 頁，首批 128 筆。沿用[計時欄位](p0-validation.md)，完整清單先逐輪加總 `queryMs + readyMs` 再取中位數。
- [先導三輪](p0-grid-pilot.csv)只比較 before 和 outline。正式[未追蹤六輪](p0-grid-search.csv)用三版的六種排列各一次。兩組各先暖身一次（CSV 第 0 輪），分開計算，保留離群值。
- 另以[原追蹤設定](../scripts/search-frames.pbtxt)、[查詢](../scripts/search-frames.sql)與 [FirstThumbnailProbe](../app/src/androidTest/java/org/iurl/litegallery/FirstThumbnailProbe.kt) 追蹤五輪，沿用前五種排列。從 pre-draw 對應到同程序的 doFrame、結果頁圖層及關聯的 SurfaceFlinger 顯示幀。這是模擬器呈現時間，未測實體面板。兩種測法的數值分開，不混算。各表除另註外為毫秒中位數。

## 首頁搜尋與繪製

| 未開啟追蹤，各六次 | before | outline | frame |
| --- | ---: | ---: | ---: |
| 首批清單提交 | 186 | 180.5 | 186 |
| 首批 ≤ 200 ms 次數 | 5/6 | 4/6 | 5/6 |
| 首張可點縮圖 pre-draw | 1,336.5 | 763.5 | 775.5 |
| pre-draw 範圍 | 1,255–1,428 | 724–1,044 | 689–792 |
| 完整清單 | 2,752.5 | 2,652.5 | 2,687 |
| 快捲同步回呼 | 2,771 | 2,671.5 | 2,702.5 |

| [Perfetto 追蹤](p0-grid-frames.csv)，各五次 | before | outline | frame |
| --- | ---: | ---: | ---: |
| 可點縮圖 pre-draw | 1,245 | 847 | 782 |
| **對應顯示幀終點** | **1,340** | **881** | **827** |
| 顯示幀終點範圍 | 1,260–1,444 | 810–913 | 778–883 |
| 主執行緒最長 doFrame | 763 | 339 | 295 |
| 上述最長幀中主執行緒 CPU 時間 | 225 | 245 | 195 |
| 首頁送出至 pre-draw 主執行緒 CPU 時間 | 621 | 667 | 555 |
| 最長 RecyclerView 佈局 | 167 | 158 | 127 |
| 建立／綁定列累計 | 83／23 | 81／23 | 80／21 |
| 最長 RenderThread DrawFrames | 477 | 69 | 78 |
| RenderThread 著色器編譯累計 | 353 | 8 | 8 |

**為何保留兩項改動**　只改圓角已大幅縮短模擬器的繪製和著色器編譯時間，但主執行緒 CPU 中位數有所增加。新容器讓最長佈局縮短 31 ms，也把主執行緒 CPU 降到原版以下。未追蹤的 pre-draw 中位數比只改圓角慢 12 ms，兩組範圍重疊。看不到單靠更換容器就能穩定加快首張縮圖的證據。保留它的理由是更低的實測佈局成本和更簡單的固定尺寸版面。

十五次追蹤均從 Glide 的 `RESOURCE_DISK_CACHE` 取得可見縮圖。十五個關聯 App 幀都被標為 Late Present，關聯的顯示幀沒有被標為 Late Present。主執行緒等待和 RenderThread 會重疊，著色器編譯也包含在繪製耗時內，欄位不可相加。

## 十萬張相簿日常捲動

[每輪數字](p0-grid-scroll.csv)來自 [P0RegressionTest](../app/src/androidTest/java/org/iurl/litegallery/P0RegressionTest.kt)。相同測試 APK、同一個主儲存區、相同畫面及慣用設定。每版先暖身一次（0）再各十輪，奇數輪 frame 先，偶數輪 before 先。每版每輪先短後長，各自重開程序。無 Perfetto，兩種手勢的 P95、P99 都先讀各輪 `gfxinfo`，再取十輪中位數。

- 等十萬筆清單完整，核對媒體數，等兩秒後重設 `gfxinfo`。短滑 x=360、y=1040 → 922、60 ms，十次後反向十次。長滑 x=360、y=1090 → 816、60 ms，三十次後反向三十次。每次間隔 300 ms，兩組都透過 UiAutomation 逐次送出，最後等一秒才讀取計數與 PSS。
- `albumPreDrawMs` 從相簿頁進入 onCreate 量到第一張可點縮圖的 pre-draw，與首頁送出搜尋的起點不同。`distance` 是 RecyclerView 回報的累計絕對位移。PSS 是捲動結束後的單次取樣，無法代表峰值。
- `roomReads` 與 `liveReads` 分別計數 Debug 紀錄中完成的索引讀取與完整資料夾讀取。每次有一次 Room 讀取（21 頁），未見完成額外的資料夾重載。這不涵蓋每個 MediaStore 呼叫，也不排除計時結束之後的工作。

| 中位數 | 短滑 before | 短滑 frame | 長滑 before | 長滑 frame |
| --- | ---: | ---: | ---: | ---: |
| P95，ms | 48 | 48 | 53 | 48 |
| P99，ms | 141.5 | 77 | 81 | 65 |
| 每輪慢幀佔比 | 9.30% | 7.67% | 14.23% | 11.14% |
| 幀數 | 392.5 | 441.5 | 1,132 | 1,288.5 |
| 累計距離，px | 6,191 | 7,513 | 66,584 | 74,351 |
| 取樣 PSS，MiB | 149.7 | 146.9 | 182.7 | 174.7 |
| 相簿首張可點縮圖 pre-draw，ms | 1,616.5 | 1,265 | 1,643 | 1,198 |

**兩項 P95 皆符合退步不超過 5% 的條件。** 長滑從 53 降到 48 ms（−9.4%）。相同手勢下新版捲過更長的距離，兩版接觸到的媒體與快取不會完全一致。以整體操作比較，不能直接把幀數或 PSS 差值歸因於每張圖片的成本。

## 照片與影片的冷暖縮圖

[混合資料逐輪數據](p0-grid-cache.csv)另加入 160 支相同規格、不同檔名的一秒 H.264 測試影片，先核對完整讀權下的 100,160 筆。每版各先做一次暖身（0），再交替五輪。圖片與影片分開清出測試用快取區。每次先讓 Glide 在空的磁碟快取目錄執行，然後重開測試程序，保留剛建立的快取再執行一次。保留原始快取並在測後還原。這只控制應用程式的 Glide 磁碟快取，無法排除系統檔案、影片解碼器或首頁封面的影響。

| 自首頁送出起算，各五輪，ms | 首批 before → frame | 首張可點縮圖 pre-draw before → frame | 提交回呼 before → frame |
| --- | ---: | ---: | ---: |
| 照片，冷 | 171 → 173 | 1,243 → 828 | 1,336 → 877 |
| 照片，暖 | 179 → 199 | 1,293 → 816 | 1,382 → 847 |
| 僅影片，冷 | 188 → 173 | 1,585 → 1,340 | 1,709 → 1,357 |
| 僅影片，暖 | 180 → 183 | 1,165 → 732 | 1,250 → 783 |

每次都有測試用的 Glide 監聽及提交回呼，未開 Perfetto。這裡的提交回呼為 `registerFrameCommitCallback`，不能代替系統顯示時間。每次確認搜尋結果總數、第一筆類型及可見圖片。以當次首批的程序識別碼過濾相鄰日誌。

- 暖快取的 20 次有效樣本均命中 `RESOURCE_DISK_CACHE`。冷快取 19 次為 `LOCAL`，原版僅影片第一輪為 `MEMORY_CACHE`，pre-draw 1,557 ms。保留該輪。只看原版四次 `LOCAL` 則為 1,596.5 ms。
- 新版照片暖快取首批增加 20 ms，仍在 200 ms 中位數目標內。未追蹤的純 JPEG 對照中，首批沒有相同的退步。本次優化主要改善縮圖繪製，沒有變更 SQL 和清單提交。
- 新版僅影片的冷暖 pre-draw 仍差 608 ms。Glide 回呼時間包含排隊、讀取、解碼與等待主執行緒的時間。這組一秒短片無法推估高解析長片的解碼表現。下一步應先在實機區分取幀成本和繪製等待，再考慮調整預載。目前維持現值。

## 重跑方式與正確性

### 量測

依[測試相簿說明](large-album-performance.md)使用獨立測試裝置、配對的 Plus Debug 與 Android 測試 APK，預授予圖片與影片權限。使用硬體加速與三欄網格。捲動前只保留十萬張基準圖片。交錯安裝不同版本時，使用同一份含 `p0Motion` 的測試 APK。每次確認測試通過再讀數字，不清除應用資料。

```sh
pkg=org.iurl.litegallery
runner="$pkg.test/androidx.test.runner.AndroidJUnitRunner"
for motion in short long; do
    adb shell am instrument -w -e p0Images 100000 -e p0Motion "$motion" \
        -e class "$pkg.P0RegressionTest#indexedScroll" "$runner"
    adb logcat -d -s P0Bench:I | tail -1
done
adb shell am instrument -w -e gridRendering true \
    -e class "$pkg.GridThumbnailRenderingTest" "$runner"
```

未追蹤搜尋與 Perfetto 分別沿用[首頁計時](p0-validation.md)和[單幀分析](p0-search-overlap.md)指令。只跑圖片可省略影片。冷暖對照需在專用裝置加入 160 支測試影片，先驗證 `MediaAccessRegressionTest` 共 100,160 筆，再以 `-e homeCase images`、`-e homeCase videos` 測試。每份 log 僅取該次程序，`SearchPerf` 的 `readyMs` 為完整清單，`ThumbPerf` 的同名欄位為 Glide 回呼。兩者不可混用。

### 畫面與測試修正

- [GridThumbnailViewTest](../app/src/test/java/org/iurl/litegallery/GridThumbnailViewTest.kt) 驗證七套主題和自訂主題四種圓角、直角時停用裁切、縮圖尺寸、左右書寫方向圖示與徽章位置。重用同一格，從已選取且有時長的影片換成未選取照片，確認網格、清單與詳細清單的選取框和影片資訊都清除。初次測試使用未掛 LayoutManager 的空 RecyclerView，兩案在載入版面前失敗，補上和畫面相同的三欄 GridLayoutManager 後通過。
- [GridThumbnailRenderingTest](../app/src/androidTest/java/org/iurl/litegallery/GridThumbnailRenderingTest.kt) 以藍底、紅色測試圖與綠色邊框驗證裝置上的硬體裁切。等待畫面提交後只讀取合成測試格的像素，不保存截圖。第一次逐色比對時，藍色角落的綠色通道為 1，預期值為 0。改用每通道最多 2 階容差，重測角落、中心、選取及取消後的邊緣均通過。

## 低記憶體下提早開圖

後續[記憶體與來源驗證](p0-memory-and-sources.md)以同一版 APK 重現純瀏覽 OOM，另做完整物件快照及修正後的等長 30 分鐘對照。以下保留當時結果。

### 失敗紀錄與修正

上述網格數據取得後，改用 Android 14 低記憶體 AVD。指定 2,048 MiB，模擬器實際配置 2,560 MiB，`/proc/meminfo` 顯示約 2.42 GiB，Java heap 上限為 192 MiB。保留十萬張 JPEG，移除測試影片。使用完整圖片、影片讀取權，未啟用所有檔案存取權。同一程序不斷在全域搜尋和一般相簿提早開圖，每十分鐘取樣一次。

[初次執行的三筆樣本](p0-grid-soak-oom.csv)到 600.6 秒已完成 163 輪，當下 Java heap 約 69.2 MiB。約 635 秒時發生 OOM，沒有後續的靜置與 GC 樣本。單一低頻樣本看不出幾十秒後的配置尖峰。

- 12:32:58.767，Viewer 回報照片已就緒。一般相簿的 Room 讀取尚未完成。
- 12:32:58.961，Android 事件紀錄確認系統因 `low-mem` 銷毀已停止的 `FolderViewActivity`，連帶取消載入工作。
- 12:33:02.164，主程序因 OOM 結束。完整清單不存在時，Viewer 原本會要求 [MediaScanner](../app/src/main/java/org/iurl/litegallery/MediaScanner.kt) 一次建立整個資料夾的完整媒體物件。當 `scanMediaInFolder` 在 `ArrayList.addAll` 另配置 400,016 bytes 時失敗。這次紀錄能定位到一次全量載入造成的記憶體壓力，無法單靠這個堆疊證明有物件洩漏，也無法證明是圓角變更造成回收。

**處理方式**　[FolderViewActivity](../app/src/main/java/org/iurl/litegallery/FolderViewActivity.kt) 在開啟本機 MediaStore 項目時多帶 ID、影片旗標與排序。Viewer 仍優先等待原工作並使用完整快照。找不到快照才透過 [ViewerPageRecovery](../app/src/main/java/org/iurl/litegallery/ViewerPageRecovery.kt) 重讀該資料夾的六欄骨架。沿用 Room 檢查點和 MediaStore 的實際資料夾限制。部分選取直接向 MediaStore 查詢。來源已空或不可讀時禁止退回完整媒體掃描。

復原時若 Room 校驗失敗，MediaStore 的新首批會取代之前的暫存列。只有最後批次、總數、權限範圍、索引修訂及目標路徑、ID、類型都符合時才接上可翻頁的清單。目標已失效就關閉 Viewer。僅按需把可見列轉成完整物件。沒有把十萬筆放進 Intent，也不把復原結果寫回共享快取。全域搜尋仍須持有一次性交接資料，無法從虛擬資料夾路徑推導查詢。NAS、外部開檔與無 MediaStore ID 的檔案保留既有讀取方式，這次未測其極限記憶體。

### 強制回收回歸

[SearchSoakTest](../app/src/androidTest/java/org/iurl/litegallery/SearchSoakTest.kt) 讓資料夾和搜尋分別暫停在第一頁，從網格點第二張。測試要求原工作被取消，Viewer 必須讀回完整的十萬張，維持第二張、滑到第三張並返回。兩案均通過。資料夾的 `viewerFolderRecovery=1` 與搜尋的 `viewerRecovery=1` 各記錄一次，資料夾透過 Room 分 21 次讀完，未建立完整媒體快照。

僅在無個人資料的專用測試 AVD 開啟「不保留活動」並重啟，確認權限和索引可用。完成後還原原設定並重啟，再進行常規長測。下列前兩項需要開啟該設定，最後一項需在還原後執行。

```sh
pkg=org.iurl.litegallery
runner="$pkg.test/androidx.test.runner.AndroidJUnitRunner"
for kind in Folder Search; do
    adb shell am instrument -w -e searchImages 100000 -e forceDestroy true \
        -e class "$pkg.SearchSoakTest#recoverAfter${kind}OwnerIsDestroyed" "$runner"
done
```

```sh
bash scripts/search-soak.sh search 1800 100000 600
```

### 修正後的 30 分鐘重測

[數據](p0-grid-soak.csv)由腳本產生。Android 14、相同 2,560 MiB 記憶體、192 MiB heap、十萬張、相同權限及取樣間隔。測試用的應用與測試 APK 和強制回收兩案逐一比對，SHA-256 相同。每輪各有一次搜尋開圖和一般相簿開圖。所有 514 次搜尋都在完整結果送達前點開，兩次開圖均檢查項目、總數與滑到下一張。另檢查換成單筆、零筆、清除、返回和釋放搜尋快照。

| 取樣 | 完成輪數 | PSS，MiB | Java heap，MiB | Native heap，MiB | 累積 GC | 已關閉但弱參照仍可讀的畫面 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 首輪後 | 1 | 174.7 | 51.3 | 45.0 | 1 | 4 |
| 10 分鐘 | 168 | 259.9 | 107.5 | 65.1 | 526 | 3 |
| 20 分鐘 | 338 | 175.3 | 36.7 | 46.8 | 1,108 | 2 |
| 30 分鐘 | 514 | 317.1 | 166.7 | 64.5 | 1,711 | 16 |
| 靜置 45 秒 | 514 | 315.4 | 166.7 | 62.7 | 1,711 | 16 |
| 要求一次 GC 後 | 514 | 301.7 | 157.3 | 52.9 | 1,712 | 0 |

**完成 1,800.95 秒，仍有記憶體壓力。** 同一個 PID，沒有偵測到 OOM、ANR 或中途重啟。測試結束後的系統程序退出原因為 instrumentation 結束。結束時仍留在日誌緩衝區的紀錄包含 19 次一般相簿復原、13 次搜尋復原，這些數字只代表下限。執行期間未開啟「不保留活動」。

最近三次定時取樣沒有連續升高。最後一次 GC 後，測試主動關閉的畫面弱參照已全數清空，但 Java heap 尚佔上限約 82%。ART 在最後幾分鐘曾有 GC 後仍使用約 189 MiB 的紀錄，另有幾次在配置壓力下回落到 19–35 MiB。結束時取樣高於[前一版的五分鐘間隔組](p0-validation.md)，兩版程式與回收時機都不同，不能把差異歸因於取樣頻率。這一輪證明先前的中斷情境已能走完，無法證明不存在其他保留鏈。正式 App 沒有強制 GC。

### 弱參照診斷

長測結束值偏高，另用同一份應用 APK、加上測試觀測的 Android 測試 APK 做[獨立 24 輪短測](p0-grid-retention.csv)。每輪從搜尋和資料夾各開一次圖。每類追蹤 24 個樣本，欄位為各次取樣時弱參照仍可讀的數量。測試程式只記數量，沒有擷取完整記憶體快照。這個診斷不會在一般長測或正式版本開啟。

```sh
pkg=org.iurl.litegallery
adb shell am instrument -w -e searchImages 100000 -e retentionCycles 24 \
    -e class "$pkg.SearchSoakTest#countReferencesAfterIdle" \
    "$pkg.test/androidx.test.runner.AndroidJUnitRunner"
adb logcat -d -s RetentionPerf:I SoakPerf:I | tail -10
```

- `Grid` 追蹤網格 adapter，`Row` 追蹤點擊列的骨架，`List` 追蹤可翻頁的 Viewer 清單，`Snapshot` 和 `Last` 追蹤來源完整快照及最後一列。搜尋與一般相簿分開計數。未能取得完整快照的回合不會記入該欄觀測總數。本輪所有欄位各取得 24 個樣本。
- 靜置 45 秒後 Java heap 為 107.4 MiB。測試依序要求三次 GC，每次等兩秒，依次為 43.5、21.9、21.8 MiB。第一次後，搜尋五類及一般相簿的網格和 Viewer 清單均已歸零，測試主動關閉的畫面也歸零。一般相簿仍有一份來源快照、其點擊列及末列，符合 [FolderMediaRepository](../app/src/main/java/org/iurl/litegallery/FolderMediaRepository.kt) 重用最新資料夾的設計。
- 這組短測沒有觀察到往次的搜尋或相簿清單持續累積，單次 GC 後的值仍會變動。尚未定位長測最後 157.3 MiB 的所有持有者。兩組時長、回收時機及觀測項目不同，不能以短測的 21.8 MiB 取代長測結果。下一步應在實體低記憶體裝置及等長純瀏覽對照測試相同指標，另驗證影片播放器及未被測試主動關閉的畫面。若復原有錯圖或安全疑慮，暫停受影響來源的提早開圖，維持授權驗證，避免恢復一次配置整個相簿的路徑。

### 程序重建與 Release 冷啟動

- 在同一個低記憶體模擬器以 Plus Debug 從一般相簿點第二張，按 Home，使用 `am kill` 結束背景程序，確認舊 PID 已消失。從啟動器入口恢復任務後確認 PID 改變，Viewer 檔名和原先相符，滑動後切換至另一張。新程序記錄一次資料夾復原和一次 Room 完整讀取（21 頁）。這次從任務保留的 Intent 恢復，沒有舊的記憶體快照可用。搜尋虛擬資料夾不使用此路徑。
- [Release 冷啟動](p0-grid-cold.csv)使用測試 VM 的測試金鑰簽署兩份 Plus Release。Focus 為網格改動前，Grid 含網格和 Viewer 復原修正。依 Focus、Grid、Grid、Focus 分四區塊，安裝後各捨棄一次暖身，再保留五輪。每次 `am force-stop` 後以 `am start -W` 開首頁，確認冷啟動成功，以 `TotalTime` 計時。未清系統檔案快取。
- 兩版各十輪，中位數 **539 → 529 ms（−1.9%）**，範圍分別 512–624 和 499–651 ms，符合退步不超過 3% 的門檻。範圍重疊，無法斷言啟動已加速。另在新版 Release 從首頁點選測試資料夾，確認正確進入相簿。這組結果與前述 4 GiB 模擬器的搜尋及捲動條件不同。

### 建置與回歸

遠端 VM 使用既有 Gradle 依賴。Core 與 Plus 的 Debug、Release 和 Debug Android 測試 APK 均建置成功，Core 281 項、Plus 368 項單元測試通過，沒有略過。包含 [ViewerPageRecoveryTest](../app/src/test/java/org/iurl/litegallery/ViewerPageRecoveryTest.kt) 的替換首批、排序、延遲實體化、不完整與已失效結果、取消測試。Core 的 Debug 與 Release 合併後權限均未列出網路存取或網路狀態權限。

Plus Debug 通過硬體裁切、七項搜尋操作回歸與十萬張索引對照。搜尋回歸涵蓋鍵盤與焦點、新查詢取代舊查詢、第二批前開圖、重建、篩選、相簿搜尋及 Viewer 順序。首屏、捲動及冷暖快取比較使用修正 Viewer 前的網格 APK，低記憶體重測與 Release 冷啟動才包含該修正。沒有在這組低記憶體實驗重跑首次建立索引。
