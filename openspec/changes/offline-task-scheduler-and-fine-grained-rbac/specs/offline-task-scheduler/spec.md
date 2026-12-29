## Purpose

讓資料工程師在授權環境中開發、驗證並發佈可追溯的多來源離線任務，讓維運人員透過表級血緣與執行記錄安全處理延遲、失敗及歷史補算。

## ADDED Requirements

### Requirement: 版本化工作台
系統 SHALL 提供目錄、多頁籤編輯、儲存、預覽、版本對比及還原草稿。

#### Scenario: 修改已發佈任務
- **WHEN** 發佈後改寫草稿並試跑
- **THEN** 既有實例與補算仍指向不可變快照，試跑不滿足正式依賴

### Requirement: 表級血緣
系統 SHALL 區分物理讀寫表、區域 CTE、暫存表與腳本內產消，支援 SQL 方言與 Python 提示。

#### Scenario: 動態或不完整腳本
- **WHEN** 分析無法確定來源
- **THEN** 回傳可信度與警告並要求人工確認，禁止靜默清除依賴

### Requirement: 依賴決策
系統 SHALL 預覽差異並保留人工鎖定和排除。

#### Scenario: 多個生產者
- **WHEN** 同環境同物理表有多個上游
- **THEN** 呈現候選並等待人工決策

### Requirement: 拓撲一致性
系統 SHALL 在保存及發佈拒絕同週期環路，允許歷史自依賴。

#### Scenario: 交錯發佈
- **WHEN** 兩筆變更合併將形成環
- **THEN** 至少拒絕一筆並返回 DAG_CYCLE_DETECTED、任務與閉環路徑

### Requirement: 定時物化
系統 SHALL 按時區、業務時間和優先級產生唯一週期，限制全局與任務並發。

#### Scenario: 主節點失聯
- **WHEN** 新節點接管後舊節點恢復
- **THEN** 拒絕過期寫入且不重複派發

### Requirement: 執行恢復
系統 SHALL 保存每次嘗試、限量分段日誌、心跳及失敗原因。

#### Scenario: 回報重播
- **WHEN** 舊嘗試或重複結果到達
- **THEN** 終態不變，手動終止與副作用不明的寫入不得自動重試

### Requirement: 批次回補
系統 SHALL 支援包含首尾日的區間、下游閉包、指定子集、暫停、恢復、取消與失敗重試。

#### Scenario: 菱形依賴
- **WHEN** 預覽後二次確認級聯
- **THEN** 共享下游每週期只執行一次且遵守批次並發上限

### Requirement: 隔離執行
系統 SHALL 只允許獨立 Worker 執行四種 SQL 與受控 Python，Shell 另需開關、明確授權及隔離。

#### Scenario: 無法驗證 MySQL
- **WHEN** 實體身份、獨立帳號或資料庫範圍未確認
- **THEN** 在執行前拒絕且不回傳連線機密

### Requirement: 運維中心
系統 SHALL 以四語雙主題提供概覽、可定位 DAG、實例、失敗及 Worker 詳情。

#### Scenario: 查看長日誌
- **WHEN** 操作員重新連線
- **THEN** 依序號增量讀取脫敏內容並可回溯版本及嘗試
