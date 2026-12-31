# R125 · Carbon 08　「只看成功」未套用時阻止產稿

基準 `6407ce4eeff029a06f1e64ef726e4768810d9f38`。核對 scope123.html 第 08 項及 carbon-30.md。原規則已能處理直接追加，這輪重現的是**先插入一次知識問答，再追加狀態**的漏攔。

## 實際操作

在實時特徵的 AI 對話選合成 Kafka 和 HBase，送出「我需要统计最近3天用户出金的最大折U金额」。首稿視窗為 259200 秒。返回後依序送出「目前有哪些已上線特徵？」、各語的「只看成功」、`order_state=1`。測試來源有 `order_state INT` 和 `is_success BOOLEAN`，都沒有已核實的狀態值合約。

| Chrome 操作 | 前測第 4 輪 | 後測第 4 輪 |
|---|---|---|
| 英文桌面 1366 × 768 | [漏篩稿](images/before-en-code.png) | [阻擋並說明](images/after-en-code.png) |
| 繁中觸控 375 × 812 | [漏篩稿](images/before-zh-TW-code.png) | [阻擋並說明](images/after-zh-TW-code.png) |
| 簡中觸控 375 × 812 | [漏篩稿](images/before-zh-CN-code.png) | [阻擋並說明](images/after-zh-CN-code.png) |
| 日文觸控 320 × 568 | [漏篩稿](images/before-ja-code.png) | [阻擋](images/after-ja-code.png) · [捲動到來源選擇](images/after-ja-action.png) |

- 前測 4/4 在[問答後遺失三日口徑](images/before-en-scope.png)，回傳 `STATUS_SCOPE_REQUIRED`。下一輪未繼續攔截，固定替身故意回傳空的額外條件，4/4 得到 `READY_FOR_DRAFT`。截圖中的 unfiltered 是合成稿名稱。
- 後測 4/4 [保留原始口徑](images/after-en-scope.png)。三日以每位用戶最新合格出金日為終點，正額逐筆折 USD 再取最大值。第 4 輪打開來源選擇確認同一來源並收起，第 5 輪再要求「改成7天」。第 3 至 5 輪共 12/12 次都是 `NEEDS_CLARIFICATION`、`USD_WITHDRAWAL_SUCCESS_PENDING:3`，皆無草稿、結構化意圖或編譯請求。未接受天數變更，也未將欄名、布林或數字代碼當作成功。
- 第 6 輪手動重送不含狀態限制的完整需求，4/4 取得[新草稿](images/after-zh-TW-recovery.png)，ID 不同，匯率同意未勾選。每組 1 次建對話、6 次送出，未呼叫模型替身。插入問答後不提供一鍵回填。
- 另用[缺少狀態欄的合成來源](images/no-column.png)重跑 R95 四語流程。相鄰原稿可[確認撤銷](images/undo-confirm.png)，[只回填文字](images/undo-restored.png)，回填期間新增 0 次 POST。另按送出才多 1 次 POST，取得新稿。切換來源後撤銷入口消失。

## 後端與限制

| 檢查 | 結果 |
|---|---|
| 舊稿與問答順序 | 問答在限制前後均不能解除限制。原稿 GET 回 404。 |
| 照字面輸入「最近3日最大折U」 | 缺分組和交易類型，不擅自補成每人出金。追加成功、`is_success=true` 或改天數仍不產稿。重新提供完整需求才重新校驗。 |
| 通用 AI 驗證 | 替身刻意省略條件，兩種中文成功要求及三種代碼比較皆阻擋。八種候選欄名的規則回歸通過。 |
| 綁定與匯率 | 規則測試換來源後只保留未解決的限制，不沿用原窗口。重送完整句仍需檢查目前來源和匯率映射，缺少 `currency → usd_rate` 時擋稿。 |

目前編譯器只能篩交易類型與正金額。**仍未支援成功交易的即時或離線計算**。若必須限定成功，須先由業務核實來源只含成功交易。接受所有狀態時才移除限制並重送完整需求。未替來源背書，未推斷未知代碼或涵蓋任意自然語句。未測實體手機、其他瀏覽器、真實模型或業務庫，未發布、排程或執行作業。

## 隔離複跑

使用 JDK 17、離線 Maven 快取、本機現有 UI 相依、Chrome 和 NODE_PATH 可解析的 Playwright。前測僅加本輪測試橋及腳本，在基準產品碼建置，測試參數用 `r125-before` 和 `AiFeatureDialogueTest#withdrawalBrowser`。後測如下。

```powershell
Set-Location platform-ui
node --input-type=module -e "import {build} from 'vite'; await build({envFile:false,build:{outDir:'dist-r125'}})"
node node_modules/typescript/bin/tsc --noEmit
node --test tests/feature*.test.mjs
Set-Location ..
mvn.cmd -o -pl platform-server -am "-Dtest=AiFeatureDialogueTest,UsdWithdrawalRuleTest,FxParityTest#withdrawalDaysEndAtEachKeysLatestEligibleEvent+maximumUsesConvertedAmountPerEventBeforeAggregation" "-Dr72.browser=r125-after" "-Dsurefire.failIfNoSpecifiedTests=false" "-Dfile.encoding=UTF-8" test
```

Vite、TypeScript 及前端 17/17 通過。Maven 80/80 通過，含規則 49、換匯與窗口 2、對話 29。靜態站和 MockMvc 橋接均由系統隨機分配 127.0.0.1 埠，後端使用隨機記憶體 H2。瀏覽器只放行本機資產，兩條對話 POST 路徑由橋接處理，其餘 API 使用合成回覆。

| 階段 | 橋接埠 | UI 埠 |
|---|---|---|
| 基準 | 65192 | 65195 |
| 首次後測 | 50084 | 50087 |
| 最終後測 | 65330 | 65335（R95）及 54937（R125） |

最終後測另驗證四語原因提示與來源按鈕。320 × 568 須捲動閱讀完整回覆。結束後核對上述 7 個回環埠，剩餘監聽 0。
