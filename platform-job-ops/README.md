# Job operations: Wave 3 Track A2

This module owns cached operations reads, active probes, multi-mode Flink submission, submission attempts, and durable attempt identities. It uses the installed `platform-common`, `platform-cluster`, and `platform-datasource` contracts and the existing V3 schema.

## HTTP behavior

- `GET /api/v1/ops/components` and `GET /api/v1/ops/components/{instanceCode}/health` resolve `X-BDP-Environment` / `?environment=` and read cached cluster health only. Both controller and service transactions are read-only. They never contact a remote cluster or save health. Multiple clusters of the same open string type (including `STARROCKS`) remain separate results.
- Only when the selected environment has no cluster rows, legacy component caches are available in the default migration environment. The legacy table is never written.
- `POST /api/v1/ops/components/probe` and `POST /api/v1/ops/components/{instanceCode}/probe` require the environment header, check maintenance, and use `ClusterService.probeHealthOnly` so collision fencing and configuration-version rules stay centralized.
- Background probes are disabled by default. Enable `bdp.ops.background-probe.enabled=true`, optionally set `bdp.ops.background-probe.delay-ms`, and maintenance still suppresses them.
- Job GETs are scoped cached reads. Launch, sync and cancel require the environment header and maintenance readiness. Cluster IDs and datasource IDs must be in the selected environment.

## Submission and reconciliation

The job row lock serializes attempts. `AttemptPersistenceService.createSubmittingAttemptInNewTx` commits the job, `SUBMITTING` attempt, correlation/idempotency identifiers, Kafka end-offset snapshot and token hash before Flink is called. All seven unresolved states block another launch with `409 JOB_ACTIVE_ATTEMPT_EXISTS`. A submission response establishes `SUBMITTING`; status sync must observe a real remote job before `RUNNING`. Session requests use the attempt correlation ID as the remote JobID, allowing status reconciliation after an ambiguous response without resubmission.

A failure definitively preceding execution becomes `FAILED`. Ambiguous submission errors become `UNKNOWN`; tokens remain valid for reconciliation. Cancellation first commits `CANCEL_REQUESTED`. Only a confirmed remote `CANCELED` state or the CLI's successful `Cancelled job <id>` confirmation ends the attempt. Terminal transitions revoke credentials atomically; local attempt-token files retire after commit. The catch-up/checkpoint fields are preserved for Wave 4, and `ONLINE` requires both catch-up and a post-catch-up checkpoint.

Application status sync and cancel resolve the YARN tracking URL via `yarn application -status` or use the Kubernetes REST Service DNS name. Set a trusted `restUrl` explicitly for authenticated YARN proxies. For an ambiguous launch use **Reconcile** or POST `/api/v1/jobs/{id}/reconcile` with the current environment header and a JSON object containing `attemptId` and `externalAppId`. The server verifies the active attempt, application binding and remote JobID. A mismatch leaves the launch blocked. Never repeat an ambiguous submission.

## Deployment settings

Set `bdp.platform.public-url` (HTTPS outside dev mode), `bdp.runtime.jar-path`, and optionally `bdp.flink.checkpoint-dir`. No machine-specific checkpoint directory is assumed. Request job config accepts only the callback URL and numeric cutover/poll/checkpoint settings; credentials and arbitrary runtime argument overrides are rejected before persistence.

**Session REST** requires the protected persistent volume described in [deployment settings](../deploy/DEPENDENCY_MATRIX.md). Configure both `bdp.flink.shared-dir` on the server and `bdp.flink.runtime-dir` on JM and TM. The local temporary directory is only used for transient leases. GSSAPI on any submission mode needs the same volume. REST requests use the selected cluster's Basic Auth and PEM trust configuration. JAR upload is mandatory.

**YARN Application (experimental):** cluster connection config supplies `flinkHome`, cluster-accessible `jarUri`, `yarnQueue`, optionally `hadoopConfDir`, and `providedConnectorsVerified=true` after verifying the runtime's provided connectors in the cluster lib path. A private temporary `config.yaml` adds `containerized.master.env.BDP_ATTEMPT_TOKEN` and `containerized.taskmanager.env.BDP_ATTEMPT_TOKEN`; `FLINK_CONF_DIR` selects it. The private config is deleted after the CLI returns. Neither token nor passwords enter CLI arguments.

**Kubernetes Application (experimental):** additionally set `k8sContainerImage`, `k8sClusterId`, `k8sNamespace`, and `k8sServiceAccount`. Each attempt gets a unique cluster ID and Secret. The operator host needs `kubectl` with permission to create and delete Secrets in that namespace. Secret content goes through stdin; the Flink command contains only `kubernetes.env.secretKeyRef`. The image option is `kubernetes.container.image.ref`. Revocation schedules deletion in the original namespace. The server retries incomplete deletes on restart and every minute after the maintenance gate opens. Target YARN/Kubernetes execution remains an external deployment acceptance gate.

Flink references: [2.3 Kubernetes deployment](https://nightlies.apache.org/flink/flink-docs-release-2.3/docs/deployment/resource-providers/native_kubernetes/) and [configuration](https://nightlies.apache.org/flink/flink-docs-release-2.3/docs/deployment/config/).

## Wave 4 handoff

`ServiceIdentityService.authenticateAttemptToken(String)` accepts the raw token or `Bearer <token>` and returns `AuthenticatedAttemptIdentity(environmentId, jobId, attemptId, tokenId)`. Missing, malformed, revoked, expired, stale or fenced identities fail with `401 ATTEMPT_TOKEN_UNAUTHORIZED`. The plaintext is returned only by `issueAttemptToken` in the in-memory `IssuedAttemptToken.token()` accessor; the database holds the SHA-256 digest and public token ID.

The internal HTTP endpoint should authenticate the identity and compare its `attemptId` to the path before calling `ComputeJobService.buildBootstrapSpec(Long)`. This DTO deliberately contains decrypted Kafka properties and must never be returned by a public management endpoint. It includes topic/datasource bindings, the persisted end-offset snapshot, skew/lookback-adjusted replay timestamp, retention warning, metadata grace and poll interval. Source/sink activity, verification and environment ownership are checked again when building it. HTTP authentication/RBAC and ACK aggregation remain in their owning Wave 4 modules.

## Verification

The module tests load the unmodified V1/V2/V3 SQL files from `../platform-server/src/main/resources/db/migration`, use H2 `MODE=MySQL;DATABASE_TO_LOWER=TRUE`, and boot Hibernate with `ddl-auto=validate`. They cover cached GET zero writes, open plugin types, transaction visibility from a second connection, concurrent attempts, ambiguous submissions, cancellation/revocation, bootstrap validation, real local HTTP JAR upload/Basic Auth, authenticated providers and secret-free application commands.

```powershell
$env:JAVA_HOME = "<TOOL_ROOT>\jdk\jdk-17.0.10"
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
mvn.cmd -f "platform-job-ops\pom.xml" test
```
