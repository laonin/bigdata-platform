# R143　R136 特徵跨版獨立複驗

**結論**　原 R132 三個後端覆寫反例在本輪 H2 均已攔截，每次都帶有實際讀到的舊版號。正常改稿、重新審核、資料與知識讀回均通過。另發現核對作業期間前端仍可能送出已不符合畫面狀態的確認。建議接受本次伺服器版號保護的測試結果，前端等待中變更須另處理，不能據此放行整條 AI 確認鏈。

- 父提交 `fcf6c29feae35a8a38844506550626cd5ffc5193`。新建 detached 工作樹，只加測試與證據。先讀 [R136 說明](../r136/matrix.md)、[既有 API 案例](../../../platform-server/src/test/java/com/bdp/server/AiCandidateR136IT.java)、[既有瀏覽器流程](../r136/browser.mjs)。
- 原始失敗見 R132 提交 `45aef5ef510fead4fac3b73f9d6171fcb7c65026`，基於 `f7d96346980739cd68009f2002abec35e985b6cd`。可用 `git show 45aef5e:docs/ux-review/independent-qa132/matrix.md` 查原紀錄。另核對 [R123 的獨立重現](C:/Users/qilin/BDP-Delivery-20261231/soak-123/r123-qa132.json)，不合併統計。R143 沿用原合成資產與隔離機制，另寫新合約的請求、讀回與競爭斷言。
- [MockMvc](../../../platform-server/src/test/java/com/bdp/server/AiCandidateR143IT.java) 經真實 controller、規則、驗證、服務與資料庫，獨立 H2 記憶庫。模型替身遇呼叫即失敗。合成作業沒有運行中的嘗試。r 是草稿修訂，v 是已確認特徵版本。審核 A、B 為同一合成 owner 的操作視角。以下「入庫」只代表特徵定義與知識同步。

## API 與持久化

Maven exit 0，240.9 秒，Surefire 44.64 秒。7 通過、0 失敗、0 錯誤、0 跳過。JVM 防護自檢以外拒絕連線及監聽 0 次。全程 CPU 親和性兩核，單測試 JVM，競爭使用兩條執行緒。沒有執行整個 R136 回歸套件。

| 驗收 | 操作、預期與實際 |
|---|---|
| 原反例 1，舊同意寫入新稿 | 先預覽 r1 的 259200 秒，保留原確認內容及 expectedRevision=1。同一對話改成 7 天，ID 不變。舊確認與舊試跑均 409 DRAFT_REVISION_CONFLICT，r2 摘要與腳本未變，兩表各 0。明確重讀、預覽 r2 再確認，604800 秒、特徵與知識各 1，再送 409 DRAFT_ALREADY_CONFIRMED |
| 原反例 2，舊 Groovy 混入新 Python | 持 r1 原文及版號在 r2 上 PUT，409 DRAFT_REVISION_CONFLICT。GET 仍 r2，兩表各 0。另行確認 r2 後逐字比對資料列的兩種腳本、特徵代碼與視窗，均為 r2 |
| 原反例 3，舊截止覆蓋新版 | 基於 v1 留下 T，先以 T+1 ms 產生 v2，再送原 expectedVersion=1，409 FEATURE_VERSION_CONFLICT。GET 與主表仍 v2、T+1，知識 v2。重讀 v2 後有意改早到 T，成功產生 v3，知識也為 v3。排除只因時間較早而拒絕的解釋 |
| 缺版對照 | r2 上送舊格式的改稿、試跑與正式確認，均 400 DRAFT_REVISION_REQUIRED。另合法建立 v1，缺版本回補 400 FEATURE_VERSION_REQUIRED，原截止與知識不變。這四次 400 全部單獨判定 |
| 正常編輯 | r1 加入本機註解後儲存得 r2，舊同意 409，重新確認 r2 才寫入，主表同時比對雙腳本 |
| 兩人同改 r2 | 屏障同步送兩份不同註解，A 200、B 409，讀回僅 r3，Groovy 為 A，Python 與 7 天摘要未串版。無自動入庫，手動確認後主表符合勝方 |
| 雙確認、雙回補 | r2 確認 A 409、B 200，主表截止為 B，雙腳本相符。v1 重回補 A 200、B 409，v2 截止為 A，再送 v1 仍拒絕，主表與知識各 1。勝方不固定，斷言依本次成功者比對，非依執行緒順序 |

## 前端獨立驗收

[可重跑腳本](../../../platform-ui/tests/ai-candidate-r143.browser.mjs) 使用同一版 dist，入口 index-Qp-kyIpA.js，Node 24.21.0、Playwright 1.51.1、Edge 159.0.4402.78 無頭模式。英文 1366×768 以鍵盤 Enter 等操作，繁中 375×812 以觸控模擬。每個情境使用全新瀏覽器內容，靜態站僅回環，攔截所有 API，其他目的地拒絕。此層的 200、409、503 及抽屜資料皆為合成回應，與上面 H2 分開。Vite 建置通過，保留超過 500 kB 分塊警告。三份既有 Node 測試共 32 通過，0 失敗、0 跳過。

### contract，兩種尺寸各三條通過

1. 特徵 → AI 對話 → 歷史 → 審稿。r1 試跑後更改替身至 r2，原確認 409。讀到 604800 秒，明確切至 r2 只回預覽。r2 改腳本，再與遠端 r3 衝突，另輸入未送出的「待核對 7 天 / 未送信 143」。讀新版回 503 及重讀成功後都保留腳本和對話文字。明確選擇放棄本機腳本才載入 r3，未送文字仍在並阻擋確認。清空文字後改稿，第一次按鍵僅儲存 r4，另行預覽、重新勾同意、確認才進入詳情。
   - 斷言完整寫請求順序為 `preview@1 approve@1 preview@2 edit@2 edit@3 preview@4 approve@4`，其中 approve@1、edit@2 回 409，沒有背景重送。
2. 歷史草稿缺 revision，確認及驗證停用，寫請求 0。
3. 特徵詳情 → 重回補。v1、v2 各在提交前發生更新。兩次 409 後讀最新仍保留 12001、12002 且禁止重送，明確清除才可改填，v3 新值 31430 只送一次，結果顯示 v4。畫面中的 Ledger revision 1 是固定合成名稱，版本看 v 標記。首輪夾具沒有回補授權且作業執行中，無法操作，未算產品失敗。改用有權限、作業已結束的合成狀態後通過。

### pending，兩個等待期間的反例

共同步驟為核對 r1 → 取消僅預覽 → 勾匯率風險 → 按正式確認 → 暫扣作業 GET。下列變化均發生在正式 POST 前，畫面已停用確認。放行 GET 後兩個寬度都仍送一次 `expectedRevision=1, jobId=143, dryRunBackfill=false`。

- **同碼重新出現**。以 visibilitychange 觸發清單刷新，顯示同碼 v9。合成 POST 回 409。重現 R132 額外的前端競態，沒有觀察到同碼被覆蓋。
- **未送文字改變**。在可編輯的對話輸入新條件，畫面顯示須重新產稿且匯率同意已取消。遠端稿號未變，合成 POST 回 200，進入原三天稿的結果詳情。返回後新文字仍保留。這條路徑沒有把補充送往模型，也未證明伺服器實際寫入。首輪用 409 測到相同送出行為，最後改為模擬版號仍有效的成功回覆。

這兩例是額外產品安全判準。建議在 [FeatureStudioPage.tsx](../../../platform-ui/src/pages/FeatureStudioPage.tsx) 的 confirmReviewedDraft 中，作業重查返回後、送 PUT 或 POST 前再核最新清單、未送文字及同意狀態。若業務把首次按下視為不可撤回，應鎖定本次輸入並清楚顯示送出範圍。現況只驗同一草稿物件仍在，不足以同步上述變化。腳本保留「變化後不再送出」斷言，兩種尺寸各兩個反例，彙總後結束碼 1。

| 證據 | 桌面 | 手機 |
|---|---|---|
| 本機腳本與新版對照 | [圖](en-1366-retained.png) | [圖](zh-TW-375-retained.png) |
| 儲存後重新審稿 | [圖](en-1366-review-again.png) | [圖](zh-TW-375-review-again.png) |
| 第二次截止衝突 | [圖](en-1366-rebuild.png) | [圖](zh-TW-375-rebuild.png) |
| 等待時出現同碼 | [圖](en-1366-duplicate-waiting.png) | [圖](zh-TW-375-duplicate-waiting.png) |
| 等待時新增未送文字 | [圖](en-1366-input-waiting.png) | [圖](zh-TW-375-input-waiting.png) |
| 合成成功回應後的詳情 | [圖](en-1366-accepted-by-fixture.png) | [圖](zh-TW-375-accepted-by-fixture.png) |

## 重跑

Windows PowerShell，從此提交的新隔離工作樹根目錄開始，使用無空格路徑及本機已有的離線工具與快取。[啟動器](mockmvc.py) 只跑 AiCandidateR143IT，使用空白臨時 Maven 設定、本機唯讀尾庫、全新 H2、JDK 17 本機 hosts 與網路攔截。先核實開頭的 fence 自檢及最後的連線計數。以下範例在專用 PowerShell 進程執行。

```powershell
[System.Diagnostics.Process]::GetCurrentProcess().ProcessorAffinity = 3
python -I -B -S -u docs/ux-review/independent-qa143/mockmvc.py D:/service/jdk/jdk-17.0.10 D:/service/maven/maven-3.9.6 D:/service/maven/repo
if ($LASTEXITCODE) { throw 'MockMvc' }

$env:GOMAXPROCS = '2'
$env:UV_THREADPOOL_SIZE = '2'
$env:RAYON_NUM_THREADS = '2'
$tmp = Join-Path (Get-Location) 'target/u143'
[void][IO.Directory]::CreateDirectory($tmp)
$env:TEMP = $env:TMP = $tmp
# 本機已安裝 Playwright 的 node_modules
$env:NODE_PATH = "$env:LOCALAPPDATA\npm-cache\_npx\a8a7eec953f1f314\node_modules"
Set-Location platform-ui
# 僅限全新隔離樹。若已有此版 dist 和依賴可略過安裝與建置。
$env:NPM_CONFIG_USERCONFIG = Join-Path $tmp 'empty-user.npmrc'
$env:NPM_CONFIG_GLOBALCONFIG = Join-Path $tmp 'empty-global.npmrc'
[IO.File]::WriteAllText($env:NPM_CONFIG_USERCONFIG,'')
[IO.File]::WriteAllText($env:NPM_CONFIG_GLOBALCONFIG,'')
npm.cmd ci --offline --ignore-scripts --no-audit --no-fund --no-update-notifier
if ($LASTEXITCODE) { throw 'offline install' }
node --input-type=module -e "import {build} from 'vite'; await build({envFile:false})"
if ($LASTEXITCODE) { throw 'build' }
node --test --test-concurrency=1 tests/review-contracts.test.mjs tests/feature-ai-matches.test.mjs tests/feature-list-freshness.test.mjs
if ($LASTEXITCODE) { throw 'node' }
node tests/ai-candidate-r143.browser.mjs --suite=contract
if ($LASTEXITCODE) { throw 'contract' }
# 此版預期下列命令結束碼 1，請確認失敗清單為 duplicate、input 各兩個尺寸
node tests/ai-candidate-r143.browser.mjs --suite=pending
```

不指定 suite 即合併執行。預設寫入 target/qa143-shots，明確加 `--record` 才更新本目錄。最終兩站分別為 127.0.0.1:53575 和 127.0.0.1:55059，均已關閉。未使用 Vite 開發站。只驗合成 owner、隔離 H2、兩種模擬視窗，未驗真實多人授權、MySQL 交易鎖、多節點、實機鍵盤、真模型、Flink、實體資料庫回補或部署。兩條併發請求同步起跑，未強制指定鎖內交錯時序。
