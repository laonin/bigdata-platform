#!/usr/bin/env python3
"""Restore the pinned Wave 5 fixture into a disposable schema and validate the packaged server."""
import hashlib
import json
import os
import re
import secrets
import subprocess
import tempfile
import threading
import zipfile
from datetime import datetime, timezone

if __package__:
    from .bdp_http_client import ROOT, BdpApiClient, settings, sql_rows
else:
    from bdp_http_client import ROOT, BdpApiClient, settings, sql_rows

DUMP = ROOT / "backups/bigdata_platform_pre_v3_wave5.sql"
DUMP_SHA256 = "874889798667ba59cbd3ec892f738ba303289a81105349b5d8fdd3bd3538167b"
JAR = ROOT / "platform-server/target/platform-server-1.0.0-SNAPSHOT.jar"
REPORT = ROOT / "target/wave5-evidence/mysql97-v3-migration-and-hibernate-report.json"
ACK_ROWS = """SELECT id,feature_id,feature_version,subtask_index,HEX(job_id)
              FROM bdp_feature_load_ack ORDER BY id"""
GROUPS = """SELECT COUNT(*) FROM (
    SELECT feature_id,feature_version,subtask_index FROM bdp_feature_load_ack
    GROUP BY feature_id,feature_version,subtask_index HAVING COUNT(DISTINCT HEX(job_id))>1
) collisions"""


class DrillError(RuntimeError):
    """Only fixed, non-sensitive diagnostics are eligible for publication."""


def require(ok, message):
    if not ok:
        raise DrillError(message)


def restore_sql(raw):
    # This extractor is intentionally specific to the reviewed mysqldump. Reject any
    # changed input before connecting, including injected client commands or SQL.
    require(hashlib.sha256(raw).hexdigest() == DUMP_SHA256, "Unrecognized pre-V3 backup")
    dump = raw.decode("utf-8-sig").replace("\r\n", "\n")
    ddl = re.findall(r"^CREATE TABLE `bdp_\w+` \(\n(?:  [^\n]*\n)+\) ENGINE=InnoDB [^\n]+;$", dump, re.M)
    inserts = re.findall(r"^INSERT INTO `bdp_\w+` VALUES [^\n]+;$", dump, re.M)
    require(len(ddl) == len(inserts) == 10, "Unexpected dump layout")
    # No USE, DROP, LOCK, executable dump directives, GTID or binlog settings.
    return "\n".join(["SET SESSION time_zone='+00:00';", "SET SESSION sql_mode='NO_AUTO_VALUE_ON_ZERO';",
                      "SET SESSION foreign_key_checks=0;", *ddl, *inserts, "SET SESSION foreign_key_checks=1;"])


def jar_evidence(report):
    with zipfile.ZipFile(JAR) as archive:
        for lib in ("mysql-connector-j-8.4.0.jar", "hibernate-core-6.5.3.Final.jar"):
            require("BOOT-INF/lib/" + lib in archive.namelist(), "Unexpected JDBC or Hibernate version")
        migration = archive.read("BOOT-INF/classes/db/migration/V3__environments_clusters_security_rbac.sql")
    digest = hashlib.sha256()
    with JAR.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    report.update(serverJar=JAR.name, serverJarSha256=digest.hexdigest(),
                  v3Sha256=hashlib.sha256(migration).hexdigest(), connectorJ="8.4.0", hibernate="6.5.3.Final")


def start_and_validate(cfg, report):
    # Do not inherit Spring overrides, JVM option injection, production credentials
    # other than MySQL, or external application configuration from the repository.
    env = {k: v for k, v in os.environ.items()
           if k.upper() in {"PATH", "SYSTEMROOT", "JAVA_HOME", "TEMP", "TMP", "LANG", "WINDIR"}}
    env.update(BDP_MYSQL_HOST=cfg["BDP_MYSQL_HOST"], BDP_MYSQL_PORT=cfg["BDP_MYSQL_PORT"],
               BDP_MYSQL_DB=cfg["BDP_MYSQL_DB"], BDP_MYSQL_USER=cfg.get("BDP_MYSQL_USER", "root"),
               BDP_MYSQL_PASSWORD=cfg.get("BDP_MYSQL_PASSWORD", ""), BDP_FLYWAY_BASELINE_ON_MIGRATE="true",
               BDP_FLYWAY_BASELINE_VERSION="2", BDP_UPGRADE_RUNNER_ENABLED="false",
               BDP_KNOWLEDGE_SYNC_ON_STARTUP="false", BDP_SECURITY_DEV_MODE="true",
               BDP_ADMIN_PASSWORD=secrets.token_urlsafe(32), BDP_BACKFILL_MODE="LOCAL_DEV_SUBPROCESS")
    command = [cfg.get("BDP_JAVA_EXE", "java"), "-jar", str(JAR), "--server.address=127.0.0.1",
               "--server.port=0", "--spring.config.location=classpath:/application.yml",
               "--spring.jpa.hibernate.ddl-auto=validate", "--bdp.upgrade.runner.enabled=false",
               "--management.endpoint.shutdown.enabled=true", "--management.endpoints.web.exposure.include=health,shutdown"]
    report.update(ddlAuto="validate", baselineVersion=2, startupErrorCount=0, serverStopped=False,
                  hibernateInitialized=False, applicationStarted=False)
    ready = threading.Event()

    def observe(stream):
        # Keep evidence of milestones, never raw lines, exception bodies or JDBC URLs.
        for line in stream:
            port = re.search(r"Tomcat started on port (\d+)", line)
            if port:
                report["serverPort"] = int(port[1])
            if "Initialized JPA EntityManagerFactory" in line:
                report["hibernateInitialized"] = True
            if re.search(r"\bERROR\b|Schema-validation:|SchemaManagementException|APPLICATION FAILED TO START", line):
                report["startupErrorCount"] += 1
            if "Started BigDataPlatformApplication" in line:
                report["applicationStarted"] = True
                ready.set()
        ready.set()

    with tempfile.TemporaryDirectory(prefix="bdp_v3_boot_") as work:
        proc = subprocess.Popen(command, cwd=work, env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                encoding="utf-8", errors="replace", stdin=subprocess.DEVNULL)
        report["serverPid"] = proc.pid
        monitor = threading.Thread(target=observe, args=(proc.stdout,), daemon=True)
        try:
            monitor.start()
            require(ready.wait(150) and proc.poll() is None and report["applicationStarted"]
                    and report["hibernateInitialized"] and report.get("serverPort"), "Server startup failed or timed out")
            client = BdpApiClient(f"http://127.0.0.1:{report['serverPort']}")
            _, health, _ = client.request("GET", "/actuator/health", expected_status=200, timeout=10)
            require(health.get("status") == "UP", "Actuator health not UP")
            report["health"] = "UP"
            client.login("admin", env["BDP_ADMIN_PASSWORD"])
            client.request("POST", "/actuator/shutdown", expected_status=200, timeout=10)
            require(proc.wait(timeout=30) == 0, "Spring shutdown failed")
        finally:
            if proc.poll() is None:
                proc.terminate()
                try:
                    proc.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    proc.kill()
                    proc.wait(timeout=10)
            report["serverStopped"] = proc.poll() is not None
            report["serverExitCode"] = proc.returncode
            if monitor.ident is not None:
                monitor.join(timeout=5)
            proc.stdout.close()
        require(not monitor.is_alive() and report["startupErrorCount"] == 0, "Startup or schema validation error")
        report["hibernateValidatePassed"] = True


def drill(report):
    raw = DUMP.read_bytes()
    report.update(backup=DUMP.name, backupSha256=hashlib.sha256(raw).hexdigest())
    restore = restore_sql(raw)
    jar_evidence(report)
    db = "bdp_v3_drill_" + secrets.token_hex(12)
    source = settings()
    host = source.get("BDP_MYSQL_HOST", "127.0.0.1")
    port = int(source.get("BDP_MYSQL_PORT", "3306"))
    require(re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9.-]*", host) and 1 <= port <= 65535, "Invalid MySQL endpoint")
    require(db.casefold() != source.get("BDP_MYSQL_DB", "bigdata_platform").casefold(), "Schema collision")
    cfg = dict(source, BDP_MYSQL_DB=db, BDP_MYSQL_HOST=host, BDP_MYSQL_PORT=str(port))
    admin = dict(cfg, BDP_MYSQL_DB="information_schema")

    def query(sql, connection=cfg):
        return sql_rows(connection, sql, doris=False, binary_mode=True, timeout=90)

    def count(sql):
        return int(query(sql)[0][0])

    report["schema"] = db
    report["mysqlVersion"] = query("SELECT VERSION()", admin)[0][0]
    require(report["mysqlVersion"].split("-")[0] == "9.7.1", "Expected MySQL 9.7.1")
    # No IF NOT EXISTS. A create collision must never enter the cleanup block.
    query(f"CREATE DATABASE {db} CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci", admin)
    try:
        report["phase"] = "restore"
        require(query("SELECT DATABASE()") == [(db,)], "Wrong restore schema")
        query(restore)
        before = query(ACK_ROWS)
        report.update(preAckCount=len(before), preDistinctJobIds=count(
            "SELECT COUNT(DISTINCT HEX(job_id)) FROM bdp_feature_load_ack"),
            multiJobIdSubtaskGroups=count(GROUPS))
        require((len(before), report["preDistinctJobIds"], report["multiJobIdSubtaskGroups"]) == (12, 2, 6),
                "Expected 12 ACKs across two remote JobIDs and six collision groups")
        report["phase"] = "flyway-hibernate"
        start_and_validate(cfg, report)
        report["phase"] = "post-migration"
        history = query("SELECT version,success,checksum FROM flyway_schema_history ORDER BY installed_rank")
        report["flywayHistory"] = [dict(version=v, success=int(ok), checksum=checksum) for v, ok, checksum in history]
        require([(v, ok) for v, ok, _ in history] == [("2", "1"), ("3", "1")], "Missing baseline or Flyway V3")
        after = query(ACK_ROWS)
        report.update(postAckCount=len(after), ackIdentityPreserved=before == after,
                      postMultiJobIdSubtaskGroups=count(GROUPS),
                      nullAttemptCount=count("SELECT COUNT(*) FROM bdp_feature_load_ack WHERE attempt_id IS NULL"),
                      legacyAttemptCount=count("""SELECT COUNT(*) FROM bdp_job_submission_attempt
                          WHERE submission_mode='LEGACY_MIGRATED' AND status='LEGACY_MIGRATED'"""),
                      unmappedAckCount=count("""SELECT COUNT(*) FROM bdp_feature_load_ack a
                          LEFT JOIN bdp_job_submission_attempt t ON t.id=a.attempt_id
                          WHERE a.attempt_id IS NULL OR t.id IS NULL OR t.submission_mode<>'LEGACY_MIGRATED'
                          OR t.status<>'LEGACY_MIGRATED' OR NOT (HEX(a.job_id) <=> HEX(t.flink_job_id))"""))
        report["catchupCompletedValidated"] = query("""SELECT column_type,is_nullable FROM information_schema.columns
            WHERE table_schema=DATABASE() AND table_name='bdp_job_submission_attempt'
            AND column_name='catchup_completed'""") == [("tinyint(1)", "NO")]
        require(before == after and report["postMultiJobIdSubtaskGroups"] == 6 and report["nullAttemptCount"] == 0
                and report["unmappedAckCount"] == 0 and report["legacyAttemptCount"] == report["preDistinctJobIds"]
                and report["catchupCompletedValidated"], "V3 column or lossless ACK mapping check failed")
    finally:
        try:
            query(f"DROP DATABASE {db}", admin)
            require(query(f"SELECT COUNT(*) FROM schemata WHERE schema_name='{db}'", admin) == [("0",)],
                    "Drill database remains after DROP")
            report["databaseDropped"] = True
        except Exception as exc:
            report["cleanupError"] = type(exc).__name__
            raise DrillError("Drill database cleanup failed") from None


def save_report(report):
    REPORT.parent.mkdir(parents=True, exist_ok=True)
    temporary = REPORT.with_suffix(".tmp-" + secrets.token_hex(6))
    temporary.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    temporary.replace(REPORT)


def main():
    report = dict(passed=False, phase="preflight", hibernateValidatePassed=False, databaseDropped=False,
                  startedAt=datetime.now(timezone.utc).isoformat())
    save_report(report)
    try:
        drill(report)
        report.update(passed=True, phase="complete")
    except Exception as exc:
        report["error"] = str(exc) if isinstance(exc, DrillError) else type(exc).__name__
    finally:
        report["finishedAt"] = datetime.now(timezone.utc).isoformat()
        save_report(report)
    print("PASS" if report["passed"] else "FAIL", report["phase"], report.get("error", ""), REPORT)
    return int(not report["passed"])


if __name__ == "__main__":
    raise SystemExit(main())
