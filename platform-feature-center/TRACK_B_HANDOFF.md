# Wave 3 Track B integration notes

All implementation and tests are confined to `platform-feature-center`. The module no longer depends on `platform-job-ops`; job and attempt ownership checks use `JdbcTemplate`.

## Wave 4 hooks

- Implement `com.bdp.feature.service.FeatureActorContext` as a Spring bean. The conditional fallback is ADMIN only when `bdp.security.enabled=false`; when enabled without an adapter, it is VIEWER. Authenticated AI ownership uses `user:<currentUserId>`.
- `FeatureOnboardingService.buildMetadataSnapshotForJob(environmentId, jobId, attemptId)` returns active/ready-pending features and decrypted lookup/sink specs. It validates the job and active attempt. Only expose it behind the authenticated internal workload API; never return this DTO from public management endpoints.
- `FeatureOnboardingService.handleLoadAck(FeatureLoadAckRequestDto)` locks the feature and active attempt in one transaction. The attempt's parallelism is authoritative. The ACK message column contains checkpoint IDs, readiness, warming state, late-event counts and fixed error codes. Free-form runtime messages are discarded.
- `AiFeatureDialogueService.claimLegacySession(envId, sessionId, legacyOwnerKey, userId)` verifies legacy ownership and the authenticated user, and updates session/draft owner keys. `archiveUnclaimedLegacySessions(envId)` is ADMIN-only. Archived sessions remain readable but cannot accept new turns.
- Existing service overloads resolve `EnvironmentContextHolder` or the active default environment. Explicit environment overloads are also available. HTTP mutations require `X-BDP-Environment`; query-value remains a read operation.

## Backfill configuration

Production defaults to `bdp.backfill.mode=ISOLATED_WORKER`. Required properties are `bdp.backfill.worker.url` (HTTPS), `bdp.backfill.worker.shared-secret`, and either `bdp.backfill.worker.ca-cert-path` or `bdp.backfill.worker.ca-cert-pem`. Optional mutual TLS uses `bdp.backfill.worker.client-cert-path` plus `bdp.backfill.worker.client-key-path` (PKCS#8 PEM). `bdp.backfill.timeout-seconds` defaults to 35.

`LOCAL_DEV_SUBPROCESS` requires `bdp.security.dev-mode=true`. `bdp.python.executable` defaults to `python3`; `bdp.backfill.runner-path` defaults to `offline-backfill-runner/backfill_runner.py`. PATH executables are supported. Child processes receive only the documented nine-key environment whitelist; passwords never enter CLI arguments.

## F4 整合契約

- 手動與 AI 草稿都必須選定已驗證的 `HBASE_SINK` 或 `DORIS_SINK`。HBase Sink 必須提供 `connectionConfig.columnFamily`。原本使用普通 Doris 的草稿需要重新綁定。舊草稿若無模板雜湊，須重新編譯或經 ADMIN 審核。
- `dryRunBackfill=true` 只回傳預覽，成功時 `backfillStatus` 與 `lifecycleStage` 都是 `DRY_RUN_COMPLETED`，沒有正式 feature ID。草稿仍為 `DRAFT_REVIEW`。正式確認時傳入 `dryRunBackfill=false`。生成的 Python 在試跑時使用 `dry_run=true` 與 `backfill_status=DRY_RUN_COMPLETED`，避免舊版 Worker 將非 READY 的頂層 status 判為 HTTP 500。
- 離線來源優先採用 Kafka 的 `storageBinding.offlineDatasourceId`。編譯摘要保存同環境的離線 ID、資料庫、資料表、指標欄位和 FX 設定。資料源若與已審核定義不符，必須重編。對數不接受自訂 SQL。
- 在每個離線 Doris 資料庫建立 `bdp_etl_watermark`。每個 `source_table` 必須恰有一筆資料，`complete_through_ms BIGINT` 是所有分區都已提交的連續事件時間上界，含等號，單位為 Unix 毫秒。ETL 完成資料提交且確認沒有缺口後才能推進上界。回補帳號只需要讀取水位表。缺表、缺列、重複列或無效水位都會阻擋正式回補。
- 正式回補使用 `min(T_stop, complete_through_ms)`。所有基線列成功寫入後，Feature Center 才在摘要記錄 `verifiedCutoverTs`。建立切版 attempt 前，由整合層讀取 `FeatureOnboardingService.verifiedCutoverForJob(environmentId, jobId)`。回傳空值表示沒有待載入或線上的累計特徵。若各累計特徵切點不同，須協調至共同水位並重新回補。Job Ops 應用該切點計算 Kafka 起讀時間及啟動快照。既有 attempt 的切點不可事後修改。未定義切版切點的一般作業保留空值。
- Ollama 預設未啟用端點。開發環境可明確配置 `bdp.ai.ollama.base-url=http://localhost:11434` 及 `bdp.ai.ollama.allowed-hosts=localhost`。部署時依實際主機設定兩者。

## Validation

Run the module-only Maven test command with Java 17. Tests load the actual server V1/V2/V3 migration SQL into H2 MySQL mode with Hibernate `validate`, exercise real repository transactions and concurrent ACKs, and use an embedded Java HTTPS server plus local subprocess fixtures. Live external HBase/Doris/Flink deployment connectivity remains an environment-level integration check.
