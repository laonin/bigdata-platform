# R197 時窗修改前的對話檢查

基於 79722b3 加入 R193 與 R192。合成 H2、MockMvc，禁止連接模型。純規則紅測第一輪回覆「2 日 渠道 · 內建規則不支援此組合」，缺少混合欄位名稱與先折算的語序。擴充既有日窗語法，保留整句匹配與欄位、匯率核准。不從對話文字或未驗證的模型輸出編譯。

- 2 日按 user_id、channel 提款累計金額折 U，第一輪純規則可成稿。改 15 分鐘後只給分桶選項。明確確認後驗證 WITHDRAW、SUM、usd_rate、雙維度、900 秒。
- 第一輪只澄清且無稿時，僅在完整日窗、明確折算及兩個解析器確認相同分組時保留人工條件。第二輪改時長與第三輪接受均不用模型，編譯結果相同。舊對話若未保存可信綁定，不會從歷史猜測。
- 追加成功、單一幣別、門檻或不換匯均未產稿或提供錯誤方案。

TradeReview188Test 的 32 項和兩條服務測試通過，補上無稿對照後重跑兩個相應服務案例均通過。未測真模型、真資料或發布。

```powershell
mvn.cmd -o -pl platform-server -am '-DforkCount=1' '-Dsurefire.failIfNoSpecifiedTests=false' '-Dtest=TradeReview188Test,AiFeatureDialogueTest#approvedFxTermsCanBeRevisedEvenIfFirstTurnHasNoDraft+rulesOnlyKeepsDayTermsWhenChangingToMinutes+proposalReplacesPeriodKeepingReviewedFx' test
```
