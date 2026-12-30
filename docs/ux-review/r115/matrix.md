# R115 ｜ Carbon 15　計算作業錯誤摘要的長行定位

**結論**　基線可以選到正確行，卻把視窗停在超長行開頭，錯誤詞仍在畫面外。修後同時顯示錯誤詞和原行號。合成失敗嘗試之間沒有重現舊行號殘留。摘要來自作業，無法僅憑目前嘗試編號判斷其歸屬，故補上四語提示。保留每段 20 行、原有循環定位和返回清單行為。

工作樹原為乾淨 detached `de59045efc5248f863f75ae06526296dc3f865d1`。確認祖先關係後只以快轉移至指定的 R111 基線 `9953fbec2fec402d6c62799af86bcac244862c36`。該物件標題提到整合 R109，本次以完整 SHA 為準。產品變更限 [JobDiagnostic.tsx](../../../platform-ui/src/pages/JobDiagnostic.tsx) 及 [專用樣式](../../../platform-ui/src/pages/JobDiagnostic.css)。

## 與 R86 的分界

先核對 [R86 矩陣](../r86/matrix.md) 和 [操作腳本](../r86/detail.mjs)。R86 已驗證 65 行分段、320 字元的普通長行、短錯誤行 30 → 56 → 30、狀態變更、過期回應、概覽下鑽和返回。本輪沿用其短錯誤行案例，新增錯誤詞本身在長行後段、失敗換失敗、內容完全相同但嘗試變更、晚回覆與焦點檢查。未重跑 R86 的概覽、跨環境與撤權全流程。

靜態核對 [ComputeJobService](../../../platform-job-ops/src/main/java/com/bdp/jobops/service/ComputeJobService.java) 及 [ComputeJob 型別](../../../platform-ui/src/types/api.ts)。errorMessage 取自作業，attemptStatus 另由目前嘗試取得。/jobs 的搜尋是清單篩選，詳情提供定位錯誤，沒有歷史嘗試選單或任意日誌全文搜尋。本輪以實際重新整理操作切換合成清單的 activeAttemptId，沒有把離線任務 RunLogs 的功能算進來。沒有新增服務、重試或啟停作業。

## 操作與證據

以 #115 搜尋後展開。第 27 行有 2,584 個字元，錯誤詞前為連續英數，後接中日文。首份摘要共 47 行含空行及 CRLF，約 3,034 個字元。另驗 1,416 字元中文單行與 2,596 字元長類別名。最大 65 行，逐組執行，沒有壓力測試。

以下是繁中介面第 27 行「エラー」文字上緣相對日誌捲動區頂端的距離，單位為 CSS px。以 DOM Range 量測文字矩形，核對中心點實際命中的元素，不只檢查整行焦點。

| 畫面 | 捲動區高度 | 修前 | 修後 |
| --- | ---: | ---: | ---: |
| 375×812 深色觸控 | 244 | 1,293 | 81 |
| 1366×850 淺色滑鼠 | 255 | 316 | 86 |
| 320×568 淺色觸控 | 170 | 1,584 | 57 |

| 操作 | 原版 | 修後 |
| --- | --- | --- |
| 前後翻段，定位 27 → 43 → 27 | 27 有焦點卻看不到錯誤詞，43 正常 | 兩個詞都可見，原行文字逐字相同。醒目標詞，行號隨折行保持可見 |
| 單行尾端「错误」及超長類名的 Exception | 三尺寸都只顯示起始片段 | 跳至各自的錯誤詞，保留原文字與行號。只有一個錯誤時可重複定位 |
| #1151 → #1152 皆失敗 | 原本就清除第 27 行位置 | 新摘要從頂端開始，無上次標示，點擊後只定位新第 3 行「錯誤」 |
| #1153 → #1154 相同單行，暫扣 #1154 再顯示 #1155 後釋放 | 舊標示原已重置。摘要無嘗試歸屬說明 | 換嘗試後捲動歸零，不帶入舊定位。明示摘要未標明所屬執行。延遲回應沒有蓋掉 #1155 或新第 3 行 |
| 清單返回、再進入、Esc | 原返回功能可用 | 保留 #115，焦點回原列，再進入未自動標示。RUNNING 不顯示舊摘要，無匹配時停用定位，空內容無日誌框 |
| 行動版操作與鍵盤 | 未重現整頁橫溢 | 實按觸控、滑鼠、Enter、Esc。檢查文件、詳情和日誌區水平寬度，跳轉後以三個高度測試每個操作鍵有無被遮擋 |

## 驗收結果與限制

- 靜態站 `127.0.0.1:18184`，每次啟動、關閉、重啟後操作，結束關閉。修前 `index-tC57Y0DY.js`，修後 `index-CppSQTw0.js`。瀏覽器全新上下文，合成唯讀權限，僅允許測試替身 GET，未連真實帳號、資料庫、引擎或外部服務。未建立排程。
- TypeScript、Vite、6/6 項既有針對性測試通過。兩版建置都提示部分打包檔超過 500 kB，本輪未調整打包設定。
- Edge 159.0.4402.78，修前繁中 3 組重現，修後三尺寸各繁中、簡中、英文、日文，共 12/12 通過。每尺寸繁中 11 次 /jobs 讀取，另三語各 9 次，修後共 114 次合成作業清單讀取。R86 的短行循環及長類名只在繁中三尺寸加測。
- 僅定位每行首個符合既有關鍵詞規則的文字，沒有推論根因。行號是本次回傳摘要內的行號。無法驗證真實引擎完整日誌、上游截斷、摘要的確切嘗試或歷史讀取。未測實機、其他瀏覽器、讀屏或全站整合。

## 截圖

| 情境 | 375 | 1366 | 320 |
| --- | --- | --- | --- |
| 日文錯誤詞在第 27 行後段 | [原版](before-375-long.png) · [修後](after-375-long.png) | [原版](before-1366-long.png) · [修後](after-1366-long.png) | [原版](before-320-long.png) · [修後](after-320-long.png) |
| 另一失敗嘗試的第 3 行 | [原版](before-375-attempt.png) · [修後](after-375-attempt.png) | [原版](before-1366-attempt.png) · [修後](after-1366-attempt.png) | [原版](before-320-attempt.png) · [修後](after-320-attempt.png) |
| 返回 #115 | [原版](before-375-return.png) · [修後](after-375-return.png) | [原版](before-1366-return.png) · [修後](after-1366-return.png) | [原版](before-320-return.png) · [修後](after-320-return.png) |
| 中文錯誤詞在單行尾端 | [原版](before-375-single.png) · [修後](after-375-single.png) | [原版](before-1366-single.png) · [修後](after-1366-single.png) | [原版](before-320-single.png) · [修後](after-320-single.png) |
| 相同摘要再換嘗試，尚未定位 | [原版](before-375-same.png) · [修後](after-375-same.png) | [原版](before-1366-same.png) · [修後](after-1366-same.png) | [原版](before-320-same.png) · [修後](after-320-same.png) |
| 長類名尾端 Exception | [原版](before-375-exception.png) · [修後](after-375-exception.png) | [原版](before-1366-exception.png) · [修後](after-1366-exception.png) | [原版](before-320-exception.png) · [修後](after-320-exception.png) |
| 簡中 | [修後](after-375-long-zh-CN.png) | [修後](after-1366-long-zh-CN.png) | [修後](after-320-long-zh-CN.png) |
| 英文 | [修後](after-375-long-en.png) | [修後](after-1366-long-en.png) | [修後](after-320-long-en.png) |
| 日文 | [修後](after-375-long-ja.png) | [修後](after-1366-long-ja.png) | [修後](after-320-long-ja.png) |

## 本機重跑

工作目錄為獨立副本的 `platform-ui`，沿用本機離線依賴、Node 24、Edge 及 Playwright 1.51.1。設定 CPU 親和性與暫存目錄後執行。瀏覽器腳本每輪先在回環埠啟動、關閉並重新監聽，再開始操作，若埠被占用則改用系統指派埠。測完自動關閉，不需開發伺服器。

```powershell
$ErrorActionPreference = 'Stop'
[System.Diagnostics.Process]::GetCurrentProcess().ProcessorAffinity = 3
$env:GOMAXPROCS = '2'
$env:RAYON_NUM_THREADS = '2'
$env:UV_THREADPOOL_SIZE = '2'
$env:OMP_NUM_THREADS = '1'
$tmp = Join-Path (Get-Location) '../target/r115'
[void][IO.Directory]::CreateDirectory($tmp)
$env:TEMP = $env:TMP = (Resolve-Path $tmp).Path
$env:BDP_PW = "$env:LOCALAPPDATA\npm-cache\_npx\a8a7eec953f1f314\node_modules\playwright"
node --max-old-space-size=1400 node_modules/typescript/bin/tsc --noEmit
if ($LASTEXITCODE) { throw 'tsc' }
node --test --test-concurrency=1 --test-name-pattern="^inspection and job|^incident and jobs|^triage uses|^job bindings|^source selection stays pinned|^job instants" tests/offline.test.mjs tests/review-contracts.test.mjs
if ($LASTEXITCODE) { throw 'test' }
node --max-old-space-size=1300 --input-type=module -e "import {build} from 'vite'; await build({envFile:false,build:{outDir:'../target/r115/after',emptyOutDir:false}})"
if ($LASTEXITCODE) { throw 'build' }
node tests/job-logs-r115.browser.mjs
if ($LASTEXITCODE) { throw 'browser' }
```

原版比較用 `node tests/job-logs-r115.browser.mjs --before`。本次先將修正前的靜態建置留在 `target/r115/before`，修正後放在 `target/r115/after`，兩者皆不上版。若要重建舊版，從本輪父提交的獨立副本以同一方式建置，將輸出位置指向本次測試副本的 before 目錄即可。腳本會更新相應截圖。

整合版請在含本提交的隔離副本上執行同一段命令，建置來源就是該副本的整合版本。若整合測試已產出相同路徑的靜態檔，完成上述環境設定後，只需執行 `node tests/job-logs-r115.browser.mjs`。亦可由採用同一 [隔離站介面](../../../platform-ui/tests/isolated-review-site.mjs) 的整合劇本匯入 [checkJobLogs(visit)](../../../platform-ui/tests/job-logs-r115.browser.mjs)，以 /jobs 為入口。測試不需要主站或後端。
