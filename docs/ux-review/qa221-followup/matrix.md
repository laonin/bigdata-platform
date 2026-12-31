# QA221 多輪修改聚合與原幣

基線 8c568d9。只取同會話當輪已綁定的結構，解析器只接受完整消費的片段。額外聲明的維度及被取代的聚合必須與前稿相符。撤銷換算需同時要求幣別分組，保留原維度。沿用環境、來源、匯率、草稿版次與鎖定檢查。

|合成操作|觀察|
|---|---|
|修前兩個新 MockMvc 案例|改總額在第一個改寫就未得到可用草稿，限制對照通過|
|修後相同案例|2/2。入金與出金各走規則及替身路徑，63 日 MAX → SUM → 原幣分組 SUM → MIN，逐輪核對結構及編譯稿|
|負例|九種互斥、錯置、單獨取消、追加篩選等請求停於澄清，無新稿|
|詞法與條件|BoundAmountEditTest、BoundTradeEditTest 3/3。含同義重排、錯誤指標、衝突維度和保留真實限制|

離線 JDK 17，從根目錄執行

```
mvn -o -pl platform-server -am -Dsurefire.failIfNoSpecifiedTests=false "-Dtest=BoundAmountEditTest,BoundTradeEditTest,AiFeatureDialogueTest#revisedAggregationOnlyChangesTheRequestedField+revisionsCannotDropRestrictionsOrReplaceAnUnrelatedGrouping" test
```

未使用真實模型、資料庫服務或驗收題庫。未驗任意自然語言覆蓋率。後續日數另測。
