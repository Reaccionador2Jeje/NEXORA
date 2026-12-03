import importlib.util
import json
import tempfile
import unittest
import zipfile
from pathlib import Path

SCRIPT = Path(__file__).resolve().parents[1] / "publisher" / "npk_repo.py"
SPEC = importlib.util.spec_from_file_location("npk_repo", SCRIPT)
npk_repo = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(npk_repo)


class NpkRepositoryTests(unittest.TestCase):
    def test_bootstrap_index_is_valid(self):
        path = Path(__file__).resolve().parents[1] / "v1" / "index.json"
        npk_repo.validate_index(npk_repo.load_json(path))

    def test_rejects_duplicate_versions(self):
        index = npk_repo.load_json(Path(__file__).resolve().parents[1] / "v1" / "index.json")
        entry = {
            "name": "hello", "version": "1.0.0", "description": "Test",
            "packageType": "data", "architecture": "any", "dependencies": [],
            "artifact": {"url": "https://example.invalid/hello.npk", "filename": "hello.npk", "size": 12, "sha256": "a" * 64}
        }
        index["packages"] = [entry, dict(entry)]
        with self.assertRaises(ValueError):
            npk_repo.validate_index(index)

    def test_rejects_non_https_artifact(self):
        index = npk_repo.load_json(Path(__file__).resolve().parents[1] / "v1" / "index.json")
        index["packages"] = [{
            "name": "hello", "version": "1.0.0", "description": "Test",
            "packageType": "data", "architecture": "any", "dependencies": [],
            "artifact": {"url": "http://example.invalid/hello.npk", "filename": "hello.npk", "size": 12, "sha256": "a" * 64}
        }]
        with self.assertRaises(ValueError):
            npk_repo.validate_index(index)

    def test_inspects_valid_npk_archive(self):
        with tempfile.TemporaryDirectory() as temp:
            package = Path(temp) / "hello.npk"
            with zipfile.ZipFile(package, "w") as archive:
                archive.writestr("nexora-package.json", json.dumps({"name": "hello", "version": "1.0.0", "description": "Test data"}))
                archive.writestr("payload/share/hello/README.txt", "hello")
            record = npk_repo.inspect_package(package)
            self.assertEqual(record["name"], "hello")
            self.assertEqual(record["packageType"], "data")
            self.assertEqual(len(record["artifact"]["sha256"]), 64)

    def test_rejects_archive_path_traversal(self):
        with tempfile.TemporaryDirectory() as temp:
            package = Path(temp) / "bad.npk"
            with zipfile.ZipFile(package, "w") as archive:
                archive.writestr("nexora-package.json", json.dumps({"name": "badpkg", "version": "1.0.0", "description": "Bad"}))
                archive.writestr("payload/../escape.txt", "no")
            with self.assertRaises(ValueError):
                npk_repo.inspect_package(package)


if __name__ == "__main__":
    unittest.main()
