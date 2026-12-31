# QA220 #23 草稿聚合一致性

基於 e73710d，僅限拋棄式 H2、MockMvc 與合成瀏覽器回應。無外部模型、業務帳戶、實際發佈或作業。

| 操作 | 結果 |
| --- | --- |
| 7 天出金折 U，保留匯率衝突檢查，只改 Python 金額 MAX 為 MIN | 修正前測試預期 409 卻收到 HTTP 200。修正後 PUT 保留 r2 供修復，原摘要 MAX、Groovy MAX、Python MIN。正式確認與預覽 API 均為 409 DRAFT_AGGREGATION_CONFLICT，主表、知識均 0 筆。 |
| 僅改 Groovy，後續再改 Python | 單側變更不能更新摘要。兩側同為 MIN 時仍不能用 MAX 摘要確認，舊修訂和錯誤指定 SUM 均拒絕。管理員明示以兩側一致的指標保存 r4，重驗 AST，摘要公式與執行累加器改為 MIN，腳本逐字不變。再次確認的合成主表為 MIN。 |
| 原樣或只加註解 | 均保留 MAX，確認成功。SQL 內衝突旗標的 MAX 不當金額。另測空值分支、未知腳本、週期比較排除與既有管理員限制。 |
| Edge，375 和 1366，繁簡英日 | 54533 共 8 組。r2 不可登記或預覽，不能以匯率同意取代核對。r3 需明示同步，r4 仍需重審匯率。各 3 次 PUT、0 次確認。截圖見本目錄。 |
| 既有回歸 | 52367 雙頁籤 8 組，62132 候選稿 14 組，238 項前端測試通過。回環站均已關閉。 |

## 重跑

- 根目錄 JDK 17，`mvn.cmd -o -pl platform-server -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=DraftAggregationTest,FeatureIsolationIntegrationTest,AiFeatureDialogueTest,FeatureHistory157Test,ProductionAiHistoryAndKnowledgeTest,PlatformSecurityRbacAndWorkloadIntegrationTest#operatorTemplateAndAdminCustomScript test`。87 項特徵中心、69 項服務通過，另 1 個選配 withdrawalBrowser 未啟用。
- platform-ui 執行 `npm run build` 和 `node --test --test-concurrency=1 tests/*.test.mjs`。以本機 Playwright 依序執行 `node tests/aggregation-qa220.browser.mjs after --ephemeral`、`node tests/script-review-qa216.browser.mjs after --ephemeral`、`node tests/ai-candidate-r143.browser.mjs after --ephemeral`。

## 限制

辨識範圍是編譯器產生的 postCompute 存取器和基線 SQL 中 base_val 聚合。動態組 SQL、複雜自訂函式等可能無法辨識，不能證明任意程式語義相同。只有已保存、可辨識且兩側相同的 ROLLING 金額 MAX、MIN、SUM 可顯式更新摘要。名稱、編碼、註解和腳本內靜態描述不重寫，需人工核對。無歷史回填，未用真 MySQL、Flink 或 Doris 測試。
