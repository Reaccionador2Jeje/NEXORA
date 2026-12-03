#!/usr/bin/env python3
"""Validate and publish NEXORA NPK v1 packages."""
from __future__ import annotations

import argparse
import hashlib
import json
import re
import shutil
import subprocess
import sys
import zipfile
from datetime import datetime, timezone
from pathlib import Path, PurePosixPath
from typing import Any

MAX_ARCHIVE_BYTES = 64 * 1024 * 1024
MAX_EXPANDED_BYTES = 256 * 1024 * 1024
MAX_ENTRIES = 2048
NAME_RE = re.compile(r"^[a-z0-9][a-z0-9+.-]{1,63}$")
VERSION_RE = re.compile(r"^[0-9]+\.[0-9]+\.[0-9]+(?:[-+][0-9A-Za-z.-]+)?$")
SHA256_RE = re.compile(r"^[a-f0-9]{64}$")


def fail(message: str) -> None:
    raise ValueError(message)


def load_json(path: Path) -> dict[str, Any]:
    try:
        value = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        fail(f"cannot read JSON file {path}: {exc}")
    if not isinstance(value, dict):
        fail(f"{path}: top-level JSON value must be an object")
    return value


def inspect_package(path: Path) -> dict[str, Any]:
    if not path.is_file() or path.suffix.lower() != ".npk":
        fail("package must be an existing .npk file")
    size = path.stat().st_size
    if size <= 0 or size > MAX_ARCHIVE_BYTES:
        fail(f"package size must be between 1 byte and {MAX_ARCHIVE_BYTES} bytes")

    try:
        with zipfile.ZipFile(path) as archive:
            infos = archive.infolist()
            if len(infos) > MAX_ENTRIES:
                fail(f"archive has more than {MAX_ENTRIES} entries")
            expanded = 0
            names: set[str] = set()
            for info in infos:
                raw = info.filename
                member = PurePosixPath(raw)
                if raw.startswith("/") or "\\" in raw or any(part in ("", ".", "..") for part in member.parts):
                    fail(f"unsafe archive path: {raw}")
                if member.is_absolute() or (member.parts and ":" in member.parts[0]):
                    fail(f"absolute archive path is not allowed: {raw}")
                if raw in names:
                    fail(f"duplicate archive entry: {raw}")
                names.add(raw)
                mode = (info.external_attr >> 16) & 0xFFFF
                if (mode & 0o170000) == 0o120000:
                    fail(f"symbolic links are not allowed: {raw}")
                if info.flag_bits & 0x1:
                    fail("encrypted ZIP entries are not supported")
                expanded += info.file_size
                if expanded > MAX_EXPANDED_BYTES:
                    fail("expanded archive exceeds the repository safety limit")

            manifest_name = "nexora-package.json"
            if manifest_name not in names:
                fail("archive is missing nexora-package.json at its root")
            if not any(name.startswith("payload/") and not name.endswith("/") for name in names):
                fail("archive must contain at least one file under payload/")

            manifest = json.loads(archive.read(manifest_name).decode("utf-8"))
    except (zipfile.BadZipFile, UnicodeDecodeError, json.JSONDecodeError, OSError) as exc:
        fail(f"invalid NPK archive: {exc}")

    if not isinstance(manifest, dict):
        fail("package manifest must be a JSON object")
    for field in ("name", "version", "description"):
        if not isinstance(manifest.get(field), str) or not manifest[field].strip():
            fail(f"manifest field '{field}' is required")
    if not NAME_RE.fullmatch(manifest["name"]):
        fail("manifest name contains unsupported characters")
    if not VERSION_RE.fullmatch(manifest["version"]):
        fail("manifest version must use MAJOR.MINOR.PATCH")
    if len(manifest["description"]) > 500:
        fail("manifest description is longer than 500 characters")

    dependencies = manifest.get("dependencies", [])
    if not isinstance(dependencies, list):
        fail("manifest dependencies must be an array")
    normalized_dependencies = []
    for dependency in dependencies:
        if not isinstance(dependency, dict) or not isinstance(dependency.get("name"), str) or not isinstance(dependency.get("version"), str):
            fail("each dependency must contain string name and version fields")
        if not NAME_RE.fullmatch(dependency["name"]):
            fail("dependency name contains unsupported characters")
        normalized_dependencies.append({"name": dependency["name"], "version": dependency["version"]})

    architecture = manifest.get("architecture", "any")
    if architecture not in ("any", "arm64", "x86_64"):
        fail("architecture must be any, arm64, or x86_64")
    package_type = manifest.get("type", "data")
    if package_type != "data":
        fail("NPK v1 remote repository currently accepts data packages only")

    digest = hashlib.sha256(path.read_bytes()).hexdigest()
    return {
        "name": manifest["name"],
        "version": manifest["version"],
        "description": manifest["description"],
        "packageType": "data",
        "architecture": architecture,
        "dependencies": normalized_dependencies,
        "artifact": {
            "filename": path.name,
            "size": size,
            "sha256": digest,
        },
    }


def validate_index(index: dict[str, Any]) -> None:
    if index.get("schemaVersion") != 1:
        fail("unsupported repository schemaVersion (expected 1)")
    repository = index.get("repository")
    if not isinstance(repository, dict):
        fail("repository metadata is required")
    for field in ("id", "name", "description", "maintainer", "homepage", "indexUrl"):
        if not isinstance(repository.get(field), str) or not repository[field].strip():
            fail(f"repository.{field} is required")
    for field in ("homepage", "indexUrl"):
        if not repository[field].startswith("https://"):
            fail(f"repository.{field} must use HTTPS")
    security = index.get("security")
    if not isinstance(security, dict) or security.get("packageChecksum") != "SHA-256":
        fail("security.packageChecksum must be SHA-256")
    if security.get("signaturesRequired") is True and security.get("metadataSignature") != "Ed25519":
        fail("signaturesRequired needs configured Ed25519 metadata signatures")
    packages = index.get("packages")
    if not isinstance(packages, list):
        fail("packages must be an array")

    seen: set[tuple[str, str]] = set()
    for package in packages:
        if not isinstance(package, dict):
            fail("each package entry must be an object")
        name, version = package.get("name"), package.get("version")
        if not isinstance(name, str) or not NAME_RE.fullmatch(name):
            fail("package name is invalid")
        if not isinstance(version, str) or not VERSION_RE.fullmatch(version):
            fail(f"{name}: package version is invalid")
        key = (name, version)
        if key in seen:
            fail(f"duplicate package version: {name} {version}")
        seen.add(key)
        for field in ("description",):
            if not isinstance(package.get(field), str) or not package[field].strip():
                fail(f"{name}: {field} is required")
        if package.get("packageType") != "data":
            fail(f"{name}: only data packages are accepted by NPK v1")
        if package.get("architecture") not in ("any", "arm64", "x86_64"):
            fail(f"{name}: unsupported architecture")
        if not isinstance(package.get("dependencies"), list):
            fail(f"{name}: dependencies must be an array")
        artifact = package.get("artifact")
        if not isinstance(artifact, dict):
            fail(f"{name}: artifact metadata is required")
        if not isinstance(artifact.get("url"), str) or not artifact["url"].startswith("https://"):
            fail(f"{name}: artifact URL must use HTTPS")
        if not isinstance(artifact.get("filename"), str) or not artifact["filename"].endswith(".npk"):
            fail(f"{name}: artifact filename must end in .npk")
        if not isinstance(artifact.get("size"), int) or not 1 <= artifact["size"] <= MAX_ARCHIVE_BYTES:
            fail(f"{name}: artifact size is outside supported limits")
        if not isinstance(artifact.get("sha256"), str) or not SHA256_RE.fullmatch(artifact["sha256"]):
            fail(f"{name}: SHA-256 digest is invalid")


def write_index(path: Path, index: dict[str, Any]) -> None:
    index["generatedAt"] = datetime.now(timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")
    validate_index(index)
    path.write_text(json.dumps(index, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def command_publish(args: argparse.Namespace) -> None:
    package_path = Path(args.package).resolve()
    record = inspect_package(package_path)
    repo = args.repo
    if not re.fullmatch(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+", repo):
        fail("--repo must use OWNER/REPOSITORY format")
    tag = f"npk-{record['name']}-{record['version']}"
    if not shutil.which("gh"):
        fail("GitHub CLI 'gh' is required; authenticate it before publishing")
    view = subprocess.run(["gh", "release", "view", tag, "--repo", repo], capture_output=True, text=True)
    if view.returncode == 0:
        upload = subprocess.run(["gh", "release", "upload", tag, str(package_path), "--repo", repo, "--clobber"], capture_output=True, text=True)
        if upload.returncode:
            fail(upload.stderr.strip() or "GitHub Release asset upload failed")
    else:
        create = subprocess.run(["gh", "release", "create", tag, str(package_path), "--repo", repo, "--title", f"NPK {record['name']} {record['version']}", "--notes", f"NEXORA data package {record['name']} version {record['version']}. SHA-256 is published in the repository index."])
        if create.returncode:
            fail("could not create GitHub Release; check gh authentication and repository permissions")

    asset_url = f"https://github.com/{repo}/releases/download/{tag}/{package_path.name}"
    record["artifact"]["url"] = asset_url
    index_path = Path(args.index)
    index = load_json(index_path)
    validate_index(index)
    identity = (record["name"], record["version"])
    index["packages"] = [p for p in index["packages"] if (p.get("name"), p.get("version")) != identity]
    index["packages"].append(record)
    index["packages"].sort(key=lambda p: (p["name"], p["version"]))
    write_index(index_path, index)
    print(f"Published asset: {asset_url}")
    print(f"Updated index: {index_path}")
    print("Review and commit the index file to publish repository metadata.")


def main() -> int:
    parser = argparse.ArgumentParser(description="NEXORA NPK repository publisher")
    sub = parser.add_subparsers(dest="command", required=True)

    check = sub.add_parser("check-package", help="validate a local NPK v1 archive")
    check.add_argument("package")
    check.set_defaults(func=lambda a: print(json.dumps(inspect_package(Path(a.package)), indent=2)))

    validate = sub.add_parser("validate-index", help="validate the repository index")
    validate.add_argument("--index", required=True)
    validate.set_defaults(func=lambda a: (validate_index(load_json(Path(a.index))), print("Repository index: valid")))

    publish = sub.add_parser("publish", help="upload a package to GitHub Releases and update index JSON")
    publish.add_argument("--package", required=True)
    publish.add_argument("--repo", required=True)
    publish.add_argument("--index", required=True)
    publish.set_defaults(func=command_publish)

    args = parser.parse_args()
    try:
        args.func(args)
    except (ValueError, OSError, subprocess.SubprocessError) as exc:
        print(f"npk-repo: error: {exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
