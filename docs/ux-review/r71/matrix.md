# R71 來源錯配、業務日期與空結果復查

基線 `57c2319`，前端基準 `index-9H3SZ3qG.js`。本輪只使用隔離工作樹，獨立 Edge 程序打開回環前端測試站的實際編輯器。測試用的是合成草稿、來源、權限與攔截回應。服務層由 Java 測試另驗。全程未使用主站、既有 Worker、業務資料、使用者帳號或外部服務。

## 同情境對照

編輯器中間選取有兩個 `${yyyy-MM-dd}` 變數、按使用者與幣別分組的查詢。前後各有一條其他 SQL，原稿另有一條手動上游依賴。僅測複製與確認操作，沒有送出寫入。

|場景|基準|R71 實測|
|---|---|---|
|錯配後開副本|[375](before-zh-TW-375-copy.png) · [1366](before-zh-TW-1366-copy.png) 留在 MySQL，來源空白|#640064 的 MySQL 受限庫不相容。只在明確按「另存為 Doris 草稿」後另開新稿，已選 DORIS_SQL 與 #85。保留整稿、清空依賴與確認，切回原稿仍是原 SQL、原來源。|
|零列復查|[375](before-zh-TW-375-empty.png) · [1366](before-zh-TW-1366-empty.png) 需回到原選區重開|按「換日期再核對」直接聚焦任務日期。未改日期前無新請求，改日期後必須重新展開及明確確認。|
|四筆四欄，375×812|[原圖](before-zh-TW-375-rows.png) 面板可見 446 px，內容 514 px，最後一列底部 y=868|[新版](after-zh-TW-375-rows.png) 面板和內容都是 424 px，底部 y=730，在底部導覽之上。每筆保留四組欄名與值。|
|四筆四欄，1366×768|[原圖](before-zh-TW-1366-rows.png) 面板可見 151 px，內容 233 px，最後一列底部 y=829|[新版](after-zh-TW-1366-rows.png) 面板和內容均 264 px，底部 y=716。初始適配僅限當次結果，不寫回使用者原本的拖曳高度。|

## 邊界驗證

- [多個候選](after-zh-TW-375-candidates.png) 初始空白，未選按鈕停用。鍵盤選擇後 [副本指定 #89](after-zh-TW-375-choice.png)。未映射、未驗證、衝突、其他資料庫和結果庫皆不列入捷徑。沒有合格候選仍可選一般未綁定副本。[無建立權](after-zh-TW-375-no-create.png) 不提供兩種副本操作。
- React 先重現選 #89 後清單縮為只剩 #85 會誤指另一來源。修正後來源集合改變或撤權，當次核對失效。Java 以表節點辨識資料庫。沒有表、跨多庫和大小寫不一致不提供單庫建議。
- 12 月 30 日零列，切至 Asia/Taipei 12 月 26 日，UTC 顯示 12 月 25 日 16 時。兩個日期參數皆展開為 26 日，兩次明確確認共兩個查詢請求。比對合成回應的 16 個值。返回原選區、Esc 關閉均無追加查詢。原稿、選區、任務、修訂、資料庫及實體目標變更的失效條件另有元件測試。
- [預覽 503](after-zh-TW-375-failure.png) 保留日期並標明尚未執行。重新展開成功後取消，查詢請求為零。日期測試含台北跨日、閏日、尼泊爾非整點偏移、紐約夏令時間兩個方向、聖保羅跳過午夜、阿皮亞跳過整日和無效時區。

## 四語操作證據

|語言、寬度|錯配|另存|空結果|再核對|結果|
|---|---|---|---|---|---|
|zh-TW 375|[target](after-zh-TW-375-target.png)|[copy](after-zh-TW-375-copy.png)|[empty](after-zh-TW-375-empty.png)|[calendar](after-zh-TW-375-calendar.png)|[rows](after-zh-TW-375-rows.png)|
|zh-TW 390|[target](after-zh-TW-390-target.png)|[copy](after-zh-TW-390-copy.png)|[empty](after-zh-TW-390-empty.png)|[calendar](after-zh-TW-390-calendar.png)|[rows](after-zh-TW-390-rows.png)|
|zh-TW 1366|[target](after-zh-TW-1366-target.png)|[copy](after-zh-TW-1366-copy.png)|[empty](after-zh-TW-1366-empty.png)|[calendar](after-zh-TW-1366-calendar.png)|[rows](after-zh-TW-1366-rows.png)|
|zh-CN 375|[target](after-zh-CN-375-target.png)|[copy](after-zh-CN-375-copy.png)|[empty](after-zh-CN-375-empty.png)|[calendar](after-zh-CN-375-calendar.png)|[rows](after-zh-CN-375-rows.png)|
|zh-CN 1366|[target](after-zh-CN-1366-target.png)|[copy](after-zh-CN-1366-copy.png)|[empty](after-zh-CN-1366-empty.png)|[calendar](after-zh-CN-1366-calendar.png)|[rows](after-zh-CN-1366-rows.png)|
|en 375|[target](after-en-375-target.png)|[copy](after-en-375-copy.png)|[empty](after-en-375-empty.png)|[calendar](after-en-375-calendar.png)|[rows](after-en-375-rows.png)|
|en 1366|[target](after-en-1366-target.png)|[copy](after-en-1366-copy.png)|[empty](after-en-1366-empty.png)|[calendar](after-en-1366-calendar.png)|[rows](after-en-1366-rows.png)|
|ja 375|[target](after-ja-375-target.png)|[copy](after-ja-375-copy.png)|[empty](after-ja-375-empty.png)|[calendar](after-ja-375-calendar.png)|[rows](after-ja-375-rows.png)|
|ja 1366|[target](after-ja-1366-target.png)|[copy](after-ja-1366-copy.png)|[empty](after-ja-1366-empty.png)|[calendar](after-ja-1366-calendar.png)|[rows](after-ja-1366-rows.png)|

## 驗證方法及限制

- `npm run build` 與 `npm test` 於 platform-ui 執行。前端 163 項通過。JDK 17 離線建置 platform-server 及相依模組，排程測試 224 項、Doris 唯讀守衛 58 項、查詢控制器 1 項通過。JAR SHA-256 為 `485AC61CAE5546BEC3BEE2ACE3B1FE50B3B4E25CF39F17F68866878E6738963C`，前端另建。
- 在本機安裝 Edge 並備妥 Playwright 或指定 BDP_PW，於 platform-ui 執行 `node tests/doris-recovery.browser.mjs`。用原版 dist 加上 `--before` 取得基準。測試每次先啟動後停止，在相同回環埠重新啟動才操作。測試站拒絕未攔截的寫入，封鎖外部連線。
- 基準埠 61571。最終版 `index-DWqeb-h0.js`，測試埠 51446。共 9 組主流程與 4 組邊界，未預期寫入與頁面錯誤都是零，站點已關閉。
- 同一前端另跑 `node tests/selection-preview.browser.mjs`，回歸未包含 targetDatabase 的舊回應、通用副本、UTC 直接輸入、NULL 與零列，四語兩尺寸共 8 組通過。回環埠 65531 已關閉。
- 這些是視窗尺寸模擬與合成資料驗收，未連真實 Doris，也未在實體手機或主站重跑。四筆完整可見的量測適用本次欄長，長內容仍可捲動。工作區另有 67.5 主站觀察項，依凍結要求保留開放。