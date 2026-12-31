# R200 即時作業在取位移後的結果庫核對

上游 R198 97d6cb8。對照主審 R196/Stream/issues.md 和 live2.log 第 102–112 行，獨立實體舊版本曾收到上傳成功、啟動請求 400，初始化時才拒絕停用的結果庫。未觀察到額外遠端作業或新寫入。本輪使用全新 H2、實際交易與合成目錄、快照和提交器，沒有連接外部作業。

## 先重現再修復

第一版測試夾具沒有提供必要的 HBase 連線欄，三項先被設定校驗攔下，不能作為產品失敗證據。補齊本機合成欄位後，4 項有 3 項本應拒絕卻未拋錯。預先停用是通過的對照。原先 validateBindings 只回傳來源，兩處重查都遺漏輸出。

現在啟動時保留當次完整解析結果，採經核對的 ID 寫入作業。取位移後重查，另於嘗試與身分的短交易完成後、遠端提交前再查一次。只在記憶體比對解析值，不傳回或記錄設定。啟動時仍走既有驗證。沒有新增網路長鎖、自動重試或改動既有作業。

| 合成操作 | 修正後實測 |
|---|---|
| #72 初始停用 | 409，未呼叫取位移，沒有嘗試、身分或提交 |
| #71 正常、#72 在 capture 內由 v1 啟用變 v2 停用 | 一次快照，409 DATASOURCE_VERIFICATION_REQUIRED，0 嘗試、0 身分、0 提交 |
| 輸出仍啟用，但版本、配置版本、ID 或叢集不同 | 每項 409 ATTEMPT_SINK_MISMATCH，零提交 |
| 解析到其他環境，或原環境停用 | 保留既有 400，零提交 |
| 來源同 ID 與版本但結構變更、Flink 配置版號更動 | 各自 409，零提交 |
| 嘗試交易後輸出改版 | 一筆 FAILED、無活動臨時身分、零提交。明確重新啟動使用穩定新版，總共一次提交且提交時交易已完成。之後停用，bootstrap 再次拒絕 |
| 繁簡英日 375 觸控與 1366 鍵盤 | 拒絕五種合成請求，焦點回到具體原因，保留原表單、按鈕停用、無原始伺服器訊息。40 次攔截，0 轉發。回環埠 53256 已關閉 |

[手機結果庫改版](375-ATTEMPT_SINK_MISMATCH.png) · [手機未驗證](375-DATASOURCE_VERIFICATION_REQUIRED.png) · [桌面結果庫改版](1366-ATTEMPT_SINK_MISMATCH.png)

## 分界與後續

- 前端最後一次核對和後端初讀間，既有請求只傳 ID，沒有預期設計修訂或欄型。若 v2 在初讀前已生效且之後不變，不能推斷人員看過 v2。建議另增有版本的預期綁定契約並兼顧舊客戶端。
- 最後一讀和遠端真正執行並非分散式原子交易。之後的變更仍靠 bootstrap 既有防線，不能承諾完全消除該時段的競態。未在此輪啟動真 Kafka、Flink、HBase 或 WSL，實體重驗由主審執行。

## 重跑

JDK 17、H2、離線 Maven，作業模組六套測試 71/71。前端建置通過，既有 Vite 大型分包提示。本機需 Edge、可解析的 Playwright 和離線依賴。

```powershell
mvn.cmd -o -pl platform-job-ops -am '-DforkCount=1' '-Dsurefire.failIfNoSpecifiedTests=false' '-Dtest=JobOpsIntegrationTest,ComputeJobCreateOnlyTest,AttemptTransitionsTest,KafkaLaunchSnapshotServiceTest,FlinkSubmittersTest,AuthenticatedProvidersTest' test
openspec validate unify-data-development-workspace --strict --no-interactive
Set-Location platform-ui
npm.cmd run build
node tests/job-replay-r151.browser.mjs
```
