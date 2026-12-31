# R179　方向更正與時間限制

基線 d475f9f。對照授權讀取的第 3 筆合成回覆。舊回覆籠統要求核對其他幣別、狀態及門檻。R178 已識別 120 分鍾，仍缺更正後的交易方向、分組與匯率。新增 4 個測試修復前均失敗。

|核對|結果|
|---|---|
|排除入金後明示提現、提款或出金|解析成 WITHDRAW。只排除入金不當作出金，兩個正向指示保留歧義|
|繁簡混排、四語顯示、內建及允許模型兩路|首次回覆明示單筆 MAX、USD、user_id、channel 與 120 分鐘。只有前一完整小時及當前小時至截止，未確認不產稿、不送模型|
|原文補上明確接受 UTC 小時分桶|以受控模型回應驗證 MockMvc 產稿。編譯後 WITHDRAW、MAX、兩維度、7200 秒、usd_rate，離線腳本先換算再取最大|
|否定折算|保留原幣，沒有反向美元指引|

四語測試覆蓋三種語序、兩種模型可用模式。只核對時間條件的明確確認，不把回覆中列出的條件當作已發布或模型已採納。僅規則模式沒有新增任意小時稿件生成器。134 個直接測試和 36 個 MockMvc 測試通過，1 項選配瀏覽器未啟用。

僅合成資料、H2、模擬模型和本機離線 Maven。未操作正式服務、實際模型、Flink 或外部資料庫。未重跑盲題或評估模型整體準確率。回歸摘要見 [results.txt](results.txt)。

指定類別重跑（JDK 17、Python 3.10、合成測試設定）

`mvn -o -pl platform-server -am -DforkCount=1 -Dsurefire.failIfNoSpecifiedTests=false -Dtest=TradeIntentCheckTest,UsdWithdrawalRuleTest,TradeClarificationTest,AiFeatureDialogueTest test`
