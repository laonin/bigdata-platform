# R187 讓使用者直接確認可執行的時間方案

基於 R185 0c5f313，僅用合成資料及 H2。R185 指定第 4、10 組的服務紅測各 1 次，分別停在籠統澄清與要求重打全文。新方案只會從可完整消耗的需求或上一版核准的聚合衍生。服務先檢查候選，通過也不產稿。再收到當輪明示接受、核對映射並驗證成功，才建立可審草稿。使用者訊息與展開後的草稿規格分開保存。

| 路徑 | 結果 |
|---|---|
| 用戶 × 渠道、往前滾動 18 小時提款筆數 → 改入金 → 接受 | 第二輪仍未產稿，舊選項失效。新稿 DEPOSIT、COUNT、user_id 和 channel，64800 秒。時間為前 17 個 UTC 小時及當前小時至最近事件，非保證完整 18 小時 |
| 2 日提款 SUM、折 USD → 最近 15 分鐘其他不變 | 保留兩個維度、WITHDRAW、SUM、usd_rate。接受後 900 秒，新草稿 ID，無發佈 |
| 90 分鐘、25/48 小時、分隔數字、成功狀態、金額門檻 | 不提供會略過限制的一鍵確認。90 分鐘無法整分小時桶，長於 24 小時須另明示可接受的日口徑 |
| 跨會話、舊選項、來源升版 | 409、零草稿，不遞增輪次。會話權限、回合、環境、技能、來源與結果版本、作業 ID 及匯率版本均比對。歷史頁不帶確認識別 |
| 繁簡英日 × 375/1366 | 8/8。攔截式 Edge 檢查手機按鈕、桌面鍵盤、修改時隱藏按鈕、切來源再切回撤銷。確認僅有當輪 ID、來源與結果和本機路徑，沒有模型同意。最終站 58174 已關閉 |

[手機](after-zh-TW-375-review.png) · [桌面](after-en-1366-review.png)。截圖為介面合成回應，非模型實測。實際編譯斷言另走 MockMvc 與 H2。未重跑盲題、外部模型、實體引擎、主站或發布。未支援的自由語序不保證可自動轉為按鈕，完整時長與日切仍需使用者選擇。未確認不會把分桶當精確滑窗。

## 重跑

在合成 H2 測試環境、JDK 17、離線依賴與 Python 3.10 執行。第一輪完整後端測試 142+49 通過，1 個選配瀏覽器測試未選。最終收緊語序後重驗專項。前端建置通過，原有分包大小提醒，單元 226/226，OpenSpec strict 通過。

```powershell
mvn -o -pl platform-server -am -DforkCount=1 -Dsurefire.failIfNoSpecifiedTests=false -Dtest=TradeIntentCheckTest,UsdWithdrawalRuleTest,TradeClarificationTest,AiFeatureDialogueTest,FeatureHistory157Test,ProductionAiHistoryAndKnowledgeTest test
openspec validate production-ai-history-knowledge --strict --no-interactive
Set-Location platform-ui
npm.cmd run build
node --test --test-concurrency=1 tests/*.test.mjs
$env:R72_CHROME='C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'
node tests/ai-buckets-r187.browser.mjs
```
