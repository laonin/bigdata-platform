# component-plugin-extensibility Specification

## Purpose

提供開放式大寫字串組件類型與插件註冊契約，使運維健康探針、連線表單 JSON Schema 校驗及各子系統 SPI 能力邊界可獨立擴充且不靜默回退。

## Requirements

### Requirement: 貫穿 Ops 呼叫鏈的開放式組件類型與向後相容
系統 SHALL 以開放式大寫字串 `typeCode`（內建 `KAFKA`/`HBASE`/`FLINK`/`DORIS`）貫穿運維契約：`ComponentOpsProvider` 將 `supportedType()` 改為 `default` 回傳 `null` 並以 `supportedTypeCode()` 為主鍵；`ComponentHealthReport` 與 `ComponentInstanceSpec` 內部改存 `String componentType` 並保留 `ComponentType` 多載相容；`ComponentOpsRegistry`、`ComponentOpsService` 與前端 `ClusterOpsPage`（改以 `clusterCode` 索引）全面支援非 Enum 組件。

#### Scenario: 非 Enum 組件插件走完健康檢查 JSON API 全鏈路
- **WHEN** 註冊 `STARROCKS` 插件與 `ComponentOpsProvider`，新增 `STARROCKS` 集群並呼叫 `/api/v1/ops/components`
- **THEN** API 正常回傳 `"componentType": "STARROCKS"` 之健康報告，且同環境多筆同類集群於前端不互相覆蓋

### Requirement: 未註冊子系統能力明確拒絕且不回退內建工廠
開放 `cluster_type` 僅開通集群註冊與已實作之運維探針；當未知或新增 `typeCode` 尚未註冊對應之 datasource、lookup、sink 或瀏覽 SPI 時，系統 MUST 明確回傳不支援錯誤，禁止靜默回退至內建 Kafka/HBase/Doris 工廠。

#### Scenario: 拒絕將僅註冊運維探針的新組件當作 Flink Sink 使用
- **WHEN** 使用者嘗試以僅註冊運維探針之 `STARROCKS` 集群建立未註冊 sink SPI 的實時特徵目標儲存
- **THEN** 系統回傳 HTTP 400 不支援錯誤，不回退使用 Doris 或 HBase 寫入器

### Requirement: 預留註冊包清單契約、後端 Schema 驗證並延後外部 JAR 載入
系統 SHALL 於 `platform-common` 定義 `BdpComponentPlugin`、`ComponentPluginDescriptor`（含連線與安全表單 JSON Schema）與 `ComponentPluginRegistry`（拒絕重複 `typeCode`），在儲存集群時由後端強制依該插件 JSON Schema 驗證設定，並定義 `META-INF/bdp-plugin.json`＋`ServiceLoader` 約定與 `GET /api/v1/cluster-plugins` API；動態外部 JAR 載入留待後續變更。

#### Scenario: 重複註冊相同 typeCode 或送入違反插件 Schema 之設定遭拒絕
- **WHEN** 嘗試重複註冊已存在之 `typeCode`，或提交缺少插件 JSON Schema 必填欄位之集群建立請求
- **THEN** 重複註冊立即拋出錯誤，而違規集群請求回傳 HTTP 400
