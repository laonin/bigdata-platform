# R85　補上「只看成功」後的出金折算

基線為 R82 9399906。依 Carbon 08 從「實時特徵 → AI 對話」進入，在模型未啟用的合成頁面選擇 Kafka 與 HBase，送出「我需要统计最近3天用户出金的最大折U金额」。核對風險後返回對話，補充「只看成功」。測試只在本機，瀏覽器送出的對話 POST 經回環橋接，由 MockMvc 使用隔離 H2 和實際規則編譯器處理。瀏覽器測例若意外呼叫模型會直接失敗。

## 驗收矩陣

| 驗收 | 實測 |
|---|---|
| 原流程 | [375 前測](images/before-zh-TW-ignored.png) 與 [1366 前測](images/before-en-ignored.png) 都只送第一輪。本機範例要求重填期間、分組、指標，清空輸入後原預覽重現。四語均重現 |
| 單輪與更正 | 原句第一輪 READY_FOR_DRAFT，259200 秒，風險提示含 USDT。鍵盤展開欄位檢查 usd_rate，再返回輸入。補充成功條件後，第二輪 NEEDS_CLARIFICATION 顯示原有 3 個 UTC 日、逐筆折 USD、正額出金、每用戶最大值。可直接開啟來源選擇 |
| 失效 | H2 查原稿回 404，會話 currentDraft 與 currentIntent 為空。輸入 status=1 仍無草稿，單改天數也不會讓成功條件消失並悄悄產稿。重新送出獨立完整原句會取得新稿，原同意未沿用，切至另一來源後不能確認 |
| 缺欄、欄名與未知代碼 | 單元測試涵蓋 status 和 order_status 欄存在但值義不明，不能推定 1、SUCCESS 等值。缺匯率另提示 currency → usd_rate 及缺率按 0 的低估風險。缺少同一來源的基礎條件時不套用原時間窗 |
| 四語後測 | [繁中 375×812](images/after-zh-TW-blocked.png) · [英文 1366×768](images/after-en-blocked.png) · [簡中 375×812](images/after-zh-CN-blocked.png) · [日文 320×568](images/after-ja-blocked.png) |

## 測試與複跑

前後分別啟停 127.0.0.1:18182。H2 為程序內資料庫。POST 橋接前測使用 127.0.0.1:54265，初次後測使用 65270，完整後測使用 56955，調整短屏捲動後再次隔離重啟使用 62041。初次後測四語通過，新增中文 API 斷言因 MockMvc 預設字串解碼失敗，已改用回應原始位元組解析 JSON。

最終結果為 TypeScript 無錯、Vite 建置完成、feature*.test.mjs 12 通過。Maven 48 通過，含 UsdWithdrawalRuleTest 30、R79 Doris 隔離 1、AiFeatureDialogueTest 17（含四語瀏覽器橋接），無跳過。R82 四語復原另以本輪 UI 回歸通過。最後短屏調整重跑建置、型別、12 個前端測試、四語 H2 瀏覽器橋接及答案上方 100 px 可見性斷言。320 日文首屏可見原條件與未套用原因，需在對話內捲動查看下方按鈕。

需要已備妥的本機相依套件、JDK 17、Chrome 及 NODE_PATH 可解析 Playwright。由工作樹根執行。前測只將本輪測試橋接和瀏覽器腳本帶到 R82，使用 r85-before 與單一 AiFeatureDialogueTest#withdrawalBrowser。

```powershell
Set-Location platform-ui
node --input-type=module -e "import {build} from 'vite'; await build({envFile:false,build:{outDir:'dist-r85'}})"
node node_modules/typescript/bin/tsc --noEmit
node --test tests/feature*.test.mjs
Set-Location ..
mvn -o -pl platform-server -am "-Dtest=AiFeatureDialogueTest,UsdWithdrawalRuleTest,FeatureIsolationIntegrationTest#metadataIsolatesIncompleteDorisWithoutChangingAuthoritativeReads" "-Dr72.browser=r85-after" "-Dsurefire.failIfNoSpecifiedTests=false" "-Dfile.encoding=UTF-8" test
```

## 邊界與設計結論

- 確定性編譯器目前僅能篩選業務類型及正額，沒有可驗證的成功碼契約及對等的即時、離線狀態過濾。此輪保留要求、指出未套用並阻擋錯稿。實際按成功值計算尚未支援，需另行定義可信映射及兩端執行語意。可改用經業務核對、已預先篩選的來源。
- 沿用已驗證條件作為畫面說明。待核對記號只存於對話驗證結果，不能供模型或編譯器還原舊稿。解除阻擋須重新完整描述需求。重新送出不含成功條件的原句會建立不篩選狀態的新稿。
- 無真實價格、實機鍵盤、正式帳號或外部連線。僅測 R76 風險揭露、鍵盤與勾選重置，以及 R79 資料探索回歸，未重跑全站。
