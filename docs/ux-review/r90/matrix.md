# R90 選區、未存全文與已存全稿 · Carbon 04

基線 e0271b8。Edge 使用合成任務 #8，資料源 #640064，MYSQL_SQL，資料庫 lab64，已存草稿 r9。下列 SQL 只作輸入字串。沒有執行 SQL、啟用 Worker 或送往外部站點。

|操作|基準與實測結果|
|---|---|
|已存全稿|[原本](before-zh-TW-375-saved.png) 沒有選區時，INSERT 只需點紅色按鈕。[新版](after-zh-TW-375-saved.png) 明列已存草稿 r9、任務、引擎、來源、資料庫與全文。焦點預設取消，未勾選不能送出。Esc 後再開須重新確認。[有選取範圍](after-zh-TW-375-ignore.png) 時明示忽略選區。|
|未存全文|[原工具列](before-zh-TW-375-toolbar.png) 標示執行 SQL，[原面板](before-zh-TW-375-full.png) 只標 r9。[新版工具列](after-zh-TW-375-toolbar.png) 區分未存稿和已存全稿。[確認](after-zh-TW-375-full.png) 明示編輯器全文限一條、未保存的 SQL 與已存設定 r9。已存全稿和發佈仍停用。|
|只選第二行|[舊手機](before-zh-TW-375-part.png) → [新手機](after-zh-TW-375-part.png) · [桌面](after-zh-TW-1366-part.png)。只顯示 L2 的 DELETE 及對應確認，沒有夾帶第一行 SELECT 或已存 INSERT。[模擬拒絕](after-zh-TW-375-rejected.png) 後禁止原地重送，返回仍有兩行原稿。|
|多句與字串|在首輪修正後另查到 [SELECT 接 DELETE](before-zh-TW-375-mixed.png) 被標成 SELECT 且確認可按。從未按下該按鈕。[修正後](after-zh-TW-375-mixed.png) 疑似多句先送既有 editor-preview，遭拒後不標為可執行 SELECT，保留選取修正入口。含字串分號的單句通過預檢。|
|四語與尺寸|繁中、簡中、英文、日文各 375×812 深色與 1366×768 亮色。八組皆通過。[簡中](after-zh-CN-375-full.png) · [日文](after-ja-375-part.png) · [英文](after-en-1366-saved.png)。|

## 請求與邊界

- 每組攔截一次已存全稿 testrun，只含任務 #8、revision=9 和 requestId，無 SQL 請求體。另攔截兩次 editor-runs，精確比對選取的 DELETE 及未存單句 UPDATE、修訂 9、來源與寫入確認。兩句使用不同請求編號，受控回應一律 400。取消沒有提交，沒有儲存、發佈或改成全稿。桌面背景的 synthetic rejection 是前一步全稿受控拒絕。
- 單句預檢和字串分號各一次。編輯器的分號提示只決定是否提前請服務端解析。已存全稿對非簡單 SELECT 或忽略選區增加核對，保守判斷可能讓含註解或特殊文字的只讀腳本也需勾選。未調整服務端權限、目標校驗與試跑契約。多句試跑仍須先儲存。
- [Edge 重跑腳本](../../../platform-ui/tests/execution-scope.browser.mjs) 在本機建置後執行，BDP_PW 指向 Playwright。回環站啟動、關閉再重啟，基準 60939，混合腳本補測 50849，最終 64863。索引 index-C5SbdyPs.js。初次腳本未攔到子路徑，靜態站回 405，修正攔截範圍後重跑。最終沒有未攔截寫入或頁面例外。
- [前端測試](../../../platform-ui/tests/editor-run.test.mjs) 所在套件 npm test 174 項通過。Maven 離線 EditorRunTest、EditorSqlTest、EditorQueryControllerTest 共 23 + 55 + 1 項通過，包含混合語句拒絕和字串分號正例。僅驗證程式、合成請求及受控回應，不宣稱實體引擎執行結果。