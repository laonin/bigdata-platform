# R118 手機 AI 對話與輸入保護

Carbon 06。專用樹 bdp-r72-ai 從乾淨的 detached `b2ea9ea` 快轉到 R116 `4ef53502df75a35201b7257dbbd33eca24f03313`。產品改動只在 FeatureStudioPage 與 AiModelConsent。沿用四語訊息，沒有改 App、全站通知、模型判斷、傳送內容或後端。

## 操作與判定

在「實時特徵 → AI 對話」載入合成歷史 A，輸入含前後空白的兩行文字，點來源列改為 #9001，回到對話，切 B 留另一段文字再切回 A。點歷史再按 Esc，然後點「＋」開新對話並輸入兩行。在提示仍顯示時直接點送出鍵中心，不等待提示消失。兩個來源皆可用，結果庫固定 #22。

* R116 的浮動成功提示截住了送出，繁中 375 還遮住第二行。新對話請求帶 #9001，成功後畫面卻回到未選來源。R118 用對話區內的狀態文字顯示相同提示，保留建立時的選擇。點擊立即進入該次傳送確認。其餘站點提示仍照常運作。
* 切換來源、歷史 A → B → A、關閉歷史時，兩版都能保留未送文字。新對話的輸入框為空，切回 A、B 分別取回原文。R118 改用頁面記憶體保留上次對話識別碼，沒有把文字或識別碼寫入持久儲存。重新載入後不保證回到同一對話或復原未送文字。
* 短視窗時原本會出現來源欄被裁掉、操作區落在底部導覽下的情形。現在打開來源時在捲動區定位到選單，回對話會聚焦文字框。375×360 的送出鍵在 y=253–293。320×340 也檢查了切歷史後的歷史、新對話與送出鍵中心。高度不足時需捲動查看其他選項、歷史內文與完整風險。
* 保持 375×812 版面，只模擬可視高度縮到 360。繁中送出鍵原在 y=676–716，同意鍵在 y=740–784。現在分別為 y=306–346、288–332。測試檢查視窗邊界、按鈕命中，並將傳送說明捲到最後一段驗證可讀。取消按鈕及 Esc 保留文字，不送出回合。
* 一般 Enter 沒有重現誤送。輸入法組字中按 Ctrl+Enter，當事件為 `isComposing=false` 且 `keyCode=229`，R116 對一般文字誤開傳送確認，對「最近3天用戶出金的最大折U金額」發出 1 次合成規則回合。R118 兩者均為 0，另驗組字結束後的 229 與重複快捷鍵。普通 Enter 可換行，正常 Ctrl+Enter 可叫出確認。只在明確同意後收到 1 個合成回合，核對確認欄位、#11 和內容，成功才清空。建立空對話的請求另計。

## 畫面證據

下表以 CSS 像素列出「新對話」提示分別覆蓋輸入框、送出鍵、範例鍵的高度。前測 PASS 表示成功重現缺陷。後測同時驗證三處無重疊、送出鍵中心實際點按有效、沒有頁面錯誤或水平溢出。

| 語言 | 視窗 | R116 | R118 | R116 截圖 | R118 截圖 |
| --- | --- | --- | --- | --- | --- |
| zh-TW | 375×812 | 14 / 40 / 38 | 0 / 0 / 0 | [前](images/before-zh-TW-375-new.png) | [後](images/after-zh-TW-375-new.png) |
| zh-TW | 1366×768 | 0 / 24 / 0 | 0 / 0 / 0 | [前](images/before-zh-TW-1366-new.png) | [後](images/after-zh-TW-1366-new.png) |
| zh-CN | 375×812 | 14 / 40 / 38 | 0 / 0 / 0 | [前](images/before-zh-CN-375-new.png) | [後](images/after-zh-CN-375-new.png) |
| zh-CN | 1366×768 | 0 / 24 / 0 | 0 / 0 / 0 | [前](images/before-zh-CN-1366-new.png) | [後](images/after-zh-CN-1366-new.png) |
| en | 375×812 | 22 / 40 / 38 | 0 / 0 / 0 | [前](images/before-en-375-new.png) | [後](images/after-en-375-new.png) |
| en | 1366×768 | 0 / 32 / 0 | 0 / 0 / 0 | [前](images/before-en-1366-new.png) | [後](images/after-en-1366-new.png) |
| ja | 375×812 | 22 / 40 / 38 | 0 / 0 / 0 | [前](images/before-ja-375-new.png) | [後](images/after-ja-375-new.png) |
| ja | 1366×768 | 0 / 32 / 0 | 0 / 0 / 0 | [前](images/before-ja-1366-new.png) | [後](images/after-ja-1366-new.png) |
| ja | 320×568 | 42 / 40 / 38 | 0 / 0 / 0 | [前](images/before-ja-320-new.png) | [後](images/after-ja-320-new.png) |

| 場景 | R116 | R118 |
| --- | --- | --- |
| 歷史切回 A | [前](images/before-zh-TW-375-history.png) | [後](images/after-zh-TW-375-history.png) |
| 375×360 切歷史 | [前](images/before-zh-TW-375-short-history.png) | [後](images/after-zh-TW-375-short-history.png) |
| 375×360 新對話 | [前](images/before-zh-TW-375-short.png) | [後](images/after-zh-TW-375-short.png) |
| 375×360 選來源 | [前](images/before-zh-TW-375-picker.png) | [後](images/after-zh-TW-375-picker.png) |
| 375×360 回對話 | [前](images/before-zh-TW-375-return.png) | [後](images/after-zh-TW-375-return.png) |
| 只有可視高度縮小，裁取上方 360 px | [前](images/before-zh-TW-375-keyboard.png) | [後](images/after-zh-TW-375-keyboard.png) |
| 同一可視範圍的傳送確認 | [前](images/before-zh-TW-375-overlay-consent.png) | [後](images/after-zh-TW-375-overlay-consent.png) |
| 組字選字時是否誤開確認 | [前](images/before-zh-TW-375-ime.png) | [後](images/after-zh-TW-375-ime.png) |
| 日文 320×340 切歷史 | [前](images/before-ja-320-short-history.png) | [後](images/after-ja-320-short-history.png) |
| 日文 320×340 選來源 | [前](images/before-ja-320-picker.png) | [後](images/after-ja-320-picker.png) |

另見 [R116 組字時誤送合成規則回合](images/before-zh-TW-375-wrong-send.png)、[R118 短視窗傳送確認](images/after-zh-TW-375-consent.png)、[R118 明確同意後回到對話](images/after-zh-TW-375-sent.png)。

## 實測結果

| 項目 | 結果 |
| --- | --- |
| R118 前測與後測 | 前測 9/9 重現，重建並重啟後 9/9 通過。375 與 1366 各四語，另有日文 320 |
| R82 慢回覆、中止、核對、重送與歷史 | 4/4 通過 |
| R106 傳送同意、取消、切換上下文、規則免彈窗 | 4/4 通過 |
| R114 同碼版本、清單刷新與未送文字 | 4/4 通過 |
| TypeScript、特徵單元測試、四語及模型設定契約 | 型別檢查通過，17/17、3/3 通過 |
| Vite | 建置成功。主 JS 517.08 kB，有超過 500 kB 的提示 |

三組既有瀏覽器回歸皆沿用繁中 375、英文 1366、簡中 375、日文 320 的組合。每輪均重新啟動本站，結束後確認 18182 無監聽。

## 在隔離整合樹複跑

Windows PowerShell 或 PowerShell 7，以 `platform-ui` 為工作目錄，使用已有的離線依賴、Playwright 和本機 Chrome。已有待驗證的 `dist` 時，直接執行以下命令。第一行是本機離線 Playwright 模組路徑，若已安裝在專案可略。

```powershell
$env:NODE_PATH="$env:USERPROFILE\.cache\codex-runtimes\codex-primary-runtime\dependencies\node\node_modules"
node tests/ai-mobile-r118.browser.mjs after
```

需要重建時，在上述瀏覽器命令之前執行以下命令。僅在隔離樹使用，會重建該樹的 dist。

```powershell
node --input-type=module -e "import {build} from 'vite';await build({envFile:false,build:{outDir:'dist'}})"
```

其他實跑命令如下。

```powershell
node node_modules/typescript/bin/tsc --noEmit
node --test tests/feature*.test.mjs
node --test --test-name-pattern='AiModelConfigModal|four locale dictionaries' tests/review-contracts.test.mjs
$env:AI_TEST_BUILD='dist'
node tests/ai-recovery-r82.browser.mjs after
node tests/ai-disclosure-r106.browser.mjs after
node tests/ai-freshness-r114.browser.mjs after
```

前測用相同測試腳本，搭配 R116 的 dist，執行 `node tests/ai-mobile-r118.browser.mjs before`。本輪先在 R116 建置並重現，再以 Vite 載入 git show 的兩個 R116 元件補齊九組前測，最後重建 R118。before 會斷言舊缺陷存在，不能用修正版 dist 代替。

## 驗收邊界

* 每次測試自建、關閉靜態站，實際使用 `127.0.0.1:18182`。獨占綁定衝突時改用系統隨機回環埠，以日誌為準。只放行本機頁面和打包的 JS/CSS，API 由 Playwright 攔截，瀏覽器儲存以記憶體 Map 替身隔離。截圖輸出到 `../target/r118`。
* 本機 Chrome 的觸控與鍵盤操作，短視窗採調整版面尺寸及模擬 visualViewport 高度兩種方式。組字採合成 composition 和 keydown 事件。未驗實機輸入法、Safari、原生鍵盤動畫、瀏海安全區、縮放、第三方通知同時顯示或極端字級。模型傳送說明在短視窗要捲動才能讀完。
* 不含真實資料、帳號、草稿、模型、服務、後端或資料庫。合成回覆只驗證前端送出行為，不能據此推論後端規則解析或生成品質。未跑需要後端的端到端套件及其他模組。
