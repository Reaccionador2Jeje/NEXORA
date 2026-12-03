#!/usr/bin/env python3
"""Fail closed if Kconfig silently drops a required NEXORA runtime option."""
from pathlib import Path
import sys

config = Path(sys.argv[1]).read_text(encoding="utf-8")
required = [
    "BR2_aarch64",
    "BR2_TOOLCHAIN_BUILDROOT_MUSL",
    "BR2_TARGET_ROOTFS_TAR",
    "BR2_PACKAGE_BUSYBOX",
    "BR2_PACKAGE_BUSYBOX_SHOW_OTHERS",
    "BR2_PACKAGE_BASH",
    "BR2_PACKAGE_COREUTILS",
    "BR2_PACKAGE_FINDUTILS",
    "BR2_PACKAGE_GREP",
    "BR2_PACKAGE_SED",
    "BR2_PACKAGE_GAWK",
    "BR2_PACKAGE_TAR",
    "BR2_PACKAGE_GIT",
    "BR2_PACKAGE_LIBCURL_CURL",
    "BR2_PACKAGE_PYTHON3",
    "BR2_PACKAGE_OPENSSH",
]
missing = [key for key in required if f"{key}=y" not in config]
if missing:
    print("NEXORA runtime configuration is missing required upstream packages:")
    print("\n".join(f" - {key}" for key in missing))
    raise SystemExit(1)
print(f"Validated {len(required)} required AArch64/musl runtime selections.")
