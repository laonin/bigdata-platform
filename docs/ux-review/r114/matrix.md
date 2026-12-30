# R114　AI 審稿同碼特徵的版本新鮮度

R111 基線 `9953fbec2fec402d6c62799af86bcac244862c36`。先確認專用工作樹無變更、detached HEAD 位於 `c097786` 且為基線祖先，再以 ff-only 快轉。沿用 Carbon 09 的清單防重範圍與 [R102 核對規則](../r102/matrix.md)。

## 重現及結論

打開即時特徵 → AI 對話。測試替身回傳合成歷史會話，已有未入庫草稿 r1。輸入帶前後空白及換行的文字，保留未送狀態，進入審稿，手動「重新整理」。測試延遲清單 GET，再以模擬分頁回到前景的 visibilitychange 觸發既有讀取，讓先發出的 GET 晚於手動讀取返回。

| 情境 | 基線 | 修正後 |
| --- | --- | --- |
| v8 → v9 等待中 | 仍顯示 v8，甚至可開啟舊版比對 | 顯示核對中，隱藏舊資料與比對入口，暫停確認，禁止重複刷新 |
| 一般成功 | 已可顯示 v9 | 核對表顯示 v9，Esc 回到檢視按鈕 |
| 手動已取得 v10，舊 v9 晚到 | 回退 v9 | 保持 v10，重新開啟比對亦為 v10 |
| 手動取得空清單，舊 v9 晚到 | v9 重新出現 | 僅說明此環境可見清單無同名或同碼，不宣稱已刪除 |
| 手動取得 503，舊 v9 晚到 | 錯誤被舊版覆蓋 | 無法核對，可重試。無候選資料 |
| 手動取得 403，舊 v9 晚到 | 限制提示被舊版覆蓋 | 保持無權限，無名稱、版本、比對視窗或手動刷新入口 |
| 單獨的 503 | 已正確顯示失敗 | 維持原有行為，不表示不存在。恢復成功後可重新比對 |
| 全流程 | 合成輸入和草稿均保留 | 未送文字逐字相同，草稿仍可見。瀏覽器非 GET 請求共 0 次 |

清單僅依同一前端實例中未篩選 GET 的發出順序判斷晚到結果。較新的請求已結束時，較舊的成功與失敗都沿用既有 AbortError 處理，不更新畫面。單元測試另覆蓋晚到的 503 以及獨立的 status 篩選讀取。只改特徵專用 listFeatures、AI 審稿等待狀態及測試，沒有改通用 request、App.tsx、同名判定、模型或後端。

## 前後畫面

| 語言與視窗 | 等待 | 晚到 v9 | 清單不再可見 | 拒絕存取 |
| --- | --- | --- | --- | --- |
| zh-TW 375×812 | [前](images/before-zh-TW-pending.png) / [後](images/after-zh-TW-pending.png) | [前](images/before-zh-TW-late.png) / [後](images/after-zh-TW-late.png) | [前](images/before-zh-TW-missing.png) / [後](images/after-zh-TW-missing.png) | [前](images/before-zh-TW-denied.png) / [後](images/after-zh-TW-denied.png) |
| en 1366×768 | [前](images/before-en-pending.png) / [後](images/after-en-pending.png) | [前](images/before-en-late.png) / [後](images/after-en-late.png) | [前](images/before-en-missing.png) / [後](images/after-en-missing.png) | [前](images/before-en-denied.png) / [後](images/after-en-denied.png) |
| zh-CN 375×812 | [前](images/before-zh-CN-pending.png) / [後](images/after-zh-CN-pending.png) | [前](images/before-zh-CN-late.png) / [後](images/after-zh-CN-late.png) | [前](images/before-zh-CN-missing.png) / [後](images/after-zh-CN-missing.png) | [前](images/before-zh-CN-denied.png) / [後](images/after-zh-CN-denied.png) |
| ja 320×568 | [前](images/before-ja-pending.png) / [後](images/after-ja-pending.png) | [前](images/before-ja-late.png) / [後](images/after-ja-late.png) | [前](images/before-ja-missing.png) / [後](images/after-ja-missing.png) | [前](images/before-ja-denied.png) / [後](images/after-ja-denied.png) |

[原可開啟舊版](images/before-zh-TW-stale.png) · [成功後核對 v9](images/after-zh-TW-current.png) · [503 被覆蓋](images/before-zh-TW-unavailable.png) · [503 保留](images/after-zh-TW-unavailable.png)

## 離線重跑與結果

從本工作樹根使用 PowerShell、Node 24.21.0、已安裝的 UI 依賴、Chrome 和 Playwright。下方前測以 git show 在建置時讀回三個 R111 前端檔案，保留新測試，無需切換工作樹。前測預期舊缺陷，後測才是驗收。只跑後測可略過前測建置區段。截圖輸出至 `target/r114`。

```powershell
$env:NODE_PATH="$env:USERPROFILE\.cache\codex-runtimes\codex-primary-runtime\dependencies\node\node_modules"
New-Item -ItemType Directory -Force target/r114 | Out-Null
# 前測建置與重現
Set-Location platform-ui
@"
import {build} from 'vite';
import {execFileSync} from 'node:child_process';
import {relative} from 'node:path';
const files=['src/api/client.ts','src/components/AiFeatureCheck.tsx','src/pages/FeatureStudioPage.tsx'];
await build({envFile:false,build:{outDir:'dist-r114'},plugins:[{
  name:'r111-ui',enforce:'pre',load(id){
    const file=relative(process.cwd(),id).replaceAll('\\','/');
    if(files.includes(file))return execFileSync('git',['show','9953fbec2fec402d6c62799af86bcac244862c36:platform-ui/'+file],{encoding:'utf8'});
  }
}]});
"@ | node --input-type=module > ../target/r114/baseline-build.log
if($LASTEXITCODE -ne 0){exit 1}
node tests/ai-freshness-r114.browser.mjs before
Set-Location ..

# 後測建置與驗收
Set-Location platform-ui
node --input-type=module -e "import {build} from 'vite'; await build({envFile:false,build:{outDir:'dist-r114'}})"
node node_modules/typescript/bin/tsc --noEmit
node --test tests/feature*.test.mjs
node tests/ai-freshness-r114.browser.mjs after
Set-Location ..
```

若整合者已有獨立的回環靜態站，從工作樹根使用下列指令，最後一個參數填該隔離站的埠。只向指定 127.0.0.1 站點取得 /features 和 /assets/ 靜態資源，應用 API 全由 Playwright 攔截。此模式不接管或關閉既有站點。

```powershell
Set-Location platform-ui
node tests/ai-freshness-r114.browser.mjs after 18182
Set-Location ..
```

- [瀏覽器案例](../../../platform-ui/tests/ai-freshness-r114.browser.mjs) 與 [讀取順序測試](../../../platform-ui/tests/feature-list-freshness.test.mjs)。首次準備合成歷史漏了回覆陣列，頁面無法呈現，補齊 fixture 後才記錄基線。前測、重建後測、另啟站指定埠重跑均四語通過。Vite 建置通過，有既有大檔警告。TypeScript 通過，前端 feature 測試 17/17 通過。
- 每次站點均獨占 127.0.0.1:18182，依序關閉與重啟，最後確認無監聽。指定埠模式用本輪另啟的靜態站驗證，未連實際整合環境或其他服務。無真實帳戶、草稿、模型或資料庫。
- 限制為 Chrome 視窗與觸控模擬。僅驗證前端清單結果順序，無法判斷較新請求本身是否取回伺服器過期快取。空清單不證明撤銷或刪除。未測實體手機、真實撤權、發布、版本回退、後端及全站回歸。
