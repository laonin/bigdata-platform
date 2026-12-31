# R72｜AI 出金折算與來源載入

工程師在「實時特徵 → AI 對話」編寫按用戶的出金特徵。錯把匯率表存在當成已核實價格會影響下游風控判斷。本輪不改計算引擎，保留可審核的既有單輪草稿。

## 操作與對照

1. 選有效 Kafka 及結果庫，輸入「最近3天用戶出金的最大折U金額」或點第三個範例。只有一張符合條件的匯率表時，首輪由平台規則回傳 READY_FOR_DRAFT。核對用戶、含當日的三個 UTC 日桶、正金額 WITHDRAW、逐筆折 USD 後 MAX、查表欄及腳本。並非精確 72 小時。
2. 基線 57c2319 已能單輪產稿和改期。短螢幕直接跳轉時，同價與缺率假設在首屏下方。現在第一屏即顯示 USD 與 USDT 按 1、其餘缺率計 0、可能低估且未查實際匯率。需要市場 USDT 價格時不可啟用。AI 頁非試跑確認需主動勾選，這是前端確認步驟，沒有變更共用 API 或其他入口。
3. 回到對話改為近 7 天，核對新日窗和折算，舊勾選失效。修改輸入、腳本、來源或結果庫時不能沿用原確認。切換綁定後需完整需求。此處參照[專案流程對照表](../development-workflow-review.md)中 Glue 的腳本邊界與 Flink CDC 的來源變更檢查，代價是切換後需重新核對。
4. 缺 mapping 僅提示缺少或不適用欄位，列明候選維度。缺匯率提示啟用 HBASE_LOOKUP（currency → usd_rate），歧義列出候選。指定 USDT 為目標、成功狀態、額外門檻、拆開天數均不可套用原 USD 草稿。
5. GET /datasources 失敗時舊版將失敗呈現為無 Kafka 和結果庫。新版顯示載入失敗，可直接重試，同頁保留原文。清單回 200 且空才呈現空選項。僅在 App 的 FeatureStudioPage 掛載處傳入既有狀態與重試函式。未修改或診斷 Doris 設定和清單 API 內部。

[基線預覽](before-zh-TW-result.png) · [新版預覽](after-zh-TW-result.png) · [基線 400](catalog-before-zh-TW-catalog.png) · [新版 400](after-zh-TW-catalog.png) · [短屏 503](after-zh-CN-error.png) · [日文](after-ja-result.png) · [英文](after-en-result.png)

## 隔離複跑

在獨立工作樹根目錄，以 Windows PowerShell、JDK 17、Node 24、Maven 離線快取、Chrome 和已安裝的 Playwright 執行。使用 PowerShell 7。瀏覽器測試將靜態檔直接取自 dist-ai，只有同源建立會話和送回合的 POST 進入臨時 127.0.0.1 隨機埠的 MockMvc 橋接，測試結束停止。H2 記憶體庫、測試身份、合成表及 mock provider。目錄、權限與狀態 GET 使用測試攔截，不使用 Vite 開發代理。

```powershell
$env:JAVA_HOME='<TOOL_ROOT>\jdk\jdk-17.0.10'
$env:PATH="$env:JAVA_HOME\bin;$env:PATH"
$env:NODE_PATH="$env:USERPROFILE\.cache\codex-runtimes\codex-primary-runtime\dependencies\node\node_modules"
$env:OPENSPEC_TELEMETRY='0'
New-Item -ItemType Directory -Force target | Out-Null
Push-Location platform-ui
npm.cmd ci --offline --ignore-scripts --no-audit --no-fund
node --input-type=module -e "import {build} from 'vite'; await build({envFile:false,build:{outDir:'dist-ai'}})"
node node_modules/typescript/bin/tsc --noEmit
node --test tests/feature*.test.mjs
Pop-Location
mvn -o -pl platform-server -am "-Dtest=AiFeatureDialogueTest,UsdWithdrawalRuleTest" "-Dr72.browser=after" "-Dsurefire.failIfNoSpecifiedTests=false" test
openspec validate realtime-feature-platform --strict
```

只重現基線清單 400 時，在上述安裝後於根目錄執行以下指令。此模式所有回應均攔截，埠號僅用於合成網址。基線單輪預覽是在改動產品碼前另啟 H2 與 Chrome 實測。

```powershell
Push-Location platform-ui
New-Item -ItemType Directory -Force dist-baseline-src | Out-Null
git -C .. archive --format=tar -o target/base.tar 57c2319:platform-ui src index.html vite.config.ts tailwind.config.js postcss.config.js package.json tsconfig.json
tar -xf ../target/base.tar -C dist-baseline-src
Push-Location dist-baseline-src
node --input-type=module -e "import {build} from 'vite'; await build({envFile:false,build:{outDir:'../dist-before',emptyOutDir:true}})"
Pop-Location
node tests/ai-withdrawal-r72.browser.mjs catalog-before 57272 1 3
Pop-Location
```

## 驗收範圍

Chrome 縮窗繁中 375×812、簡中 375×470、日文 320×568、英文 1366×768。四語檢查 400 → 重試保稿、首輪預覽、回到對話改期、503 保留文字與送出按鈕命中、成功空清單、改選其他來源後隱藏舊摘要與禁止確認。測試圖在 target/r72。未實測實體鍵盤、真實匯率、無效 Doris 欄位如何觸發 400、外部模型或實際啟用。瀏覽器不送確認，整合測試既有確認案例僅寫入合成 H2。


2026-12-30 23:14（本機時間）最終複跑：Maven 離線 29 項規則測試及 15 項對話測試（含一次四語瀏覽器測試），共 44 項，失敗、錯誤、跳過均為 0。瀏覽器確認實際提交前的勾選預設關閉，手動勾選後改期即重置。Node 8 項通過，TypeScript、Vite、OpenSpec strict、git diff --check 通過。前後截圖取自獨立測試輪次，H2 編號隨建庫改變。未跑全部專案測試。
