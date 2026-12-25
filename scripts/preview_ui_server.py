#!/usr/bin/env python3
"""
Standalone Loopback-Only Static Preview Server for BDP platform-ui (127.0.0.1:18180).

Security & Isolation Guarantees:
  - Strictly binds ONLY to 127.0.0.1 (loopback); never binds 0.0.0.0 or opens public ports.
  - Serves built static assets from `platform-ui/dist` with SPA index.html fallback.
  - Strictly reverse-proxies ONLY `/api/*` paths to the local BDP API (`http://127.0.0.1:18080`).
  - Does NOT modify Tailscale, running platform-server, or Flink jobs.

Usage:
  python scripts/preview_ui_server.py --port 18180
"""
import argparse
import http.server
import mimetypes
import socketserver
import urllib.error
import urllib.request
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
DIST_DIR = REPO_ROOT / "platform-ui" / "dist"
DEFAULT_API_BASE = "http://127.0.0.1:18080"


class BdpPreviewHandler(http.server.BaseHTTPRequestHandler):
    api_base: str = DEFAULT_API_BASE
    ai_api_base: str | None = None
    dist_dir: Path = DIST_DIR

    def log_message(self, format: str, *args) -> None:
        # Keep stdout compact
        pass

    def _resolve_target_api_base(self) -> str:
        if self.ai_api_base and self.path.startswith("/api/v1/ai/"):
            return self.ai_api_base
        return self.api_base

    def _proxy_api(self) -> None:
        if not self.path.startswith("/api/"):
            self.send_error(403, "Only /api/* paths may be proxied")
            return

        target_base = self._resolve_target_api_base()
        target_url = f"{target_base.rstrip('/')}{self.path}"
        content_len = int(self.headers.get("Content-Length", "0") or "0")
        body = self.rfile.read(content_len) if content_len > 0 else None

        req = urllib.request.Request(target_url, data=body, method=self.command)
        if self.headers.get("Content-Type"):
            req.add_header("Content-Type", self.headers["Content-Type"])
        if self.headers.get("Accept"):
            req.add_header("Accept", self.headers["Accept"])
        if self.headers.get("Cookie"):
            req.add_header("Cookie", self.headers["Cookie"])

        try:
            with urllib.request.urlopen(req, timeout=60) as resp:
                resp_body = resp.read()
                self.send_response(resp.status)
                self.send_header("Content-Type", resp.headers.get("Content-Type", "application/json; charset=utf-8"))
                self.send_header("Content-Length", str(len(resp_body)))
                self.send_header("Cache-Control", "no-store")
                for cookie_val in resp.headers.get_all("Set-Cookie", []):
                    self.send_header("Set-Cookie", cookie_val)
                self.end_headers()
                self.wfile.write(resp_body)
        except urllib.error.HTTPError as e:
            err_body = e.read()
            self.send_response(e.code)
            self.send_header("Content-Type", e.headers.get("Content-Type", "application/json; charset=utf-8"))
            self.send_header("Content-Length", str(len(err_body)))
            for cookie_val in e.headers.get_all("Set-Cookie", []):
                self.send_header("Set-Cookie", cookie_val)
            self.end_headers()
            self.wfile.write(err_body)
        except Exception as ex:
            payload = f'{{"code":"PROXY_ERROR","message":"{str(ex)}","data":null}}'.encode("utf-8")
            self.send_response(502)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)

    def _serve_static(self) -> None:
        clean_path = self.path.split("?", 1)[0].split("#", 1)[0].lstrip("/")
        target = (self.dist_dir / clean_path).resolve() if clean_path else (self.dist_dir / "index.html").resolve()

        # Prevent directory traversal outside dist_dir
        try:
            target.relative_to(self.dist_dir.resolve())
        except ValueError:
            self.send_error(403, "Forbidden")
            return

        if not target.exists() or target.is_dir():
            target = (self.dist_dir / "index.html").resolve()
        if not target.exists():
            self.send_error(404, "Built UI not found. Run npm run build in platform-ui.")
            return

        data = target.read_bytes()
        mime, _ = mimetypes.guess_type(str(target))
        if not mime:
            mime = "application/octet-stream"
        if mime.startswith("text/") or mime in ("application/javascript", "application/json"):
            mime = f"{mime}; charset=utf-8"

        self.send_response(200)
        self.send_header("Content-Type", mime)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-cache" if target.name == "index.html" else "public, max-age=300")
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self) -> None:
        if self.path.startswith("/api/"):
            self._proxy_api()
        else:
            self._serve_static()

    def do_POST(self) -> None:
        if self.path.startswith("/api/"):
            self._proxy_api()
        else:
            self.send_error(405, "Method Not Allowed")

    def do_PUT(self) -> None:
        if self.path.startswith("/api/"):
            self._proxy_api()
        else:
            self.send_error(405, "Method Not Allowed")

    def do_DELETE(self) -> None:
        if self.path.startswith("/api/"):
            self._proxy_api()
        else:
            self.send_error(405, "Method Not Allowed")


class ThreadingLoopbackServer(socketserver.ThreadingMixIn, http.server.HTTPServer):
    daemon_threads = True
    allow_reuse_address = True


def main() -> None:
    parser = argparse.ArgumentParser(description="Loopback-only static preview + /api/* proxy for BDP platform-ui")
    parser.add_argument("--port", type=int, default=18180, help="Loopback port on 127.0.0.1 (default: 18180)")
    parser.add_argument("--api-base", type=str, default=DEFAULT_API_BASE, help="Local BDP API origin")
    parser.add_argument("--ai-api-base", type=str, default=None, help="Optional separate loopback origin for /api/v1/ai/*")
    parser.add_argument("--dist-dir", type=str, default=str(DIST_DIR), help="Static dist directory to serve")
    args = parser.parse_args()

    resolved_dist = Path(args.dist_dir)
    if not resolved_dist.is_absolute():
        resolved_dist = (REPO_ROOT / resolved_dist).resolve()
    if not resolved_dist.exists():
        raise SystemExit(f"ERROR: {resolved_dist} does not exist. Build platform-ui first.")

    BdpPreviewHandler.api_base = args.api_base
    BdpPreviewHandler.ai_api_base = args.ai_api_base
    BdpPreviewHandler.dist_dir = resolved_dist

    # Strictly loopback only (127.0.0.1) — never expose to LAN/public
    server = ThreadingLoopbackServer(("127.0.0.1", args.port), BdpPreviewHandler)
    ai_note = f", /api/v1/ai/* -> {args.ai_api_base}" if args.ai_api_base else ""
    print(f"BDP UI Preview listening on http://127.0.0.1:{args.port} (serving {resolved_dist}, /api/* -> {args.api_base}{ai_note})", flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
