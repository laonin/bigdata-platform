# QA218 #27 目錄移動與空目錄刪除

基線 `0b519bb62b8bfc7dc303a166265ab2f97c1aa908`。資料工程師在編輯 SQL 時，要把 Ledger 連同 History 移至 Archive，並移除不再使用的空目錄。既有工作台允許修改任務草稿的 folderId，但沒有改變目錄本身位置的入口。此輪保留任務的版本與編輯流程。

## 操作與結果

Edge 無頭瀏覽器，靜態 dist 站僅綁 127.0.0.1，375×812 深色觸控模擬、1366×768 亮色鍵盤。攔截目錄寫請求，限制其他請求只能到本機唯讀合成 API。未啟用開發代理。

| 操作 | 覆蓋與實測 | 證據 |
|---|---|---|
| 開啟任務樹，展開 Ledger、History | 基線 64691，繁中兩尺寸，五個目錄皆只有展開與收合。API 亦只有 GET、POST | [手機](before-zh-TW-375-full-tree.png) · [桌面](before-zh-TW-1366-full-tree.png) |
| 目錄操作及未存編輯 | 54354，繁中、簡中、英文、日文各兩尺寸。先改 SQL 和草稿目錄，History 被本頁未存稿引用，Active 被已存任務引用，Ledger 有子目錄，三者均不可刪除 | [未存稿](after-zh-TW-375-full-local.png) |
| 移動 Ledger #11 至 Archive #13 | 排除自身、後代、原父及同名衝突，無預選。送 PUT 時核對原父與目的父。初測手機焦點誤回搜尋框，改為等待分支展開後聚焦 #11。History #12 與未存 SQL、草稿位置保留 | [移動確認](after-zh-TW-375-full-move.png) · [結果](after-zh-TW-375-full-moved.png) · [桌面](after-zh-TW-1366-full-moved.png) · [日文](after-ja-375-full-move.png) |
| 再移回根目錄，模擬過期 409 | 不顯示原始錯誤，不重送，必須先更新清單。刪除 Empty #14 預設聚焦取消，Esc 回到刪除鍵，再明確確認只送一次 DELETE。回根目錄新增 Daily。同名 Ledger 不允許送出 | [衝突](after-zh-CN-1366-full-stale.png) · [取消](after-zh-TW-375-full-confirm.png) · [英文](after-en-375-full-confirm.png) |
| 權限與請求 | 54354 另有繁中兩尺寸的按鈕與 API 權限不成對、只有刪除能力兩組。如預期隱藏未授權操作。合計 8 個完整情境各攔截 4 次寫入，另 4 個權限情境零寫入。無未攔截寫入，無 JS 錯誤 | `tests/task-folders-qa218.browser.mjs` |
| 其他頁刪除本頁草稿選定的空目錄 | 51378，繁中兩尺寸。更新後保留 #12 並標為不可用，點儲存聚焦目錄，明確選根後原 SQL 不變。零寫入 | [失效位置](after-zh-TW-375-missing-removed.png) |

## 服務契約及邊界

- POST `/api/v1/offline-tasks/folders` 仍使用 create 權限。PUT `/folders/{id}` 使用 edit 權限，傳 `expectedParentId`、`parentId`、`expectedTargetParentId`。DELETE `/folders/{id}?expectedParentId=…` 使用 delete 權限。權限前綴均為 `scheduler:task:`。環境由既有授權上下文解析。
- 三種寫入均在環境鎖內處理，使用 READ_COMMITTED 避免解析環境時先建立舊讀取快照。任務儲存會檢查當下目錄列。移動只更新目錄父 ID，禁止根、循環及跨環境。刪除只處理無子目錄、無有效草稿的單一目錄。每次以 ID 遞增讀取最多 32 筆草稿 JSON，遇解析失敗拒絕刪除。歷史版本與軟刪任務保留原 ID，不會改寫。
- H2 MySQL 相容模式套用 V6、V7，TaskFoldersTest 6、TaskServiceTest 5、EditorRunTest 23，共 34/34，零跳過。含兩執行緒相向移動、建立與刪除、儲存與刪除競爭，舊父與被刪目的地、跨環境、重名、已發佈與軟刪、第二頁草稿、損壞 JSON。測試以 TransactionTemplate 執行並檢查交易與授權註解，未跑真 MySQL、實體引擎或真登入。H2 及瀏覽器均已關閉。
- 過期判定比對目錄 ID 與直接父關係，不含整棵樹修訂號。目錄移出又移回同一位置、祖先路徑改變但直接父 ID 相同無法辨識。空目錄檢查仍需讀取環境中所有未刪除任務，未量測極大型環境耗時。其他分頁尚未送出的草稿不能由服務端預知。
- 前端建置通過，保留 Vite 大分包警告。離線工作區單元 65/65。此獨立基線前端全集 228/238，另 10 個 AI 設定與助手測試替身欠缺 `container.contains`。主線另處理於 `5ec3f53`，此樹未合入或驗該修正。OpenSpec 嚴格驗證通過。

## 重跑

使用已備妥的本地依賴、JDK 17、Edge 和 Playwright。Maven 測試使用離線設定、空白暫存 HOME 及兩核。重跑基線需先建置基線 dist 並搭配本次瀏覽器腳本加 `--before`。新版預設包括失效位置，也可用 `--missing` 單跑。

```sh
mvn -o -pl platform-offline-scheduler -am -DforkCount=1 -Dsurefire.failIfNoSpecifiedTests=false -Dtest=TaskFoldersTest,TaskServiceTest,EditorRunTest test
openspec validate offline-task-scheduler-and-fine-grained-rbac --strict
cd platform-ui
npm run build
node --test --test-concurrency=1 tests/offline.test.mjs
node tests/task-folders-qa218.browser.mjs after
```
