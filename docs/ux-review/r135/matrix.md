# R135　手機即時特徵導覽

從 `f7d96346980739cd68009f2002abec35e985b6cd` 的獨立 detached 工作樹重現 R131。操作者在 AI 對話已寫好需求，模型不可用，想查看手動模板後繼續編輯。繁中 375px 時，末端的「規則模板（手動）」超出導覽 20px，沒有捲軸提示。在日文 320px，鍵盤返回 AI 可選中原按鈕，但左邊清單退出畫面、焦點外框也被裁掉一部分。兩版都能留住未送文字。

## 改動與取捨

- 沿用原有按鈕、權限、順序、按下狀態與切換處理。手機把固定 18px 間距改成可點的按鈕空間，焦點框內縮 2px。未使用全域溢出遮罩。
- 單靠取消三段間距只能回收 54px，日文 320px 最多超出 140px。共用模組的兩列排版會多佔一列對話高度。因此僅在 479px 以下含 479px 顯示短標籤，例如「清單 (0)／AI 對話／知識庫／手動模板」。只讀時顯示「AI 紀錄／模板範例」。保留數量、完整名稱提示和所有授權入口。480px 起恢復完整文案，768px 起維持原樣式。
- 產品差異限於 [FeatureStudioPage 頂部導覽](../../../platform-ui/src/pages/FeatureStudioPage.tsx)及 [index.css 的窄屏 .feature-studio](../../../platform-ui/src/index.css)。未動狀態撤銷、傳送、輸入保護或共用字典。
- 依據專案產品評審及 OpenSpec [四語 AI 對話與手動入口](../../../openspec/changes/ai-feature-dialogue/specs/ai-dialogue-ui/spec.md)、[響應式導覽](../../../openspec/changes/responsive-console-i18n/specs/responsive-console-ui/spec.md)。以專案內可執行的 [R118 操作](../../../platform-ui/tests/ai-mobile-r118.browser.mjs) 比對輸入與返回行為。兩項既有 OpenSpec 變更均通過 strict 驗證。

## 前後實測

合成權限分為完整、無知識庫、只讀及無 AI。四語 × 三個視窗 × 四種權限，前後各 48 組。先從清單進 AI（無 AI 時進知識庫），輸入含換行、頭尾空白的文字，點手動入口再返回。另從首個按鈕依序用 Tab、Enter 前進，Shift+Tab、空白鍵返回。量測按鈕與文字邊界，檢查單一活動狀態、鍵盤焦點、視窗內中心命中與是否保留輸入。

下表為完整權限、AI 頁籤活動時的導覽橫向超出量，單位為 CSS px。其餘組合與切回結果見 [48 組原始量測](measurements.csv)。空白高度代表該權限沒有可輸入的 AI 對話。

| 視窗 | 繁中 | 簡中 | 英文 | 日文 | 對話區／訊息區／輸入區高度，前後相同 |
|---|---|---|---|---|---|
| 320 × 568 | 75 → 0 | 75 → 0 | 132 → 0 | 140 → 0 | 361／174／109 |
| 375 × 812 | 20 → 0 | 20 → 0 | 77 → 0 | 85 → 0 | 605／418／109 |
| 1366 × 768 | 0 → 0 | 0 → 0 | 0 → 0 | 0 → 0 | 596／389／119 |

- 含減權組合，320px 超寬由 14/16 降至 0/16，375px 由 10/16 降至 0/16。手機導覽含底線維持 41px，按鈕維持 40px 高、13px 字級。桌面 16/16 的導覽位置、寬高、字級、名稱及選中狀態量測一致。
- 24 組有輸入權限的情境中，切換前、觸控或滑鼠返回、鍵盤返回三次比對原文，未送文字完全一致。輸入框、核對鍵、歷史、新對話及來源選擇均可命中。導覽矩陣中沒有寫入請求。減權組另用 144 字元的合成名稱測試，長來源沿用原本的省略顯示。
- 四語另載入 123 筆合成特徵，選中手動頁籤依序調整寬度 320、375、390、430、479、480、767、768、1366、320，40 次量測均無導覽橫向溢出，手動按鈕保有焦點。回到 AI 後原文仍在。[日文手動焦點](images/320-count-manual.png) · [繁中返回](images/320-count-return.png)
- R118 輸入保護 9/9 通過，含歷史 A/B 切換、來源重選、短視窗、模擬鍵盤、組字及同意後送出。組字時合成規則 POST 為 0。繁中 375px 模擬可視高度 360px 時，[送出鍵位於 y=306–346](images/r118-keyboard.png)，中心可點。

| 畫面 | 前測 | 後測 |
|---|---|---|
| 繁中 375，輸入中 | [右端截字](images/before-zh-TW-375-full-input.png) | [四入口](images/after-zh-TW-375-full-input.png) · [手動頁](images/after-zh-TW-375-full-studio.png) · [返回焦點](images/after-zh-TW-375-full-return.png) |
| 日文 320，鍵盤返回 | [清單滑出](images/before-ja-320-full-return.png) | [完整焦點](images/after-ja-320-full-return.png) |
| 簡中 320 | [前](images/before-zh-CN-320-full-input.png) | [後](images/after-zh-CN-320-full-input.png) |
| 英文 320，只讀 | [範例入口在視窗外](images/before-en-320-reader-input.png) | [歷史及範例](images/after-en-320-reader-input.png) |
| 英文 320，減少權限 | [無知識庫](images/before-en-320-noKB-input.png) | [無知識庫](images/after-en-320-noKB-input.png) · [無 AI](images/after-en-320-noAI-input.png) |
| 英文桌面 1366 | [前](images/before-en-1366-full-input.png) | [後](images/after-en-1366-full-input.png) |

## 隔離複跑與邊界

Windows 本機 Chrome 159.0.8154.113、Playwright 1.62.1、Node 24.21.0。限制子程序繼承前兩個邏輯核心，Node 回報 2。127.0.0.1 隨機埠前測 54161、後測 65398、R118 54996、連續改寬 51305，完成後四埠監聽數為 0。Vite 前後建置成功，既有主包大小警告仍在。TypeScript 通過，特徵及知識庫測試 32/32、選定契約 3/3。

以下從此樹的 platform-ui 執行，NODE_PATH 須可解析本機 Playwright。先以基準產品碼搭配此目錄測試腳本跑 before，再以修改後的產品碼重建並跑 after。兩次使用同一目錄下的 target/r135 以對照前測 JSON。

```powershell
[System.Diagnostics.Process]::GetCurrentProcess().ProcessorAffinity = [IntPtr]3
$env:GOMAXPROCS='2'
$env:UV_THREADPOOL_SIZE='2'
$env:AI_TEST_EPHEMERAL='1'
npm.cmd ci --offline --ignore-scripts --no-audit --no-fund
node --input-type=module -e "import {build} from 'vite'; await build({envFile:false,build:{outDir:'dist'}})"
node ../docs/ux-review/r135/navigation.browser.mjs before
# 套用本次產品改動並重跑上面的 Vite 建置後
node ../docs/ux-review/r135/navigation.browser.mjs after
node ../docs/ux-review/r135/resize.browser.mjs
node tests/ai-mobile-r118.browser.mjs after
node node_modules/typescript/bin/tsc --noEmit
node --test --test-concurrency=1 tests/feature*.test.mjs tests/knowledge.test.mjs
node --test --test-name-pattern='AiModelConfigModal|four locale dictionaries' tests/review-contracts.test.mjs
```

僅用本機合成 API 與 Chrome 模擬觸控、鍵盤。未驗實機瀏海、原生輸入法、Safari、螢幕閱讀器、極端字級、320px 以下或超過三位數的清單數量。未連真實服務、模型或部署環境。
