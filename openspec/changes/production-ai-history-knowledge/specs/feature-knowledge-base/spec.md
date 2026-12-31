# feature-knowledge-base Specification

## Purpose
定義持久化於 MySQL 之可查詢、可重建特徵知識庫同步機制、查詢介面及 AI 檢索既有特徵摘要能力。

## ADDED Requirements

### Requirement: 已確認特徵冪等同步與重建
系統 MUST 於 MySQL 建立 `bdp_feature_knowledge` 資料表，僅同步已確認入庫（`bdp_feature_meta`）的特徵（含既有線上特徵與後續確認／狀態更新之特徵），確保冪等更新且不被未確認草稿污染。

#### Scenario: 啟動同步、確認同步與重建零重複
- **WHEN** 服務啟動、特徵人工確認上線、Flink ACK 狀態更新或管理員呼叫重建介面 `POST /api/v1/knowledge/features/rebuild`
- **THEN** 系統 MUST 依 `feature_id` / `feature_code` 冪等寫入或更新編碼、名稱、來源、維度、指標、公式、視窗、過濾、儲存、狀態、版本與時間等實際欄位
- **AND** 未經確認之草稿 MUST NOT 出現在知識庫中，且知識庫記錄 MUST NOT 包含憑證、原始腳本或業務流水。

### Requirement: 知識庫檢索 API 與 AI 真實既有特徵問答
系統 MUST 提供 `/api/v1/knowledge/features` 關鍵字檢索與編碼詳情 API，並支援 AI 對話檢索真實既有特徵摘要。

#### Scenario: 知識索引失同步
- **WHEN** 查詢清單、按編碼取詳情、產生問答引用或提供精簡提示目錄
- **THEN** 系統 SHALL 僅採用同環境且主表 ID、編碼、版本、特徵狀態與回補狀態相符的知識。缺失與過期項不得冒充現行資料
- **AND** 讀取不修改索引，重建仍能更新舊版與移除孤立索引。既有歷史對話保留原記錄

#### Scenario: AI 依知識庫回答既有特徵清單與指定編碼口徑
- **WHEN** 用戶在 AI 對話中詢問「目前有哪些特徵」或依特定 `feature_code` 查詢計算口徑
- **THEN** 系統 MUST 查詢 `bdp_feature_knowledge` 真實記錄並回傳 `status = "KNOWLEDGE_ANSWER"`、`draft = null` 與對應 `referencedKnowledge` 清單
- **AND** 系統 MUST NOT 臆造不存在的特徵、不得將憑證／原始腳本／業務流水送往模型，亦不得誤生成新草稿。
