# data-explorer Specification

## Purpose

提供統一跨叢集數據瀏覽能力，涵蓋 Kafka 主題消息檢索、HBase 命名空間與分頁瀏覽、以及基於語法樹轉譯的唯讀 SQL 查詢引擎與四語響應式介面。

## Requirements

### Requirement: 叢集自動發現與安全連線快取
系統 SHALL 透過 `GET /api/v1/explorer/clusters` 回傳可用之 Kafka 與 HBase 叢集清單，來源包含 `application.yml` 預設叢集（`default`）以及 `bdp_datasource` 中狀態為 `ACTIVE` 之 `KAFKA`、`HBASE_SINK`、`HBASE_LOOKUP` 數據源（`ds-<id>`），並依端點去重。系統 MUST 僅在後端解析 `clusterId`，且對未知叢集回傳 HTTP 404 `CLUSTER_NOT_FOUND`。

#### Scenario: 列出預設叢集與去重結果
- **WHEN** 用戶端呼叫 `GET /api/v1/explorer/clusters` 且預設端點與既有 ACTIVE 數據源端點相同
- **THEN** 系統僅回傳一筆 `default` Kafka 與一筆 `default` HBase 叢集項目

### Requirement: Kafka UI 風格叢集、Topic 與消息瀏覽
系統 SHALL 提供 Kafka 叢集總覽、Topic 列表／詳情／配置（敏感值遮蔽為 `"******"`）、建立 Topic、無狀態有界消息瀏覽（支援 `LATEST`、`EARLIEST`、`OFFSET`、`TIMESTAMP`、分區過濾、關鍵字掃描上限 5000 筆與 4 秒超時、嚴格 UTF-8/JSON/TEXT/BINARY 解碼及 64 KB 截斷）、生產消息與消費組 Lag 查詢。系統 MUST NOT 記錄消息內容於日誌，且 MUST NOT 提供刪除 Topic、清空或重置 Offset 接口。

#### Scenario: 瀏覽 JSON 消息並進行關鍵字過濾
- **WHEN** 用戶端對 `bdp_fin_ledger_rt` 以 `seek=LATEST` 讀取消息並對新建 `bdp_explorer_smoke` 發送 JSON 消息後以關鍵字查詢
- **THEN** 系統正確辨識 `JSON` 格式回傳最新消息且無需建立持久 consumer group

### Requirement: HBase 命名空間、表結構與分頁資料瀏覽
系統 SHALL 提供 HBase 命名空間查詢、表列表（預設跳過 `hbase:` 系統命名空間）、表結構／Column Family／Regions 詳情，以及基於 `limit+1` 之 `nextStartRow` 分頁資料瀏覽，並正確標示二進位內容與 64 KB 截斷。

#### Scenario: 瀏覽 HBase 表資料與結構
- **WHEN** 用戶端查詢 `dim_fx_rate` 資料列與表結構詳情
- **THEN** 系統回傳 `BTC`、`ETH`、`USDT` 等列資料與 `cf` 列族及 Region 邊界資訊

### Requirement: HBase 唯讀 SQL 查詢引擎
系統 SHALL 透過 JSqlParser 4.9 將唯讀 SQL 轉譯為 HBase `Admin`／`Get`／`MultiGet`／有界 `Scan` 與 Filter 執行計畫，支援 `SELECT`、`SELECT COUNT(*)`、`SHOW TABLES [IN ns]`、`DESCRIBE|DESC table`；對 `WHERE` 過濾欄位 MUST 自動擴展抓取欄位並在輸出時投影回原請求欄位；對寫入、DDL、`JOIN`、`GROUP BY`、`HAVING`、`ORDER BY`、`DISTINCT`、子查詢、`UNION`、`IS NULL` 及多語句輸入 MUST 回傳 HTTP 400 `UNSUPPORTED_SQL`。系統 MUST 明確標示比較採用 UTF-8 字典序且不使用 Apache Phoenix。

#### Scenario: 執行點查、欄位過濾投影擴展與拒絕 DELETE
- **WHEN** 用戶端執行 `SELECT rowkey FROM dim_fx_rate WHERE cf.usd_rate = '100000.00'`、`SELECT COUNT(*) FROM dim_fx_rate` 以及 `DELETE FROM dim_fx_rate WHERE rowkey = 'USD'`
- **THEN** 點查與欄位過濾正確回傳 `BTC` 並僅輸出 `rowkey` 欄；`DELETE` 被拒絕並回傳 HTTP 400 `UNSUPPORTED_SQL`，且表資料筆數維持不變

### Requirement: 統一數據瀏覽前端與四語／雙主題／行動版支援
系統 SHALL 提供 `/explorer` 頁面並整合至側欄、指令面板（`Ctrl+K`）、概覽拓撲節點與行動版 5 項底部導航列，完整支援日間／夜間主題及 `zh-TW`、`zh-CN`、`ja`、`en` 四語介面。

#### Scenario: 桌機與手機端操作數據瀏覽器無溢出且無 console error
- **WHEN** 使用者於 1440×900 日／夜間模式及 390×844 手機視窗操作 Kafka、HBase 表瀏覽與 HBase SQL 分頁
- **THEN** 所有功能正常運作，手機版 5 項底部導航無水平溢出或裁切，且瀏覽器主控台無錯誤
