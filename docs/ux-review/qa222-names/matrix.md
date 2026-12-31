# QA222 #23 同步聚合後的名稱和識別

基線 a8a79b2。後端 ec38d6c。僅合成資料，資料庫測試用 H2，瀏覽器操作使用本機靜態站與攔截 API，沒有連模型或派發作業。

| 情境 | 實測與結果 |
|---|---|
| 七日折 U 規則 | 基線 MockMvc 把兩份腳本由 MAX 改 MIN，依序存 r2、r3，再明示同步。r4 的編碼仍是 user_id_usd_withdraw_max_7d，新增斷言 1/1 失敗。修後同測試取得 user_id_usd_withdraw_min_7d 和最小出金金額。r3 提案、r4 複核、重新 GET、請求快照與 H2 登記一致。過期修訂拒絕。 |
| 十一日通用標題 | 規則產稿後改兩份腳本並同步，H2 登記 v1 為「按 [user_id] ROLLING USD折算 MIN 特徵」、user_id_usd_withdraw_min_11d，回補狀態 NONE。 |
| 非自動欄位與舊稿 | 人工填的名稱或編碼即使剛好等於編譯器預設值也分別保留。無命名標記的舊稿兩欄均保留。同步後有核對提示，未更改已登記識別。正常註解修改仍按原 MAX 登記。 |
| 衝突與核對 | H2 再登記同碼回 409 FEATURE_DUPLICATE_CODE，既有資料仍一筆、ID 不變。Edge 核對同步後新名稱和編碼，同名異碼允許經複核後繼續，同碼禁止送出，可打開比對再按 Esc 關閉。重整後須重新勾選匯率確認。 |
| 四語與手機 | 127.0.0.1 隨機埠 49837 基線繁中 375×812、1366×768。64752 修後繁簡英日各兩尺寸，加繁中手機自訂標題對照，共 9/9。每組三次修訂、零次確認。檢查明示同步前的提案、同步後的名稱、原最大額專用提示消失、兩側腳本不一致仍被擋。另在 59188 執行 R143 pending 4/4，檢查中出現重碼或輸入改變均未送出。各站已關閉。 |
| 迭代時發現 | 初版清單與業務卡 React 鍵值相同，切到 MIN 後仍可見舊最大額提示。清單加專屬鍵值前綴，回歸要求畫面無舊業務卡。 |

## 畫面

瀏覽器延用 QA220 三日合成資料，模擬伺服器回覆；七日及十一日由真實編譯與 MockMvc 測試驗證。

- 手機 [修改前](before-375-aligned.png)、[同步後](after-375-aligned.png)、[保留人工名稱](after-375-manual-aligned.png)、[同碼核對](after-375-duplicate.png)
- 桌面 [修改前](before-1366-aligned.png)、[同步後](after-1366-aligned.png)、[同碼核對](after-1366-duplicate.png)

## 重跑

JDK 17，Maven 離線快取，H2 測試設定，限制兩核心及單一測試 JVM。DraftAggregationTest 3、FxQualifierTest 8、AiFeatureDialogueTest 指定案例 5，共 16 通過。平台 UI 的 TypeScript 與 Vite 建置、20 項相關單測通過。瀏覽器使用已安裝的 Edge 與 Playwright。

~~~powershell
mvn.cmd -B -o -pl platform-server -am '-DforkCount=1' '-Dsurefire.failIfNoSpecifiedTests=false' '-Dtest=DraftAggregationTest,FxQualifierTest,AiFeatureDialogueTest#consistentScriptChangeRequiresExplicitRevisionToUpdateTheAccumulator+commentsDoNotChangeAmounts+unchangedAmountsStillConfirm+rejectInconsistentAggregationBeforeRegistration+alignedGenericTitleAndWindowCodeAreRegisteredTogether' test
Set-Location platform-ui
node node_modules/typescript/bin/tsc --noEmit
node node_modules/vite/bin/vite.js build
node --test --test-concurrency=1 tests/feature-ai-matches.test.mjs tests/feature-ai-withdrawal-review.test.mjs tests/feature-list-freshness.test.mjs tests/feature-examples.test.mjs tests/aiWindowReview.test.mjs
node tests/aggregation-qa220.browser.mjs after --ephemeral
node tests/ai-candidate-r143.browser.mjs after --ephemeral --suite=pending
~~~

## 邊界

只適用可辨識且兩份腳本一致、無歷史回補的 ROLLING 金額聚合。手工腳本及註解逐字保留，Python CONFIG_HEADER 可能有舊 feature_code。此路徑的 preview、preparePublication 不啟動 Python，重回補重編也核對視窗與指標後走相同判斷。Groovy 生成器只把名稱與編碼放在註解。不得將原 Python 直接作為新識別的獨立回補程式。無法證明任意自訂腳本語義。沒有既有版本遷移、真實 MySQL、Flink、Doris、外部呼叫或正式業務驗證。
