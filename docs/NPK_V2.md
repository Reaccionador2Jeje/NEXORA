# NPK v2 — Executable package format

NPK v2 is the executable-package format used by the `npk` command in NEXORA.
It is separate from the NPK v1 data-only format; v1 packages remain readable by
the existing repository tooling and are not silently treated as executable.

## Archive layout

An NPK v2 package is a ZIP archive with this layout:

```text
hello-nexora.npk
├── nexora-package.json
└── payload/
    └── usr/
        └── local/
            └── bin/
                └── hello-nexora
```

Example `nexora-package.json`:

```json
{
  "schema_version": 2,
  "name": "hello-nexora",
  "version": "1.0.0",
  "description": "A small NEXORA example program",
  "package_type": "program",
  "target": "linux-aarch64",
  "executables": [
    "usr/local/bin/hello-nexora"
  ]
}
```

All paths in `executables` are relative to `payload/`. Executable files must
also have the executable bit set in the ZIP Unix mode metadata.

## Runtime targets

- `any`: architecture-independent files, such as documentation or data.
- `linux-x86_64`: native Linux x86-64 executable.
- `linux-aarch64`: native Linux ARM64 executable.
- `android-aarch64`: Android ARM64 executable built for Android's Bionic ABI.
- `wasm32-wasip1`: reserved for the future NEXORA WASM runtime; rejected by
  the current installer until that runtime is available.

A Linux/glibc executable is not an Android executable. Publishers must build
separate artifacts for Linux and Android targets.

## Building packages

A package source directory contains the manifest and a `payload/` directory.
The packer reads the manifest, validates executable paths, preserves file
permissions, and marks every manifest-declared executable as executable in the
archive:

```sh
npk pack ./my-package ./my-package-1.0.0.npk
npk verify ./my-package-1.0.0.npk
```

The repository includes a first Android ARM64 example at
`examples/npk/hello-nexora-android`. It is a small `/system/bin/sh` program,
not a Linux/glibc binary. Build it from the repository root with:

```sh
cargo run -p nexora-cli --bin npk -- pack examples/npk/hello-nexora-android ./hello-nexora-1.0.0-android-aarch64.npk
```

## Commands

```sh
npk verify ./hello-nexora.npk
npk install ./hello-nexora.npk
npk list
npk info hello-nexora
npk files hello-nexora
hello-nexora
npk remove hello-nexora
npk root
```

The NEXORA terminal also accepts the same commands as `npk <command>`.

## Installation prefix

The manager never writes to the host's system directories. It uses
`NEXORA_PREFIX` when set, otherwise:

- Linux/macOS: `~/.local/share/nexora/prefix`
- Windows: `%LOCALAPPDATA%/NEXORA/prefix`

On Android, the Android app must set `NEXORA_PREFIX` to its private runtime
prefix. The logical `usr/local/bin` path is therefore inside that prefix, not
the Android host filesystem.

Installed package files are recorded in
`var/lib/npk/installed.json`; `npk remove` only removes files recorded for
that package.

## Safety limits and current scope

The local installer rejects path traversal, absolute paths, symbolic links,
unexpected archive entries, unsupported package targets, duplicate package
installs, and file collisions. Archive size is limited to 64 MiB, expanded
payload to 256 MiB, and entries to 2,048. Installation is unprivileged.

This first implementation supports local NPK v2 building, verification, installation,
listing, inspection, execution lookup, and removal. Remote repository syncing,
dependency resolution, package signatures, and automatic upgrades are not
enabled yet. Do not distribute production packages until repository signatures
and a pinned trusted public key are implemented. The existing v1 repository
currently accepts data-only packages and must be upgraded separately before it
can publish v2 executable artifacts.
