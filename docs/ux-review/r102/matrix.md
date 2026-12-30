# R102　AI 草稿與可見特徵比對

父提交 `62e808ed3e886be85d40690f2bb91a02981252b3`。只處理 Carbon 09 的清單防重及現有版本核對。對照 OpenSpec 的 [AI 審稿](../../../openspec/changes/realtime-feature-platform/specs/ai-feature-onboarding/spec.md) 與 [環境隔離](../../../openspec/changes/configurable-multi-env-deployment/specs/environment-cluster-registry/spec.md)。

## 操作與原始問題

1. 即時特徵 → AI 對話，輸入「我需要统计最近3天用户出金的最大折U金额」，依提示選合成 Kafka，使用唯一可用結果庫，送出。
2. 同環境可見清單已有同代碼的停用特徵 v8，名稱、指標與窗口不同。舊頁未呈現衝突，仍可選試跑並送出。瀏覽器用替身回 409。另用 MockMvc + 隔離 H2 走實際確認邏輯，`FeatureOnboardingService.prepareDraft` 在試跑分流前回 `FEATURE_DUPLICATE_CODE`，原特徵仍僅一筆，v8 與腳本未變，原草稿可讀。未重現覆蓋。
3. 新頁在審稿摘要後顯示核對結果。點「檢視現有版本」或 Enter，對照清單版與本次草稿。Esc 或關閉回到審稿。必要時手動重新整理清單或返回對話調整需求，沒有自動改名、重送、登錄或套用。

## 驗收矩陣

| 情境 | 實測與判準 |
| --- | --- |
| 原句與同碼 | 四語頁面送同一句簡中需求，選好來源後一次對話回 READY_FOR_DRAFT。停用 v8 仍占用代碼。顯示衝突，勾選試跑仍不可送出，可從確認區返回核對。 |
| 唯讀檢視 | 375 觸控、1366 滑鼠、鍵盤 Enter、Tab、Esc。核對 SUM 與 MAX、版本、來源、維度、時間窗與匯率欄。關閉後焦點返回按鈕，已勾的匯率同意仍在。回對話修改輸入，再進入比對，前後空白與換行保留，過期稿不能確認。比對期間清單讀取數、AI POST 數不變，無確認請求。 |
| 同名異碼 | 以草稿傳回名稱配上另一代碼與不同計算。僅提示比對，試跑按鈕可用，不自動試跑。大小寫或全半形折疊、空白差異與同來源、表、聚合、維度及窗口設定的候選只提示，不以此判定同名或語義相同。近似分支及多筆排序在單元測試覆蓋。 |
| 資料不足 | 清單有外環境資料時不展示該筆，不能宣稱無重名。缺少環境、無效 ID、空白代碼、名稱缺漏另有單元測試。 |
| 載入與權限 | 375 繁中及 1366 英文延遲 GET 先顯示待核對。保留頁面權限但清單回 403 時不顯示舊資料。撤去 feature:view 後整頁由既有 403 攔截，沒有 GET 清單。四語另測 503 隱藏舊候選，重試回空陣列才顯示可見清單未見同名或同碼。 |
| 清單過時 | 可見清單為空時手動送出一次試跑，替身回 409。禁止沿用原清單重送，草稿保留。手動更新後看見同碼 v8，仍不可試跑。 |
| 補充與撤銷 | 同一份建置另啟靜態站跑 R95 原腳本。四語補充成功限制不猜值，取消保留未送輸入，確認只回填，再次送出才得不同草稿且同意重置。單句含成功限制不出稿，換來源撤銷失效。 |

## 前後畫面

| 語言與視窗 | 原審稿 | 新審稿 | 唯讀檢視 | 同名異碼 |
| --- | --- | --- | --- | --- |
| zh-TW 375×812 | [舊](images/before-zh-TW-review.png) | [新](images/after-zh-TW-review.png) | [現有與草稿](images/after-zh-TW-compare.png) | [核對](images/after-zh-TW-name.png) |
| en 1366×768 | [舊](images/before-en-review.png) | [新](images/after-en-review.png) | [現有與草稿](images/after-en-compare.png) | [核對](images/after-en-name.png) |
| zh-CN 375×812 | [舊](images/before-zh-CN-review.png) | [新](images/after-zh-CN-review.png) | [現有與草稿](images/after-zh-CN-compare.png) | [核對](images/after-zh-CN-name.png) |
| ja 320×568 | [舊](images/before-ja-review.png) | [新](images/after-ja-review.png) | [現有與草稿](images/after-ja-compare.png) | [核對](images/after-ja-name.png) |

[原可送出](images/before-zh-TW-preview.png) · [伺服器衝突](images/after-zh-TW-reported.png) · [未載入](images/after-zh-TW-loading.png) · [清單拒絕](images/after-zh-TW-denied.png) · [頁面拒絕](images/after-en-no-access.png) · [載入失敗](images/after-zh-TW-error.png) · [空清單](images/after-zh-TW-clear.png)

## 測試結果

- 修改前四語重現及 H2 驗證共 2 個 JUnit 測試通過。修改後 Vite 建置、TypeScript、前端 15 項與 OpenSpec strict 通過。Maven 離線指定測試 71 項全過，含 UsdWithdrawalRuleTest 48、FxParityTest 2、AiFeatureDialogueTest 21，無跳過。瀏覽器兩組各四種視窗語言組合，在 JUnit 內執行，不重複列計。
- [本輪腳本](../../../platform-ui/tests/ai-duplicates-r102.browser.mjs) 與 [R95 回歸](../../../platform-ui/tests/ai-undo-r95.browser.mjs) 都走相同的隔離橋接。回歸畫面可核對[補充受阻](images/after-zh-TW-status.png)、[確認覆蓋輸入](images/after-zh-TW-confirm.png)、[只回填](images/after-zh-TW-restored.png)及[單輪含成功限制](images/after-zh-TW-combined.png)。

## 隔離與限制

- 18182 在首次檢查時已有監聽，未連線或干預。所有測試均獨占 127.0.0.1 系統隨機埠。前測靜態站 50957、橋接 50810。改後靜態站 61634，R95 另啟 60979，共用本輪橋接 61629。首次前測 49518／49514 在冷啟動等候 4.5 秒逾時，僅把首稿等待上限放寬為 20 秒。首次後測 64702／64693 因移除頁面權限後仍找 AI 分頁而失敗，已分開測頁面與清單拒絕。
- 只有建立 AI 對話及送出輪次兩個 POST 經回環橋接進入 MockMvc 與記憶體 H2。清單、使用者授權、資料來源、確認回應等由瀏覽器替身提供，測試模型若於原句流程被呼叫即失敗。沒有 Vite 代理、外部模型、實際寫入業務庫、發布、作業啟動或排程。測試結束關閉靜態站與橋接。
- 既有 App 僅補傳清單所屬的目前環境 ID 和清單 GET 的 403 狀態。未改權限決策、其他模組 UI 或正式後端。比對取自當前可見清單快照，更新須手動重新整理，無法排除同步競態或不可見項目。後端仍是最終衝突判準。沒有用名字推論計算一致，名稱不等於唯一鍵。欄位無資料以「—」呈現，腳本編輯不改變原始草稿摘要。
- 沒有完整版本歷史、腳本等價性判斷、別名搜尋、知識失效驗證、發版或回退。未測真實環境的權限切換時序、有效作業下實際入庫、模型內容、真手機、跨瀏覽器或全專案回歸。375 和 320 是 Chrome 觸控模擬，1366 為桌機模擬。頁面不具清單權限時由既有路由保護，未繞過它。

## 隔離複跑

由本輪工作樹根執行。需要本機 JDK 17、Maven 離線快取、Python 3、Node 及已裝好的 UI 相依套件，Chrome 和 NODE_PATH 可解析的 Playwright。前測使用上一輪產品碼加本輪測試腳本和測試橋接，將 r102-after 改為 r102-before，限定 AiFeatureDialogueTest#withdrawalBrowser+sameCodeRejectsEvenDryRunWithoutChangingTheExistingFeature。前後執行各自建置並重新啟停靜態站。

```powershell
Set-Location platform-ui
node --input-type=module -e "import {build} from 'vite'; await build({envFile:false,build:{outDir:'dist-r102'}})"
node node_modules/typescript/bin/tsc --noEmit
node --test tests/feature*.test.mjs
Set-Location ..
mvn -o -pl platform-server -am "-Dtest=AiFeatureDialogueTest,UsdWithdrawalRuleTest,FxParityTest#withdrawalDaysEndAtEachKeysLatestEligibleEvent+maximumUsesConvertedAmountPerEventBeforeAggregation" "-Dr72.browser=r102-after" "-Dsurefire.failIfNoSpecifiedTests=false" "-Dfile.encoding=UTF-8" test
```

腳本由 Maven 測試傳入隨機埠與合成來源 ID，無須啟動其他服務。截圖預設在 `target/r102` 與 `target/r95`。本輪結束後檢查上述 9 個測試埠，127.0.0.1 監聽數為 0。
