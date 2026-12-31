# QA213　日窗的方向、分組與時間邊界

從 46d3465 另開分支。原始 8 項新檢查皆失敗。合成欄位為 user_id、channel、currency、amount、biz_type、event_time，唯一核准匯率為 usd_rate。

| 測項 | 結果 |
|---|---|
| 5 天存款、明確取消出金後 3 日充值、28 天存入 | H2 + MockMvc 分別在純規則及允許模型替身兩種模式送出。6 次均直接成稿，未呼叫模型。檢查 DEPOSIT、MIN / MAX / MAX、channel / channel / user_id × channel、秒數、usd_rate、UTC 提示和草稿。 |
| 日窗規則 | 明確 DAY 的「往前滾動 N 天」沿用產品 UTC 日桶契約，以各組最近合格事件所在日為準，含未滿的當前桶。沒有將小時或分鐘改為天。 |
| 1 日原幣總額 | 引擎在 86,400 秒使用 3,600 秒桶，超過才按日。保留 channel、currency、DEPOSIT、SUM，無稿，提示 2–365 日和小時分桶的差異。 |
| 安全對照 | 異方向、缺新方向、先求極值、120 小時、精確往前、狀態、渠道、幣別矛盾、附加城市及映射歧義均不放行。有效映射上的合成拒絕、真缺 currency、缺 usd_rate 分開驗證。 |
| 回歸 | 首輪平台回歸有兩項既有原幣對話測試失敗。已限縮新判讀路徑，讓按使用者原幣分組的舊對話保留澄清與版次綁定。原測試未放寬。最終五套規則 395 項、三套平台 63 項通過，1 項需選用的 withdrawalBrowser 未執行。 |

無真實模型或引擎，未重跑獨立題庫，不能推定其他 DAY 或精確時分需求的產稿數。未變更引擎及歷史稿。

```powershell
mvn.cmd -o -pl platform-server -am "-Dsurefire.failIfNoSpecifiedTests=false" "-Dtest=TradeReview188Test,TradeHints199Test,TradeIntentCheckTest,TradeClarificationTest,UsdWithdrawalRuleTest,AiFeatureDialogueTest,FeatureHistory157Test,ProductionAiHistoryAndKnowledgeTest" test
```
