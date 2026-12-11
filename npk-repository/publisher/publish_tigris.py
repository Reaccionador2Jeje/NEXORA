#!/usr/bin/env python3
"""Publish reviewed NPK v1 data archives to the private Tigris bucket."""
from __future__ import annotations
import argparse, hashlib, json, os, re, sys
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

MAX_BYTES = 64 * 1024 * 1024
NAME_RE = re.compile(r"^[a-z0-9][a-z0-9+.-]{1,63}$")
VERSION_RE = re.compile(r"^[0-9]+\.[0-9]+\.[0-9]+(?:[-+][0-9A-Za-z.-]+)?$")
API = "https://nexora-npk-api.cristopheriguaran-7.workers.dev"

def main():
    p = argparse.ArgumentParser()
    p.add_argument("--package", required=True)
    p.add_argument("--index", default="npk-repository/v1/index.json")
    p.add_argument("--bucket", default=os.environ.get("TIGRIS_BUCKET", "nexora-packages"))
    p.add_argument("--endpoint", default=os.environ.get("TIGRIS_ENDPOINT", "https://t3.storage.dev"))
    p.add_argument("--region", default=os.environ.get("TIGRIS_REGION", "auto"))
    a = p.parse_args()
    try:
        import boto3
        from botocore.config import Config
        from npk_repo import inspect_package, load_json, validate_index, write_index
        path = Path(a.package)
        record = inspect_package(path)
        if path.stat().st_size > MAX_BYTES: raise ValueError("package exceeds upload limit")
        key = f"packages/{record['name']}/{record['version']}/{path.name}"
        client = boto3.client("s3", endpoint_url=a.endpoint, region_name=a.region,
            aws_access_key_id=os.environ["TIGRIS_ACCESS_KEY_ID"],
            aws_secret_access_key=os.environ["TIGRIS_SECRET_ACCESS_KEY"],
            config=Config(signature_version="s3v4", s3={"addressing_style": "virtual"}))
        client.upload_file(str(path), a.bucket, key, ExtraArgs={"ContentType":"application/vnd.nexora.npk"})
        record["artifact"]["url"] = f"{API}/api/v1/artifacts/{record['name']}/{record['version']}"
        index_path = Path(a.index)
        index = load_json(index_path)
        validate_index(index)
        identity = (record["name"], record["version"])
        index["packages"] = [x for x in index["packages"] if (x.get("name"), x.get("version")) != identity]
        index["packages"].append(record)
        index["packages"].sort(key=lambda x: (x["name"], x["version"]))
        write_index(index_path, index)
        print(f"Uploaded s3://{a.bucket}/{key}")
        print(f"Updated catalogue: {index_path}")
    except Exception as exc:
        print(f"npk-tigris-publish: {exc}", file=sys.stderr)
        raise SystemExit(1)

if __name__ == "__main__": main()
