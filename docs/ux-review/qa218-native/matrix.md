# QA218 原幣分組與折算變更

基線 4098fdb。以合成日級交易重現明確原幣分組仍無稿。修正後 20 組日數、入金及出金與多輪雙向修改驗證有序維度、交易、指標及折算旗標。缺 currency 或欄位未核准、只取消換匯、附加狀態或合併所有幣種均不得產稿。未以資料庫真實欄位、外部模型或獨立盲題驗收。

重跑 `mvn.cmd -o -pl platform-server -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=TradeReview188Test,AiFeatureDialogueTest test`。與同批歷史撤銷和來源篩選一起回歸，總數見 qa218-filters。