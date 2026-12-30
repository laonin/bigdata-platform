# R82　AI 對話等待與歷史復原

基線為 R80 1238aa9。依 Carbon 06、10 從「實時特徵 → AI 對話」進入。Chrome 隔離設定檔搭配 Playwright 合成 API。前後各自啟停 UI，實際都綁定 127.0.0.1:18182，獨占失敗才改系統隨機回環埠。未連真模型。H2 及 MockMvc 另測寫入邏輯。

| 驗收 | 前測 | 修正後 |
|---|---|---|
| A 留字，先點 B 再點 C，最後放行 B | [B 覆寫 C 且帶入 A 輸入](images/before-zh-TW-late.png) | 四語皆停在 C，A 的輸入回 A 才還原。Esc 關閉抽屜也忽略遲到回覆 |
| Ctrl+Enter 連按，停止等待 | [等待中無停止操作](images/before-en-waiting.png) | 只有一次 POST。[停止後保稿](images/after-zh-TW-stopped.png)，切至 B 後 A 才完成，回 A 看見該輪，未重送 |
| 回 B 送出，逾時後核對先回 503、再回未見該輪 | 原畫面無核對操作 | [375](images/after-zh-TW-timeout.png)、[桌面](images/after-en-timeout.png)、[簡中](images/after-zh-CN-timeout.png)、[日文](images/after-ja-timeout.png) 保留文字和來源。核對失敗時快捷鍵無效，核對成功後[一鍵重送](images/after-en-recovered.png)，兩份請求一致 |
| 前一次已寫入，舊客戶端畫面仍從第 0 輪重送 | 既有鎖只比較本次請求開始後的變動 | H2 同一前綴先 200 再 409，GET 只有一筆。未傳 expectedTurnCount 的舊流程仍通過 |

四語為繁中 375×812、英文 1366×768、簡中 375×812、日文 320×568。前測斷言刻意重現故障，早期合成歷史缺模型名與延遲數字。後測檢查主文件無橫向溢出。TypeScript 無錯，feature*.test.mjs 11 通過，Vite 建置成功。UsdWithdrawalRuleTest 29 通過，AiFeatureDialogueTest 15 通過，另 1 個選用瀏覽器橋接未啟用。

## 隔離複跑

需要已備妥的本機相依套件、JDK 17、Chrome 及 NODE_PATH 可解析的 Playwright。在工作樹根執行，前測用 R80 原始碼及本輪兩個測試檔，最後參數改 before。前後程序都會自動關站。

```powershell
mvn -o -pl platform-server -am "-Dtest=AiFeatureDialogueTest,UsdWithdrawalRuleTest" "-Dsurefire.failIfNoSpecifiedTests=false" "-Dfile.encoding=UTF-8" test
Set-Location platform-ui
node --input-type=module -e "import {build} from 'vite'; await build({envFile:false,build:{outDir:'dist-r82'}})"
node node_modules/typescript/bin/tsc --noEmit
node --test tests/feature*.test.mjs
node tests/ai-recovery-r82.browser.mjs after
```

## 邊界

- 客戶端等待上限 90 秒，測試只把該計時器加速到 1.2 秒。停止會中止本地請求，無法保證遠端已停止推理或不計費。未知先核對，並行提交仍可能各自開始運算，伺服器僅允許一筆寫入。
- 草稿暫存在該環境的頁面記憶體，不保證重新載入或關閉瀏覽器後恢復。以輪數、下一輪文字核對，無跨裝置請求識別碼。建立對話時若未收到 ID，尚未送出輪次，可能留下空對話。
- 本輪未重測實機軟鍵盤、模型管理或真實長連線。保留既有審稿及 Doris 探索隔離，未改 App 或資料來源服務。
