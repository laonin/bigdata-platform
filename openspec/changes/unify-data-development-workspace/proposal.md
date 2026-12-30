# Proposal

## Why

已登記的 Doris 離線資產無法在任務選取，SQL 寫入目標要重複輸入，開發與集成操作分散。

## What Changes

分離來源開發及執行條件，從 SQL 建議穩定任務身份，整合批次、實時集成和運維。持續採用四語、環境權限及逐輪版本部署。

## Capabilities

### New Capabilities
- `data-development` 管理授權開發來源、任務識別及開發工作區。

### Modified Capabilities

## Impact

調度模組、平台服務、資料資產讀取及前端入口。沿用 V6、既有 Worker 和 RBAC。保留既有網址及 API 授權邊界。

追加範圍包括欄位導正、逐實例健康、資料庫上下文、血緣語義及有資料時的跨裝置可用性。

延續複驗。支援過期草稿安全另存、授權來源直達開發及大清單操作，按實測證據追蹤未達項目。
