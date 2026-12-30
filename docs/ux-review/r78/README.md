# R78　Doris 設定缺漏與共享數據源清單

基線 `9f5a4bc`。同環境的 Kafka、Doris 結果庫、HBase 結果庫及 Doris 來源先以合成資料登記。只在 H2 移除 Doris 叢集的 `username`。原本清單逐筆呼叫 `validatedConnection`，其中一筆拋出 `PLUGIN_SCHEMA_VALIDATION_FAILED` 就中止整批。重試讀到相同設定仍會失敗。

## 介面與驗收條件

沿用[公共數據源規格](../../../openspec/changes/realtime-feature-platform/specs/platform-foundation-and-datasource/spec.md)的寫入拒絕條件。沒有資料庫遷移或新端點。僅公開 `GET /api/v1/datasources` 換用 `listCatalog`，保留權限註解、環境解析、類型過濾、排序與陣列格式。內部 `list`、單筆讀取、寫入與執行解析繼續走嚴格路徑。

- **WHEN** 同環境的 DORIS 或 DORIS_SINK 綁定支援該能力的 Doris 叢集，既有驗證回傳 400 Schema 錯誤，且依實際註冊 Schema 複核，唯一違規是必填 username 缺失、null 或空白。
- **THEN** 清單 SHALL 保留其他正常列。問題列只提供核對所需的資產、環境、叢集識別及版本，新增可選 `catalogIssue=DORIS_USERNAME_REQUIRED`。設定、密鑰、欄位、維度、儲存綁定皆空，不帶表名、例外內容或違規明細。只在回應投影為 `physicalVerified=false` 和 `PENDING_VERIFICATION`，原已停用者仍為 `DISABLED`。不更新資料庫，不新增預設帳號。正常列維持既有公開 DTO 與遮罩規則。
- **WHEN** 型別錯誤、多重違規、非法 JSON 或跨環境引用。
- **THEN** 清單 MUST 拒絕，不能把它們歸入此原因。其他 Schema 錯誤仍回 400，移除可能含任意鍵名的詳細資訊。清單不以例外訊息字串判斷。

[資產頁](evidence/datasources-375.png)可展開核對環境及 ID 並重讀，問題列沒有編輯、刪除或開發入口。[作業](evidence/jobs-375.png)和[手動特徵](evidence/features-375.png)顯示問題資產和叢集代碼、原因及處理方式，選項只保留可用輸出。與 R72 整合時保留既有整批失敗重試。此提交以 R74 為父版本，未合入 R72。

## 實測與重跑

在工作樹根目錄用 PowerShell 7 執行。需要本機 JDK 17.0.10、Maven 離線快取、Node 24、npm 離線快取、Chrome、Playwright 1.51.1。路徑列於 [h2.ps1](h2.ps1) 與 [ui.ps1](ui.ps1)。Maven 使用臨時離線設定，限制兩個處理器及每個 JVM 384 MiB 堆積。測試以隨機記憶體 H2、MockMvc、假探針和模擬連線執行。

```powershell
$q = 'docs/ux-review/r78'
pwsh -NoProfile -File "$q/h2.ps1" -Baseline  # 預期 1
pwsh -NoProfile -File "$q/h2.ps1" -Suite     # 預期 0
pwsh -NoProfile -File "$q/ui.ps1"            # 預期 0
```

- [紅綠紀錄](evidence/h2.txt)取自同一份[整合測試](../../../platform-datasource/src/test/java/com/bdp/datasource/DatasourceMultiEnvIntegrationTest.java)。基線模式用 Git archive 匯出至本輪 .local，僅換測試。首讀預期 200，實際 400。修復版整類 10/10 通過。專項核對四列、過濾、遮罩、拒絕與修復，另驗建檔失敗不落庫、更新失敗保留名稱和版本、執行解析仍拒絕。
- tsc、Vite production build 通過，1917 模組。[離線瀏覽器腳本](catalog.mjs)使用合成 GET，阻擋未知路由與寫入，並模擬未過濾的叢集清單仍回 400。無 HTTP 監聽。輸出在 .local。[9/9 結果](evidence/catalog.json)涵蓋繁中 1366×768、375×812 的資產、作業及手動特徵，另驗三語手機資產頁。手動特徵驗證先選 HBase、修復後保留、手動改選 Doris、再失效時清空、可再選 HBase。切換環境後不殘留舊列與操作權。
- 未對真實叢集、後端完整 RBAC 攔截鏈或部署環境驗收。權限證據限端點註解及合成前端能力。瀏覽器與 H2 分開測試。未改叢集管理 API 或修補資料，舊叢集設定仍需管理員依授權流程修正。未測 AI、離線排程、實際作業提交或外部連線。
