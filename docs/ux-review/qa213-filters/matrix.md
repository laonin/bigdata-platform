# QA213　交易限制的澄清

基於本線 a4f34df，在 JDK 17、兩核、離線 Maven 及合成來源上驗證。規則分析和結構化提案校驗共用限制辨識。這些辨識結果只供攔截和提示，不能新增欄位、改寫原需求或放行編譯。

| 檢查 | 證據與結果 |
|---|---|
| 修正前 | 新增的 20 個原因斷言全數失敗。來源歐元被當作換算目標，要求使用者重新選 USD 或按原幣分組。折算前的原額門檻也被解讀成不折算。這些是說明錯誤，既有案例未誤產稿。 |
| 來源與門檻 | 4 組繁簡條件分別指明來源幣別篩選或折算前的原幣金額門檻，保留 USD，無草稿且不反問是否改用 USD。 |
| 其他限制 | 22 組去重、排除交易、日內時段或地域。每組以無附加條件的有效提案作對照，再驗證規則及故意漏條件的提案都只澄清，不產稿。 |
| 相反情境 | 真正要求換算成歐元仍被攔截。原幣分組、移除渠道維度、排除入金等不誤報為新篩選。繁簡英日回覆均核對取消換算及 USDT 不能宣稱已指定 USD。 |
| MockMvc 與 H2 | 繁中來源歐元、簡中原額至少兩百、同一訂單只算一次並排除退款、香港且每日 9 到 12 點。四次均為 NEEDS_CLARIFICATION，最後兩次各指出兩項條件。均無草稿和編譯請求。 |
| 邊界 | 此次只處理可識別的中文條件，未知表達仍須通過原有校驗。未新增篩選執行能力。未讀取獨立題庫、未重跑 96 題、未使用實體模型、現場服務或真實資料。 |

五套規則測試 377 項通過，三套平台測試 62 項通過，另有 1 項需顯式啟用的 withdrawalBrowser 未執行。OpenSpec 嚴格驗證通過。

重跑指令如下。

```powershell
mvn.cmd -o -pl platform-server -am "-Dsurefire.failIfNoSpecifiedTests=false" "-Dtest=TradeReview188Test,TradeHints199Test,TradeIntentCheckTest,TradeClarificationTest,UsdWithdrawalRuleTest,AiFeatureDialogueTest,FeatureHistory157Test,ProductionAiHistoryAndKnowledgeTest" test
```
