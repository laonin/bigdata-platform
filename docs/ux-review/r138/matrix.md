# R138　跨週期依賴版本驗收

基線 `861e849`，單一 bdp-r70 工作樹。UTC 合成資料，預設 2024-03-01。只在同一測試庫重建 SlotPlanner、RunStore、DispatchLedger、BatchService。未啟動平台或 Worker，無真實作業、業務 SQL、外部探測或既有資料庫變更。

## 先重現，再驗修正

| 驗證 | 修正前 | 修正後 |
|---|---|---|
| CRON 下游 10:15 等待每小時 T-1。10:00 執行中，00:00 成功。上游改每日後重建排程器 | 單案 1/1 失敗，先 QUEUED 後 DISPATCHED | 留在 WAITING_DEPENDENCY。原 10:00 成功後兩次領取僅一筆合成嘗試。原時刻失敗則 SKIPPED / UPSTREAM_FAILED |
| 25 列級聯的 2 月 29 日 12:00。小時改每日 18:00 | 借前一天 18:00 的 CRON 成功，誤入列 | 未改版及改版皆等 B1 的 11:00。即使當日同時刻另有 CRON 成功也不放行 |
| 50 列級聯的 2 月 29 日 12:00。每日 12:00 改每小時 | 改等不存在的 11:00 CRON | 未改版及改版皆承認 B1 前一天 12:00 的成功，正常入列 |

[合成狀態摘錄](r137-rerun.txt) 保留上游版本、實際槽位及下游前後狀態。獨立 QA 的兩個 Java 檔原樣複製到本樹暫測，沒有修改 QA 樹，複跑後移除本地暫存副本。BatchDependency137Test 的 Git blob 為 `a16e569c2b3a996e72b57708a041881d6691a3cc`，CrossCycle137Test 為 `e53dfe2dbeb20d67444a2ab933ede3e6c81dce01`。

- 批次測試改前 2/4、改後 4/4。另跑完整 R137 合併集 274/275，退出 1。唯一失敗是 `unreachableSameSlotIsPublished`，兩個觸發分鐘無交集的當期排程仍能發佈，24 列都在等，0 列入列。此為 R139 獨立問題，保留原測試門檻。
- R138 本地測試另有連續兩次單筆重跑的原批次追溯、第二頁分批建立及回滾測試。下列可重跑命令只需要本提交，無須 QA 樹。

## 驗收範圍

| 類別 | 實測及限制 |
|---|---|
| 排程版本 | 同一上游 T-1/T-2 共用一筆版本綁定。已建立的週期依原時區，UTC 改 Asia/Taipei 不移動歷史結果。新週期採 v2。回滾後版本綁定與實例皆為 0，游標不移動 |
| 確認及分頁 | 只改批外上游版號就使舊指紋失效。已確認後改 Cron，失敗重試沿用原版。144 列分 128、16 兩頁，第二頁在改版及服務重建後仍按照原小時排程放行 |
| 重跑 | 失敗項重試從來源批次取回成功父項。單筆 CRON 重跑保留版本，單筆批次重跑再重跑仍找得到原批次歷史槽。當期邊規則不變。既有 RETRY_WAIT 已通過依賴檢查，沿用同實例，不重新選依賴 |
| 舊計畫 | 缺少新欄位的舊批次可由同批上游版本證明。舊 CRON 無綁定、舊批次缺批外版本、上下游快照缺失、上游跨環境或同時刻版本不符皆不得派發。等待中記 SKIPPED / UPSTREAM_PLAN_UNVERIFIED，無法核對的舊單筆重跑預覽拒絕 |
| 使用者判讀 | 實例摘要提供繁簡中、英、日原因和核對依賴、時區及重新預覽指引。離線元件斷言英文，未另驗四語瀏覽器版面 |
| 遷移 | V7 僅新增依賴版本表，不改寫 V4 或 V6，不推算舊版本。Flyway 驗證使用 H2。MySQL 在獨立空 schema 依序執行 V6、V7 SQL，未連現場庫，也未在 MySQL 跑整條 Flyway 歷史 |
| 運行界線 | 以相同時區資料庫規則及不可變版本重算歷史時刻。未測 JDK 時區資料更新、真實雙主切換或外部寫入。不要混用不識別綁定的舊排程器。核對失效依賴後，應重新預覽新的補算範圍，不自動重送。9.4 保持開放 |

## 最終結果

| 項目 | 通過 | 範圍 |
|---|---:|---|
| 排程模組 | 253/253 | H2 與單元測試，含本輪 FrozenDependencyTest 17 項，無跳過 |
| 另行匯入的 R137 問題複驗 | 5/5 | 最終版再跑 BatchDependency137Test 全四項和 CrossCycle137Test 的 pendingDownstreamMustNotChangeTargetAfterUpstreamRepublish，未將零偏移案算入通過數 |
| MySQL 9.7.1 | 17/17 | FrozenDependencyMysqlIT，最終回環埠 52820。前次 15/15 用 59140。兩次均正常退出 0、臨時目錄已刪除、兩埠皆無監聽 |
| Flyway H2 | 4/4 | OfflineSchemaTest、V3SchemaFlywayValidateTest，含空庫、基線升級、重複遷移 |
| 離線前端 | 60/60 | offline.test.mjs，tsc --noEmit 通過 |
| OpenSpec | 通過 | offline-task-scheduler-and-fine-grained-rbac 嚴格驗證 |

## 可重跑命令

Windows，本機 JDK 17、Maven 3.9.6 離線快取、Python 3.10 與 psutil、MySQL 9.7.1、已安裝前端依賴。由專案根目錄執行。MySQL 選項只啟動獨佔動態回環埠、全新資料目錄與測試帳號，TLS 驗證臨時 CA。原 R89 不帶參數仍只執行批次套件。

```powershell
$env:JAVA_TOOL_OPTIONS='-XX:ActiveProcessorCount=2 -Xmx1024m -Dfile.encoding=UTF-8'
mvn.cmd -o -pl platform-offline-scheduler -am '-Dtest=com.bdp.offline.**.*Test' '-Dsurefire.failIfNoSpecifiedTests=false' test
mvn.cmd -o -pl platform-server -am '-Dtest=OfflineSchemaTest,V3SchemaFlywayValidateTest' '-Dsurefire.failIfNoSpecifiedTests=false' test
python.exe -I docs/ux-review/r89/isolated_batch.py --dependencies
$env:OPENSPEC_TELEMETRY='0'
openspec validate offline-task-scheduler-and-fine-grained-rbac --strict --no-interactive
Push-Location platform-ui
node.exe --test tests/offline.test.mjs
node.exe node_modules/typescript/bin/tsc --noEmit
Pop-Location
```

在乾淨測試環境執行，不設定 BDP_OFFLINE_TEST_PORT 或既有資料庫連線。實測用獨立 Maven settings、本地唯讀快取及工作樹內暫存庫。
