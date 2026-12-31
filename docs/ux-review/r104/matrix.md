# R104 ｜ Carbon 20　HBase 資料瀏覽

從乾淨 detached `4740272a5518d15c77fc68fe5754a1be6ae449f3` 進行。只更動 HBase 瀏覽元件、相應樣式、測試與證據。沒有修改 API、共用表格、SQL 頁或後端。

## 驗收判斷

原版的列鍵複製可能改寫內容，換頁完成還可能留著上一頁的詳情，建議修正後再整合。修後在合成合約下通過。**Carbon 20 的實際叢集位元組驗收仍保留**。本輪只證明本機編碼器與顯示相符，沒有讀取 HBase。

| 實際操作 | 修前 | 修後 |
| --- | --- | --- |
| 同一列族依序檢視空字串、缺欄、兩個空格、另一列族的文字 null | 空字串與空白皆像空格，缺欄與文字 null 都寫 null，只差樣式 | 空內容 · 0 B、未回傳、只有空白 · 2 B、原樣 null。空內容可看詳情，不能複製空值。缺欄無互動 |
| 兩把鍵同樣顯示 `a\x00\xFF`，按 Enter，看詳情，複製，再按 Esc | 原本有 BIN 標示，僅顯示文字 | 二進位鍵切換至 `61 00 FF`，可切回，複製目前畫面字串。文字鍵沒有十六進位動作。按 Esc 焦點歸還列鍵。另注入損壞字串，拒絕換算 |
| 第三頁文字鍵 `{"n":9007199254740993,"n":2}` 點複製 | 被當成 JSON，實際只剩第二個 n，另加換行與空格 | 逐字相等。複製以記憶體替身核對，沒有讀寫系統剪貼簿 |
| 在第一頁按下一頁，暫扣回應，按空白鍵重開舊列鍵詳情，再放行 | 已換成第二頁 d:2，舊鍵彈窗仍開著 | 接受新頁時關閉舊詳情。切換回應也重置手機展開列 |
| 第三頁上一頁注入 503，再重試，回第二、第一頁 | 已能留在第三頁，未觀察錯跳 | 仍留在第三頁，重試用第二頁原游標。回第一頁不附游標。另測前綴及起點含空白與反斜線、頁長 2，續頁只送 prefix、limit 和 cursor，回首頁使用原文字起點 |
| 目錄搜尋 notes，點 qa:notes，故意回傳 lab:events 的頁 | 標題為 B 表，內容與續頁游標來自 A 表 | 核對 table 後拒收，沒有錯列或下一頁。按查詢恢復 B。這是合成的錯誤回應，沒有證據顯示真實後端曾回錯表 |
| 切換命名空間，A 表續頁期間切到 B，再放行 A | 修後追加 | 只有 B 的列與欄位，無 A 的游標、起點或前綴。列族回全部，頁長保留。無 SQL 入口 |
| 選 f，翻到只有 foo 的頁，取消選擇 | 無列族操作 | 只顯示 f 的欄位，保留每筆列鍵。此頁沒有 f 時作明示，仍可往後翻。切換顯示不重新查詢。另驗無匹配空頁、缺游標不沿用 nextStartRow、截斷值保留後端標記 |
| 375 開闔目錄、展開列、點儲存格及翻頁 | 原本只有目錄可摺疊 | 目錄 Esc 歸還焦點。列可觸控、Enter 或空白鍵收展。摺疊鈕和下一頁實測高度至少 44 px。截圖檢查無頁面橫向溢位 |

## 後端欄位與 OpenSpec

- 靜態核對 [DTO](../../../platform-data-explorer/src/main/java/com/bdp/explorer/hbase/HBaseExplorerDtos.java)、[瀏覽服務](../../../platform-data-explorer/src/main/java/com/bdp/explorer/hbase/HBaseExplorerService.java) 與 [編碼器](../../../platform-data-explorer/src/main/java/com/bdp/explorer/hbase/HBaseCellCodec.java)。RowItem 只有 rowkey、rowkeyBinary、cells。CellValue 才有 value、timestamp、binary、truncated、originalBytes。空欄位只說本次未回傳，不推論不存在。列鍵無獨立原始長度或截斷旗標。
- 後端先試嚴格 UTF-8，再按控制字元等條件決定是否使用 HBase `Bytes.toStringBinary`。本機 shaded client 2.6.2 以可列印 ASCII 表示普通字元，反斜線及其他位元組以大寫 `\xHH` 表示。只有 rowkeyBinary 為真而且完全符合這個格式才顯示換算預覽。含替代字元、截斷後綴或不規範跳脫就保留文字。沒有把有損字串重編碼為原始位元組，沒有解析游標，也沒有把預覽填入起點。
- TableSummary 提供 columnFamilies。查詢參數只有 prefix、startRow 或 cursor、limit。列族以本頁 columns 的完整 `族名:` 前綴做欄位投影，不更動列數、游標或後端掃描。若要求全表只查特定列族，須由後端補掃描條件並建立相容的分頁契約。
- 對照 [資料瀏覽](../../../openspec/changes/add-data-explorer/specs/data-explorer/spec.md) 的目錄、列族、limit+1、二進位與 64 KiB 截斷，以及 [開發工作區](../../../openspec/changes/unify-data-development-workspace/specs/data-development/spec.md) 的不透明游標、回頁、手機、鍵盤與錯誤保頁。採用後者及現行 API 的 nextCursor 續頁。nextStartRow 無法涵蓋二進位鍵。上一頁是重新讀取原範圍，沒有快照保證。

## 實跑紀錄與限制

- 兩個建置均在獨占的 `127.0.0.1:18184` 先啟停、再重啟。無 Vite dev、代理或排程。測完關閉。Edge 159.0.4402.78，1366×850 滑鼠、375×812 觸控模擬。獨立瀏覽器上下文攔截 API，只有合成 GET，沒有真正連叢集、登入或執行 SQL。修前入口 `index-C27f1OWz.js`，修後 `index-Kf7np6ta.js`。
- [本輪瀏覽器案例](../../../platform-ui/tests/hbase-r104.browser.mjs) 修前繁中兩尺寸各 7 次合成列讀取，修後繁中、簡中、英文、日文各兩尺寸共 8 組通過，每組 19 次，合計 152 次合成列讀取。計數含故意失敗、錯表、延遲與取消的請求，未含舊案例、清單或結構查詢。
- [舊案例重跑](../../../platform-ui/tests/hbase-legacy-r104.browser.mjs) 修前、修後各 2 組通過。checkRows、checkWorkspace 的原斷言都保留，增加回環站參數與限定，舊預設值不變。checkRows 的替身原本對第二張表仍固定回第一張表名，本輪讓正常回應跟隨請求表名，錯表另由新案例負向驗證。舊案例不寫既有畫面。
- TypeScript、Vite、[4 項 Node 測試](../../../platform-ui/tests/hbase-display-r104.test.mjs) 通過，0 失敗、0 跳過。[離線交叉檢查](../../../platform-ui/tests/hbase-codec-r104.mjs) 用 JDK 17.0.10 在臨時目錄只編譯實際編碼器、DTO、例外類與合成輸入程式。256 種位元組混合向量、同顯示不同型別、空值與截斷案例通過。只載入本機 HBase shaded client 2.6.2 與 slf4j-api 2.0.16，無日誌提供者的提示符合此最小類別路徑。
- 未涵蓋真機、深色主題、讀屏、其他瀏覽器、真實 HBase RPC、表異動並行、跨版本編碼、實際授權及全站回歸。後續如要宣稱列鍵原始位元組可匯出，需由服務提供明確的逐列無損欄位與長度合約，並在另行授權的獨立 HBase 測試環境核對寫入位元組與讀回結果。

## 畫面

| 情境 | 1366 | 375 |
| --- | --- | --- |
| 空內容、未回傳與文字 | [原畫面](before-1366-cells.png) · [修正後](after-1366-cells.png) | [原畫面](before-375-cells.png) · [修正後](after-375-cells.png) |
| 二進位鍵 | [原畫面](before-1366-binary.png) · [修正後](after-1366-binary.png) | [原畫面](before-375-binary.png) · [修正後](after-375-binary.png) |
| 續頁抵達時的詳情 | [原畫面](before-1366-arrival.png) · [修正後](after-1366-arrival.png) | [原畫面](before-375-arrival.png) · [修正後](after-375-arrival.png) |
| JSON 外觀的文字鍵 | [原畫面](before-1366-json.png) · [修正後](after-1366-json.png) | [原畫面](before-375-json.png) · [修正後](after-375-json.png) |
| 上一頁失敗 | [原畫面](before-1366-failed-back.png) · [修正後](after-1366-failed-back.png) | [原畫面](before-375-failed-back.png) · [修正後](after-375-failed-back.png) |
| 錯表回應注入 | [原畫面](before-1366-mismatch.png) · [修正後](after-1366-mismatch.png) | [原畫面](before-375-mismatch.png) · [修正後](after-375-mismatch.png) |
| 十六進位預覽 | [修正後](after-1366-hex.png) | [修正後](after-375-hex.png) |
| 本頁只看 f | [修正後](after-1366-family.png) | [修正後](after-375-family.png) |
| 此頁無 f | [修正後](after-1366-no-family.png) | [修正後](after-375-no-family.png) |
| 空結果 | [修正後](after-1366-empty.png) | [修正後](after-375-empty.png) |
| 切表後釋放舊請求 | [修正後](after-1366-table-b.png) | [修正後](after-375-table-b.png) |
| 簡中 | [修正後](after-1366-cells-zh-CN.png) | [修正後](after-375-cells-zh-CN.png) |
| 日文 | [修正後](after-1366-cells-ja.png) | [修正後](after-375-cells-ja.png) |
| 英文 | [修正後](after-1366-cells-en.png) | [修正後](after-375-cells-en.png) |

## 本機重跑

工作目錄為獨立副本的 `platform-ui`，沿用本機離線依賴、Node 24、Edge 及 Playwright 1.51.1。設定 CPU 親和性與暫存目錄後執行。瀏覽器腳本每輪先在回環埠啟動、關閉並重新監聽，再開始操作，若埠被占用則改用系統指派埠。測完自動關閉，不需開發伺服器。

```powershell
$ErrorActionPreference = 'Stop'
[System.Diagnostics.Process]::GetCurrentProcess().ProcessorAffinity = 3
$env:GOMAXPROCS = '2'
$env:RAYON_NUM_THREADS = '2'
$env:UV_THREADPOOL_SIZE = '2'
$env:OMP_NUM_THREADS = '1'
$tmp = Join-Path (Get-Location) '../target/r104'
[void][IO.Directory]::CreateDirectory($tmp)
$env:TEMP = $env:TMP = (Resolve-Path $tmp).Path
$env:BDP_PW = "$env:LOCALAPPDATA\npm-cache\_npx\a8a7eec953f1f314\node_modules\playwright"
node --max-old-space-size=1400 node_modules/typescript/bin/tsc --noEmit
if ($LASTEXITCODE) { throw 'tsc' }
node --test --test-concurrency=1 tests/hbase-display-r104.test.mjs
if ($LASTEXITCODE) { throw 'test' }
node --max-old-space-size=1300 --input-type=module -e "import {build} from 'vite'; await build({envFile:false,build:{outDir:'../target/r104/after',emptyOutDir:false}})"
if ($LASTEXITCODE) { throw 'build' }
node tests/hbase-codec-r104.mjs '<TOOL_ROOT>/jdk/jdk-17.0.10' '<TOOL_ROOT>/maven/repo'
if ($LASTEXITCODE) { throw 'codec' }
node tests/hbase-legacy-r104.browser.mjs
if ($LASTEXITCODE) { throw 'legacy' }
node tests/hbase-r104.browser.mjs
if ($LASTEXITCODE) { throw 'browser' }
```

舊案例比較用 `node tests/hbase-legacy-r104.browser.mjs --before`，原版重現用 `node tests/hbase-r104.browser.mjs --before`。本次先將修正前的靜態建置留在 `target/r104/before`，修正後放在 `target/r104/after`，兩者皆不上版。若要重建舊版，從本輪父提交的獨立副本以同一方式建置，將輸出位置指向本次測試副本的 before 目錄即可。腳本會更新相應截圖。
