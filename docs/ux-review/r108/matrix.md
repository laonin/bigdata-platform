# R108 ｜ Carbon 30　字體偏好與窄屏操作

父提交 `5849d1d12e1d30adf7f792642b5347970d3b9502`，起始為乾淨的 detached 工作樹。產品修改限於 [FontSettings.tsx](../../../platform-ui/src/theme/FontSettings.tsx) 和 [typography.css](../../../platform-ui/src/theme/typography.css)。App、SQL 元件、既有字體清單、回退順序和儲存格式都沒有更動。

## 先重現再修正

在全新瀏覽器上下文預置合成偏好 `{ui:"jheng",code:"menlo"}`。打開資料瀏覽的 Doris SQL，輸入中日文、英文、數字及小數的合成手稿。從桌面帳號選單或行動「更多」進入字體偏好。未執行 SQL。

| 操作與期望 | 原版實測 | 修後結果 |
| --- | --- | --- |
| 320×568、英文、強制色彩。開窗後應可直接取消、還原或儲存 | 內容高約 577 px、可視高度 532 px。第一次量測三鍵下緣約在 y=577，初始畫面看不到操作。Tab 到還原後可操作，但下方焦點框被裁掉 | 操作列與捲動內容分開。焦點移至程式碼選單時一起帶出 SQL 預覽，實測預覽上下緣均在捲動區內。開啟即看得見三鍵，觸控高度至少 44 px。強制色彩保留按鈕邊界與 3 px 系統色焦點框 |
| 已選本機不能使用的 Menlo，試改兩種字體後，只想還原程式碼字體 | 原選項被停用，選別項後無法選回。整組取消會一起失去介面調整 | 標明正在回退。可逐項復原，焦點回相應選單。只改介面並儲存，程式碼仍為 menlo。沒有把本機回退選項寫回偏好 |
| 比對全局介面、程式碼預覽和 SQL 稿件 | 介面預覽與 body 的字體清單原本一致。三尺寸程式碼預覽皆 14 px，實際編輯器受到資料瀏覽輔助文字樣式影響，皆 13 px。英文預覽缺少中日文 | 預覽使用固定多語樣本。排除 SQL 的輔助文字樣式，320 和 375 預覽與實際編輯器皆 16 px，1366 皆 14 px。除檢查 CSS，也逐組比對兩處實際渲染的字體集合 |
| 取消、還原及保存 | 原版 Esc 與取消可還原，沒有重現自動覆寫 | 還原預設不立即寫入，取消仍回舊值。鍵盤及觸控儲存後重開有效，重載後再儲存預設，兩項都恢復 auto。預覽和取消、儲存期間手稿逐字相同 |
| 瀏覽器拒絕寫入偏好 | 修後加驗 | 英文三尺寸只對合成字體鍵注入 QuotaExceededError。可見失敗提示與「僅本頁套用」。套用後本頁變更，儲存仍是先前值，重新載入恢復原設定 |

## 實測範圍與邊界

- 對照 Carbon 30、[OpenSpec 本機排版與跨斷點焦點](../../../openspec/changes/unify-data-development-workspace/specs/data-development/spec.md) 及 [工程工作區鍵盤退出](../../../openspec/changes/enterprise-data-platform-ux-redesign/specs/engineering-workspace/spec.md)。本輪只驗證字體偏好及相關入口，不能推論平台全部頁面符合無障礙要求。
- 修前 `index-Kf7np6ta.js`，修後 `index-CASb0_1c.js`。兩版都在 `127.0.0.1:18184` 獨占啟停、重啟再操作，測完關閉。Edge 159.0.4402.78 新建暫時瀏覽器與獨立上下文，不使用既有設定檔。站外請求與 Service Worker 封鎖。無下載字體、真實身分、憑證、後端或資料庫。只有合成 GET，沒有寫入 API。
- [瀏覽器腳本](../../../platform-ui/tests/fonts-r108.browser.mjs) 修前英文 3 組，修後繁中、簡中、英文、日文各 3 組。320×568 觸控及強制色彩、375×812 觸控及深色、1366×850 滑鼠及淺色。全程模擬減少動態效果。強制色彩由瀏覽器模擬，沒有改 Windows 的無障礙設定。
- 實按 Tab、Shift+Tab、方向鍵、Enter、Esc，檢查可見焦點、對話框循環及返回入口。英文另測 320／375 → 1366 和 1366 → 375，取消後焦點回可見的帳號或更多。儲存前後確認語言、主題、強制色彩及減少動態效果仍一致。重新載入測試前先清空合成手稿，沒有測試跨重載保存 SQL。
- 本機 Menlo 探測失敗，Edge 對合成字串實際採用 Consolas，中文及日文另用 Noto Sans TC、SimSun。介面從 Microsoft JhengHei 換到 Microsoft YaHei，程式碼切到 Courier New。用 Edge 的 CSS.getPlatformFontsForNode 檢查本次元素用到的字體，沒有列舉電腦字體。測試只證明此次字形集合及 CSS 相同，不宣稱逐字形完全等寬或其他系統選用相同字體。
- 未測實體手機、讀屏、其他瀏覽器、Windows 原生高對比主題、所有 DPI 與縮放、其他編輯器或全站整合。四語以分開的上下文載入，沒有在開啟的字體視窗內即時切換語言。保留原有本機白名單及瀏覽器回退機制。若本機有 Menlo 或缺少測試用的其他字體，須另選合適環境驗證，請勿為重跑安裝或移除字體。

## 結果與畫面

TypeScript、Vite、既有本機字體測試 1/1 通過。修前 3 組重現，修後 12/12 通過。測試站工具增加 320px 觸控、主題和瀏覽器初始化選項。未刪改既有驗收斷言。39 張截圖如下。

| 情境 | 320 強制色彩 | 375 深色 | 1366 淺色 |
| --- | --- | --- | --- |
| 既有 Menlo 缺少 | [原版](before-320-missing-en.png) · [修後](after-320-missing-en.png) | [原版](before-375-missing-en.png) · [修後](after-375-missing-en.png) | [原版](before-1366-missing-en.png) · [修後](after-1366-missing-en.png) |
| Tab 到還原預設 | [原版](before-320-footer-en.png) · [修後](after-320-footer-en.png) | [原版](before-375-footer-en.png) · [修後](after-375-footer-en.png) | [原版](before-1366-footer-en.png) · [修後](after-1366-footer-en.png) |
| 分項預覽（英） | [原版](before-320-preview-en.png) · [修後](after-320-preview-en.png) | [原版](before-375-preview-en.png) · [修後](after-375-preview-en.png) | [原版](before-1366-preview-en.png) · [修後](after-1366-preview-en.png) |
| 還原預設，未儲存 | [原版](before-320-reset-en.png) · [修後](after-320-reset-en.png) | [原版](before-375-reset-en.png) · [修後](after-375-reset-en.png) | [原版](before-1366-reset-en.png) · [修後](after-1366-reset-en.png) |
| 儲存失敗 | [修後](after-320-temporary-en.png) | [修後](after-375-temporary-en.png) | [修後](after-1366-temporary-en.png) |
| 已套用的 SQL 稿件 | [修後](after-320-editor-en.png) | [修後](after-375-editor-en.png) | [修後](after-1366-editor-en.png) |
| 繁中 | [修後](after-320-preview-zh-TW.png) | [修後](after-375-preview-zh-TW.png) | [修後](after-1366-preview-zh-TW.png) |
| 簡中 | [修後](after-320-preview-zh-CN.png) | [修後](after-375-preview-zh-CN.png) | [修後](after-1366-preview-zh-CN.png) |
| 日文 | [修後](after-320-preview-ja.png) | [修後](after-375-preview-ja.png) | [修後](after-1366-preview-ja.png) |

## 本機重跑

工作目錄為獨立副本的 `platform-ui`，沿用本機離線依賴、Node 24、Edge 及 Playwright 1.51.1。設定 CPU 親和性與暫存目錄後執行。瀏覽器腳本每輪先在回環埠啟動、關閉並重新監聽，再開始操作，若埠被占用則改用系統指派埠。測完自動關閉，不需開發伺服器。

```powershell
$ErrorActionPreference = 'Stop'
[System.Diagnostics.Process]::GetCurrentProcess().ProcessorAffinity = 3
$env:GOMAXPROCS = '2'
$env:RAYON_NUM_THREADS = '2'
$env:UV_THREADPOOL_SIZE = '2'
$env:OMP_NUM_THREADS = '1'
$tmp = Join-Path (Get-Location) '../target/r108'
[void][IO.Directory]::CreateDirectory($tmp)
$env:TEMP = $env:TMP = (Resolve-Path $tmp).Path
$env:BDP_PW = "$env:LOCALAPPDATA\npm-cache\_npx\a8a7eec953f1f314\node_modules\playwright"
node --max-old-space-size=1400 node_modules/typescript/bin/tsc --noEmit
if ($LASTEXITCODE) { throw 'tsc' }
node --test --test-concurrency=1 --test-name-pattern="^local font preferences" tests/offline.test.mjs
if ($LASTEXITCODE) { throw 'test' }
node --max-old-space-size=1300 --input-type=module -e "import {build} from 'vite'; await build({envFile:false,build:{outDir:'../target/r108/after',emptyOutDir:false}})"
if ($LASTEXITCODE) { throw 'build' }
node tests/fonts-r108.browser.mjs
if ($LASTEXITCODE) { throw 'browser' }
```

原版比較用 `node tests/fonts-r108.browser.mjs --before`。本次先將修正前的靜態建置留在 `target/r108/before`，修正後放在 `target/r108/after`，兩者皆不上版。若要重建舊版，從本輪父提交的獨立副本以同一方式建置，將輸出位置指向本次測試副本的 before 目錄即可。腳本會更新相應截圖。
