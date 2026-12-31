# R163 · F63-1 離線發佈與補算稽核

基線 `0686ff95757e912903006d0828365f02424f5419`。範圍為第 63 項的離線事件辨識，對照 OpenSpec `configurable-multi-env-deployment/specs/platform-auth-rbac` 的脫敏稽核規格。保留操作人、環境、時間、請求 ID、結果、欄位名及既有查詢權限。不改驗證、授權、環境、資料表或排程。

## 獨立重現和核對

原始 F 組紀錄的任務與批次恰巧同號。本輪在獨立 H2 先建控制任務，再建立第二份草稿、改至修訂 2、發佈版本 1，明確斷言任務和批次編號不同。以 MockMvc 經登入、CSRF、環境、控制器、Flyway、稽核寫入和查詢接口逐筆驗證。測試啟動時缺 Worker 設定，已在測試中替換 BackfillExecutor，再跑基線得以下 5 處斷言失敗。測試不啟動調度或實際 Worker，取消後實例數為 0。

| 操作 | 修正前 | 修正後 |
| --- | --- | --- |
| 建立任務與發佈 | 發佈只見 HTTP 200 | 建立仍為 OFFLINE_TASK / CREATE，發佈 PUBLISH 顯示 version=1，取已發佈版本，不能用修訂 2 替代 |
| 預覽單日補算 | OFFLINE_TASK / CREATE | OFFLINE_BATCH / PREVIEW，尚無批次 ID，顯示計畫實例數與任務 ID、版本 |
| 預覽指紋已變更 | OFFLINE_TASK / CREATE | OFFLINE_BATCH / SUBMIT，FAILED、HTTP 409，無新批次 ID |
| 受理同一範圍 | OFFLINE_TASK / CREATE | OFFLINE_BATCH / SUBMIT，SUCCESS，核對新批次 ID、任務與版本。僅指受理成功 |
| 取消 | OFFLINE_TASK / CANCEL | OFFLINE_BATCH / CANCEL，指向受理時取得的批次 |
| 資源篩選與脫敏 | 缺批次類型 | OFFLINE_BATCH 返回以上四筆批次事件。指紋、拒絕輸入、描述和腳本標記不在回應中 |
| 其他對照 | 補充單測 | 路由前 403 只取純數字批次 ID，重試保留原批次並附返回的批次 ID。256 任務測試確認完整配對、omitted 數和 1024 字元上限 |

HTTP 摘要中的 `count` 為計畫實例數，`task=21@v4` 表示任務 21 的發佈版本 4。只由已成功的服務端結果寫入，未將表單、腳本、完整計畫或指紋帶入，也不對舊 CREATE 記錄猜測及回寫。長計畫以 `omitted` 標明未列任務數，不能由單筆摘要還原所有計畫內容。

## 瀏覽器驗收

Edge 159.0.4402.78。每次啟停再啟動獨立靜態站，API 全部攔截，只放行合成 GET 資料。四筆合成事件使用任務 21、批次 7。前端與後端分層驗證，未連線真實平台。基線繁中兩尺寸見兩筆 CREATE 且無補算篩選。修後繁中、簡中、英文、日文各 1366×850 和 375×812，共 8/8。打開提交紀錄、核對 ID 和版本、切兩種資源篩選、以 Enter 展開發佈紀錄，確認顯示動作文案與對應查詢條件。58953、64629、58365 已關閉並查無監聽。

| 尺寸 | 改前 | 改後 |
| --- | --- | --- |
| 桌面 | [兩筆建立](before-1366-events.png) | [預覽與提交](after-1366-events.png) |
| 手機 | [批次歸入任務](before-375-events.png) | [展開核對](after-375-events.png) |

## 重跑

使用 JDK 17，Maven 離線快取，兩核心單測試 JVM。H2 僅用暫時記憶體庫及隨機合成登入設定。4/4 通過，無跳過。前端建置通過，Vite 仍提示部分分包超過 500 kB。既有 review-contracts 27/27 通過。需預先備妥 UI 離線套件及 Playwright（可指定 BDP_PW）與 Edge。

```sh
mvn -o -B -ntp -pl platform-server -am test '-Dtest=OfflineAudit*Test' -Dsurefire.failIfNoSpecifiedTests=false -Dbdp.scheduler.enabled=false -Dserver.address=127.0.0.1
cd platform-ui
npm run build
node --test tests/review-contracts.test.mjs
node tests/offline-audit-r163.browser.mjs after
```

基線對照需先以舊版 UI 打包至 `target/r163/before`，再以同一瀏覽器腳本傳入 `--before`。本輪未覆蓋實際派發與嘗試、物理 MySQL、既有資料追補、全量安全套件或其他 F 組項目。
