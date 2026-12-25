"""Standard-library BDP session client and shared live verification settings."""
import json
import os
import re
import subprocess
import sys
from http.cookiejar import CookieJar
from pathlib import Path
from urllib.error import HTTPError, URLError
from urllib.parse import unquote, urlsplit
from urllib.request import HTTPCookieProcessor, HTTPRedirectHandler, Request, build_opener

ROOT = Path(__file__).resolve().parents[1]
AUTH = "/api/v1/auth"
SENSITIVE = re.compile(
    r"password|passwd|secret|token|cookie|authorization|private.?key|api.?key"
    r"|\bbearer\b|\b(?:j?session(?:id)?|xsrf-token)\b",
    re.I,
)
CORE_FEATURES = ("user_currency_usd_withdraw_sum", "user_usd_withdraw_7d_stddev", "user_channel_withdraw_dod")


def redact_sensitive_text(text):
    """Treat a multi-line diagnostic as one unit, including folded headers and JSON."""
    value = str(text)
    decoded = unquote(value)
    if SENSITIVE.search(decoded) or re.search(r"bdp_att_|v1:|-----BEGIN", decoded, re.I):
        return "[redacted]"
    return value


def settings():
    """Process settings take precedence. Never source .env as a shell script."""
    values = {}
    path = ROOT / ".env"
    if path.is_file():
        for line in path.read_text(encoding="utf-8-sig").splitlines():
            key, sep, value = line.strip().removeprefix("export ").partition("=")
            if sep and key.strip().startswith("BDP_"):
                value = value.strip()
                if value[:1] in ('"', "'") and value.endswith(value[0]):
                    value = value[1:-1]
                values[key.strip()] = value
    values.update({k: v for k, v in os.environ.items() if k.startswith("BDP_")})
    return values


def _install_safe_parser_error(parser):
    def safe_error(message):
        text = str(message)
        if "unrecognized arguments:" in text:
            safe_msg = "unrecognized command-line arguments (note: plaintext password flags are unsupported; use --password-env)"
        else:
            safe_msg = re.sub(r"'[^']*'|\"[^\"]*\"", "'[redacted]'", text)
            safe_msg = redact_sensitive_text(safe_msg)
        parser.print_usage(sys.stderr)
        parser.exit(2, f"{parser.prog}: error: {safe_msg}\n")

    parser.error = safe_error


def add_client_options(parser, cfg):
    # argparse would otherwise accept --password as an abbreviation for --password-env
    # and echo unrecognized argument values back to stderr.
    parser.allow_abbrev = False
    _install_safe_parser_error(parser)
    parser.add_argument("--base-url", default=cfg.get("BDP_BASE_URL", "http://127.0.0.1:18080"))
    parser.add_argument("--environment", default=cfg.get("BDP_ENV", "default"))
    parser.add_argument("--username", default=cfg.get("BDP_VERIFY_USERNAME") or cfg.get("BDP_ADMIN_USERNAME") or "admin")
    parser.add_argument("--password-env", metavar="ENV_VAR_NAME",
                        help="Read the login password from this environment variable.")


def client_password(args, cfg):
    if args.password_env is not None:
        name = identifier(args.password_env)
        value = os.environ.get(name, cfg.get(name))
        if not value:
            raise ValueError("Selected password environment variable is empty or missing")
        return value
    return cfg.get("BDP_VERIFY_PASSWORD") or cfg.get("BDP_ADMIN_PASSWORD")


def identifier(name):
    if not re.fullmatch(r"[A-Za-z_][A-Za-z0-9_]*", name):
        raise ValueError("Invalid SQL identifier")
    return name


def sql_rows(cfg, sql, *, doris=True, timeout=45, binary_mode=False):
    """Run a batch on stdin. Never put SQL, credentials or server diagnostics in errors."""
    prefix = "BDP_DORIS_" if doris else "BDP_MYSQL_"
    exe = cfg.get("BDP_MYSQL_EXE", r"C:\mysql-9.7.1-winx64\bin\mysql.exe" if os.name == "nt" else "mysql")
    host = cfg.get(prefix + ("FE_HOST" if doris else "HOST"), "127.0.0.1")
    port = cfg.get(prefix + ("FE_QUERY_PORT" if doris else "PORT"), "9030" if doris else "3306")
    cmd = [exe, "--no-defaults", "--protocol=TCP", "-h", host, "-P", str(int(port)),
           "-u", cfg.get(prefix + "USER", "root"), "--batch", "--raw", "--skip-column-names",
           "--default-character-set=utf8mb4"]
    if not doris:
        if binary_mode:
            cmd.insert(2, "--no-login-paths")
            cmd.extend(["--binary-mode", "--local-infile=0", "--skip-reconnect"])
        cmd.append(identifier(cfg.get("BDP_MYSQL_DB", "bigdata_platform")))
    env = {key: value for key, value in os.environ.items() if not key.startswith("BDP_")}
    env["MYSQL_PWD"] = cfg.get(prefix + "PASSWORD", "")
    result = subprocess.run(cmd, env=env, input=sql, text=True, encoding="utf-8",
                            errors="replace", capture_output=True, timeout=timeout)
    if result.returncode:
        number = re.search(r"ERROR (\d+)", result.stderr)
        raise RuntimeError(("Doris" if doris else "MySQL") + " batch failed"
                           + (" " + number.group() if number else ""))
    return [tuple(line.split("\t")) for line in result.stdout.splitlines() if line]


class NoRedirect(HTTPRedirectHandler):
    # Never forward session headers or a login body to another origin.
    def redirect_request(self, *args, **kwargs):
        return None


class BdpApiClient:
    def __init__(self, base_url="http://127.0.0.1:18080", env_code="default"):
        url = urlsplit(base_url)
        if url.scheme not in ("http", "https") or not url.hostname or url.username is not None or url.query or url.fragment:
            raise ValueError("Expected an HTTP(S) base URL without credentials, query or fragment")
        self.base_url = base_url.rstrip("/")
        self.env_code = env_code
        self.jar = CookieJar()
        self.opener = build_opener(NoRedirect(), HTTPCookieProcessor(self.jar))
        self.auth_enabled = True
        self._sensitive = set()

    @property
    def csrf_token(self):
        for cookie in self.jar:
            if cookie.name == "XSRF-TOKEN" and not cookie.is_expired():
                return unquote(cookie.value)
        return None

    def _remember(self, data, sensitive=False):
        if isinstance(data, dict):
            for key, value in data.items():
                self._remember(value, sensitive or bool(SENSITIVE.search(str(key))))
        elif isinstance(data, (list, tuple)):
            for value in data:
                self._remember(value, sensitive)
        elif sensitive and data:
            self._sensitive.add(str(data))

    def _error(self, method, status, payload):
        error = payload if isinstance(payload, dict) else {}
        self._remember(error)
        code = error.get("code", "UNKNOWN")
        message = error.get("message", "No JSON error message")
        if not isinstance(code, str) or not re.fullmatch(r"[A-Za-z0-9_.-]+", code):
            code = "UNKNOWN"
        if not isinstance(message, str) or SENSITIVE.search(message) or "://" in message or "-----BEGIN" in message:
            message = "[redacted]"
        for value in sorted(self._sensitive, key=len, reverse=True):
            message = message.replace(value, "[redacted]")
            code = code.replace(value, "[redacted]")
        message = redact_sensitive_text(message)
        code = redact_sensitive_text(code)
        return RuntimeError(f"{method} HTTP {status} code={code} message={' '.join(message.split())[:300]}")

    def request(self, method, path, body=None, env_code=None, include_csrf=True,
                extra_headers=None, expected_status=None, timeout=45):
        if not path.startswith("/") or path.startswith("//"):
            raise ValueError("Expected an API path")
        method = method.upper()
        self._remember(body)
        self._remember(extra_headers)
        if self.csrf_token:
            self._sensitive.add(self.csrf_token)
        data = None if body is None else json.dumps(body, ensure_ascii=False, allow_nan=False).encode("utf-8")
        headers = {"Accept": "application/json", "X-BDP-Environment": env_code or self.env_code}
        if data is not None:
            headers["Content-Type"] = "application/json"
        if include_csrf and self.csrf_token:
            headers["X-XSRF-TOKEN"] = self.csrf_token
        headers.update(extra_headers or {})
        req = Request(self.base_url + path, data=data, headers=headers, method=method)
        try:
            response = self.opener.open(req, timeout=timeout)
        except HTTPError as error:
            response = error
        except (URLError, OSError) as error:
            raise RuntimeError(f"{method} transport failed ({type(error).__name__})") from None
        with response:
            status, response_headers = response.status, response.headers
            raw = response.read()
        self._sensitive.update(c.value for c in self.jar if c.value)
        try:
            payload = json.loads(raw) if raw else {}
        except (ValueError, UnicodeError):
            payload = {}
            if 200 <= status < 300:
                raise self._error(method, status, payload) from None
        expected = (expected_status,) if isinstance(expected_status, int) else expected_status
        if expected is not None and status not in expected:
            raise self._error(method, status, payload)
        return status, payload, response_headers

    def api(self, method, path, body=None, **kwargs):
        """Require an ApiResponse success envelope and return only its data."""
        status, payload, _ = self.request(method, "/api/v1" + path, body, expected_status=200, **kwargs)
        if not isinstance(payload, dict) or payload.get("code") != "OK" or "data" not in payload:
            raise self._error(method, status, payload)
        return payload["data"]

    def login(self, username, password):
        status, payload, _ = self.request("GET", AUTH + "/me", expected_status=(200, 401))
        user = payload.get("data", payload) if isinstance(payload, dict) else None
        if (status == 200 and isinstance(user, dict) and user.get("authEnabled") is False
                and payload.get("code", "OK") == "OK"):
            self.auth_enabled = False
            return user
        self.auth_enabled = True
        if not password:
            raise RuntimeError("Login requires BDP_VERIFY_PASSWORD or BDP_ADMIN_PASSWORD")
        _, bootstrap, _ = self.request("GET", AUTH + "/csrf", expected_status=200)
        if not isinstance(bootstrap, dict) or bootstrap.get("code", "OK") != "OK":
            raise self._error("GET", 200, bootstrap)
        old = self.csrf_token
        if not old:
            raise RuntimeError("CSRF bootstrap cookie missing")
        user = self.api("POST", "/auth/login", {"username": username, "password": password})
        if not isinstance(user, dict) or user.get("username") != username or not self.csrf_token or self.csrf_token == old:
            raise RuntimeError("Login identity or CSRF rotation check failed")
        return user

    def logout(self):
        if self.auth_enabled:
            status, payload, _ = self.request("POST", AUTH + "/logout", expected_status=(200, 204))
            if status == 200 and payload.get("code", "OK") != "OK":
                raise self._error("POST", status, payload)
        self._sensitive.clear()
