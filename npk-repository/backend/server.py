#!/usr/bin/env python3
"""Read-only HTTP API for the NEXORA NPK repository."""
from __future__ import annotations

import json
import os
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import unquote, urlparse

ROOT = Path(__file__).resolve().parents[1]
INDEX_PATH = Path(os.environ.get("NPK_REPOSITORY_INDEX", ROOT / "v1" / "index.json"))
HOST = os.environ.get("HOST", "0.0.0.0")
PORT = int(os.environ.get("PORT", "8080"))


def read_index() -> dict:
    data = json.loads(INDEX_PATH.read_text(encoding="utf-8"))
    if data.get("schemaVersion") != 1 or not isinstance(data.get("packages"), list):
        raise ValueError("repository index is invalid")
    return data


class Handler(BaseHTTPRequestHandler):
    server_version = "NEXORA-NPK-Repository/0.1"

    def send_json(self, payload: dict, status: int = 200) -> None:
        body = json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "public, max-age=60")
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.end_headers()
        self.wfile.write(body)

    def do_OPTIONS(self) -> None:
        self.send_response(204)
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Access-Control-Allow-Methods", "GET, OPTIONS")
        self.send_header("Access-Control-Allow-Headers", "Accept, Content-Type")
        self.end_headers()

    def do_GET(self) -> None:
        route = unquote(urlparse(self.path).path)
        try:
            if route == "/health":
                self.send_json({"status": "ok", "service": "nexora-npk-repository", "apiVersion": 1})
                return
            if route == "/api/v1/index":
                self.send_json(read_index())
                return
            parts = route.strip("/").split("/")
            if len(parts) in (4, 5) and parts[:3] == ["api", "v1", "packages"]:
                name = parts[3]
                if not name or "/" in name or name in (".", ".."):
                    self.send_json({"error": "invalid package name"}, 400)
                    return
                index = read_index()
                matches = [p for p in index["packages"] if p.get("name") == name]
                if len(parts) == 5:
                    matches = [p for p in matches if p.get("version") == parts[4]]
                    if not matches:
                        self.send_json({"error": "package version not found"}, 404)
                        return
                    self.send_json(matches[0])
                    return
                if not matches:
                    self.send_json({"error": "package not found", "name": name}, 404)
                    return
                matches.sort(key=lambda p: p.get("version", ""), reverse=True)
                self.send_json({"name": name, "versions": matches})
                return
            self.send_json({"error": "not found"}, 404)
        except (OSError, json.JSONDecodeError, ValueError) as exc:
            self.send_json({"error": "repository index unavailable", "detail": str(exc)}, 503)

    def log_message(self, fmt: str, *args: object) -> None:
        print(f"npk-api: {self.address_string()} - {fmt % args}", flush=True)


if __name__ == "__main__":
    print(f"NPK repository API listening on {HOST}:{PORT}", flush=True)
    ThreadingHTTPServer((HOST, PORT), Handler).serve_forever()
