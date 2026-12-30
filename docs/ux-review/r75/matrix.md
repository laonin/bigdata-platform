# R75 選區業務時刻與 Hive 中斷核對

基線 `45c8168`，隔離工作樹 `bdp-r70`。日期修正 `af61ddc`，Hive 修正 `b037ec2`。只驗數據開發。未連主站、實際 Worker、使用者帳號或業務資料。

## 選區執行

|操作|觀察與判定|證據|
|---|---|---|
|390×844 中間選取一條含兩個日期變數的 SELECT，UTC 設為 2026-12-26 05:40，重新選中相同的當地日期|基線沒有可指定當天起點的獨立操作。重選仍是台北 13:40。新版保留手填時分，明示實際時刻以及重選效果。|[基線](before-zh-TW-390-time.png) · [保留時分](after-zh-TW-390-time.png)|
|鍵盤選「使用當日開始」再展開|台北 12 月 26 日 00:00，UTC 前一天 16:00。原預覽失效，按鍵未觸發額外預覽或查詢。重新展開傳送 2026-12-25T16:00Z，確認才可用。Esc 返回後整份 SQL 未變。|[手機](after-zh-TW-390-start.png) · [桌面](after-zh-CN-1366-start.png)|
|受控寫入預覽、時區邊界|同日不變，明確重設後，即使重新展開仍需重新勾選寫入。Apia 2011-12-30 不存在，拒絕轉為鄰日。São Paulo 2018-11-04 跳過午夜，以 01:00 開始。Kiritimati 閏日換算回前一 UTC 日。|[元件測試](../../../platform-ui/tests/editor-run.test.mjs)|

## Hive

獨立驗證資料來自 `bdp-r71-hive` 工作樹的 `docs/ux-review/lab-hive71/README.md`。該次原生 HS2 大樣本試驗記錄本機 MR 執行緒在終態後仍使用 CPU 超過 30 秒。本輪沒有重跑真 Hive，也沒有將觀察時間設為安全等待門檻。HS2 操作確認、運算資源停止及前序資料提交必須分開核對。

|場景|觀察與判定|證據|
|---|---|---|
|隔離 H2，冪等、可重試，Worker 回報取消確認|修正前 3 組中 TIMEOUT 和 FAILED / QUERY_CANCELLED 再派發，KILLED 未重送。修正後三組均維持終態、attempt 1，沒有待派發嘗試。一般 Hive 執行失敗仍可依設定重試。|[SchedulerTest](../../../platform-offline-scheduler/src/test/java/com/bdp/offline/SchedulerTest.java)|
|執行快照及批次|以原版本或 v0 快照認定，不依目前草稿引擎。成功、未派發即取消、其他引擎和其他環境不計。批次只計可重試的 Hive 中斷，排除 KILLED，2 筆轉為 1 筆可驗。|[BatchTest](../../../platform-offline-scheduler/src/test/java/com/bdp/offline/BatchTest.java)|
|週期實例 #104 已確認取消、#105 部分完成且遠端停止未知|桌面核對取消事件。手機無日誌權限仍有核對提示，沒有請求日誌。#103 成功和 #102 Doris 逾時均無 Hive 提示。|[已取消](after-zh-TW-1366-killed.png) · [無日誌權限](after-zh-TW-390-timeout.png)|
|#105 單筆和含下游重跑|兩種分別預覽 1、2 個任務。原實例、版本、可能重複寫入與資源核對均保留。未勾選時不可提交，均以 Esc 離開。|[單筆](after-zh-CN-390-rerun.png) · [含下游](after-zh-TW-390-cascade.png)|
|批次 #95，合成彙總 505 筆、可重試 2、Hive 中斷 1|僅計算可重試範圍，不用首屏推算。初版英日文過長，焦點落取消後看不到標題。縮短重複提醒後，以標題頂部實際命中測試確認批次編號可見。全程未提交。|[英文](after-en-390-batch.png) · [日文](after-ja-390-batch.png)|

## 驗收方式與限制

- JDK 17，Maven 離線執行 `com.bdp.offline.**.*Test,DorisReadOnlySqlGuardTest,EditorQueryControllerTest`，分別 229、58、1 通過，零跳過。另執行 `mvn -o -pl platform-server -am -DskipTests package` 成功。JAR SHA-256 `FDEFE71CDF77B422817706DEBA13D161DD1F58779FE71C0D1804B4FF39AEF625`。
- platform-ui 執行 `npm test` 164 項通過。初跑發現 Studio 測試替身缺少新匯出，補齊後整套回歸。執行 `npm run build` 通過，入口 `index-DVvFy5CZ.js`、`index-BGGsj0h3.css`。
- 建置後以本機 Playwright 與 Edge 執行 [clock-hive.browser.mjs](../../../platform-ui/tests/clock-hive.browser.mjs) 和 [doris-recovery.browser.mjs](../../../platform-ui/tests/doris-recovery.browser.mjs)。[隔離站](../../../platform-ui/tests/selection-site.mjs) 先停止再於原回環埠重啟，使用真實 dist 與合成 API，僅攔截預覽，無真實寫入或重派。服務層與 UI 分開驗證，未做真實叢集端到端測試。
- R75 繁中、簡中、英文、日文各跑 390×844 與 1366×768，日期 8 組、Hive 8 組。另回歸 R71 四語副本及空結果，375×812 四列末端 y=730，1366×768 為 y=716。最終 R75 埠 54869，R71 埠 56635，站點關閉，伺服器未收到寫請求，無頁面例外。
- 既有主站驗收 67.5 維持開放。沒有部署、推送、合併或歸檔。