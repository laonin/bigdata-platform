#!/usr/bin/env python3
"""DESTRUCTIVE Wave 5 acceptance. Only run on an isolated disposable WSL2 stack.

Requires --isolated-env and the process variable BDP_ALLOW_DESTRUCTIVE_E2E=YES_ISOLATED.
Default resource names also require --allow-default-names. Leaves the replay job and
demo data running for live_readonly_verify.py. Never runs Maven, UI builds or restarts.
"""
import argparse
import hashlib
import http.client
import json
import os
import re
import secrets
import shlex
import socket
import ssl
import statistics
import subprocess
import sys
import time
import zipfile
from contextlib import ExitStack
from datetime import datetime
from decimal import Decimal
from pathlib import Path
from urllib.parse import quote, urlsplit

if __package__:
    from .bdp_http_client import ROOT, BdpApiClient, add_client_options, client_password, identifier, settings, sql_rows
else:
    from bdp_http_client import ROOT, BdpApiClient, add_client_options, client_password, identifier, settings, sql_rows

JOB = "bdp_rt_feature_engine_prod"
MIGRATION_REPORT = ROOT / "target/wave5-evidence/mysql97-v3-migration-and-hibernate-report.json"
PINNED_PRE_V3_DUMP = ROOT / "backups/bigdata_platform_pre_v3_wave5.sql"
PINNED_PRE_V3_DUMP_SHA256 = "874889798667ba59cbd3ec892f738ba303289a81105349b5d8fdd3bd3538167b"
PACKAGED_SERVER_JAR = ROOT / "platform-server/target/platform-server-1.0.0-SNAPSHOT.jar"
ENV_B = "e2e-collision-env"
SINK, KAFKA, DORIS, LOOKUP = "hbase_rt_feature_store", "kafka_fin_ledger_rt", "doris_demo_fin_ledger", "dim_fx_rate"
FEATURES = (
    ("user_currency_usd_withdraw_sum", "SUM", "LIFETIME", ["user_id", "currency"]),
    ("user_usd_withdraw_7d_stddev", "STDDEV", "ROLLING", ["user_id"]),
    ("user_channel_withdraw_dod", "DOD", "PERIOD_COMPARE", ["user_id", "channel"]),
)
ACTIVE = ("SUBMITTING", "REPLAYING", "WARMING_UP", "RUNNING", "ONLINE", "UNKNOWN", "CANCEL_REQUESTED")
RATES = {"BTC": 100000, "ETH": 4000, "USDT": 1}
SKEW = 60_000
LOOKBACK = 604800_000
DEFAULTS = {"BDP_MYSQL_DB": "bigdata_platform", "BDP_DORIS_DB": "bdp_demo",
            "BDP_KAFKA_TOPIC": "bdp_fin_ledger_rt", "BDP_HBASE_FEATURE_TABLE": "bdp_rt_feature_store",
            "BDP_HBASE_FX_TABLE": "dim_fx_rate"}


def check(condition, message):
    if not condition:
        raise AssertionError(message)


def wait_for(label, poll, seconds=180):
    end = time.monotonic() + seconds
    while True:
        result = poll()
        if result:
            return result
        if time.monotonic() >= end:
            raise TimeoutError(f"Timed out waiting for {label}")
        time.sleep(2)


def expect(client, method, path, status, code=None, body=None, **options):
    _, payload, _ = client.request(method, "/api/v1" + path, body, expected_status=status, **options)
    if code:
        check(payload.get("code") == code, f"{method} {path} expected HTTP {status} code={code}")
    print(f"  {method} {path} -> {status} {code or ''}")


def enforce_isolation_guard(argv=None, cfg=None):
    cfg = settings() if cfg is None else cfg
    parser = argparse.ArgumentParser(description=__doc__)
    add_client_options(parser, cfg)
    parser.add_argument("--isolated-env", action="store_true")
    parser.add_argument("--allow-default-names", action="store_true")
    parser.add_argument("--migration-report", type=Path, default=MIGRATION_REPORT)
    for option in ("url", "ca-cert", "client-cert", "client-key"):
        key = "BDP_BACKFILL_WORKER_" + option.upper().replace("-", "_")
        parser.add_argument("--worker-" + option, default=cfg.get(key) or cfg.get(key + "_PATH"))
    args = parser.parse_args(argv)
    if not args.isolated_env or os.environ.get("BDP_ALLOW_DESTRUCTIVE_E2E") != "YES_ISOLATED":
        parser.error("[BLOCKED] Requires --isolated-env and BDP_ALLOW_DESTRUCTIVE_E2E=YES_ISOLATED")
    if not args.allow_default_names and any(cfg.get(k, v).lower() == v for k, v in DEFAULTS.items()):
        parser.error("[BLOCKED] Default demo resources require --allow-default-names")
    if args.environment == ENV_B:
        parser.error("The primary environment cannot be the collision fixture")
    return args


def events(t0):
    # The same records feed Doris and Kafka. On partition 0 the order is
    # +60s, +45s, +30s, including a reversal for the same rolling key (U1001).
    def event(tx, user, coin, channel, amount, delta):
        return dict(table_name="fin_ledger", tx_id=tx, user_id=user, currency=coin,
                    channel=channel, amount=amount, biz_type="WITHDRAW", event_time=t0 + delta)

    history = [
        event("tx_hist_1", "U1001", "BTC", "APP", "1.0", -3600_000),
        event("tx_hist_2", "U1001", "ETH", "WEB", "1.0", -1800_000),
        event("tx_hist_3", "U1002", "BTC", "APP", "0.5", -900_000),
        event("tx_hist_4", "U1002", "USDT", "API", "2500", -300_000),
    ]
    realtime = [
        event("tx_rt_3", "U1002", "BTC", "APP", "0.25", 60_000),
        event("tx_rt_2", "U1001", "ETH", "WEB", "2.0", 45_000),
        event("tx_rt_1", "U1001", "BTC", "APP", "0.5", 30_000),
    ]
    return history, realtime


def request_worker_health(args, with_cert):
    url = urlsplit(args.worker_url)
    context = ssl.create_default_context(cafile=args.worker_ca_cert)
    if with_cert:
        context.load_cert_chain(args.worker_client_cert, args.worker_client_key)
    conn = http.client.HTTPSConnection(url.hostname, url.port, context=context, timeout=10)
    try:
        conn.request("GET", url.path.rstrip("/") + "/healthz")
        response = conn.getresponse()
        return response.status, response.read()
    finally:
        conn.close()


def worker_health(args):
    status, data = request_worker_health(args, True)
    health = json.loads(data)
    check(status == 200 and health.get("status") == "UP" and health.get("tls") is True
          and health.get("mtls") is True, "Authenticated mTLS worker health check failed")
    count = health.get("dispatchedSuccessCount")
    check(type(count) is int and count >= 0, "Missing or invalid worker dispatch count")
    return health


def verify_worker(args):
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
    env = dict(os.environ, BDP_SECURITY_DEV_MODE="false", BDP_WORKER_TLS_CERT="", BDP_WORKER_TLS_KEY="",
               BDP_WORKER_TLS_CLIENT_CA="", BDP_WORKER_BIND_HOST="127.0.0.1")
    process = subprocess.run([sys.executable, str(ROOT / "offline-backfill-runner" / "worker_server.py"),
                              "--allow-insecure-dev-http", "--port", str(port)],
                             env=env, capture_output=True, timeout=10)
    check(process.returncode == 2 and b"Plaintext HTTP is forbidden" in process.stderr,
          "Worker did not reject plaintext startup for the expected TLS policy reason")
    credentials = (args.worker_ca_cert, args.worker_client_cert, args.worker_client_key)
    if not args.worker_url and not any(credentials):
        print("  SKIP mTLS health check (no external worker configured)")
        return False
    url = urlsplit(args.worker_url or "")
    check(url.scheme == "https" and url.hostname and not url.username and not url.query and not url.fragment
          and all(credentials), "Worker requires HTTPS, CA, client certificate and key")

    try:
        status, _ = request_worker_health(args, False)
        check(status in (401, 403), "Worker accepted a request without a client certificate")
    except ssl.SSLCertVerificationError:
        raise
    except (ssl.SSLError, ConnectionResetError, http.client.RemoteDisconnected):
        pass
    worker_health(args)
    print("  Worker rejected plaintext and anonymous TLS, authenticated mTLS UP")
    return True


def _sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def verify_migration_report(path, *, backup_path=PINNED_PRE_V3_DUMP, server_jar_path=PACKAGED_SERVER_JAR):
    try:
        report = json.loads(Path(path).read_text(encoding="utf-8-sig"))
    except (ValueError, OSError):
        raise AssertionError("PARTIAL: missing or unreadable MySQL V3 migration report") from None
    check(isinstance(report, dict), "PARTIAL: migration report must be a JSON object")

    int_fields = (
        "preAckCount", "postAckCount", "preDistinctJobIds", "multiJobIdSubtaskGroups",
        "postMultiJobIdSubtaskGroups", "nullAttemptCount", "legacyAttemptCount",
        "unmappedAckCount", "baselineVersion", "startupErrorCount", "serverExitCode",
        "serverPid", "serverPort",
    )
    bool_true_fields = (
        "passed", "hibernateValidatePassed", "databaseDropped", "serverStopped",
        "hibernateInitialized", "applicationStarted", "ackIdentityPreserved",
        "catchupCompletedValidated",
    )
    backup_file = Path(backup_path)
    jar_file = Path(server_jar_path)
    try:
        started_dt = datetime.fromisoformat(report["startedAt"]) if type(report.get("startedAt")) is str else None
        finished_dt = datetime.fromisoformat(report["finishedAt"]) if type(report.get("finishedAt")) is str else None
    except ValueError:
        started_dt = finished_dt = None
    check(
        all(report.get(k) is True for k in bool_true_fields)
        and report.get("phase") == "complete"
        and report.get("ddlAuto") == "validate"
        and report.get("health") == "UP"
        and report.get("backup") == backup_file.name
        and report.get("serverJar") == jar_file.name
        and type(report.get("schema")) is str
        and bool(re.fullmatch(r"bdp_v3_drill_[0-9a-f]{24}", report["schema"]))
        and started_dt is not None and finished_dt is not None and started_dt <= finished_dt
        and type(report.get("mysqlVersion")) is str
        and report["mysqlVersion"].split("-")[0] == "9.7.1"
        and bool(re.fullmatch(r"9\.7\.1(?:-[A-Za-z0-9._-]+)?", report["mysqlVersion"]))
        and report.get("connectorJ") == "8.4.0"
        and report.get("hibernate") == "6.5.3.Final"
        and all(type(report.get(k)) is int for k in int_fields)
        and report["serverPid"] > 0
        and 1 <= report["serverPort"] <= 65535
        and report["baselineVersion"] == 2
        and report["startupErrorCount"] == 0
        and report["serverExitCode"] == 0
        and 2 <= report["preDistinctJobIds"] <= report["preAckCount"]
        and report["legacyAttemptCount"] == report["preDistinctJobIds"]
        and 2 * report["multiJobIdSubtaskGroups"] <= report["preAckCount"]
        and 2 * report["postMultiJobIdSubtaskGroups"] <= report["postAckCount"]
        and (
            report["preAckCount"],
            report["postAckCount"],
            report["preDistinctJobIds"],
            report["legacyAttemptCount"],
            report["multiJobIdSubtaskGroups"],
            report["postMultiJobIdSubtaskGroups"],
        ) == (12, 12, 2, 2, 6, 6)
        and report["nullAttemptCount"] == 0
        and report["unmappedAckCount"] == 0,
        "PARTIAL: incomplete or contradictory MySQL V3 multi-JobID or Hibernate evidence",
    )
    flyway = report.get("flywayHistory")
    check(
        isinstance(flyway, list)
        and len(flyway) == 2
        and all(
            isinstance(r, dict)
            and type(r.get("version")) is str
            and type(r.get("success")) is int
            and type(r.get("checksum")) is str
            for r in flyway
        )
        and [(r["version"], r["success"]) for r in flyway] == [("2", 1), ("3", 1)]
        and flyway[0]["checksum"] == "NULL"
        and bool(re.fullmatch(r"-?[0-9]+", flyway[1]["checksum"])),
        "PARTIAL: Flyway V2/V3 ordered history invalid or contains non-string version / extra entries",
    )
    check(backup_file.is_file() and jar_file.is_file(),
          "PARTIAL: missing backup dump or packaged server JAR for migration hash verification")
    expected_dump_sha = _sha256_file(backup_file)
    expected_jar_sha = _sha256_file(jar_file)
    try:
        with zipfile.ZipFile(jar_file) as archive:
            v3_bytes = archive.read("BOOT-INF/classes/db/migration/V3__environments_clusters_security_rbac.sql")
    except (OSError, KeyError, zipfile.BadZipFile):
        raise AssertionError("PARTIAL: packaged server JAR missing V3 Flyway migration") from None
    expected_v3_sha = hashlib.sha256(v3_bytes).hexdigest()
    check(
        expected_dump_sha == PINNED_PRE_V3_DUMP_SHA256
        and report.get("backupSha256") == expected_dump_sha
        and report.get("serverJarSha256") == expected_jar_sha
        and report.get("v3Sha256") == expected_v3_sha,
        "PARTIAL: migration report artifact SHA-256 mismatch against backup or packaged server JAR",
    )
    print(f"  Verified migration report {path}, ACKs={report['postAckCount']}, "
          f"multi-JobID groups={report['multiJobIdSubtaskGroups']}")


class Acceptance:
    def __init__(self, args, cfg, sessions):
        self.args, self.cfg, self.sessions = args, cfg, sessions
        self.admin = BdpApiClient(args.base_url, args.environment)
        self.api = self.admin.api
        self.db = identifier(cfg["BDP_DORIS_DB"])
        self.store = identifier(cfg["BDP_HBASE_FEATURE_TABLE"])
        self.fx = identifier(cfg["BDP_HBASE_FX_TABLE"])
        self.temp = identifier(cfg.get("BDP_HBASE_TEMP_TABLE", "bdp_env_b_temp_store"
                                       if self.store == DEFAULTS["BDP_HBASE_FEATURE_TABLE"] else self.store + "_temp"))
        check(len({self.store, self.fx, self.temp}) == 3, "HBase fixture tables must be distinct")
        self.topic = cfg["BDP_KAFKA_TOPIC"]
        check(re.fullmatch(r"[A-Za-z0-9_][A-Za-z0-9._-]{0,248}", self.topic), "Invalid topic name")
        self.connections = {
            "KAFKA": dict(bootstrapServers=cfg.get("BDP_KAFKA_BOOTSTRAP", "127.0.0.1:9092")),
            "HBASE": dict(zkQuorum=cfg.get("BDP_HBASE_ZK_QUORUM", "127.0.0.1"),
                          zkPort=int(cfg.get("BDP_HBASE_ZK_PORT", 2181)), authMode="SIMPLE"),
            "FLINK": dict(restUrl=cfg.get("BDP_FLINK_REST_URL", "http://127.0.0.1:8081"),
                          deploymentMode="SESSION_REST"),
            "DORIS": dict(feHost=cfg.get("BDP_DORIS_FE_HOST", "127.0.0.1"),
                          queryPort=int(cfg.get("BDP_DORIS_FE_QUERY_PORT", 9030)),
                          feHttpPort=int(cfg.get("BDP_DORIS_FE_HTTP_PORT", 8030)),
                          beHttpPort=int(cfg.get("BDP_DORIS_BE_HTTP_PORT", 8040)),
                          username=cfg.get("BDP_DORIS_USER", "root")),
        }
        self.clusters = {}
        self.flink = BdpApiClient(self.connections["FLINK"]["restUrl"])

    def mysql(self, sql):
        return sql_rows(self.cfg, sql, doris=False)

    def migration(self):
        check(self.mysql("SELECT version FROM flyway_schema_history WHERE success=1 "
                         "ORDER BY installed_rank DESC LIMIT 1") == [("3",)], "Expected successful Flyway V3")
        check(self.mysql("SELECT state_value FROM bdp_system_state WHERE state_key='UPGRADE_MAINTENANCE_GATE'")
              == [("READY",)], "UpgradeBackfillRunner maintenance gate is not READY")
        check(self.mysql("""SELECT is_nullable FROM information_schema.columns
            WHERE table_schema=DATABASE() AND table_name='bdp_feature_load_ack' AND column_name='attempt_id';
            SELECT column_name FROM information_schema.statistics WHERE table_schema=DATABASE()
              AND table_name='bdp_feature_load_ack' AND index_name='uk_bdp_feature_ack_attempt'
              AND non_unique=0 ORDER BY seq_in_index""") ==
              [("NO",), ("feature_id",), ("feature_version",), ("attempt_id",), ("subtask_index",)],
              "V3 ACK attempt column or unique index differs from the migration")
        check(self.mysql("""SELECT COUNT(*) FROM bdp_feature_load_ack a
            LEFT JOIN bdp_job_submission_attempt t ON t.id=a.attempt_id
            WHERE a.attempt_id IS NULL OR t.id IS NULL OR
            (t.submission_mode='LEGACY_MIGRATED' AND NOT (a.job_id <=> t.flink_job_id))""") == [("0",)],
              "Unmapped ACK or legacy ACK linked to wrong remote JobID")
        rows = self.mysql("""SELECT t.flink_job_id,t.id,COUNT(a.id),t.status,t.submission_mode,
                t.idempotency_key=CONCAT('legacy-migrated-',t.flink_job_id)
            FROM bdp_job_submission_attempt t LEFT JOIN bdp_feature_load_ack a ON a.attempt_id=t.id
            WHERE t.submission_mode='LEGACY_MIGRATED' OR t.status='LEGACY_MIGRATED'
            GROUP BY t.id,t.flink_job_id,t.status,t.submission_mode,t.idempotency_key ORDER BY t.id""")
        seen = set()
        for remote, attempt, count, state, mode, key_matches in rows:
            check(state == mode == "LEGACY_MIGRATED" and key_matches == "1" and remote not in seen and remote != "NULL"
                  and re.fullmatch(r"[A-Za-z0-9._-]+", remote), "Invalid legacy JobID mapping")
            seen.add(remote)
            print(f"  LEGACY_MIGRATED remote={remote} attempt={int(attempt)} ACKs={int(count)}")
        multi = self.mysql("""SELECT COUNT(*) FROM (
            SELECT a.feature_id,a.feature_version,a.subtask_index
            FROM bdp_feature_load_ack a JOIN bdp_job_submission_attempt t ON t.id=a.attempt_id
            WHERE t.submission_mode='LEGACY_MIGRATED'
            GROUP BY a.feature_id,a.feature_version,a.subtask_index HAVING COUNT(DISTINCT a.job_id)>1
            ) multi_remote""")
        print(f"  Flyway V3 READY, legacy JobIDs={len(rows)}, multi-JobID ACK groups={multi[0][0]}")
        verify_migration_report(getattr(self.args, "migration_report", MIGRATION_REPORT))

    def login(self, client, username, password, role):
        user = client.login(username, password)
        self.sessions.callback(client.logout)
        check(user.get("authEnabled") is True and user.get("role") == role, f"Expected authenticated {role}")

    def cancel(self, job):
        path = f"/jobs/{int(job['id'])}"
        result = self.api("POST", path + "/cancel", timeout=120)

        def terminated():
            current = self.api("POST", path + "/sync")
            return current if current["attemptStatus"] in ("CANCELED", "FINISHED", "FAILED") else None

        if result["attemptStatus"] in ACTIVE:
            result = wait_for("Flink termination", terminated)
        check(result["attemptStatus"] == "CANCELED", "Flink did not confirm cancellation")
        self.no_active_attempt(int(job["id"]))

    def no_active_attempt(self, job_id):
        check(self.mysql(f"SELECT COUNT(*) FROM bdp_job_submission_attempt WHERE job_id={job_id} "
                         f"AND status IN {ACTIVE}") == [("0",)], "Active attempt still present")

    def cleanup(self):
        env = self.env_id
        codes = tuple(f[0] for f in FEATURES)
        scope = f"f.environment_id={env} AND f.feature_code IN {codes}"
        job_scope = f"j.environment_id={env} AND j.job_code='{JOB}'"
        check(self.mysql(f"""SELECT COUNT(*) FROM bdp_feature_meta f LEFT JOIN bdp_compute_job j ON j.id=f.job_id
            WHERE ({job_scope} AND NOT ({scope})) OR
                  ({scope} AND f.job_id IS NOT NULL AND (j.id IS NULL OR NOT ({job_scope})))""") == [("0",)],
              "Non-fixture references to demo job or features")
        for job in self.api("GET", "/jobs"):
            if job["jobCode"] != JOB:
                continue
            job_id = int(job["id"])
            if job.get("attemptStatus") in ACTIVE:
                self.cancel(job)
            self.no_active_attempt(job_id)
            remote = job.get("flinkJobId")
            if remote and re.fullmatch("[0-9a-fA-F]{32}", remote):
                self.stop_legacy_if_running(remote)

        # No feature/job DELETE API. Limit each join to the selected environment
        # and the exact demo codes. Keep migrated attempts as provenance.
        self.mysql(f"""
            START TRANSACTION;
            DELETE v FROM bdp_feature_verify_log v JOIN bdp_feature_meta f ON f.id=v.feature_id WHERE {scope};
            DELETE a FROM bdp_feature_load_ack a JOIN bdp_feature_meta f ON f.id=a.feature_id WHERE {scope};
            DELETE k FROM bdp_feature_knowledge k JOIN bdp_feature_meta f ON f.id=k.feature_id WHERE {scope};
            DELETE f FROM bdp_feature_meta f WHERE {scope};
            DELETE FROM bdp_feature_draft WHERE environment_id={env} AND session_id IS NULL
              AND JSON_UNQUOTE(JSON_EXTRACT(request_snapshot_json,'$.featureCode')) IN {codes + ("e2e_operator_template",)};
            DELETE s FROM bdp_service_identity s JOIN bdp_compute_job j ON j.id=s.job_id WHERE {job_scope};
            UPDATE bdp_job_submission_attempt t JOIN bdp_compute_job j ON j.id=t.job_id
              SET t.job_id=NULL WHERE {job_scope} AND t.submission_mode='LEGACY_MIGRATED';
            DELETE t FROM bdp_job_submission_attempt t JOIN bdp_compute_job j ON j.id=t.job_id WHERE {job_scope};
            DELETE j FROM bdp_compute_job j WHERE {job_scope};
            COMMIT;
        """)
        self.drop_fixtures(None, {KAFKA, DORIS, LOOKUP, SINK, "e2e-unverified-sink"}, {"e2e-unverified-hbase"})
        self.cleanup_collision()

    def stop_legacy_if_running(self, remote):
        path = "/jobs/" + remote
        terminal = {"CANCELED", "FINISHED", "FAILED"}

        def stopped():
            status, job, _ = self.flink.request("GET", path, expected_status=(200, 404))
            return status == 404 or job["state"] in terminal

        if not stopped():
            self.flink.request("PATCH", path + "?mode=cancel", expected_status=(200, 202))
            wait_for("legacy remote job cancellation", stopped)

    def drop_fixtures(self, env, datasource_codes, cluster_codes):
        for ds in self.api("GET", "/datasources", env_code=env):
            if ds["datasourceCode"] in datasource_codes:
                self.api("DELETE", f"/datasources/{ds['id']}", env_code=env)
        for cluster in self.api("GET", "/clusters", env_code=env):
            if cluster["clusterCode"] in cluster_codes:
                self.api("DELETE", f"/clusters/{cluster['id']}", env_code=env)

    def cleanup_collision(self):
        for env in self.api("GET", "/environments"):
            if env["envCode"] != ENV_B:
                continue
            path = f"/environments/{env['id']}"
            if env["status"] == "DISABLED":
                self.api("PUT", path, {"status": "ACTIVE"})
            self.drop_fixtures(ENV_B, {"e2e-conflict", "e2e-rekey-temp", "e2e-rekey-target"},
                               {"e2e-collision-hbase", "e2e-rekey-hbase"})
            self.api("DELETE", path)

    def create_cluster(self, kind, code, connection=None, env=None):
        body = dict(clusterType=kind, clusterCode=code, clusterName=code,
                    connectionConfig=connection or self.connections[kind], verifyNow=False)
        if kind == "DORIS" and self.cfg.get("BDP_DORIS_PASSWORD"):
            body["secretConfig"] = {"password": self.cfg["BDP_DORIS_PASSWORD"]}
        cluster = self.api("POST", "/clusters", body, env_code=env)
        check(cluster["status"] == "PENDING_VERIFICATION" and not cluster.get("physicalClusterId"),
              f"{code} was activated without a probe")
        return cluster

    def activate(self, cluster, env=None):
        path = f"/clusters/{cluster['id']}"
        probe = self.api("POST", path + "/test-connection?activate=true", env_code=env, timeout=90)
        current = self.api("GET", path, env_code=env)
        check(probe["reachable"] and current["status"] == "ACTIVE"
              and (current.get("physicalClusterId") or "").strip()
              and current["physicalClusterId"] == probe["physicalClusterId"],
              f"Physical verification failed for {cluster['clusterCode']}")
        return current

    def setup(self):
        self.login(self.admin, self.args.username, client_password(self.args, self.cfg), "ADMIN")
        primary = [e for e in self.api("GET", "/environments") if e["envCode"] == self.args.environment]
        check(len(primary) == 1 and primary[0]["status"] == "ACTIVE", "Active environment required")
        self.env_id = int(primary[0]["id"])
        check(self.mysql(f"SELECT env_code FROM bdp_environment WHERE id={self.env_id}") ==
              [(self.args.environment,)], "API and MySQL environments disagree")
        existing = self.api("GET", "/clusters")
        defaults = {"authMode": "SIMPLE", "zkPort": 2181, "queryPort": 9030,
                    "feHttpPort": 8030, "beHttpPort": 8040}
        selected = {}
        for kind, config in self.connections.items():
            peers = [c for c in existing if c["clusterType"] == kind and c["clusterCode"] != "e2e-unverified-hbase"]
            matching = [c for c in peers if all(
                str(c["connectionConfig"].get(k, defaults.get(k))).rstrip("/") == str(v).rstrip("/")
                for k, v in config.items())]
            check(not peers or matching, f"{kind} registered endpoints disagree with the isolated fixture")
            selected[kind] = max(matching, key=lambda c: c["defaultCluster"], default=None)
        self.cleanup()
        for kind, registered in selected.items():
            cluster = registered or self.create_cluster(kind, f"e2e-{self.env_id}-{kind.lower()}")
            self.clusters[kind] = self.activate(cluster)
        for method, suffix in (("POST", "/probe"), ("GET", "")):
            reports = self.api(method, "/ops/components" + suffix, timeout=120)
            up = {(r["componentType"], r["instanceCode"]) for r in reports if r["status"] == "UP"}
            for kind, cluster in self.clusters.items():
                check((kind, cluster["clusterCode"]) in up, f"{kind} is not UP after {method}")
        self.kafka = "/explorer/kafka/" + quote(self.clusters["KAFKA"]["clusterCode"], safe="")
        self.hbase = "/explorer/hbase/" + quote(self.clusters["HBASE"]["clusterCode"], safe="")
        self.topic_path = self.kafka + "/topics/" + self.topic
        print("  Kafka, HBase, Flink and Doris ACTIVE / UP")

    def account(self, role):
        name, password = "e2e_" + role.lower(), secrets.token_urlsafe(24)
        previous = next((u for u in self.api("GET", "/users") if u["username"] == name), None)
        body = dict(displayName=name, password=password, role=role, status="ACTIVE")
        if previous:
            user = self.api("PUT", f"/users/{previous['id']}", body)
        else:
            user = self.api("POST", "/users", dict(body, username=name))
        check(user["role"] == role and user["status"] == "ACTIVE", "Test account not activated")
        return user, password

    def security(self):
        expect(BdpApiClient(self.args.base_url, self.args.environment), "GET", "/features", 401)
        expect(self.admin, "POST", "/ops/components/probe", 403, include_csrf=False)
        viewer, password = self.account("VIEWER")
        operator, op_password = self.account("OPERATOR")
        self.viewer = BdpApiClient(self.args.base_url, self.args.environment)
        self.operator = BdpApiClient(self.args.base_url, self.args.environment)
        self.login(self.operator, operator["username"], op_password, "OPERATOR")
        self.login(self.viewer, viewer["username"], password, "VIEWER")

        def snapshot():
            # opt_version is incremented on updates, including persisted probes.
            return self.mysql("""SELECT id,opt_version,config_version,status,health_status,last_checked_at,
                updated_at FROM bdp_cluster ORDER BY id;
                SELECT COUNT(*),MAX(id) FROM bdp_audit_log;""")

        before = snapshot()
        check(self.viewer.api("GET", "/ops/components"), "VIEWER received no health reports")
        check(snapshot() == before, "Read-only component GET modified cluster or audit data")
        expect(self.viewer, "POST", "/ops/components/probe", 403)
        for path in ("/users", "/audit-logs"):
            expect(self.viewer, "GET", path, 403)
        path = f"/users/{viewer['id']}"
        check(self.viewer.api("GET", "/auth/me")["id"] == viewer["id"], "Viewer session not live")
        self.api("PUT", path, {"status": "DISABLED"})
        try:
            expect(self.viewer, "GET", "/auth/me", 401)
        finally:
            self.api("PUT", path, {"status": "ACTIVE"})
        check(self.viewer.login(viewer["username"], password)["role"] == "VIEWER", "Viewer re-login failed")

    def wsl(self, script):
        # stdin avoids generated .sh files and Windows command-line quoting.
        proc = subprocess.run(["wsl", "-e", "bash", "-s"], input=("set -euo pipefail\n" + script + "\n").encode(),
                              capture_output=True, timeout=180)
        check(proc.returncode == 0, f"WSL fixture setup failed (exit {proc.returncode})")

    def reset_topic(self):
        tool = shlex.quote(self.cfg.get("BDP_WSL_KAFKA_HOME", "/home/qilin/bigdata/kafka") + "/bin/kafka-topics.sh")
        bootstrap = shlex.quote(self.connections["KAFKA"]["bootstrapServers"])
        exact_topic = shlex.quote(re.escape(self.topic))
        self.wsl(f"""
topics() {{ {tool} --bootstrap-server {bootstrap} "$@"; }}
topic={self.topic}
existing=$(topics --list)
if grep -Fxq "$topic" <<< "$existing"; then
    topics --delete --topic {exact_topic}
    for i in {{1..25}}; do
        existing=$(topics --list)
        if ! grep -Fxq "$topic" <<< "$existing"; then break; fi
        sleep 1
    done
fi
topics --create --topic "$topic" --partitions 2 --replication-factor 1
""")
        self.check_offsets({0: 0, 1: 0})

    def check_offsets(self, expected):
        info = self.api("GET", self.topic_path)
        starts = {p["partition"]: p["earliestOffset"] for p in info["partitions"]}
        ends = {p["partition"]: p["latestOffset"] for p in info["partitions"]}
        check(info["partitionCount"] == 2 and starts == {0: 0, 1: 0} and ends == expected,
              "Kafka partition offset mismatch")

    def hbase_shell(self, commands):
        tool = shlex.quote(self.cfg.get("BDP_WSL_HBASE_HOME", "/home/qilin/bigdata/hbase") + "/bin/hbase")
        self.wsl(f"{tool} shell -n <<'HBASE'\n{commands}\nexit\nHBASE")

    def sink_body(self, cluster, code, table, status="ACTIVE", probe=True):
        return dict(datasourceCode=code, datasourceName=code, datasourceType="HBASE_SINK",
                    clusterId=cluster["id"], tableName=table, status=status, verifyConnectivity=probe,
                    connectionConfig=dict(tableName=table, columnFamily="cf"),
                    schemaMetadata=dict(tableName=table, columnFamily="cf"))

    def register(self, body):
        ds = self.api("POST", "/datasources", body, timeout=90)
        check(ds["status"] == "ACTIVE" and ds["physicalVerified"] is True and ds["clusterId"] == body["clusterId"],
              f"Unverified datasource {body['datasourceCode']}")
        return int(ds["id"])

    def locks(self):
        return self.mysql("""SELECT coordinate_key,environment_id,cluster_id,datasource_id,created_at,updated_at
            FROM bdp_storage_coordinate_lock ORDER BY coordinate_key;
            SELECT coordinate_key,cluster_id,datasource_id FROM bdp_storage_coordinate_ref
            ORDER BY coordinate_key,cluster_id,datasource_id""")

    def collisions(self):
        pending = self.create_cluster("HBASE", "e2e-unverified-hbase")
        try:
            # verifyConnectivity=true would implicitly activate the cluster.
            body = self.sink_body(pending, "e2e-unverified-sink", self.store, probe=False)
            expect(self.admin, "POST", "/datasources", 409, "DATASOURCE_VERIFICATION_REQUIRED", body)
        finally:
            self.drop_fixtures(None, {"e2e-unverified-sink"}, {"e2e-unverified-hbase"})

        self.reset_topic()
        self.hbase_shell(f"""
['{self.store}', '{self.temp}', '{self.fx}'].each do |t|
  if exists(t)
    disable t if is_enabled(t)
    drop t
  end
end
create '{self.store}', 'cf'
create '{self.temp}', 'cf'""")
        primary = self.clusters["HBASE"]
        self.sink_id = self.register(self.sink_body(primary, SINK, self.store))
        key = f"HBASE::{primary['physicalClusterId']}::default::{self.store}"
        original = self.locks()
        check((key, str(primary["id"]), str(self.sink_id)) in original and
              any(row[:2] == (key, str(self.env_id)) for row in original), "Primary HBase lock absent")
        self.api("POST", "/environments", dict(envCode=ENV_B, envName=ENV_B, status="ACTIVE"))
        try:
            other = self.activate(self.create_cluster("HBASE", "e2e-collision-hbase", env=ENV_B), ENV_B)
            check(other["physicalClusterId"] == primary["physicalClusterId"], "HBase physical IDs differ")
            expect(self.admin, "POST", "/datasources", 409, "CROSS_ENV_STORAGE_COLLISION",
                   self.sink_body(other, "e2e-conflict", self.store), env_code=ENV_B)
            check(not self.api("GET", "/datasources", env_code=ENV_B) and self.locks() == original,
                  "Rejected datasource left a row or lock")

            real = self.connections["HBASE"]
            fake = dict(real, zkPort=2182 if real["zkPort"] != 2182 else 2183)
            rekey = self.create_cluster("HBASE", "e2e-rekey-hbase", fake, ENV_B)
            path = f"/clusters/{rekey['id']}"
            # ClusterService iterates ALL bound rows in ID order, even pending ones.
            # The first lock and physical_verified update must roll back on the second.
            for code, table in (("e2e-rekey-temp", self.temp), ("e2e-rekey-target", self.store)):
                body = self.sink_body(rekey, code, table, "PENDING_VERIFICATION", False)
                ds = self.api("POST", "/datasources", body, env_code=ENV_B)
                check(ds["status"] == "PENDING_VERIFICATION" and not ds["physicalVerified"],
                      "Expected an unverified binding without a lock")

            def snapshot():
                return (self.api("GET", path, env_code=ENV_B),
                        self.api("GET", "/datasources", env_code=ENV_B), self.locks())

            before = snapshot()
            check(before[2] == original and len(before[1]) == 2, "Unexpected pending locks or bindings")
            expect(self.admin, "PUT", path, 409, "CROSS_ENV_STORAGE_COLLISION",
                   dict(connectionConfig=real, verifyNow=True, optVersion=before[0]["optVersion"]), env_code=ENV_B)
            check(snapshot() == before, "Cluster rekey leaked endpoint, version, binding or lock changes")
        finally:
            self.cleanup_collision()
        check(self.locks() == original, "Collision cleanup damaged the primary lock")

    def sync_doris(self, records, frontier, count):
        values = ",\n".join("('{tx_id}','{user_id}','{currency}','{channel}',{amount},"
                            "'{biz_type}',{event_time})".format(**event) for event in records)
        # Commit the source batch before publishing its inclusive watermark.
        sql_rows(self.cfg, f"INSERT INTO {self.db}.fin_ledger VALUES {values};")
        check(sql_rows(self.cfg, f"SELECT COUNT(*),COUNT(DISTINCT tx_id) FROM {self.db}.fin_ledger "
                       f"WHERE event_time <= {frontier}") == [(str(count), str(count))],
              "Incomplete Doris batch, refusing to publish the watermark")
        sql_rows(self.cfg, f"INSERT INTO {self.db}.bdp_etl_watermark VALUES ('fin_ledger',{frontier});")
        check(sql_rows(self.cfg, f"SELECT complete_through_ms FROM {self.db}.bdp_etl_watermark "
                       "WHERE source_table='fin_ledger'") == [(str(frontier),)], "Doris watermark mismatch")

    def seed_doris(self):
        self.t0 = int(time.time() * 1000) - 600_000
        self.history, self.realtime = events(self.t0)
        watermark = (ROOT / "scripts/doris/bdp_etl_watermark.sql").read_text(encoding="utf-8-sig")
        ddl = f"""
CREATE DATABASE IF NOT EXISTS {self.db};
DROP TABLE IF EXISTS {self.db}.fin_ledger;
CREATE TABLE {self.db}.fin_ledger (
    tx_id VARCHAR(64),
    user_id VARCHAR(64),
    currency VARCHAR(32),
    channel VARCHAR(32),
    amount DECIMAL(24, 8),
    biz_type VARCHAR(32),
    event_time BIGINT
) DUPLICATE KEY(tx_id)
DISTRIBUTED BY HASH(user_id) BUCKETS 2
PROPERTIES ("replication_num" = "1");

DROP TABLE IF EXISTS {self.db}.dim_fx_rate;
CREATE TABLE {self.db}.dim_fx_rate (
    currency VARCHAR(32),
    usd_rate DECIMAL(24, 8)
) UNIQUE KEY(currency)
DISTRIBUTED BY HASH(currency) BUCKETS 1
PROPERTIES ("replication_num" = "1");

DROP TABLE IF EXISTS {self.db}.ads_bdp_feature_result;
CREATE TABLE {self.db}.ads_bdp_feature_result (
    feature_code VARCHAR(128),
    composite_key VARCHAR(256),
    dimensions_json VARCHAR(1024),
    base_val DECIMAL(38, 8),
    rt_delta DECIMAL(38, 8),
    final_val DECIMAL(38, 8),
    cutoff_ts BIGINT,
    feature_version INT,
    updated_at BIGINT
) UNIQUE KEY(feature_code, composite_key)
DISTRIBUTED BY HASH(composite_key) BUCKETS 2
PROPERTIES ("replication_num" = "1", "function_column.sequence_col" = "feature_version");

INSERT INTO {self.db}.dim_fx_rate VALUES
('BTC', 100000.00000000),
('ETH', 4000.00000000),
('USDT', 1.00000000),
('USD', 1.00000000);

USE {self.db};
DROP TABLE IF EXISTS bdp_etl_watermark;
{watermark}
"""
        sql_rows(self.cfg, ddl, timeout=120)
        self.sync_doris(self.history, self.t0, 4)
        self.doris_id = self.register(dict(
            datasourceCode=DORIS, datasourceName=DORIS, datasourceType="DORIS",
            clusterId=self.clusters["DORIS"]["id"], tableName="fin_ledger", verifyConnectivity=True,
            connectionConfig=dict(database=self.db, tableName="fin_ledger"),
            schemaMetadata=dict(tableName="fin_ledger")))
        self.kafka_id = self.register(dict(
            datasourceCode=KAFKA, datasourceName=KAFKA, datasourceType="KAFKA",
            clusterId=self.clusters["KAFKA"]["id"], eventFormat="flat-json", discriminatorField="table_name",
            candidateDimensions=["user_id", "currency", "channel"], connectionConfig=dict(topic=self.topic),
            storageBinding=dict(offlineDatasourceId=self.doris_id), verifyConnectivity=True,
            schemaMetadata=dict(tableName="fin_ledger", fields=dict(tx_id="STRING", user_id="STRING",
                                currency="STRING", channel="STRING", amount="DECIMAL",
                                biz_type="STRING", event_time="BIGINT"))))
        sink = self.api("GET", f"/datasources/{self.sink_id}")
        check(sink["tableName"] == self.store and sink["physicalVerified"] and sink["status"] == "ACTIVE",
              "Expected verified HBase sink")
        print(f"  Doris seeded with four rows through T0={self.t0}")

    def job_body(self, replay=False):
        config = dict(checkpointIntervalMs=3000, checkpointMinPauseMs=1000,
                      pollIntervalMs=2000, maxOutOfOrdernessMs=SKEW)
        if replay:
            config["cutoverTs"] = self.t0
        return dict(jobCode=JOB, jobName="BDP Wave 5 feature engine",
                    flinkClusterId=self.clusters["FLINK"]["id"], submissionMode="SESSION_REST",
                    datasourceIds=[self.kafka_id], sinkIds=[self.sink_id], parallelism=2, jobConfig=config)

    def draft_body(self, spec, publish=False):
        code, metric, window, dims = spec
        body = dict(prompt=f"Calculate {metric} withdrawals by {', '.join(dims)}", featureCode=code,
                    featureName=code, datasourceId=self.kafka_id, sinkDatasourceId=self.sink_id,
                    sourceTable="fin_ledger", dimensions=dims, amountField="amount",
                    filterTypeValue="WITHDRAW", metricType=metric, windowType=window)
        if publish:
            body.update(jobId=self.job_id, lookupDatasourceIds=[self.fx_id])
        if window == "ROLLING":
            body["windowSizeSeconds"] = LOOKBACK // 1000
        return body

    def authorization(self):
        template = dict(self.draft_body(FEATURES[0]), featureCode="e2e_operator_template")
        expect(self.admin, "POST", "/features/draft", 400, "INVALID_TARGET_TABLE_OVERRIDE",
               dict(template, targetTable="tampered_wrong_table"))
        expect(self.operator, "POST", "/jobs", 403, "CUSTOM_RUNTIME_ARTIFACT_REQUIRES_ADMIN",
               dict(self.job_body(), jarUri="file:///tmp/custom.jar"))
        draft = self.operator.api("POST", "/features/draft", template)
        check(draft["scriptOrigin"] == "COMPILER_TEMPLATE" and draft["validationResult"]["valid"]
              and draft["pythonScript"], "Expected a preflighted operator template")
        path = "/features/draft/" + draft["draftId"]
        expect(self.operator, "PUT", path, 403, "CUSTOM_SCRIPT_REQUIRES_ADMIN",
               {"expectedRevision": draft["revision"], "editedPythonScript": draft["pythonScript"] + "\n# Wave 5 custom change\n"})
        unchanged = self.operator.api("GET", path)
        check(unchanged["revision"] == draft["revision"] and unchanged["pythonScript"] == draft["pythonScript"],
              "Denied script edit was persisted")

    def sync(self, job):
        current = self.api("POST", f"/jobs/{job['id']}/sync")
        check(current["status"] not in ("FAILED", "CANCELED", "FINISHED", "CANCEL_REQUESTED")
              and current["activeAttemptId"] == job["activeAttemptId"]
              and current["flinkJobId"] == job["flinkJobId"], "Attempt stopped or changed unexpectedly")
        return current

    def remote_job(self, remote):
        _, job, _ = self.flink.request("GET", "/jobs/" + remote, expected_status=200)
        return job

    def launch(self, replay=False):
        job = self.api("POST", "/jobs", self.job_body(replay), timeout=180)
        remote = job["flinkJobId"]
        check(job["submissionMode"] == "SESSION_REST" and job["activeAttemptId"]
              and re.fullmatch("[0-9a-fA-F]{32}", remote or ""), "Missing SESSION_REST Flink JobID or attempt")

        def running():
            current = self.sync(job)
            return current if current["status"] == "RUNNING" and self.remote_job(remote)["state"] == "RUNNING" else None

        print(f"  SESSION_REST JobID={remote} attempt={job['activeAttemptId']}")
        return wait_for("RUNNING in control plane and Flink", running)

    def hot_lookup(self):
        commands = [f"create '{self.fx}', 'cf'"]
        commands.extend(f"put '{self.fx}', '{coin}', 'cf:usd_rate', '{rate}'" for coin, rate in RATES.items())
        self.hbase_shell("\n".join(commands))
        self.fx_id = self.register(dict(
            datasourceCode=LOOKUP, datasourceName=LOOKUP, datasourceType="HBASE_LOOKUP",
            clusterId=self.clusters["HBASE"]["id"], tableName=self.fx, verifyConnectivity=True,
            connectionConfig=dict(tableName=self.fx, columnFamily="cf", cacheTtlSeconds=60, negativeCacheTtlSeconds=10),
            storageBinding=dict(offlineTable="dim_fx_rate"),
            schemaMetadata=dict(tableName=self.fx, rowKeyRule="${currency}", columnFamily="cf",
                                qualifiers=["usd_rate"], offlineDorisTable="dim_fx_rate")))

    def publish(self, spec):
        code, metric, window, dims = spec
        draft = self.api("POST", "/features/draft", self.draft_body(spec, True))
        check(draft["stage"] == "DRAFT_REVIEW" and draft["validationResult"]["valid"] is True
              and draft["sinkDatasourceId"] == self.sink_id and draft["coreLogicSummary"]["targetTable"] == self.store,
              f"{code} draft or sink binding invalid")
        check(all(f["featureCode"] != code for f in self.api("GET", "/features")), "Draft persisted before confirm")
        if window == "LIFETIME":
            before_count = worker_health(self.args)["dispatchedSuccessCount"]
        feature = self.api("POST", f"/features/draft/{draft['draftId']}/confirm",
                           dict(expectedRevision=draft["revision"], cutoffTs=self.t0,
                                dryRunBackfill=False, confirmedBy=self.args.username), timeout=180)
        check(feature["featureCode"] == code and feature["metricType"] == metric and feature["windowType"] == window
              and feature["dimensions"] == dims and feature["jobId"] == self.job_id
              and feature["sinkDatasourceId"] == self.sink_id and feature["targetTable"] == self.store
              and feature["lookupDatasourceIds"] == [self.fx_id] and feature["cutoffTs"] == self.t0,
              f"{code} confirmed definition mismatch")
        if window == "LIFETIME":
            check(feature["backfillStatus"] == "READY" and feature["baselineValid"] is True,
                  "T0 backfill failed or baseline is not verified")
            task_id = feature.get("backfillTaskId")
            executor_mode = feature.get("backfillExecutor")
            check(
                executor_mode == "ISOLATED_WORKER"
                and isinstance(task_id, str)
                and bool(re.fullmatch(r"bf-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", task_id)),
                "PARTIAL: confirmed LIFETIME feature missing ISOLATED_WORKER executor or valid backfillTaskId",
            )
            health = worker_health(self.args)
            last = health.get("lastCompletedDispatch")
            check(health["mtls"] is True and health["dispatchedSuccessCount"] == before_count + 1
                  and isinstance(last, dict)
                  and last.get("taskId") == task_id
                  and last.get("featureCode") == "user_currency_usd_withdraw_sum"
                  and int(last["cutoffTs"]) == int(self.t0)
                  and int(last["featureVersion"]) == int(feature["version"])
                  and last.get("dryRun") is False
                  and last.get("templateDigest") and last["templateDigest"] == feature["templateDigest"],
                  "PARTIAL: worker completion does not match the confirmed LIFETIME backfill taskId/metadata")
            print(f"  mTLS worker dispatch {before_count} -> {before_count + 1}, "
                  f"taskId={task_id} executor={executor_mode} "
                  f"{code} v{feature['version']} T0={self.t0} dryRun=false digest matched")
            check(feature["status"] == 0 and feature["errorMessage"] == "REDEPLOY_REQUIRED",
                  "Dynamic LIFETIME must await replay of the verified baseline")
        else:
            check(feature["backfillStatus"] == "NONE", "Window feature unexpectedly backfilled")
        if window == "ROLLING":
            check(feature["windowSizeSeconds"] == 604800, "Expected a seven-day rolling window")
        print(f"  {code} backfill={feature['backfillStatus']} stage={feature['lifecycleStage']}")
        return int(feature["id"])

    def current_features(self):
        rows = {f["id"]: f for f in self.api("GET", "/features") if f["id"] in self.feature_ids}
        check(len(rows) == 3 and all(f["status"] in (0, 1) for f in rows.values()), "Missing or failed feature")
        return [rows[fid] for fid in self.feature_ids]

    @staticmethod
    def acked(feature):
        return feature["ackedSubtasks"] == feature["totalSubtasks"] == 2

    def hot_phase(self):
        _, overview, _ = self.flink.request("GET", "/overview", expected_status=200)
        check(overview["flink-version"] == "2.3.1", "Flink 2.3.1 is required")
        job = self.launch()
        self.job_id = int(job["id"])
        remote = job["flinkJobId"]
        start = self.remote_job(remote)["start-time"]
        self.hot_lookup()
        self.feature_ids = tuple(self.publish(spec) for spec in FEATURES)

        def loaded():
            current = self.sync(job)
            lifetime, *windows = self.current_features()
            # No events have been produced. Dynamic windows require coveredEventTimeMs,
            # and attachDynamicFeature explicitly excludes LIFETIME from this snapshot.
            check(lifetime.get("errorMessage") == "REDEPLOY_REQUIRED" and lifetime["status"] == 0
                  and not current["catchupCompleted"], "Initial attempt prematurely accepted a new baseline")
            return current["status"] == "RUNNING" and all(
                self.acked(f) and f["lifecycleStage"] == "WARMING_UP" for f in windows)

        wait_for("both hot window ACKs on both subtasks", loaded)
        after = self.remote_job(remote)
        check(after["state"] == "RUNNING" and after["start-time"] == start, "Flink restarted during hot load")
        print("  Hot lookup and window ACKs verified, LIFETIME requires redeployment")
        self.cancel(job)
        check(self.remote_job(remote)["state"] == "CANCELED", "Old Flink job still active")
        return job

    def preload(self):
        self.reset_topic()
        self.records = {}
        ends = {0: 0, 1: 0}
        # Both partitions have a known non-zero launch frontier. No extra
        # withdrawal is introduced merely to exercise bounded disorder.
        for event in self.history + self.realtime:
            partition = 1 if event["tx_id"] in ("tx_hist_3", "tx_hist_4") else 0
            result = self.api("POST", self.topic_path + "/messages",
                              dict(key=event["tx_id"], value=json.dumps(event), partition=partition))
            check((result["partition"], result["offset"]) == (partition, ends[partition]),
                  "Kafka produced an unexpected partition/offset")
            self.records[partition, ends[partition]] = event
            ends[partition] += 1
        self.check_offsets(ends)
        self.ends = {f"{self.topic}:{p}": end for p, end in ends.items()}
        check(0 < self.records[0, 2]["event_time"] - self.records[0, 4]["event_time"] <= SKEW,
              "Expected out-of-order timestamps within L_skew")

    def replay(self, old):
        self.preload()
        job = self.launch(replay=True)
        self.attempt = int(job["activeAttemptId"])
        check(job["id"] == self.job_id and job["flinkJobId"] != old["flinkJobId"]
              and self.attempt != old["activeAttemptId"], "Expected same job with a fresh attempt and remote JobID")
        evidence = self.mysql(f"""SELECT end_offsets_json,cutover_ts,offline_watermark_ms,max_window_lookback_ms,
            max_out_of_orderness_ms,replay_start_timestamp_ms FROM bdp_job_submission_attempt
            WHERE id={self.attempt} AND job_id={self.job_id} AND environment_id={self.env_id}""")
        check(len(evidence) == 1 and json.loads(evidence[0][0]) == self.ends
              and tuple(map(int, evidence[0][1:])) ==
              (self.t0, self.t0, LOOKBACK, SKEW, self.t0 - LOOKBACK - SKEW),
              "Persisted endOffsetsAtLaunch, T0, L_skew or replay start mismatch")

        def caught_up():
            current = self.sync(job)
            features = self.current_features()
            if (current["status"] == "RUNNING" and current["catchupCompleted"] is True
                    and (current.get("postCatchupCheckpointId") or 0) > 0
                    and all(f["status"] == 1 and f["lifecycleStage"] == "ONLINE"
                            and self.acked(f) and f["lateDroppedEvents"] == 0 for f in features)):
                return current["postCatchupCheckpointId"]
            return None

        checkpoint = wait_for("catch-up, post-catch-up checkpoint and three ONLINE features", caught_up, 300)
        ready = self.mysql(f"""SELECT f.id,COUNT(DISTINCT a.subtask_index) FROM bdp_feature_meta f
            JOIN bdp_feature_load_ack a ON a.feature_id=f.id AND a.feature_version=f.version
                AND a.attempt_id=f.load_attempt_id
            WHERE f.id IN {self.feature_ids} AND f.load_attempt_id={self.attempt}
                AND f.load_feature_version=f.version AND f.ready_checkpoint_id BETWEEN 1 AND {int(checkpoint)}
                AND a.ack_status='SUCCESS' AND a.subtask_index IN (0,1)
            GROUP BY f.id""")
        check({int(fid): int(n) for fid, n in ready} == dict.fromkeys(self.feature_ids, 2),
              "Missing current-attempt ACK/checkpoint evidence")
        print(f"  Replayed through {self.ends}, postCatchupCheckpointId={checkpoint}, all three ONLINE")

    def values(self):
        lifetime, rolling, dod = self.feature_ids

        def query(fid, **dims):
            value = self.viewer.api("POST", f"/features/{fid}/query-value", {"dimensions": dims})
            check(value["found"] is True, f"Missing HBase feature {fid} for {dims}")
            return value

        for user, coin, base, delta in (("U1001", "BTC", 100000, 50000), ("U1001", "ETH", 4000, 8000),
                                        ("U1002", "BTC", 50000, 25000), ("U1002", "USDT", 2500, 0)):
            value = query(lifetime, currency=coin, user_id=user)
            actual = tuple(Decimal(str(value[k])) for k in ("baseVal", "rtDelta", "totalVal"))
            check(actual == (base, delta, base + delta) and value["cutoffTs"] == self.t0,
                  f"{user}#{coin} T0 stitching mismatch, got {actual}")
            print(f"  {user}#{coin} base={base} delta={delta} total={base + delta}")

        for user in ("U1001", "U1002"):
            amounts = [Decimal(e["amount"]) * RATES[e["currency"]] for e in self.history + self.realtime
                       if e["user_id"] == user]
            expected = statistics.pstdev(amounts).quantize(Decimal("0.00000001"))
            actual = Decimal(str(query(rolling, user_id=user)["totalVal"]))
            check(actual == expected, f"{user} STDDEV_POP={actual}, expected {expected}")
            print(f"  {user} STDDEV_POP={expected}")
        query(dod, user_id="U1001", channel="APP")

    def reconcile(self):
        frontier = self.t0 + 60_000
        self.sync_doris(self.realtime, frontier, 7)
        for fid, (code, _, _, dims) in zip(self.feature_ids, FEATURES):
            expected = {"#".join(f"{d}={e[d]}" for d in dims) for e in self.history + self.realtime}
            result = self.api("POST", f"/features/{fid}/verify",
                              dict(tolerance=0, sampleLimit=20, diagnosticOnly=False, asOfTs=frontier), timeout=120)
            check(result["verifyStatus"] == "PASSED" and result["mismatchCount"] == 0
                  and result["verificationMode"] == "CUTOVER_ACCEPTANCE" and result["attemptId"] == self.attempt
                  and result["checkpointId"] > 0 and result["asOfTs"] == frontier
                  and Decimal(str(result["tolerance"])) == 0 and result["sampleCount"] == len(expected)
                  and {item["compositeKey"] for item in result["items"]} == expected
                  and all(item["passed"] and Decimal(str(item["delta"])) == 0 for item in result["items"]),
                  f"{code} zero-tolerance reconciliation failed, mismatches={result['mismatchCount']}")
            print(f"  {code} PASSED samples={len(expected)} mismatches=0")

    def explorer(self):
        topics = self.api("GET", self.kafka + "/topics")
        check(any(t["name"] == self.topic and t["partitionCount"] == 2 for t in topics), "Kafka topic absent")
        self.check_offsets({0: 5, 1: 2})
        observed = {}
        for p in (0, 1):
            page = self.api("GET", self.topic_path + f"/messages?partition={p}&seek=EARLIEST&limit=20")
            for item in page["messages"]:
                observed[item["partition"], item["offset"]] = json.loads(item["value"]["text"])
        check(observed == self.records, "Kafka Explorer did not return the exact seven ledger events")

        tables = self.api("GET", self.hbase + "/tables")
        check({self.store, self.fx} <= {t["name"] for t in tables}, "HBase table listing incomplete")
        rows = self.api("GET", self.hbase + f"/tables/{self.fx}/rows")["rows"]
        check({r["rowkey"]: Decimal(r["cells"]["cf:usd_rate"]["value"]) for r in rows} == RATES,
              "HBase Browser FX rows mismatch")
        rows = self.api("GET", self.hbase + f"/tables/{self.store}/rows")["rows"]
        for code, _, _, dims in FEATURES:
            keys = {code + "|" + "#".join(f"{d}={e[d]}" for d in dims) for e in self.history + self.realtime}
            check(keys <= {r["rowkey"] for r in rows if r["cells"]}, f"Missing HBase Browser rows for {code}")
        for client in (self.admin, self.viewer):
            tables = client.api("POST", self.hbase + "/sql", {"sql": "SHOW TABLES"})
            check({self.store, self.fx} <= {r["table"] for r in tables["rows"]}, "SHOW TABLES mismatch")
            query = client.api("POST", self.hbase + "/sql", {"sql": f"SELECT * FROM {self.fx} LIMIT 10"})
            check({r["rowkey"]: Decimal(r["cf:usd_rate"]) for r in query["rows"]} == RATES,
                  "HBase SQL FX rows mismatch")
        print("  Kafka Explorer, HBase Browser and ADMIN / VIEWER SQL passed")

    def run(self):
        print("[Step 0A] V3 and historical ACK evidence before any cleanup")
        self.migration()
        if self.cfg.get("BDP_BACKFILL_MODE") != "ISOLATED_WORKER" or not verify_worker(self.args):
            print("PARTIAL: explicitly configure BDP_BACKFILL_MODE=ISOLATED_WORKER and mTLS Worker credentials.")
            return 1
        print("[Step 0B] Login, scoped cleanup and physical cluster verification")
        self.setup()
        print("[Step 1] CSRF, RBAC and immediate session revocation")
        self.security()
        print("[Step 2] Activation gate, storage collision and transactional rekey rollback")
        self.collisions()
        print("[Step 3] ETL watermark, source bindings, target and operator restrictions")
        self.seed_doris()
        self.authorization()
        print("[Step 4] SESSION_REST, hot loading and cold split-cutover replay")
        old = self.hot_phase()
        self.replay(old)
        self.values()
        print("[Step 5] Zero-error Doris reconciliation and Data Explorer")
        self.reconcile()
        self.explorer()
        print("PASS: correlated ISOLATED_WORKER mTLS dispatch, T0 READY and live replay checks passed.")
        return 0


def main(argv=None):
    cfg = {**DEFAULTS, **settings()}
    args = enforce_isolation_guard(argv, cfg)
    with ExitStack() as sessions:
        return Acceptance(args, cfg, sessions).run()


if __name__ == "__main__":
    raise SystemExit(main())
