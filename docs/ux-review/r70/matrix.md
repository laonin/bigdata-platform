# R70 選取執行與 Doris 回傳列

本輪在獨立工作樹自 `3a69c75` 開始。沒有連主站、載入使用者草稿、操作真實資料或向 Worker 派發。下列瀏覽器資料均為合成，Java 與 UI 分層驗收。

## 基準與修正

以合成的 SELECT 欄位補足回報中省略的部分，保留日期運算、條件與分組。在編輯器測試中，這一行前面另有 DELETE，後面另有 SELECT，僅選中間一行。

```sql
SELECT user_id,UPPER(TRIM(currency)),MAX(amount) FROM bdp_demo.fin_ledger WHERE event_time >= CAST(DATEDIFF('${yyyy-MM-dd}', '1970-01-01') AS BIGINT)*86400000-28800000-259200000 AND event_time < CAST(DATEDIFF('${yyyy-MM-dd}', '1970-01-01') AS BIGINT)*86400000-28800000 GROUP BY user_id,UPPER(TRIM(currency))
```

原版以 H2 重現未展開字串遭 `INVALID_EDITOR_SQL` 拒絕，先用排程渲染再驗證則通過。Edge 在舊版 `index-BfIbAOTs.js` 攔截相同 400，檢查請求保留兩處未展開變數，錯誤後仍可重送。[375 基準](before-zh-TW-375-error.png) · [1366 基準](before-zh-TW-1366-error.png)

|操作|預期與實測|證據|
|---|---|---|
|合成 #640064 選取回報 SQL|顯示僅限 lab64 和 BIGINT 方言差異，禁止確認，未送出執行。另開副本的來源欄為空，切回原分頁仍保留整份 SQL。|下表「目標」及 `EditorRunTest`|
|已儲存的 #85 任務，同一選區變更日期|時間輸入採 UTC。2026-12-25 16時30分對應 Asia/Taipei 12 月 26 日 00時30分。改時間先停用確認，再次展開兩個日期相同。未展開、範圍或目標已變更不可沿用。|下表「確認」及 `editor-run.test.mjs`|
|確認 12 月 26 日|每次明確確認只發一次 editor-query，直接顯示兩筆合成回應、來源、修訂和耗時，保留 48.1250 與 NULL，手機逐列核對。|下表「兩列」|
|返回選區，再查 12 月 30 日|恢復 CodeMirror 焦點及原選區。零列成功訊息取代先前結果。再開後 Esc 不發查詢，切回另一任務無舊結果。|下表「零列」|
|重試與負向邊界|拒絕沒有條件的刪除、缺寫入確認、未知或破損變數、多句、修改後的預覽或實體、無權查詢。一般跨庫警告，別名、註解和字串不算跨庫。Doris 沒有結果回應時不轉派 Worker。|H2、React 與 Java 測試|
|受控 JDBC|經 Doris 唯讀檢查，核對實際資料庫參數、單次 execute、200 列上限加一列判斷截斷、十進位與 NULL、no-store、目標失效不重送。|Mockito `EditorQueryControllerTest`|

## 隔離 Edge 截圖

|語言與寬度|目標|確認|兩列|零列|
|---|---|---|---|---|
|zh-TW 375 |[target](after-zh-TW-375-target.png)|[preview](after-zh-TW-375-preview.png)|[rows](after-zh-TW-375-rows.png)|[empty](after-zh-TW-375-empty.png)|
|zh-TW 1366 |[target](after-zh-TW-1366-target.png)|[preview](after-zh-TW-1366-preview.png)|[rows](after-zh-TW-1366-rows.png)|[empty](after-zh-TW-1366-empty.png)|
|zh-CN 375 |[target](after-zh-CN-375-target.png)|[preview](after-zh-CN-375-preview.png)|[rows](after-zh-CN-375-rows.png)|[empty](after-zh-CN-375-empty.png)|
|zh-CN 1366 |[target](after-zh-CN-1366-target.png)|[preview](after-zh-CN-1366-preview.png)|[rows](after-zh-CN-1366-rows.png)|[empty](after-zh-CN-1366-empty.png)|
|en 375 |[target](after-en-375-target.png)|[preview](after-en-375-preview.png)|[rows](after-en-375-rows.png)|[empty](after-en-375-empty.png)|
|en 1366 |[target](after-en-1366-target.png)|[preview](after-en-1366-preview.png)|[rows](after-en-1366-rows.png)|[empty](after-en-1366-empty.png)|
|ja 375 |[target](after-ja-375-target.png)|[preview](after-ja-375-preview.png)|[rows](after-ja-375-rows.png)|[empty](after-ja-375-empty.png)|
|ja 1366 |[target](after-ja-1366-target.png)|[preview](after-ja-1366-preview.png)|[rows](after-ja-1366-rows.png)|[empty](after-ja-1366-empty.png)|

375×812 暗色及 1366×768 亮色。每組 6 次預覽、2 次明確查詢、0 次 editor-runs、0 次未預期寫入。新測試在 127.0.0.1 的 51221 起停後重啟，R69 回歸在 55141 同樣重啟，含 390 寬及縮高，四語共 12 組。兩站均關閉，無頁面例外。測試站只提供前端建置與合成 GET，POST 由 Playwright 攔截，未啟動實際資料服務。

## 重現與界線

- 在 platform-ui 執行 `npm test`，160 項通過。執行 `npm run build`，入口 `index-9H3SZ3qG.js`。安裝 Edge 並備妥 Playwright 或指定 BDP_PW 後，執行 `node tests/selection-preview.browser.mjs` 和 `node tests/studio-mobile.browser.mjs`。查舊版時使用基準 dist 與前一腳本的 `--before`。
- JDK 17，未設定外部測試埠，執行 `mvn -o -pl platform-server -am "-Dtest=com.bdp.offline.**.*Test,DorisReadOnlySqlGuardTest,EditorQueryControllerTest" -Dsurefire.failIfNoSpecifiedTests=false test`。排程 223 項、唯讀守衛 58 項、控制器 1 項，均通過。離線 package 成功，JAR 含 EditorQueryController、platform-data-explorer 及 platform-offline-scheduler。前端 dist 另建。
- 配置中的單庫限制只匹配環境 1、來源 640064、MYSQL_SQL、lab64 四項。瀏覽器合成站用獨立環境，模擬相應拒絕。Doris 查詢必須由已映射且驗證的離線資產定位實際叢集，須具有任務與資料瀏覽查詢權限。結果只在當頁檢視，不寫入執行日誌。正式 Worker 寫入路徑未更換。
- 主審另報 #85 於業務日 2026-12-26 為 4 組、2026-12-30 為 0 組。上述兩筆合成列僅驗證介面。新版本連接實體 Doris、完整平台登入、主站部署與遠端推送由主審獨立驗證。