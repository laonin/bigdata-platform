# R167 · AI 草稿的預覽與正式確認

基線 `bba9055ee2fd5b298b7a44366a0ad43272a3dcee`（R165）。沿用本基線的 R157 封存保護，沒有修改產品、驗證條件或測試跳過規則。

## 判定

R165 的 `previewKeepsDraftReviewableAndRealRunPublishesOnlyAnchoredBaseline` 使用合成 session ID 註冊草稿，缺少相應的會話紀錄。實際 `AiFeatureDialogueService` 先鎖定有效會話，再登記編譯結果並保存 currentDraftId。只傳一個相同的 owner 不能證明這份草稿仍是會話目前審核的版本。舊測試收到 403 符合伺服器契約。

|情境|實測|
|---|---|
|相同環境、擁有者、有效會話、目前草稿|預覽 DRY_RUN_COMPLETED，仍可審核，主表 0 筆。原測試繼續驗證正式確認、900 ms 錨點及載入回執，沒有移除斷言。|
|錯誤請求者、會話擁有者不符、找不到會話|預覽與確認都回 AI_DRAFT_FORBIDDEN 403|
|目前草稿已更換或會話已封存|預覽與確認分別依情況回 DRAFT_REVISION_CONFLICT 或 AI_SESSION_ARCHIVED 409|
|以上全部拒絕|草稿仍為 DRAFT_REVIEW，特徵 0 筆，未呼叫執行器或儲存服務|
|FeatureHistory157Test|3/3，含封存競爭、封存後讀取及禁止修改|

## 重跑

JDK 17、離線 Maven、獨立 H2，測試資料及執行器均為合成。保留原預覽用的本地 Python 程序，沒有連接真實引擎、執行業務回補或發布。初次提取測試 helper 後舊變數離開作用域，已在 helper 核對編譯摘要與回傳代碼一致。

```sh
mvn -o -pl platform-server -am -DforkCount=1 -Dsurefire.failIfNoSpecifiedTests=false -Dtest='BackfillExecutorTest,BaselineFenceLiveTest,FeatureIsolationIntegrationTest,FeaturePolicyTest,StorageAndDispatcherTest,AiModelRuntimeConfigTest,ModelDestinationTest,UsdWithdrawalRuleTest,BackfillWriterGuardTest,DorisVersionFenceTest,FxParityTest,FxQualifierTest,PythonAstProcessTest,FeatureHistory157Test' test
```

共 13 個 feature-center 測試類，192 項中 190 通過、0 失敗、0 錯誤。原有 AiModelRuntimeConfigTest 的 2 個外部 MySQL 條件案例缺獨立連線設定而跳過，未改任何標準。另有 server 的 3 項全過。[摘要](results.txt)
