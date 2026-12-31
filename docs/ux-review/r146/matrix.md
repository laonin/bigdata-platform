# R146　作業核對期間的草稿確認

基線 `fcf6c29feae35a8a38844506550626cd5ffc5193`，獨立 detached 工作樹。讀取 R143 `0aa5115cdd383eb722af42131397bce511c509d2` 的 README 與瀏覽器腳本。原始腳本 Git blob `ef96b7c2cdcac42354e288ccf5f64dafb9918aeb`，以暫存副本原樣執行，不覆蓋 R143 證據。

## 行為與驗收

點擊時記下當前審核狀態的變更次數。作業讀取完成到 PUT 或 POST 前，要求仍在相同稿件且中途沒有改變。輸入、匯率同意、重碼判斷、繫結與可操作條件都納入。單純載入時保留比對用的作業身分，重新讀到的作業仍須通過既有嘗試比對。正式確認沿用讀取前後的權限核對。AST 預檢返回至儲存也受保護。中斷後不自動重送，保留原編輯，核對區提供四語提示。

Edge 159.0.4402.78，1366×768 英文鍵盤、375×812 繁中觸控模擬，服務只提供靜態 dist。全攔截合成 API，數字以請求記錄與畫面斷言為準。

|案例|觀察|
|---|---|
|R143 pending 基線 59387|兩寬各發一次重碼確認，合成 409。另各發一次未送文字變更後的確認，合成 200 並[進入結果](before-input-375.png)。共四個反例，原斷言退出 1。|
|R143 pending 修後 49696|兩寬各兩例，等待中可輸入，重新讀取出現同碼或新增文字後，解除等待均 0 PUT、0 POST，文字仍在。|
|R143 contract 50332|兩寬各三例。兩次回補衝突保留截止值，明確清除再送 v3→v4。缺版拒絕。確認衝突、儲存衝突、503、明確重讀和採用新版後，按序 preview@1 approve@1 preview@2 edit@2 edit@3 preview@4 approve@4。|
|R146 65297|兩寬各八例。輸入後清空無寫入，重新同意並主動確認一次才有 POST。無匯率同意的改回原值亦無寫入。[重碼出現再消失](after-duplicate-back-1366.png)、作業嘗試變更、收回確認權限均無寫入。條件不變時同內容刷新仍送一次 r3、作業 4。|
|R146 另兩個儲存入口（含於上列）|[修改腳本後等作業](after-save-375.png)及 AST 預檢期間輸入未送文字，皆沒有 PUT 或確認，逐字保留腳本和輸入。AST 案例有一次預檢 POST。首輪手機截圖發現浮層遮住按鈕，已改成區內提示，補測按鈕中心可命中。|

TypeScript、Vite 通過，保留 Vite 大分塊警告。前端相關測試 53 通過，0 失敗，0 略過。各腳本 finally 關站。未連真實服務，未驗 DB、真機、實際運算或新開模型。簡中及日文補文案未逐頁操作，手動編輯共用防護未做獨立瀏覽器案例。保護以頁面收到的狀態為限，無法撤回已送請求，最終授權、版本及重碼仍由伺服器判定。

## 複跑

PowerShell，於隔離工作樹根目錄，已安裝 Edge、離線 npm 快取、Node 24 與 Playwright。NODE_PATH 可替換為本機離線套件位置。原 QA 要有本機 0aa5115 物件，獨立 R146 腳本無此依賴。基線紅測在獨立 fcf6c29 的 dist 僅跑 pending。

```powershell
New-Item -Force -ItemType Directory target/u146 | Out-Null
git archive --format=tar -o target/u146/qa.tar 0aa5115:platform-ui/tests ai-candidate-r143.browser.mjs ai-isolated.browser.mjs
tar.exe -xf target/u146/qa.tar -C target/u146
git hash-object target/u146/ai-candidate-r143.browser.mjs
$env:TEMP=$env:TMP="$PWD/target/u146"
$env:NODE_PATH="$env:LOCALAPPDATA/npm-cache/_npx/a8a7eec953f1f314/node_modules"
$env:GOMAXPROCS=$env:UV_THREADPOOL_SIZE=$env:RAYON_NUM_THREADS='2'
$env:npm_config_userconfig="$PWD/target/blank"
$env:npm_config_globalconfig="$PWD/target/blank2"
Set-Content -Encoding ascii $env:npm_config_userconfig ''
Set-Content -Encoding ascii $env:npm_config_globalconfig ''
Set-Location platform-ui
npm.cmd ci --offline --ignore-scripts --no-fund --no-audit
node node_modules/typescript/bin/tsc --noEmit
node --input-type=module -e "import {build} from 'vite'; await build({envFile:false,logLevel:'warn'})"
node ../target/u146/ai-candidate-r143.browser.mjs --suite=contract
node ../target/u146/ai-candidate-r143.browser.mjs --suite=pending
node tests/ai-review-r146.browser.mjs
node --test --test-concurrency=1 tests/feature*.test.mjs tests/review-contracts.test.mjs tests/access.test.mjs
```
