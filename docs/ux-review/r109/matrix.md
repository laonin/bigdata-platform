# R109　SQL 助手送出前核對

Carbon 29，數據開發。基線 `07db44e`，隔離前端 `index-BbQTWPXv.js` → `index-BicmC8fv.js`。兩版均使用相同的合成任務與 SQL，無使用者內容。

## 實際接收範圍

| 接收方 | 核對依據 | 使用者能判斷的範圍 |
| --- | --- | --- |
| BDP 平台 | [ScriptAssistantController](../../../platform-server/src/main/java/com/bdp/server/scriptassistant/ScriptAssistantController.java)、[請求封裝](../../../platform-ui/src/api/client.ts) | 依當前環境驗對話與建立或編輯權。請求本文只有任務 ID、方言、來源 ID、需求、SQL 五欄。任務及來源 ID 留在 BDP，該入口不依 ID 查表或補樣本。 |
| BDP 伺服器上的 Ollama | [LocalScriptAssistant](../../../platform-server/src/main/java/com/bdp/server/scriptassistant/LocalScriptAssistant.java)、[LocalOllamaClient](../../../platform-server/src/main/java/com/bdp/server/scriptassistant/LocalOllamaClient.java) | 系統指令指定 SQL 方言，使用者輸入僅含本次需求與附件。後端只接受受允許的回環 Ollama，檢查模型資訊後才提交文字。此路徑沒有 CLI 轉送。 |
| 瀏覽器內的原稿與對話 | [ScriptAssistant](../../../platform-ui/src/pages/offline/ScriptAssistant.tsx) | 取代範圍與本次附件分開。預設只送需求，勾選才附選區或整稿，主動修訂才附最新建議。SQL 中的註解、常值和需求內自行輸入的資料仍會隨文字送出。清空對話不清空編輯器，也不承諾能撤回已送內容。 |

## 實際操作與結果

Edge 使用 127.0.0.1:18181 的獨占靜態站，每個腳本先關閉並重新啟動，再開新瀏覽器上下文。只允許此來源，攔截助手請求直接回傳測試替身，不使用代理或真實模型。手機 375×812 深色觸控，桌面 1366×768 亮色鍵盤。

| 操作 | 預期與實測 | 畫面 |
| --- | --- | --- |
| 改前在未儲存的草稿選第 2 行，取得第一份候選，清掉下一句再寫無關需求 | 兩尺寸都直接送出，第 2 次仍帶上前次候選的 24 個字元。舊版沒有獨立核對步驟。 | [手機輸入](before-zh-TW-375-compose.png) · [清空後](before-zh-TW-375-refine.png) · [桌面](before-zh-TW-1366-refine.png) |
| 選區核對，Esc，重新核對 | 初始焦點在返回修改，Esc 保留輸入及原始空白且 0 次請求。重新確認後僅送修剪過的需求、選中的第 2 行和平台欄位。未包含相鄰第 1、3 行。 | [手機輸入](after-zh-TW-375-compose.png) · [核對](after-zh-TW-375-review.png) · [桌面](after-zh-TW-1366-review.png) |
| 修訂、返回、清空輸入、再選修訂 | 核對顯示候選原文，未帶前次問題、摘要或編輯器原文。清空需求撤銷附件，之後選擇修訂並確認才送出候選。 | [修訂](after-zh-TW-375-refine.png) · [清空輸入](after-zh-TW-375-cleared.png) |
| 清空對話，新需求，改選第 3 行，取消選區再核對全稿 | 清空移除對話及附加選擇，新需求送出空的 `script`。另兩次核對精確顯示第 3 行與整稿，均取消，未增加請求。 | [第 3 行](after-zh-TW-375-another.png) · [整稿](after-zh-TW-375-whole.png) |
| 從 #9 切到 #8 再返回 | #8 是 MySQL、來源 #640064，無 #9 的選取內容或來源 #85。返回後逐行比對未存稿相同。 | [另一任務](after-zh-TW-375-other.png) |
| 繁中、簡中、英文、日文 × 兩尺寸 | 8 組各 3 個確認請求，24 個請求的欄位與預期完全相符。核對區未橫溢，桌面 Tab 到確認後 Enter、手機觸控可達。頁面錯誤與抵達靜態站的寫入皆為 0。 | [簡中](after-zh-CN-375-review.png) · [英文](after-en-375-refine.png) · [日文](after-ja-375-whole.png) |

## 回歸與重跑

- 在 `platform-ui` 以現有離線依賴執行 `npm run build` 和 `npm test`。建置成功、185/185 通過，含 [SQL 助手元件測試](../../../platform-ui/tests/script-assistant.test.mjs) 29 項。覆蓋相同文字但不同位置、修訂變動、叢集改綁、換任務、權限停用、連按、失敗重試重新核對與取消後晚到回應。
- 使用本機 Edge 與已安裝的 Playwright，必要時將 `BDP_PW` 指向 Playwright 套件目錄。執行 [node tests/assistant-disclosure.browser.mjs](../../../platform-ui/tests/assistant-disclosure.browser.mjs)。重現改前情境時須搭配基線 dist 和 `--before`，不帶參數執行新版四語兩尺寸。
- [node tests/assistant-scope.browser.mjs](../../../platform-ui/tests/assistant-scope.browser.mjs) 在四語 375、390、1366 共 12 組驗證套入選區、復原、重做、切換任務及取消或確認切環境。選區查詢、預覽及模型回覆均為攔截假資料。
- OpenSpec `unify-data-development-workspace` 嚴格驗證通過。測完關閉隔離站，18181 無監聽。

## 限制

接收服務的判定依 Java 契約，未連真實 BDP、模型、資料庫、主站或外部網路，沒有驗證實際部署機器、推論品質或供應端留存政策。只核對本次送出內容，沒有自動辨識敏感字串。送出後取消僅停止等待。未變更即時特徵、權限、調度或部署。