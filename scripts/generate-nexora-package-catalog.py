#!/usr/bin/env python3
"""Index real upstream Buildroot target package recipes without claiming they are built."""
from pathlib import Path
import json
import re
import sys

root = Path(sys.argv[1])
out = Path(sys.argv[2])
packages = []
for recipe in sorted((root / "package").glob("*/*.mk")):
    package_dir = recipe.parent.name
    stem = recipe.stem
    if stem != package_dir:
        continue
    source = recipe.read_text(encoding="utf-8", errors="replace")
    macros = sorted(set(re.findall(r"\$\(eval \$\(([^)]+)-package\)\)", source)))
    target_recipe = any(macro in {
        "generic", "autotools", "cmake", "cargo", "python", "meson",
        "qmake", "waf", "go", "luarocks", "perl", "kconfig"
    } for macro in macros)
    if not target_recipe:
        continue
    upper = re.sub(r"[^A-Za-z0-9]", "_", package_dir).upper()
    def variable(suffix):
        match = re.search(
            rf"^{re.escape(upper)}_{suffix}\s*[:?+]?=\s*(.*?)\s*$",
            source, re.MULTILINE
        )
        value = match.group(1).strip().strip('"') if match else None
        return value if value and "$(" not in value else None
    packages.append({
        "name": package_dir,
        "recipe": recipe.relative_to(root).as_posix(),
        "version": variable("VERSION"),
        "source": variable("SITE"),
        "license": variable("LICENSE"),
        "state": "source-recipe-catalogued-not-built",
        "architectures": ["aarch64"],
        "libc": "musl"
    })
out.parent.mkdir(parents=True, exist_ok=True)
out.write_text(json.dumps({
    "schemaVersion": 1,
    "repository": "NEXORA upstream source catalog",
    "buildSystem": "Buildroot recipes; not a distribution rootfs",
    "packageCount": len(packages),
    "packages": packages
}, indent=2) + "\n", encoding="utf-8")
print(f"Indexed {len(packages)} real target package recipes from {root / 'package'}.")
