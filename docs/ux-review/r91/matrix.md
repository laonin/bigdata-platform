# R91　每位用戶的三個 UTC 日

基線 64e8e59。實時特徵 → AI 對話 → 選擇合成 Kafka、HBase → 送出「我需要统计最近3天用户出金的最大折U金额」→ 返回對話 → 補充「截至當下，包含今天」。

## 已重現和驗收

| 案例 | 前測 | 後測 |
|---|---|---|
| 繁中 375×812 觸控 | [含今日至今](images/before-zh-TW-scope.png) | [最近合格出金日](images/after-zh-TW-scope.png) · [不可按查詢時間截止](images/after-zh-TW-blocked.png) |
| 英文 1366×768 | [through now](images/before-en-scope.png) | [每位用戶分別定窗](images/after-en-scope.png) · [截止限制](images/after-en-blocked.png) |
| 簡中 375×812、日文 320×568 觸控 | [簡中](images/before-zh-CN-scope.png) · [日文](images/before-ja-scope.png) | [簡中](images/after-zh-CN-scope.png) · [日文](images/after-ja-scope.png) |
| 模型忽略「截至當下」 | Mock provider 原先把補充改為一般 3 日，wallClockRequestCannotBeRewrittenByTheProviderAsEventDays 實際紅測得到 READY_FOR_DRAFT | 同測改回 NEEDS_CLARIFICATION，無新稿、舊稿 GET 404。一般原句仍一次 READY_FOR_DRAFT，明示無狀態過濾 |

## 可執行反例

FxParityTest.withdrawalDaysEndAtEachKeysLatestEligibleEvent 固定查詢時間 1700000000000 ms，以 D 表示該 UTC 日零點。生成的 Groovy 做篩選、逐筆換匯和最終取值，使用 Flink 的 MaxPlugin 及 TimeBucketWindowView。測試依 DynamicFeatureComputeFunction.updateBuckets 的上界規則逐鍵記錄已見合格事件最大時間。獨立重算由 FeatureInspectionService 生成 SQL。Python 只乾跑產生基線 SQL，兩段 SQL 都實際在隔離 H2 MySQL 模式執行。

| 合成鍵 | 輸入 | Flink 日桶 | 獨立重算 | Python 指定截止預覽 |
|---|---|---:|---:|---:|
| active | D−3 的 777、D−2 的 20×2、D 前 1 ms 的 30、D 的 1000，均為正額出金 | 1000 | 1000 | 1000 |
| idle | 同前三筆，D 的 1000 為入金，另有 0 元出金 | 777 | 777 | 40 |
| edge | D 的 1，遲到的 D−2 零點 7、再早 1 ms 的 999 | 7 | 7 | 7 |

邊界包含起始零點。999 距最後一筆未滿 72 小時仍被排除。idle 的最後合格事件在 D−1，故包含 D−3。此例用真實可編譯的入金、零額排除測試定窗，沒有合成成功碼。只驗附加事件，未執行整個 Flink 作業、事件撤回、狀態清理或 Doris 實庫。指定截止預覽與閒置鍵的差異保留，未改引擎定義，未承諾歷史補齊或查證市價。

## 結果

UI 全部以 127.0.0.1:18182 獨占啟停，對話 POST 經 MockMvc、程序內 H2，前後回環橋接分別為 58419、55870。Vite、TypeScript、前端 12 項通過。Maven 59 項通過（規則 39、換匯及時間反例 2、對話含四語瀏覽器 18）。R82 四語中止、逾時、歷史與核對重送重跑通過。R72/R76 初次回歸橋接 57663 在英文 375×470 加安全區時發現操作區超出 6 px。調整後以 55781 重跑 R72、R76、R85、R91。短屏英文及日文最少留出 13 px。R72 驗來源清單錯誤重試、空清單、改天數、失敗保稿、換來源。R76 驗四語 320×568、375×812、375×470、1366×768 鍵盤及模擬安全區。R85 驗成功條件未套用、無有效稿及新稿同意清空。觸控為 Playwright 合成 tap，未以實機或真實模型驗收。


## 隔離複跑

由本輪工作樹根執行。需要本機 JDK 17、Maven 離線快取、Python 3、Node 及已裝好的 UI 相依套件，Chrome 和 NODE_PATH 可解析的 Playwright。前測使用上一輪產品碼加本輪測試腳本和測試橋接，將 r91-after 改為 r91-before，限定 AiFeatureDialogueTest#withdrawalBrowser。前後執行各自建置並重新啟停靜態站。

```powershell
Set-Location platform-ui
node --input-type=module -e "import {build} from 'vite'; await build({envFile:false,build:{outDir:'dist-r91'}})"
node node_modules/typescript/bin/tsc --noEmit
node --test tests/feature*.test.mjs
Set-Location ..
mvn -o -pl platform-server -am "-Dtest=AiFeatureDialogueTest,UsdWithdrawalRuleTest,FxParityTest#withdrawalDaysEndAtEachKeysLatestEligibleEvent+maximumUsesConvertedAmountPerEventBeforeAggregation" "-Dr72.browser=r91-after" "-Dsurefire.failIfNoSpecifiedTests=false" "-Dfile.encoding=UTF-8" test
```

另可單獨複跑時間反例和跨輪回歸。

```powershell
mvn -o -pl platform-feature-center -am "-Dtest=FxParityTest#withdrawalDaysEndAtEachKeysLatestEligibleEvent" "-Dsurefire.failIfNoSpecifiedTests=false" test
mvn -o -pl platform-server -am "-Dtest=AiFeatureDialogueTest#withdrawalBrowser" "-Dr72.browser=r91-regression" "-Dsurefire.failIfNoSpecifiedTests=false" test
Set-Location platform-ui
$env:AI_TEST_BUILD='r91'
node tests/ai-recovery-r82.browser.mjs r91-regression
```
