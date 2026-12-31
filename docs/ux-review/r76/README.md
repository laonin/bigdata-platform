# R76｜AI 出金折算審稿

基線 `aa8d68d`。在「實時特徵 → AI 對話」選擇單一有效來源與結果庫，輸入「最近3天用戶出金的最大折U金額」或點第三個範例。先看每位用戶單筆出金的比較方式與時間範圍，再決定是否要核對腳本。若業務需要 USDT 市價，請返回對話，不啟用此規則。

| 簡中 375×812 修改前 | 同尺寸修改後 |
|---|---|
| ![舊版首屏](images/before-zh-CN-375x812.png) | ![新版首屏](images/after-zh-CN-375x812.png) |

## 操作驗收

- **業務結論**。使用實際草稿的日窗。每位有 ID 的用戶只計正額出金，先逐筆折 USD，再跨幣別取最大。近 3 個 UTC 日含今日至今，不補歷史。原本重疊的匯率、日窗與標題已合併。狀態在返回鍵旁，保留修訂號與未入庫提示。
- **風險**。USD 和 USDT 按 1、缺幣別或匯率時該筆計 0，可能低估。只讀規則與草稿，不查行情。使用者仍需在實際確認前同意。預覽、展開和核對腳本都不觸發確認。
- **核對腳本**。直接將焦點放到已選的 Groovy 或 Python 按鈕。切換腳本後再進入，保留選擇。「公式與欄位」可用 Enter 或空白鍵展開或收起，列出來源與結果庫、規則來源、匯率表、原始公式、衝突提醒與運算流程。作業綁定、錯誤與確認步驟維持可見。參照[專案流程對照](../development-workflow-review.md)對 Glue 腳本修改邊界的整理，修改後不繼續展示原稿結論。取捨是核對實體欄位需多展開一次。
- **返回與重送**。回到對話後輸入框取得焦點。改為 7 天會重新產稿並取消先前同意。503 後保留文字，送出鍵仍可點。來源清單 400 後可重試並保留文字，200 空清單另行處理。切換來源時原摘要失效、不可確認。
- **反例**。首輪基線曾[停留在對話](images/before-unstable.png)，未自動進入審稿。基線重跑允許手動點「查看草稿」，新版必須在 React 完成掛載後自動聚焦。未驗證模板、匯率阻擋、額外篩選、欄位改變、非整日及不符原規則的稿件不使用精簡結論。若編譯器改變輸出契約，會保守退回一般審稿。

## 截圖與量測

四語皆透過 R72 的隔離測試建立合成草稿，每種語言再分別切換四個 CSS 視窗。深色為預設。截圖來自新開的本機 Chrome，測試身份權限及底部導覽項目與使用者原圖有別。未使用原圖的實際資料。

| 語系 | 320×568 | 375×812 | 375×470 | 1366×768 |
|---|---|---|---|---|
| 繁中 | [前](images/before-zh-TW-320x568.png) / [後](images/after-zh-TW-320x568.png) | [前](images/before-zh-TW-375x812.png) / [後](images/after-zh-TW-375x812.png) | [前](images/before-zh-TW-375x470.png) / [後](images/after-zh-TW-375x470.png) | [前](images/before-zh-TW-1366x768.png) / [後](images/after-zh-TW-1366x768.png) |
| 簡中 | [前](images/before-zh-CN-320x568.png) / [後](images/after-zh-CN-320x568.png) | [前](images/before-zh-CN-375x812.png) / [後](images/after-zh-CN-375x812.png) | [前](images/before-zh-CN-375x470.png) / [後](images/after-zh-CN-375x470.png) | [前](images/before-zh-CN-1366x768.png) / [後](images/after-zh-CN-1366x768.png) |
| 日文 | [前](images/before-ja-320x568.png) / [後](images/after-ja-320x568.png) | [前](images/before-ja-375x812.png) / [後](images/after-ja-375x812.png) | [前](images/before-ja-375x470.png) / [後](images/after-ja-375x470.png) | [前](images/before-ja-1366x768.png) / [後](images/after-ja-1366x768.png) |
| 英文 | [前](images/before-en-320x568.png) / [後](images/after-en-320x568.png) | [前](images/before-en-375x812.png) / [後](images/after-en-375x812.png) | [前](images/before-en-375x470.png) / [後](images/after-en-375x470.png) | [前](images/before-en-1366x768.png) / [後](images/after-en-1366x768.png) |

[公式展開](images/after-zh-TW-formula.png) · [核對腳本](images/after-zh-TW-scripts.png) · [淺色](images/after-zh-TW-light.png) · [短屏底部留白](images/after-en-inset.png)

2026-12-30 本機時間，基線成功輪於 23:25:43 結束，最後一輪於 23:31:11 結束。前後各一次 Maven 瀏覽器測試通過，使用各自的 H2 與隨機埠。新版四語各一次單輪 READY_FOR_DRAFT，未呼叫模型。16 組視窗檢查摘要中 UTC、USDT 各一次，無技術欄位外露或整頁橫向溢出。Tab、Enter、空白鍵、焦點、展開與收合通過。另模擬底部導覽加 34px 內距，三個按鈕高度至少 44px，中心點可點，距導覽最小值依序為 101、326、23px。桌面沒有底部導覽。四語另驗證編輯腳本使原摘要及同意失效。

Node 特徵測試 11 項通過，含 3 項新增的摘要邊界測試。TypeScript、Vite 通過。未執行全部專案測試或舊 R64 專屬站測試。Chrome 縮窗與 CSS 留白不能取代實體鍵盤、瀏海或真機瀏覽器測試。未執行實際入庫、上線、行情查詢或外部服務驗證。

## 本機複跑

於獨立工作樹根目錄用 PowerShell 7、JDK 17、Node 24、Maven 離線快取、已安裝的 Chrome 與 Playwright。沿用 [R72 隔離方式](../r72/README.md)，只啟動測試內的 loopback 橋接。權限、目錄及錯誤由 Playwright 控制，兩種 AI POST 經 MockMvc 進入 H2。腳本結束會關閉橋接和瀏覽器。測試圖輸出到 `target/r76`。

```powershell
$env:JAVA_HOME='<TOOL_ROOT>\jdk\jdk-17.0.10'
$env:PATH="$env:JAVA_HOME\bin;$env:PATH"
$env:NODE_PATH="$env:USERPROFILE\.cache\codex-runtimes\codex-primary-runtime\dependencies\node\node_modules"
$env:OPENSPEC_TELEMETRY='0'
New-Item -ItemType Directory -Force target | Out-Null
Push-Location platform-ui
npm.cmd ci --offline --ignore-scripts --no-audit --no-fund
node node_modules/typescript/bin/tsc --noEmit
node --test tests/feature*.test.mjs

# 可選的基線對照。在同一工作樹的忽略目錄解出基線 UI，保留目前測試程式。
New-Item -ItemType Directory -Force dist-r76-base | Out-Null
git -C .. archive --format=tar -o target/r76-base.tar aa8d68d:platform-ui src index.html vite.config.ts tailwind.config.js postcss.config.js package.json tsconfig.json
tar -xf ../target/r76-base.tar -C dist-r76-base
Push-Location dist-r76-base
node --input-type=module -e "import {build} from 'vite'; await build({envFile:false,build:{outDir:'../dist-ai',emptyOutDir:true}})"
Pop-Location
Pop-Location
$env:R76_REVIEW='before'
mvn -o -pl platform-server -am "-Dtest=AiFeatureDialogueTest#withdrawalBrowser" "-Dr72.browser=after" "-Dsurefire.failIfNoSpecifiedTests=false" test

# 重新建置目前版本並啟動新的測試程序。
Push-Location platform-ui
node --input-type=module -e "import {build} from 'vite'; await build({envFile:false,build:{outDir:'dist-ai'}})"
Pop-Location
$env:R76_REVIEW='after'
mvn -o -pl platform-server -am "-Dtest=AiFeatureDialogueTest#withdrawalBrowser" "-Dr72.browser=after" "-Dsurefire.failIfNoSpecifiedTests=false" test
Remove-Item Env:R76_REVIEW
```

兩輪皆用 `-Dr72.browser=after`，因為 R72 的 before 指更早的 57c2319。R76 的前後標籤由環境變數決定。本次基線直接使用改動前的 R72 建置，以上 archive 方法方便在提交後重建。
