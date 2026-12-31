# R124　調度實例的異動、產出與中斷

基線 `6407ce4`。Carbon 25 涉及的「排程成功但零產出」仍需引擎提供可信數據。這次修正 [調度清單的執行摘要](../../../platform-ui/src/pages/offline/RunSummary.tsx)，只套用在 [Operations](../../../platform-ui/src/pages/offline/Operations.tsx) 使用的 compact 模式。保留實例狀態、詳情和嘗試切換。沒有增加告警、重送、阻斷下游或更改權限。

## 先核對計數來源

|可見事實|如何判讀|
|---|---|
|[RunStore.Run](../../../platform-offline-scheduler/src/main/java/com/bdp/offline/RunStore.java) 只有 reason 等實例欄位，沒有結果列數或目標分區產量。[DispatchLedger](../../../platform-offline-scheduler/src/main/java/com/bdp/offline/DispatchLedger.java) 成功時用 `path("affectedRows").asLong()` 寫入數字。|計數缺省可被記成 0。若 reason 本身不存在或無合法計數，顯示未提供。僅從 SUCCESS 和合法的十進位 long 文字讀取異動值。|
|[SQL Worker](../../../offline-backfill-runner/offline_sql.py) 非 Hive 查詢逐批讀完結果集，不將回傳列數加到異動數。其餘語句累加異動，Hive 取驅動計數，未知也可能記 0。|異動 0、異動正數、日誌中某一行 affected、空日誌都不足以證明實際目標產出。不能從現在的草稿推定歷史實例執行了哪段 SQL。|
|DispatchLedger 同次嘗試已出現完成語句時，失敗或中斷原因可帶 `SQL_PARTIAL_EXECUTION:` 前綴。後綴另有 `SQL_CANCEL_UNCONFIRMED`。|前者要求核對先前寫入，即使日誌寫 affected 0 也一樣。後者表示遠端停止未確認，單獨出現時不推論已有語句完成。兩者都無法判定提交筆數。|
|[選取查詢](../../../platform-server/src/main/java/com/bdp/server/config/EditorQueryController.java) 另走具查詢權限的讀取 API。[Doris 回應](../../../platform-data-explorer/src/main/java/com/bdp/explorer/doris/DorisExplorerService.java) 含 columns、rows、rowCount、truncated。|有欄位且未截斷的空集合才是本次查詢回傳 0 列。無欄位時不報 0。截斷只反映預覽，不能套到任何調度實例。|

## 操作矩陣

|合成案例|操作與觀察|畫面|
|---|---|---|
|#625　SUCCESS，affectedRows=0|舊清單只見異動 0 和查詢列數未知。現在標明 0 可能是預設值，查詢與產出列數未知。開啟實例核對業務時間與版本，切到第 1 次嘗試不沿用第 2 次摘要。|[375 前](before-zh-TW-375-logs-list.png) · [375 後](after-zh-TW-375-logs-list.png) · [唯讀詳情](after-zh-TW-375-reader-zero.png)|
|#622、#618 未提供，#621、#619 有異動|null 和非契約的 rowCount=0 均不補零。12 及 9223372036854775807 保留原值，未當成查詢或產出總數。|[桌面前](before-zh-TW-1366-logs-list.png) · [桌面後](after-zh-TW-1366-logs-list.png) · [英文](after-en-1366-reader-list.png)|
|#624 FAILED、#623 與 #616 TIMEOUT|改前兩筆 TIMEOUT 都縮為 SQL_PARTIAL_EXECUTION:SQL_CA… 。改後三者均提示有語句已完成，僅 #623 額外顯示停止未確認。#616 不宣稱資源已釋放。桌面 Enter、手機點按均能開合原始代碼。普通失敗 #620 無部分執行提示。|[前](before-zh-TW-1366-reader-failures.png) · [後](after-zh-TW-1366-reader-failures.png) · [手機原碼](after-zh-TW-375-logs-code.png) · [簡中](after-zh-CN-375-reader-failures.png)|
|#623 兩次嘗試、有或無日誌權限|第 2 次日誌為 statement 1 affected 0，保留雙重風險。切到第 1 次的 affected 13，不顯示第 2 次的原因或成功計數。無日誌權限仍可看實例摘要，日誌請求為 0。|[可讀日誌](after-zh-TW-375-logs-detail.png) · [無日誌權限](after-zh-TW-375-reader-detail.png)|
|#617 LOST 和手動刷新|原先缺原因只顯示破折號。現在明示執行結果未知、先核對遠端作業。刷新後 #614 可另看 WORKER_ERROR，#613 同時保留未確認和先前寫入提醒，#615 僅有停止未確認。|[日文](after-ja-375-reader-lost.png) · [桌面](after-zh-TW-1366-logs-lost.png)|
|獨立查詢對照|既有 R105 腳本用合成回應驗有欄位零列、無結果集、200 列截斷。返回調度 #401 的異動 0，無預覽截斷標籤。|[零列](control-empty.png) · [無結果集](control-none.png) · [截斷](control-part.png)|

## 驗收結果

- 基線 `index-DJrLN7Yk.js`，繁中兩尺寸、含及不含日誌權限共 4 組，埠 54057。第一版 `index-Dyxshcxh.js` 跑完 16 組，埠 62022。檢視對照圖時另確認 #617 LOST 的空摘要，追加修正後再建置。
- 最終版 `index-CbmuU91B.js`，繁中、簡中、英、日各測 375×812 深色觸控與 1366×768 亮色鍵盤，兩種日誌權限共 16/16。每組走週期實例、詳情、失敗篩選及刷新。僅需實例資料即可讀取風險，受限組未呼叫日誌。最終埠 55946。
- R105 完整合成對照在第一版用埠 50210，四語、雙尺寸各回傳 3 組查詢和 3 組預覽，另有繁中受限對照。最終版在 60946 再跑繁中兩尺寸及受限對照，三張 control 圖來自此輪。所有測試站自行關閉，寫入和頁面錯誤清單皆空。
- 前端建置成功，仍有原有的分包超過 500 kB 提示。前端單測 206/206，OpenSpec `unify-data-development-workspace` 嚴格驗證通過。

## 重跑與限制

在 `platform-ui` 下使用 Node 24、已安裝的 Edge、Playwright 和離線依賴。若專案已能解析 playwright，省略第一行。其他機器可指向本機套件目錄。

```powershell
$env:BDP_PW = Join-Path $env:LOCALAPPDATA 'npm-cache\_npx\a8a7eec953f1f314\node_modules\playwright'
npm.cmd run build
npm.cmd test
node tests/instance-outcomes.browser.mjs after
```

- [R124 腳本](../../../platform-ui/tests/instance-outcomes.browser.mjs) 直接讀取 dist，在 127.0.0.1 交由系統選埠，先關閉再用同埠重啟。只允許本機合成 GET，攔截外部連線。輸出在 `../target/r124-shots`。若已有改前 dist，可用參數 `before` 重現舊版摘要。測試資料中的 #616 有 Hive 中斷標記，改後讓它使用獨立的 #10 任務識別，與 #623 的 Doris 任務分開。其計數與原因碼未改。
- [R105 對照](../../../platform-ui/tests/run-output.browser.mjs) 只在標準輸入替換優先埠為隨機埠，既有測試檔不變。該腳本的預覽及查詢均由合成回應攔截，未送至引擎。由 `platform-ui` 依下列方式執行完整對照。末尾可加 `--quick` 只重驗繁中兩尺寸及受限模式。

```powershell
Set-Location tests
(Get-Content -Raw -Encoding UTF8 run-output.browser.mjs).Replace('preferredPort:18181','preferredPort:0') | node --input-type=module -
```

- 僅驗證前端如何讀取合成欄位。沒有真實 SQL、資料庫、Worker、排程、實體手機或主站驗收。沒有依據評估真實資料量、交易是否提交、引擎是否已停止或後續依賴狀態。若需判斷「成功但零產出」，仍須另行定義計數範圍與引擎可用性，並由服務端傳回已確認的產出計數。Carbon 25 的零產出告警與阻斷仍未驗證。
