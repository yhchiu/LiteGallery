# 自訂順序後的固定短滑與首頁首屏覆測

2026-12-30 ・ [自訂順序與上次實測](folder-order.md) ・ [效能門檻](plans/2026-12-28-roadmap.md) ・ [日常操作](plans/2026-12-28-02-everyday-browsing.md)

**固定短滑尚未通過 5% 門檻。** 每輪重裝的前後版 P95 從 33 到 38 ms（+15.15%），同一安裝下多次重開為 33 到 34 ms（+3.03%）。無索引首頁的封面預繪 P95 在未錄製時改為降低 61 ms，但兩次逐幀追蹤都看到新版在綁定後多花時間等繪製。這次沒有調整 App 排程、快取或圖片品質。

## 比較方式

上次自訂順序版在固定短滑的 P95 從 32 增至 34 ms，合併兩組共 20 對，增加 6.25%。無索引首張封面的預繪 P95 也在兩種測法分別增加 128、85 ms。本次重開同一台測試 VM，先以同一份 APK 分兩組測試，量測相同程式在不同輪次的波動。接著比較舊版和新版，將測試 APK 固定。這次只改分析工具和文件。

| 代號 | Plus Debug | SHA-256 前 12 碼 |
| --- | --- | --- |
| old | [首頁隱藏版](folder-visibility.md) `a5aa8f7` | `358a9853462b` |
| new、a、b | [自訂順序版](folder-order.md) `5b20a90` | `b0bb754d86ba` |
| 全程使用的測試 APK | 自訂順序版 | `1e423f79fe15` |

- 使用遠端 Android 14 x86_64 唯讀模擬器，4 vCPU、SwiftShader 軟體繪圖、720 × 1280、320 dpi。一般應用程式 heap 成長上限 192 MiB，開機後 `MemTotal` 為 2,534,120 KiB。完整授權，10 萬張合成照片與 160 支本機影片，預設排序。沒有使用釘選、隱藏或自訂順位。
- [indexedScroll](../app/src/androidTest/java/org/iurl/litegallery/P0RegressionTest.kt) 直接啟動相簿。每輪核對測試成功、同一程序只出現一次 `source=room rows=100000`、網格載入 10 萬張、總距離 7,200 px。每段線性滑動 360 px，耗時 300 ms，等停止再等 100 ms，正反方向各 10 段。未開啟首頁。沒有同時編譯、擷取 heap 或執行其他裝置測試。
- 除特別註明，時間單位為 ms。以每輪 `gfxinfo` 的 P95、P99 各取中位數。掉幀率以所有正式樣本的 Janky frames 合計除以總幀數。CSV 保留暖身輪 `iteration=0`，計算時排除。各次安裝保留 App 資料與快取。無索引首屏實驗另行移開專用測試資料庫。
- 功能本身使用的順位儲存及拖曳介面都不在捲動測試的執行路徑。即使兩組表現不同，整個 APK 對照仍無法定位到單一程式變動。

## 固定短滑

[同版兩組](order-check-same.csv)和[前後版](order-check-versions.csv)各測十對，每輪重裝 App 和測試 APK，再以新程序啟動。奇數輪先 b 或 new，偶數輪先 a 或 old。

| 組別 | 正式次數 | P95 | P99 | 掉幀率 |
| --- | ---: | ---: | ---: | ---: |
| 同版 a | 10 | 33 | 48 | 10.51% |
| 同版 b | 10 | 33 | 57 | 10.86% |
| 每輪安裝 old | 10 | 33 | 53 | 10.69% |
| 每輪安裝 new | 10 | 38 | 57 | 11.32% |
| 分組安裝 old | 12 | 33 | 59 | 10.62% |
| 分組安裝 new | 12 | 34 | 55 | 10.79% |

同版 a、b 的 P95 中位數相同，單輪仍落在 32–44 ms。用這 20 筆做敏感度檢查，每對取一筆給 a，另一筆給 b，限制兩組各有 5 次先跑。共有 252 種分配，P95 中位數的絕對差距為 0、2、4、6 ms 的組合數依序為 78、128、34、12。**同一個 APK 的數據也可能出現 2 ms 的差距。** 這只是改變同一批資料的分組方式，沒有增加樣本，也不能當作不同版本的顯著性檢定。

前後版 P95 增加 5 ms（+15.15%）。新版三次較快、一次相同、六次較慢，逐對相減後的中位數為 +3 ms。前 3 對新版較快，最後 4 對新版都較慢，兩個方向都涵蓋先跑與後跑。兩版每輪都是一次 GC。配置量中位數為 2,756,472 → 2,743,152 位元組，結束時 PSS 約 140.2 → 140.1 MiB。單看這組資料，**固定短滑超過 5% 門檻**。

[分組安裝](order-check-installed.csv)另測同一版本安裝後多次開相簿。區塊順序是舊、新、新、舊、新、舊、舊、新。每區塊只安裝一次，暖身一次再測 3 次，仍逐次強制停止並開新程序。還原無索引測試前的測試庫，其他條件相同。這組 P95 增加 3.03%，在門檻內。各區塊正式樣本的 P95 中位數依序為 34、34、34、32、32、32、34、32 ms。這組每版僅 4 次獨立安裝，暖身、執行順序和測量時段都可能影響差距。兩組測法分開判讀，保留每輪安裝超標的紀錄。

### 逐幀診斷

另做[固定短滑追蹤](order-check-frames.csv)。每版暖身一次，再交替安裝六對，奇數輪先 old，偶數輪先 new。啟用 Perfetto 時兩版的 `gfxinfo` P95 中位數都是 41 ms，P99 都是 59 ms。錄製會改變時序，這些數字不併入效能驗收。

[分析查詢](../scripts/album-scroll.sql)從 `P0Bench` 確認程序和手勢，選取與該程序第一次至最後一次 `RV Scroll` 重疊的主執行緒及 RenderThread 畫格，逐幀計算與各排程狀態重疊的時間。下表是逐輪 P95 的中位數，以微秒計。分位數可能取自不同幀，不能相加。CPU 數值表示 Android 客體排程器標為 Running 的時間，無法反映外層 VM 暫停或實體 CPU 的全部狀況。排隊時間為已可執行但尚未取得 CPU 的 `R` 或 `R+`，其餘非執行時間可能包含等鎖或休眠。

| 指標（µs） | 舊版 | 新版 |
| --- | ---: | ---: |
| 主執行緒單幀 | 19,821 | 21,866 |
| 主執行緒 CPU | 10,193.5 | 10,631 |
| 主執行緒排隊 | 3,943.5 | 4,416.5 |
| 主執行緒其餘非執行時間 | 14,593.5 | 15,343.5 |
| 主執行緒 `postAndWait` | 15,561 | 17,169 |
| 網格單次綁定 | 4,767.5 | 5,259.5 |
| RenderThread 單幀 | 25,070.5 | 25,469.5 |
| RenderThread CPU | 14,778.5 | 15,486 |
| RenderThread 排隊 | 3,194.5 | 3,093 |
| RenderThread 其餘非執行時間 | 16,771 | 16,696 |

兩版的綁定與建立項目數中位數均為 67 和 28，12 輪正式樣本各記錄到 110 次 Glide `decodeBitmap`。新版的主執行緒單幀 P95 中位數多 2.045 ms，同步等待繪製的 `postAndWait` 本身也有變慢的跡象（+1.608 ms），綁定 P95 增加 0.492 ms。沒有逐幀因果證據可將整個 5 ms 差距算到某一項。

## 首張封面

沿用[上次獨立覆測方式](folder-order.md#首張封面預繪覆測)。每次強制停止，在可丟棄的模擬器上移開 App 資料庫，維持媒體、快取、授權與一般排序不變。每次確認冷啟動成功，核對該程序只有一筆首張可點封面預繪時間（`coverMs`）。這是從首頁開始計時，早於畫面真正顯示。觀測到預繪後停止，不列入完整建庫或 Release 啟動數字。

[本次分組](order-check-cover.csv)依序舊、新、新、舊、新、舊、舊、新，與[上次](folder-order-blocks.csv)相反。每區塊只安裝一次，暖身一次後測五次。每版 20 次的 P95 取第 19 小的數值。

| 無索引首頁預繪 | 中位數 | P95 | 最慢 |
| --- | ---: | ---: | ---: |
| 上次，先新 | 1,069 → 1,077 | 1,141 → 1,226 | 1,187 → 1,231 |
| 本次，先舊 | 1,078 → 1,067.5 | 1,235 → 1,174 | 1,315 → 1,277 |

本次中位數降低 10.5 ms，P95 降低 61 ms，和上次的 +85 ms 方向相反。上次完整建庫組仍有 +128 ms 的 P95 退步，本次只追至預繪，不混入完整建庫驗收。沒有證據可單憑安裝順序推斷改善或排除回歸。

### 首頁逐幀分析

使用 [home-cover.pbtxt](../scripts/home-cover.pbtxt) 和[擴充的查詢](../scripts/home-cover.sql) 重讀上次 16 份追蹤，並反轉每對版本順序另錄 16 份。兩輪都是每次先安裝、移開資料庫，啟動前約 0.5 秒開始錄製，每版 8 次，皆保留。[逐次結果](order-check-home-trace.csv)的 `prior` 是上次原檔的重算，`repeat` 是本次測試，無法對應的欄位標為 `na`。首頁第一個 `traversal` 可能只有載入提示，第一次 `RV OnLayout` 也可能只排到標頭。用第二次 `RV OnBindView` 的起點近似第一張封面綁定的起點。預繪記號取自[首頁第一個可點、可見且有 Bitmap 的縮圖](../app/src/main/java/org/iurl/litegallery/BrowseTiming.kt)。

| 事件或耗時（ms，中位數） | 上次舊 → 新 | 本次舊 → 新 |
| --- | ---: | ---: |
| 首次 traversal 開始 | 175.5 → 185 | 172 → 181.5 |
| 首次列表排版開始 | 227.5 → 231 | 214 → 224.5 |
| 首次 traversal 結束 | 546 → 582 | 532 → 548 |
| 工作執行緒最長 Binder 呼叫耗時 | 109.5 → 115.5 | 101 → 106 |
| 封面綁定開始 | 677.5 → 719 | 660 → 727 |
| 封面綁定至預繪耗時 | 421.5 → 460.5 | 418.5 → 470 |
| 預繪前 Glide 解碼累計耗時 | 1 → 1 | 1 → 1 |
| 預繪前主執行緒 `postAndWait` 累計耗時 | 296.5 → 332 | 293 → 346.5 |
| 封面預繪 | 1,098.5 → 1,202.5 | 1,082.5 → 1,217.5 |
| 封面繪製結束 | 1,482 → 1,590 | 1,490.5 → 1,605.5 |

上次有 10/16 筆能配到實際顯示幀，本次有 7/16 筆。本次舊版配到 5/8，新版只有 2/8，不能用這些樣本直接比較上屏時間。各階段耗時逐筆相減後再取中位數。上一輪新版第 3 次的工作執行緒 Binder 呼叫持續 712 ms，結束時間超過首個 traversal 結束約 483 ms。其餘 31 筆中最長的工作執行緒 Binder 呼叫都在首個 traversal 結束前完成。即使沒有重現這一筆極端值，錄製時新版的封面綁定、預繪與繪製結束都較晚。

### 綁定至預繪區間

將排程和事件切片裁切在封面綁定開始到預繪之間再加總。以下是每輪耗時總和的中位數。等待和繪製會重疊，不能相加推算總延遲。

| 區間內耗時（ms） | 上次舊 → 新 | 本次舊 → 新 |
| --- | ---: | ---: |
| 主執行緒 CPU | 102.5 → 122 | 100 → 104 |
| 主執行緒排隊 | 7 → 5.5 | 10 → 6.5 |
| 主執行緒 `postAndWait` | 295.5 → 331.5 | 292.5 → 346 |
| RenderThread CPU | 333.5 → 372 | 342 → 380.5 |
| RenderThread 排隊 | 17.5 → 10.5 | 6 → 6.5 |
| 著色器編譯 | 264.5 → 294 | 263.5 → 268 |

32 份追蹤中，每份都有 3 次 `DrawFrames` 和 3 次 `postAndWait` 與這段時間重疊。兩輪新版 RenderThread CPU 中位數都多 38.5 ms，主執行緒等待分別多 36、53.5 ms，兩者比排程排隊及解碼耗時更值得優先查。著色器編譯增加幅度不一致。相同的繪製次數不能保證每一幀都做相同的事。SwiftShader 和錄製本身都可能影響結果，目前還不能將差距歸因於特定控制項。

## 判斷與後續

- **保留兩組效能疑點。** 每輪重裝的固定短滑仍超標，無索引封面在不錄製時未穩定重現退步，錄製時新版的繪製等待連續兩組較長。先沿用相同 APK 做硬體加速實機對照，對齊螢幕更新率、網格、電源與溫度狀態。分開測固定距離、原手勢及無索引首張實際顯示幀，不能用模擬器的預繪替代實機驗收。
- **有足夠依據才改 App。** 若實機仍有相同等待，先在測試副本追查首次繪製的圖層、背景及佈局成本，一次只改一項。相簿另查綁定與繪製等待，避免從首頁結果直接推論相簿慢幀原因。現有證據不足以支持加大快取、降低縮圖品質或改寫索引。自訂封面延後，保留一般排序未啟用自訂功能的對照。
- 本輪只有同機 Plus Debug 短滑、冷啟動預繪與分段追蹤。未重測 Release 啟動、完整建庫、長滑、手動搜尋、長時間記憶體或對 01 凍結版的累積差距。既有結果見[上次驗證](folder-order.md)。沒有可連線的實體 Android 裝置。

## 重測方式

沿用[專用樣本與暖身條件](p0-grid-sizing.md#重跑方式與回退)，安裝上表列出的 Plus Debug 和固定的測試 APK，確認裝置上已有完整索引和授權。日常計時只執行 `run_fixed_scroll`，記錄當次程序的 `P0Bench`、`IndexPerf`。另起一輪診斷才加錄 Perfetto。下例在專用 Android 14 模擬器上操作，`tp` 設為 Trace Processor v60.0 的執行檔路徑。

```bash
set -euo pipefail
export ANDROID_SERIAL="${ANDROID_SERIAL:?select the benchmark emulator}"
pkg=org.iurl.litegallery
run_fixed_scroll() {
    adb shell am instrument -w -e p0Images 100000 -e p0Motion fixed \
        -e class "$pkg.P0RegressionTest#indexedScroll" \
        "$pkg.test/androidx.test.runner.AndroidJUnitRunner"
}
out="/data/misc/perfetto-traces/lg-fixed-$$.pftrace"
mkdir -p perf-results
adb shell -T "perfetto --txt -c - -o $out" <scripts/album-scroll.pbtxt &
recorder=$!
sleep 1
run_fixed_scroll
wait "$recorder"
adb pull "$out" "perf-results/fixed-$$.pftrace"
"$tp" query -f scripts/album-scroll.sql "perf-results/fixed-$$.pftrace"
```

每份追蹤只跑一次。核對 instrumentation 輸出為 `OK (1 test)`，且有實際執行的 `.` 與對應計時訊息。核對查詢只回一列，手勢及樣本筆數符合預期。預設錄製 22 秒，長滑或較慢的裝置應先延長時間，檢查沒有環形緩衝區覆寫。首頁另依[首張封面追蹤方式](home-cover-performance.md)使用獨立設定。

若需要重算同版分組敏感度，在專案根目錄執行以下程式，輸出為中位數差距絕對值的次數分布。

```python
import csv
from collections import Counter
from itertools import combinations
from statistics import median

with open("docs/order-check-same.csv") as source:
    p95 = {(int(r["iteration"]), r["apk"]): int(r["p95Ms"]) for r in csv.DictReader(source)}
pairs = [[p95[i, k] for k in ("ba" if i % 2 else "ab")] for i in range(1, 11)]
diffs = Counter()
for first in combinations(range(10), 5):
    a = [pair[int(i not in first)] for i, pair in enumerate(pairs)]
    b = [pair[int(i in first)] for i, pair in enumerate(pairs)]
    diffs[abs(median(a) - median(b))] += 1
print(diffs)
```

### 分析工具核對

- [捲動設定](../scripts/album-scroll.pbtxt)和[查詢](../scripts/album-scroll.sql)支援從同一筆 `P0Bench` 判讀 `short`、`fixed`、`long`、`fixedLong`。缺少或重複計時訊息、沒有兩種執行緒畫格，或排程狀態無法涵蓋完整畫格時不回傳結果。沿用原查詢並只改手勢篩選作對照，14 份固定短滑及另外 1 份原手勢短滑的既有 10 欄數值逐筆相同。原手勢只驗證工具，未納入正式比較。
- 首頁查詢多記首次 traversal、列表排版、最長 Binder 呼叫的開始點及綁定後等待。重讀上次 16 份追蹤，原有欄位與[原始報表](folder-order-trace.csv)相同。另用合成事件核對重複訊息、排程缺口、同長 Binder 取較早一次、跨邊界裁切與缺少事件的處理。
