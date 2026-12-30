# R105 排程成功、異動計數及查詢結果

父提交 655ed2f。繁中 375×812 觸控與 1366×768 桌面先跑基準，再用相同合成資料重建、關站及重新啟動。舊版無結果集和真的查到 0 列兩張畫面相同。排程成功但缺少計數只有破折號，缺日誌權限的詳情也看不到摘要。

| 測試 | 結果 | 對照圖 |
|---|---|---|
| 週期實例 | #401 記錄異動 0、#402 未提供、#403 記錄異動 12，均維持 SUCCESS。#404 失敗保留 SQL_EXECUTION_FAILED，不套用成功計數。 | [375 前](before-zh-TW-375-list.png) · [375 後](after-zh-TW-375-list.png) · [桌面前](before-zh-TW-1366-list.png) · [桌面後](after-zh-TW-1366-list.png) |
| 實例詳情與嘗試 | #401 提示預設值風險，依業務時刻及版本核對目標。從第 2 次切到第 1 次不沿用最新計數，回第 2 次恢復。#402 無計數不補零，#403 異動 12 仍無查詢總數。 | [0 前](before-zh-TW-375-run401.png) · [0 後](after-zh-TW-375-run401.png) · [缺少前](before-zh-TW-375-run402.png) · [缺少後](after-en-375-run402.png) · [異動 12](after-zh-CN-375-run403.png) |
| 受限角色 | 移除日誌與瀏覽授權，保留實例讀取。打開 #401，再回批次開發的執行歷史選 #401，兩處都可核對計數，日誌請求 0。 | [前](before-zh-TW-375-restricted.png) · [後](after-zh-TW-375-restricted.png) · [執行歷史](after-zh-TW-375-history.png) |
| 無結果集 | 空欄位、空資料、rowCount=0、truncated=false。顯示列數未知及核對入口，不顯示 0 或空表格。 | [前](before-zh-TW-375-none.png) · [後](after-zh-TW-375-none.png) · [英文](after-en-1366-none.png) |
| 已知空集合 | 有 id 欄，空資料且未截斷。明示本次查詢回傳 0 列，提示核對日期與條件，不推論表為空。 | [前](before-zh-TW-375-empty.png) · [後](after-zh-TW-375-empty.png) |
| 預覽截斷 | 預覽 200 列，服務回傳 truncated=true，頁籤標示 200+，總筆數未知。回到 #401 仍只見該實例的異動摘要。 | [前](before-zh-TW-375-part.png) · [後](after-zh-TW-375-part.png) · [日文](after-ja-1366-part.png) |

## 能力與證據邊界

Carbon 25 希望區分成功零產出和正常產出。這次核對到的兩條通道提供不同證據。

| 通道 | 可驗證的資料 | 不可推論的內容 |
|---|---|---|
| 定時、補算、全稿與 Worker 執行 | [SQL 執行器](../../../offline-backfill-runner/offline_sql.py) 的非 Hive 查詢有結果集時逐批讀完，不累加回傳列數。其他語句累加非負異動數。Hive 取驅動的 rowcount，未知也可計為 0。[Worker](../../../offline-backfill-runner/offline_dispatch.py) 上報 affectedRows。[調度記錄](../../../platform-offline-scheduler/src/main/java/com/bdp/offline/DispatchLedger.java) 以 asLong 取得成功計數，缺欄時也可能寫成 0。[實例](../../../platform-offline-scheduler/src/main/java/com/bdp/offline/RunStore.java) 只有 reason，沒有結果集、產出列數或目的分區總數。 | 紀錄值 0 不能證明沒有輸出，正數也不能當作查詢總量、唯一筆數或分區總量。清單與詳情保留 SUCCESS。不要以空白日誌、成功狀態或最新草稿推定產出。 |
| 開發頁 Doris 唯讀單句 | [控制器](../../../platform-server/src/main/java/com/bdp/server/config/EditorQueryController.java) 以 200 為本入口的預覽上限。[查詢服務](../../../platform-data-explorer/src/main/java/com/bdp/explorer/doris/DorisExplorerService.java) 在 JDBC 沒有結果集時也會回空欄位、空資料、0、未截斷。有結果集時保留欄名，讀到額外一列才設 truncated。 | 預覽的 0 只代表這一次查詢回傳 0 列。截斷時不能推算總數。兩者均不回填排程紀錄。 |

本輪只修改數據開發及調度介面。沒有發送告警、配置下游阻斷、修改權限或更動引擎。若要判定排程確實零產出，後續須先由引擎或授權核對程序提供可驗證的輸出對象、統計範圍、嘗試編號、計數及是否完整，保留「未知」，再另行設計告警及依賴政策。

## 驗收與重跑

前端 `index-BbQTWPXv.js`，在 platform-ui 使用本機依賴執行 `npm test`（179/179）及 `npm run build`。單測包含 [非標準計數、超過安全整數、缺少及負值](../../../platform-ui/tests/offline.test.mjs)、[無欄位且有資料的矛盾回應](../../../platform-ui/tests/editor-run.test.mjs)。[歷史測試](../../../platform-ui/tests/studio-history.test.mjs) 改載入實際摘要元件，保留舊有斷言。

BDP_PW 指向已安裝的 Playwright 模組，在 platform-ui 用 Node 24 執行下列腳本。以 Edge 開啟建置後的靜態站，[測試站](../../../platform-ui/tests/selection-site.mjs) 只綁 127.0.0.1，停止後重啟同埠。頁面 API 以合成回應攔截，沒有對外代理。各站結束均關閉，未預期寫入及頁面例外均為 0。

| 腳本 | 範圍 |
|---|---|
| [node tests/run-output.browser.mjs](../../../platform-ui/tests/run-output.browser.mjs) | 18181。舊版 dist 加 `--before` 跑繁中兩尺寸；新版繁簡中、日、英各 375 與 1366，加繁中兩組受限角色。375 觸控、1366 Enter 開啟、Tab 核對焦點、Enter 確認、Esc 關閉。完整授權組各攔截 3 次展開、3 次唯讀查詢。 |
| [R81 查詢契約](../../../platform-ui/tests/query-contract.browser.mjs) | 57230。四語兩尺寸。0、1、199、200、201、1000、長值、NULL、截短、失敗、切來源、切任務、最大化及還原。 |
| [R90 全稿與選區](../../../platform-ui/tests/execution-scope.browser.mjs) | 57666。四語兩尺寸。已存全稿、未存內容、選區與寫入確認。 |
| [R99 失敗及回查](../../../platform-ui/tests/action-feedback.browser.mjs) | 18181。四語兩尺寸及繁中額外測試。明確拒絕、未知結果、重新讀取、日誌、晚回應與拒絕回執。 |

首輪自測曾在確認抽屜初始焦點就位前送 Enter 而切換最大化，已改為等焦點進入抽屜後用 Tab 走到確認。受限角色從預設最新失敗的 #404 改為明選 #401。兩者都已在新腳本完整重跑。無實際主站、資料庫、Worker、派發、告警或下游驗收。