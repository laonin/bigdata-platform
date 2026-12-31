# R199　交易特徵提示與提案核對

測試基線為 97d6cb83d550dd0553515fce4dc9a7c7d7f161d1。從 R198 提供的兩份提示範例取詞界、限定操作、期間未定及反例設計，在獨立樹用合成欄位與提案測試，沒有讀取盲題或實際對話。

## 修正前

原版 TradeHints199Test 首批 5 項全部紅測，0 個執行錯誤。

| 合成場景 | 原版實測 | 本輪驗證 |
| --- | --- | --- |
| 近 4 小時按用戶統計出金次數，另外按城市拆分 | 只提示 UTC 小時分桶 | 先說明城市分組缺口，保留已知方向、筆數、用戶與時間邊界。沒有草稿。 |
| 近 5 天按用戶統計出金次數，還要分國籍 | 進入不相干的金額單位澄清 | 指出缺少可核對的國籍維度。沒有草稿。 |
| 同樣統計次數，明說「时间範圍待定」或「時間還沒有決定」 | 兩例都問金額與幣別 | 都只問統計期間，維持 COUNT、WITHDRAW、user_id。不能讓提案或上一輪的 5 天自動補上。 |
| 明示另依國籍，合成提案只傳 user_id | 原本得到非空 validatedIntent | 校驗拒絕漏項。即使來源已支援，提案也須明示正確分組。 |

## 對照與邊界

- 只讀地比較本次明示的操作、來源欄位、已核准候選維度和提案。缺映射、有欄但未核准、已核准但提案漏掉、同名候選含大小寫歧義均不產稿。唯一正確欄位和提案一致時通過。不由提示選來源、補分組、授權或重寫模型輸出。
- 分組與資料列篩選分開。明示城市篩選仍不支援，後面再加分組也不能抹去。排序、文字說明、city_id、cityscape、nationality_ledger 不誤讀為城市或國籍分組。取消、否定及多輪增加／移除兩個鍵都核對保留的原分組，未修改前一輪物件。
- 繁簡混排、英文全形、日文別稱、兩個維度並列、長輸入尾端取消、費率或渠道待定均有對照。既有會員等級和週期提示保留。識別限明示操作及已知用語，不推斷其他地理欄位等價，也不替代資料源校驗或編譯器。

## 重跑

JDK 17、離線 Maven、單一測試 JVM、2 核。實測另隔離臨時設定與可寫快取。已有相依快取可在專案根目錄執行。

~~~powershell
$env:JAVA_TOOL_OPTIONS = '-XX:ActiveProcessorCount=2 -Xmx640m -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -Dfile.encoding=UTF-8'
mvn -o -B -ntp -pl platform-feature-center -am '-DforkCount=1' '-DreuseForks=true' '-Dsurefire.failIfNoSpecifiedTests=false' '-Dtest=TradeHints199Test,TradeReview188Test,TradeIntentCheckTest,TradeClarificationTest,UsdWithdrawalRuleTest' test
~~~

最終退出碼 0，TradeHints199Test 53、TradeReview188Test 32、TradeIntentCheckTest 75、TradeClarificationTest 18、UsdWithdrawalRuleTest 49，共 227 通過，0 失敗、0 錯誤、0 略過。只驗本機規則及服務校驗與既有編譯單測，未執行模型、HTTP、資料庫、瀏覽器或工作提交。測試程序已退出。
