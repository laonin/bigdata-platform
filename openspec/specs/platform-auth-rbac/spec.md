# platform-auth-rbac Specification

## Purpose

定義平台基礎會話安全（Spring Security SPA Session 與 CSRF 刷新）、純唯讀健康查詢、自訂腳本管理員門檻、Attempt 維度 ACK 聚合與脫敏審計日誌。

## Requirements

### Requirement: Spring Security 6.3 SPA Session 與 CSRF 刷新
系統 SHALL 預設啟用認證（`bdp.security.enabled=true`，僅顯式測試 profile 關閉），提供 `/api/v1/auth/login`、`logout`、`me` 端點，採用 `HttpOnly`、`SameSite=Lax`（HTTPS 部署強制 `Secure`）Session Cookie，並依 Spring Security 6.3 SPA 官方規範配置 `CookieCsrfTokenRepository.withHttpOnlyFalse()`、`SpaCsrfTokenRequestHandler` 與 `CsrfCookieFilter`。登入成功與登出後前端與後端 MUST 刷新 CSRF token；停用帳號或變更角色即時撤銷既有 session；`/login` 與 `/admin` 納入 SPA fallback。

#### Scenario: 登入登出刷新 CSRF 且帳號停用即時撤銷 Session
- **WHEN** 使用者登入後執行變更請求、登出再重新登入，隨後管理員停用該帳號
- **THEN** 每次會話切換皆簽發新 `XSRF-TOKEN` 且 `client.ts` 正確合併夾帶 headers；停用後原 session 立即回傳 HTTP 401

### Requirement: 純唯讀 GET、逐操作 RBAC 與自訂腳本 ADMIN 門檻
系統 SHALL 將 `GET /api/v1/ops/components` 與 `GET .../health` 改為純唯讀快取查詢（主動巡檢拆為 `POST .../probe` 限 `OPERATOR`/`ADMIN`＋背景排程），並依「角色 × API 操作 × 資源範圍」控管：`VIEWER` 僅能讀取快取／業務資料及執行唯讀 `POST .../sql`／`POST .../query-value`；`OPERATOR` 管理所選環境數據源、受限作業提交、Explorer 生產，且**僅能執行編譯器模板雜湊（`template_digest`）匹配之 Python 回補腳本**；手改自訂 Python 腳本（`ADMIN_CUSTOM`）、任意 `jarUri`/image、環境／集群寫入及用戶／審計讀寫皆限 `ADMIN`（非匹配回 HTTP 403 `CUSTOM_SCRIPT_REQUIRES_ADMIN`）。AI 舊資料依認領或管理員封存遷移。

#### Scenario: VIEWER 讀取運維不寫 DB 且 OPERATOR 手改 Python 遭 403 拒絕
- **WHEN** `VIEWER` 呼叫 `GET /api/v1/ops/components`，或 `OPERATOR` 修改草稿中之 Python 腳本後嘗試儲存確認
- **THEN** `VIEWER` 取得快取健康狀態且資料庫無巡檢寫入；`OPERATOR` 手改 Python 因 `template_digest` 不符回傳 HTTP 403 `CUSTOM_SCRIPT_REQUIRES_ADMIN`

### Requirement: 無碰撞歷史遷移之 Attempt 維度 ACK 持久化與單一交易聚合
系統 SHALL 於 `V3` 先為歷史相異遠端 `job_id` 建立 `1:1` 對應之 `LEGACY_MIGRATED` attempt 記錄並回填 `bdp_feature_load_ack.attempt_id`（禁止統一填常數 `0` 導致多次歷史部署唯一鍵碰撞），再將唯一鍵改為 `(feature_id, feature_version, attempt_id, subtask_index)`。執行期 ACK 驗證、寫入與按 `attempt_id` 聚合更新特徵狀態 MUST 在同一筆 `SELECT ... FOR UPDATE` 交易內完成，於 `SUCCESS` 與 `FAILED` 兩分支一致核對活躍 `attempt_id`、`featureVersion == feature.version` 且 `0 <= subtaskIndex < attempt.parallelism`。

#### Scenario: 舊 Attempt 或舊版本失敗 ACK 不影響當前活躍 Attempt 聚合
- **WHEN** 作業已重部署為新 `attempt_id` 或特徵升至 `version=2`，延遲送達舊 `attempt_id` 或 `version=1` 之 `FAILED` ACK
- **THEN** 系統拒絕該過期 ACK，且聚合查詢僅統計當前活躍 `attempt_id` 與 `version=2` 之紀錄

### Requirement: 脫敏審計日誌與安全初始管理員建立
系統 SHALL 將管理與資源變更操作（含請求 ID、環境、動作、資源識別、結果與變更欄位名）寫入 `bdp_audit_log`，嚴禁記錄原始密鑰、`attemptToken` 或完整提交參數。初始無用戶時依 `BDP_ADMIN_USERNAME`/`BDP_ADMIN_PASSWORD` 建立管理員；`bdp.security.dev-mode=false` 未提供 `BDP_ADMIN_PASSWORD` 時 MUST 拒絕啟動且不得將密碼印入日誌。

#### Scenario: 審計紀錄與作業配置全程無憑證明文
- **WHEN** 管理員更新集群密鑰或操作員提交作業後檢查 `bdp_audit_log` 與 `bdp_compute_job.job_config_json`
- **THEN** 紀錄僅含脫敏欄位名稱與識別碼，無任何密碼或 `attemptToken`
