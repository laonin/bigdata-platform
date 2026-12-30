# 數據開發工作流程復盤

2026-12-30，對照產品官方文件與 BDP 實際操作。對照產品僅做文件研究。BDP 的主站及隔離環境實測分開記錄。每項設計都必須回答使用者正在編輯什麼、下一步會產生什麼、失敗後從哪裡接續。

## 先修三個操作斷點

|工作|實際斷點|設計與驗收判準|
|---|---|---|
|把事件送到下游|「實時集成」直接開計算作業，必須猜引擎與下一步|進入設計頁即看到來源、格式、欄位、目標和檢查。儲存後能重開，沒有新增運行實例。準備部署和查看運行分開，操作後可返回原設定|
|讓助手撰寫或修改 SQL|使用者要離開編輯器、重述上下文、複製回來，再自行找出改了哪裡|就地輸入需求，選擇是否附上腳本，候選與原文比對，可繼續修改、複製或套用。未套用前不動原文，套用後不自動寫庫或發佈|
|只執行一條寫入|「試跑」名稱容易被理解成不落庫，選中一行與整份腳本沒有區分|選區和整份草稿各有清楚入口，顯示實際 SQL、目標、寫入與重試範圍。取消時零實例。成功後定位本次實例、核對影響行數，保留未存稿|

## 同一件事，各平台怎麼做

|參考|值得借鑑的行為|BDP 取捨和否定案例|
|---|---|---|
|[DataWorks 集成](https://www.alibabacloud.com/help/en/dataworks/user-guide/data-integration-overview) 與 [實時同步運維](https://www.alibabacloud.com/help/en/dataworks/user-guide/manage-real-time-synchronization-nodes)|集成設計有來源與去向的語境，運維能按節點狀態、來源或目的地定位|用戶先選工作目標。從觀測入口不能變成建立新作業，失效資產不能按同名自動換綁|
|[AWS Glue Studio 視覺作業](https://docs.aws.amazon.com/glue/latest/dg/author-job-glue.html)|視覺設計與生成腳本有明確的修改邊界|先呈現能執行的來源、轉換與結果。任意腳本與表單不保證可逆，無法轉回時保留原稿並明示不可逆部分|
|[Airbyte 欄位配置](https://docs.airbyte.com/platform/using-airbyte/configuring-schema) 與 [同步方式](https://docs.airbyte.com/platform/using-airbyte/core-concepts/sync-modes)|明確選擇同步哪些欄位、如何處理增量和歷史|維度映射只代表特徵計算的分組鍵。當前不宣稱支援原表全量搬遷、主鍵去重或任意 CDC|
|[Flink CDC 結構變更](https://nightlies.apache.org/flink/flink-cdc-docs-stable/docs/core-concept/schema-evolution/) 與 [SeaTunnel 轉換](https://seatunnel.apache.org/docs/architecture/transform-plugin-system/)|欄位轉換與來源結構變更都有顯式處理策略|來源換版須重新檢查。後續用刪欄、改型別和同名表改綁驗證，避免舊設計靜默寫到新目標|
|[Databricks Genie Code](https://docs.databricks.com/aws/en/notebooks/code-assistant) 與 [SQL 編輯器](https://docs.databricks.com/aws/en/sql/user/sql-editor/run-queries)|編輯環境內提供生成建議、接受或拒絕，以及選取語句執行|在同一工作頁完成對話與比對。執行前凍結實際選取的內容，切換任務後不得把舊回覆套到新任務|
|[DBeaver 交易模式](https://dbeaver.com/docs/dbeaver/Auto-and-Manual-Commit-Modes/) 與 [CloudBeaver SQL 編輯器](https://dbeaver.com/docs/cloudbeaver/SQL-Editor/)|讓使用者理解執行及提交的差別|現有 Worker 成功後會提交。本版顯示寫入後果，單次執行不承諾回滾。資料瀏覽維持原有唯讀職責|
|[Redshift 查詢版本](https://docs.aws.amazon.com/redshift/latest/mgmt/query-editor-v2-query-versions.html)|腳本修改與版本追溯是獨立工作|把編輯中內容、已存草稿、單次執行快照、發佈版本及運行嘗試分開呈現。核對輸出時要能辨別實際使用的版本|

## 從設計走到運行

1. 使用者要建同步時，從數據開發進入實時集成。核對 Kafka 來源、格式、選取維度，以及 Doris 或 HBase 的特徵結果庫。現有引擎為事件到特徵結果。瀏覽器草稿只能在當地使用，後續需要伺服器持久化、分享、版本衝突與跨裝置續編。
2. 批量開發頁中，SQL 助手用本地 Ollama，僅在主動提交後生成候選。腳本原文預設不附帶。追問攜帶上一份候選，套用會使原血緣確認失效。真實主站的業務 SQL 不用作示範或外部模型測試。
3. 已保存並映射來源的任務，可以把未儲存的一句靜態 SQL 放入獨立執行快照。整份腳本試跑則按已保存版本。執行引擎與目標來源需要符合任務修訂，沒有權限或尚未映射時保留內容。新建未保存任務不能產生無歸屬的執行實例。
4. 對結果有疑義時，先按業務時間核對任務、實例、嘗試、輸出。資料庫拒絕、調度器未啟用、節點無心跳和操作未授權要保留各自原因。不要用一個綠色狀態代替端到端結果。

## 模型接入判斷

已檢查本機 codex exec 的標準輸入、輸出格式、短期工作階段與唯讀選項，以及 [agy 非互動介面](https://antigravity.google/docs/cli/headless/) 的單次請求與結構化輸出。本次 Codex 合成測試命令被自動審批拒絕，未取得遠端回覆。沒有把兩個代理的桌面登入共享給主站。

若引入 CLI，優先選擇操作者電腦上的可選連接程式，限制傳送範圍、模型、時間和輸出格式，預覽將傳送的內容，保留來源標記與取消能力，只有候選腳本可回填。服務端不得直接拼接終端指令或借用管理員個人登入。先以合成資料比對首輪可用率、錯表率、修訂保留率、延遲和失敗恢復，再決定是否啟用。模型切換不可靜默外送。

## 下一批驗收優先順序

- 優先核實匯率失聯與真缺值的區分、高精度折算、過期心跳和任務寫入範圍。資料正確性問題先於美化。
- 補齊實時同步伺服器草稿、設定版本差異、驗證後部署、消費進度、結構變動告警和故障續接。壓測資料與真實業務隔離。
- 建立選取結果與 SQL 的回看能力，區分排隊時間和引擎執行時間。用長語句、窄螢幕、軟鍵盤、連線中斷、權限變動和雙擊反覆驗收。
- 由 [獨立 QA 計畫](independent-qa64/test-plan.md) 追蹤覆蓋。每一項都應列出已驗、未驗和不能放行的原因，避免用分數或導航點擊率代替可用性。
