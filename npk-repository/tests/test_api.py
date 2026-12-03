import importlib.util
import json
import tempfile
import threading
import unittest
from http.server import ThreadingHTTPServer
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import urlopen

SCRIPT = Path(__file__).resolve().parents[1] / "backend" / "server.py"
SPEC = importlib.util.spec_from_file_location("npk_server", SCRIPT)
npk_server = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(npk_server)


class NpkApiTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory()
        cls.index_path = Path(cls.temp.name) / "index.json"
        cls.index_path.write_text(json.dumps({
            "schemaVersion": 1,
            "repository": {"id": "nexora-official"},
            "packages": [{
                "name": "hello", "version": "1.0.0", "description": "Test package",
                "packageType": "data", "architecture": "any", "dependencies": [],
                "artifact": {"url": "https://example.invalid/hello.npk", "filename": "hello.npk", "size": 10, "sha256": "a" * 64}
            }]
        }), encoding="utf-8")
        npk_server.INDEX_PATH = cls.index_path
        cls.httpd = ThreadingHTTPServer(("127.0.0.1", 0), npk_server.Handler)
        cls.thread = threading.Thread(target=cls.httpd.serve_forever, daemon=True)
        cls.thread.start()
        cls.base = f"http://127.0.0.1:{cls.httpd.server_port}"

    @classmethod
    def tearDownClass(cls):
        cls.httpd.shutdown()
        cls.httpd.server_close()
        cls.thread.join(timeout=2)
        cls.temp.cleanup()

    def get_json(self, path):
        with urlopen(self.base + path, timeout=3) as response:
            return response.status, json.loads(response.read().decode("utf-8"))

    def test_health(self):
        status, payload = self.get_json("/health")
        self.assertEqual(status, 200)
        self.assertEqual(payload["status"], "ok")

    def test_index(self):
        status, payload = self.get_json("/api/v1/index")
        self.assertEqual(status, 200)
        self.assertEqual(payload["schemaVersion"], 1)

    def test_package_versions(self):
        status, payload = self.get_json("/api/v1/packages/hello")
        self.assertEqual(status, 200)
        self.assertEqual(payload["versions"][0]["version"], "1.0.0")

    def test_exact_package_version(self):
        status, payload = self.get_json("/api/v1/packages/hello/1.0.0")
        self.assertEqual(status, 200)
        self.assertEqual(payload["name"], "hello")

    def test_unknown_package_returns_404(self):
        with self.assertRaises(HTTPError) as error:
            urlopen(self.base + "/api/v1/packages/missing", timeout=3)
        self.assertEqual(error.exception.code, 404)


if __name__ == "__main__":
    unittest.main()
