#!/usr/bin/env python3
"""
BDP Standardized Offline Backfill Runner (offline-backfill-runner/backfill_runner.py)
Executes a validated 3-stage Python Doris backfill script up to cutoff_ts (T0)
against Apache Doris FE and prints a structured JSON summary to stdout.
"""
import argparse
import ast
import importlib.util
import json
import os
import shutil
import ssl
import subprocess
import sys
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple


FORBIDDEN_IMPORTS = {"os", "subprocess", "shutil", "socket", "ctypes", "importlib", "pty"}
FORBIDDEN_CALLS = {"eval", "exec", "__import__", "compile", "open"}
FORBIDDEN_DUNDER_ATTRS = {
    "__subclasses__",
    "__globals__",
    "__builtins__",
    "__code__",
    "__closure__",
    "__loader__",
    "__spec__",
}


def redact_secret(text: str, secret: Optional[str]) -> str:
    if not text:
        return text
    if secret:
        return text.replace(secret, "***REDACTED***")
    return text


def verify_script_safety(source: str) -> None:
    if not source or not source.strip():
        raise ValueError("Backfill script must not be empty")
    tree = ast.parse(source)
    for node in ast.walk(tree):
        if isinstance(node, ast.Import):
            for alias in node.names:
                if alias.name.split(".")[0] in FORBIDDEN_IMPORTS:
                    raise ValueError(f"Forbidden import '{alias.name}' at line {getattr(node, 'lineno', 1)}")
        elif isinstance(node, ast.ImportFrom):
            root = (node.module or "").split(".")[0]
            if root in FORBIDDEN_IMPORTS:
                raise ValueError(f"Forbidden import-from '{node.module}' at line {getattr(node, 'lineno', 1)}")
        elif isinstance(node, ast.Call):
            if isinstance(node.func, ast.Name) and node.func.id in FORBIDDEN_CALLS:
                raise ValueError(f"Forbidden call '{node.func.id}()' at line {getattr(node, 'lineno', 1)}")
        elif isinstance(node, ast.Attribute):
            if node.attr in FORBIDDEN_DUNDER_ATTRS:
                raise ValueError(f"Forbidden attribute '{node.attr}' at line {getattr(node, 'lineno', 1)}")


class MysqlCliCursor:
    """
    Lightweight DB-API-compatible cursor wrapping the MySQL CLI binary to talk to Doris FE (port 9030)
    when PyMySQL is not installed in the Python environment.
    """

    def __init__(
        self,
        mysql_bin: str,
        host: str,
        port: int,
        user: str,
        password: str,
        tls: bool = False,
        ca_cert: str = "",
    ) -> None:
        self.mysql_bin = mysql_bin
        self.host = host
        self.port = port
        self.user = user
        self.password = password or ""
        self.tls = tls or bool(ca_cert)
        self.ca_cert = ca_cert or ""
        self._rows: List[Tuple[Any, ...]] = []

    def execute(self, sql: str) -> None:
        env: Dict[str, str] = {}
        for key in ("PATH", "SYSTEMROOT", "TEMP", "TMP", "HOME", "LANG"):
            val = os.environ.get(key)
            if val is not None:
                env[key] = val
        if self.password:
            env["MYSQL_PWD"] = self.password

        cmd = [
            self.mysql_bin,
            "-h",
            self.host,
            "-P",
            str(self.port),
            "-u",
            self.user,
            "--batch",
            "--raw",
            "--skip-column-names",
            "--connect-timeout=4",
        ]
        if self.ca_cert:
            cmd.extend(["--ssl-mode=VERIFY_CA", f"--ssl-ca={self.ca_cert}"])
        elif self.tls:
            cmd.append("--ssl-mode=REQUIRED")
        cmd.extend(["-e", sql])

        proc = subprocess.run(
            cmd,
            capture_output=True,
            text=True,
            encoding="utf-8",
            timeout=25,
            env=env,
        )
        if proc.returncode != 0:
            err = redact_secret((proc.stderr or proc.stdout or "").strip(), self.password)
            raise RuntimeError(f"Doris SQL execution failed (rc={proc.returncode}): {err}")

        rows: List[Tuple[Any, ...]] = []
        for line in proc.stdout.splitlines():
            if not line.strip():
                continue
            cols = line.split("\t")
            rows.append(tuple(None if c == "\\N" else c for c in cols))
        self._rows = rows

    def fetchall(self) -> List[Tuple[Any, ...]]:
        return list(self._rows)

    def close(self) -> None:
        self._rows = []


def find_mysql_cli() -> Optional[str]:
    configured = os.environ.get("BDP_MYSQL_CLI", "").strip()
    if configured:
        direct = Path(configured)
        if direct.is_file():
            return str(direct)
        resolved = shutil.which(configured)
        if resolved and Path(resolved).is_file():
            return resolved

    found = shutil.which("mysql")
    if found and Path(found).is_file():
        return found

    if os.name == "nt":
        found_exe = shutil.which("mysql.exe")
        if found_exe and Path(found_exe).is_file():
            return found_exe
        for entry in os.environ.get("PATH", "").split(os.pathsep):
            if entry:
                cand = Path(entry) / "mysql.exe"
                if cand.is_file():
                    return str(cand)
    return None


def _build_doris_ssl_context(tls: bool, ca_cert: str) -> Optional[ssl.SSLContext]:
    if not tls and not ca_cert:
        return None
    if ca_cert:
        ca_path = Path(ca_cert)
        if not ca_path.is_file():
            raise FileNotFoundError(f"Doris CA certificate file not found: {ca_cert}")
        ctx = ssl.create_default_context(ssl.Purpose.SERVER_AUTH, cafile=str(ca_path))
    else:
        ctx = ssl.create_default_context(ssl.Purpose.SERVER_AUTH)
    ctx.minimum_version = ssl.TLSVersion.TLSv1_2
    ctx.verify_mode = ssl.CERT_REQUIRED
    return ctx


def open_doris_cursor(
    host: str,
    port: int,
    user: str,
    password: str,
    tls: bool = False,
    ca_cert: str = "",
) -> Optional[Any]:
    errors: List[str] = []
    ssl_ctx = _build_doris_ssl_context(tls=tls, ca_cert=ca_cert)

    # 1. Try PyMySQL if installed
    try:
        import pymysql  # type: ignore

        connect_kwargs: Dict[str, Any] = {
            "host": host,
            "port": port,
            "user": user,
            "password": password,
            "connect_timeout": 4,
            "read_timeout": 20,
            "autocommit": True,
        }
        if ssl_ctx is not None:
            connect_kwargs["ssl"] = ssl_ctx
        conn = pymysql.connect(**connect_kwargs)
        return conn.cursor()
    except ImportError:
        errors.append("PyMySQL module not installed")
    except Exception as exc:
        errors.append(f"PyMySQL connection failed: {redact_secret(str(exc), password)}")

    # 2. Fallback to mysql CLI connecting to Doris MySQL protocol port (9030)
    mysql_bin = find_mysql_cli()
    if mysql_bin:
        cursor = MysqlCliCursor(
            mysql_bin=mysql_bin,
            host=host,
            port=port,
            user=user,
            password=password,
            tls=tls,
            ca_cert=ca_cert,
        )
        try:
            cursor.execute("SELECT 1")
            return cursor
        except Exception as exc:
            errors.append(f"mysql CLI connection failed: {redact_secret(str(exc), password)}")
    else:
        errors.append("mysql CLI not found via BDP_MYSQL_CLI or PATH")

    raise ConnectionError(f"Unable to connect to Doris FE at {host}:{port} ({'; '.join(errors)})")


def _parse_env_bool(name: str) -> bool:
    return os.environ.get(name, "").strip().lower() in ("1", "true", "yes")


def main() -> int:
    parser = argparse.ArgumentParser(description="BDP Doris Offline Backfill Runner")
    parser.add_argument("--script-file", required=True, help="Path to generated 3-stage Python backfill script")
    parser.add_argument("--cutoff-ts", type=int, required=True, help="Unified cutoff timestamp T0 in epoch millis")
    parser.add_argument("--feature-version", type=int, default=None)
    parser.add_argument("--doris-host", default=os.environ.get("BDP_DORIS_FE_HOST", "localhost"))
    parser.add_argument("--doris-port", type=int, default=int(os.environ.get("BDP_DORIS_FE_QUERY_PORT", "9030")))
    parser.add_argument("--doris-user", default=os.environ.get("BDP_DORIS_USER", "root"))
    parser.add_argument(
        "--doris-password",
        default=None,
        help="Doris password (prefer BDP_DORIS_PASSWORD env var to avoid process cmdline exposure)",
    )
    parser.add_argument(
        "--doris-tls",
        action="store_true",
        default=_parse_env_bool("BDP_DORIS_TLS"),
        help="Require TLS 1.2+ connection to Doris FE MySQL port",
    )
    parser.add_argument(
        "--doris-ca-cert",
        default=os.environ.get("BDP_DORIS_CA_CERT", ""),
        help="Optional CA PEM file path to verify Doris FE TLS certificate",
    )
    parser.add_argument("--dry-run", action="store_true", help="Validate & generate SQL without executing against Doris")
    args = parser.parse_args()
    if args.feature_version is not None and args.feature_version <= 0:
        parser.error("--feature-version must be positive")

    doris_password = args.doris_password if args.doris_password is not None else os.environ.get("BDP_DORIS_PASSWORD", "")
    doris_tls = bool(args.doris_tls or args.doris_ca_cert)

    script_path = Path(args.script_file)
    source = script_path.read_text(encoding="utf-8")
    verify_script_safety(source)

    spec = importlib.util.spec_from_file_location("bdp_generated_backfill", str(script_path))
    if spec is None or spec.loader is None:
        raise RuntimeError(f"Unable to load backfill script from {script_path}")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    if args.feature_version is not None:
        module.AUTHORITATIVE_FEATURE_VERSION = args.feature_version
        if isinstance(getattr(module, "CONFIG_HEADER", None), dict):
            module.CONFIG_HEADER["feature_version"] = args.feature_version

    if not hasattr(module, "build_baseline_sql") or not hasattr(module, "execute_and_write_target"):
        raise ValueError("Generated script missing required build_baseline_sql or execute_and_write_target")

    cursor = None
    if not args.dry_run:
        try:
            cursor = open_doris_cursor(
                host=args.doris_host,
                port=args.doris_port,
                user=args.doris_user,
                password=doris_password,
                tls=doris_tls,
                ca_cert=args.doris_ca_cert,
            )
        except Exception as exc:
            err_msg = redact_secret(str(exc), doris_password)
            if not err_msg.startswith("Unable to connect to Doris FE"):
                err_msg = f"Unable to connect to Doris FE at {args.doris_host}:{args.doris_port}: {err_msg}"
            print(
                json.dumps(
                    {
                        "status": "FAILED",
                        "cutoff_ts": args.cutoff_ts,
                        "error": err_msg,
                    },
                    ensure_ascii=False,
                )
            )
            return 1

        if cursor is None:
            print(
                json.dumps(
                    {
                        "status": "FAILED",
                        "cutoff_ts": args.cutoff_ts,
                        "error": f"Unable to connect to Doris FE at {args.doris_host}:{args.doris_port}",
                    },
                    ensure_ascii=False,
                )
            )
            return 1

    try:
        result: Dict[str, Any] = module.execute_and_write_target(
            doris_cursor=cursor,
            cutoff_ts=args.cutoff_ts,
            dry_run=bool(args.dry_run),
        )
        if args.feature_version is not None and isinstance(result, dict):
            # Preserve explicit mismatches for the dispatcher's batch and row checks.
            result.setdefault("feature_version", args.feature_version)
            rows = result.get("baseline_rows")
            if isinstance(rows, list):
                for row in rows:
                    if isinstance(row, dict):
                        row.setdefault("feature_version", args.feature_version)
    except Exception as exc:
        sql_preview = module.build_baseline_sql(cutoff_ts=args.cutoff_ts)
        result = {
            "status": "FAILED",
            "cutoff_ts": args.cutoff_ts,
            "error": redact_secret(str(exc), doris_password),
            "sql": sql_preview,
        }
        print(json.dumps(result, ensure_ascii=False))
        return 1
    finally:
        if cursor is not None:
            try:
                cursor.close()
            except Exception:
                pass

    print(json.dumps(result, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except Exception as e:
        secret = os.environ.get("BDP_DORIS_PASSWORD", "")
        print(json.dumps({"status": "FAILED", "error": redact_secret(str(e), secret)}, ensure_ascii=False))
        sys.exit(1)
