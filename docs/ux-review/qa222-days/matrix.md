# QA222 日數追問

父提交 f30a877，延續 QA221 的聚合及原幣追問。檢視外部候選的詞法後只保留必要時間範圍、動作、保留條件與語尾，沿用平台既有正規化與拆開數字拒絕。未將個人路徑、驗收工具、題庫或模型資料帶入產品。

|合成操作|結果及邊界|
|---|---|
|先執行新增的兩項 MockMvc 測試|原版 1 失敗。其他都維持原樣，只要改看最近55天的資料，未能沿用 63 天出金折算草稿|
|日數捷徑|2 至 365 日。「拉」前須有明確時間欄位，後須有到或至。僅說單看一段日期還需聲明其他條件沿用。新增語法須有同環境同一會話前稿、來源和結果綁定、當前輪與草稿版次。保留原有明確更正路徑|
|規則與替身雙路|63→55→112 日後明示取消折算並增加幣別，再換 17 日。逐次核對方向、聚合、維度、匯率和秒數，第二輪沿用同一草稿 ID 並遞增修訂。將替身配置成被呼叫就失敗，未要求模型補全|
|無稿及多欄|新會話拒絕借用；單日、24 小時、分開的 3 0、僅美元、同時改方向或總額、成功狀態、城市、裸拉取均無新稿。詞法層另驗重述、否定、前後加限制和邊界。1 天與 24 小時未放寬|
|並發與澄清|前一輪僅澄清時拒用單看捷徑。另端修改版本後收到 409，原修訂保留，會話輪次未增加|

JDK 17、H2、MockMvc 離線回歸。詞法及語義 438 項通過，服務 75 通過、1 個需 r72.browser 的瀏覽器測試未啟用。再加入無前稿及衝突對照，單跑三項日數服務案例 3/3。下列命令包含新增對照。

```
mvn -o -pl platform-server -am -Dsurefire.failIfNoSpecifiedTests=false "-Dtest=BoundTradeEditTest,TradeReview188Test,TradeHints199Test,TradeIntentCheckTest,TradeClarificationTest,UsdWithdrawalRuleTest,AiFeatureDialogueTest,FeatureHistory157Test,ProductionAiHistoryAndKnowledgeTest,BoundAmountEditTest,CjkDayEditTest" test
```

未連真實模型或業務服務，未部署。驗收方的獨立詞法探針與完整平台成稿率均未列入本輪數字。
