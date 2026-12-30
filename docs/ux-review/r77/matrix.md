# R77 SQL 助手套入後的選區與環境隔離

Carbon 第 4、18 項交集，本輪限定數據開發 offline 工作區。基線 `8b1bdff`，修正 `b3d0d95`。未修改資料瀏覽、共用導覽、模型、後端與執行權限。

## P1 重現

開啟合成草稿 #9，三行為 `DELETE FROM qa.events WHERE id=9;`、`SELECT 1` 及 `; SELECT 2`。只選第二行，開啟 SQL 助手，勾選附上選取的 SQL，套入受控回應 `SELECT 77 AS chosen`。前後兩行用於確認邊界，全程沒有送到模型或資料庫。

基線 Edge 在 390 與 1366 都只更改第二行，但把**三行整稿**設為選區。回焦後讀取的選區字串等於整份新文件。執行選取因此核對到多條語句，遭單句保護攔截。若在此選區直接輸入，前後語句均有被換掉的風險。沒有證據顯示發生過真實誤寫。

|情境|實測|截圖|
|---|---|---|
|390×844 亮色|選區從整份文件縮為助手回傳的第二行。確認抽屜只展示該 SELECT。|[基線核對](before-zh-TW-390-review.png) · [套入](after-zh-TW-390-applied.png) · [修正後核對](after-zh-TW-390-review.png)|
|1366×768 亮色|保留手稿前後語句。僅在手動確認後產生一次受控查詢。|[基線](before-zh-TW-1366-review.png) · [修正後](after-zh-TW-1366-review.png)|
|375×812 深色|助手關閉後焦點回編輯器，替換內容仍被選中。|[選區](after-zh-TW-375-applied.png) · [英文核對](after-en-375-review.png)|
|快速輸入與復原|初次修正後 390 寬快速輸入與套入被合為一筆歷史。修正後，立即輸入 SELECT 78 只改中段。第一次復原回到助手內容，取消核對後再復原回到 SELECT 1 和原選區，重做恢復助手內容和選區。|[操作腳本](../../../platform-ui/tests/assistant-scope.browser.mjs)|
|同一環境，任務切換|#9 未儲存切至 #8，沒有帶入 #9 的文字和結果。切回 #9 仍有手稿和選區。|同上|
|同環境同名來源重新綁定|元件測試先重現來源 ID 與庫名相同、只改實體叢集仍能套入。修正後舊建議失效，改回原叢集仍失效。只改顯示名仍可用。編輯器拒絕時保留失效提示，不退回整稿。|[正反例](../../../platform-ui/tests/script-assistant.test.mjs)|
|取消切換環境|在 sandbox #2 查到合成值 QA_SANDBOX_ONLY。取消捨棄後，仍為 sandbox、原稿與結果保留，回選區仍為助手那一段。|[取消](after-zh-TW-375-kept.png)|
|明確捨棄後切到同名任務|兩環境皆有 #9、r9、#85、同庫名。alternate #3 只顯示 SELECT 204 AS alternate_only，無舊選區與結果。預覽的環境標頭和實體叢集由 sandbox / qa-be 變為 alternate / east，未自動查詢。切回 sandbox 開啟已存原稿，舊結果未復活。|[新環境](after-zh-TW-375-alternate.png) · [日文](after-ja-390-alternate.png)|

## 範圍與重跑

- 本機 Edge 視窗模擬手機與桌面。繁中、簡中、英文、日文各跑 375×812 深色、390×844 和 1366×768 亮色，共 12 組。前端 `npm test` 166 項、`npm run build` 通過。最終入口 `index-gMHoCg4k.js`。
- 於工作樹先建置 platform-ui，再以可用的 Playwright 與本機 Edge 執行 `node platform-ui/tests/assistant-scope.browser.mjs`。若 Playwright 不在模組路徑，以 BDP_PW 指向本地套件。對照基線時，使用隔離建置的基線 dist 與此腳本的 `--before` 模式。基線及修正後均使用新瀏覽器情境。
- 回環站先啟動再重啟，實際操作前端與 CodeMirror。合成 API 攔截助手、預覽與唯讀查詢，檢查各次請求及環境，沒有真實模型推論或資料庫執行。R77 埠 64456。另以 `clock-hive.browser.mjs` 回歸 R75 四語兩尺寸 16 組，埠 63099。兩站已關閉，無頁面例外，回環站均未收到寫請求。
- 沿用現有捨棄確認。沒有將 SQL 跨環境移植或持久化。實體手機、外部引擎與資料瀏覽模組未驗，不能據此結清 Carbon 第 18 項全部要求。主站未操作，OpenSpec 67.5 保留。