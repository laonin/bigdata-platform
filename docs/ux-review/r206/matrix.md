# R206　作業建立時核對已選資產的版本

基準 R204 `ab72947e5ac0f852f271947ab3823f8ce2e74e03`。依據 R203/Stream/issues.md 的設計確認與第一次服務查詢間隙，使用隔離的 Spring MVC、H2、真實交易與合成目錄、位移和提交替身。未啟動外部作業。

## 復現

`JobOpsIntegrationTest.reviewedSourcesAndOutputsMustMatchTheFirstRead` 先在原始服務上送出最後一輪核對值。輸入 ID 不變，畫面版本為 1，伺服器首次解析已是版本 2 且 region 為 LONG。原服務忽略版本，未拋預期衝突，1 項測試失敗。R200 僅能防止首次讀取之後的變化。

## 契約

新建 `createOnly:true` 必帶 `expectedSourceVersions` 與 `expectedSinkVersions`，各自為十進位 ID 字串對應正整數版本的物件。無輸出時傳空物件。僅傳版本，不傳連線、結構或密鑰。按環境驗證來源與結果庫後，在取位移前比對。後續的快照後、提交前和啟動檢查維持不變。

| 試驗 | 實測 |
| --- | --- |
| 同 ID 輸入升版，或僅輸出升版 | 409 JOB_BINDING_CHANGED。沒有擷取位移、作業、嘗試、身分或提交 |
| 遺漏一端、版本集合與 ID 不對等、重複輸出、字串、布林、超界、非整數、零或負值 | 400 JOB_BINDING_REQUIRED，未提交 |
| HTTP 缺版本、過期、重新核對 | 400 → 409 → 200，最後只發出 1 次合成提交 |
| 兩來源兩輸出，版本對錯 ID | 拒絕。物件順序與選擇順序不同仍可逐 ID 核實 |
| 取位移中升版，再用舊版本重試 | 首次為 ATTEMPT_SINK_MISMATCH，第二次 JOB_BINDING_CHANGED，合計僅 1 次取位移，0 嘗試。更新版本後接受一次 |
| 同編碼重複新建、並行碰撞、已活動嘗試 | 仍由原有防重機制拒絕，不會沿用舊作業 |
| 舊式無 createOnly 或 false 且省略兩份版本 | 保留原有啟動、明確重啟及暖機確認。若帶任一集合必須完整核對兩端 |

第一次回歸發現舊式暖機客戶端序列化空欄後收到 400。已讓 DTO 省略未設定的兩個新增欄位，原暖機驗證不變。舊版 createOnly 畫面如仍只傳 ID 必須重新載入新版並核對，不會自動降級重發。

## 驗證

在已配置本機 Maven 快取與 JDK 17 的隔離環境執行。共 75 通過，無失敗、錯誤或跳過，其中 50 項 JobOpsIntegrationTest。前端證據見 [畫面與操作](ui.md)。

```text
mvn -o -pl platform-job-ops -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=JobOpsIntegrationTest,ComputeJobCreateOnlyTest,KafkaLaunchSnapshotServiceTest,AuthenticatedProvidersTest,FlinkSubmittersTest,AttemptTransitionsTest test
openspec validate unify-data-development-workspace --strict --no-interactive
```

## 限制

一般 DatasourceService.update 在寫入結構時遞增 version，所以本次未增加結構摘要。首次解析前如有繞過此服務、直接改庫而不改版本的操作，兩張版本表無法偵測。首次解析之後仍核對完整解析值。舊式無版本呼叫無從證明使用者看到哪一版，僅保留原有後續檢查。版本聲明不提供授權，不能代替來源、叢集、環境與角色檢查。最後核對後變更仍靠後續保護，已登記嘗試時保留失敗事實並回收本次身分。未在實體 Kafka、Flink 或 HBase 重跑。
