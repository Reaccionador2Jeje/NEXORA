# NEXORA Mobile Runtime (NMR)

NMR is the native Android runtime for NEXORA. It runs inside the NEXORA Android application's own process and private app storage. NMR itself has no guest runtime dependency. Standard Android ARM64 builds can separately launch Ubuntu via PRoot with `install-ubuntu`, `ubuntu-status` and `ubuntu`. Test persistence by creating a file in /root, exiting Bash and reopening Ubuntu. Use :interrupt for Ctrl+C.

## Architecture

- **NMR Core:** Android-native command dispatcher and app-private filesystem workspace.
- **NEXORA TTY:** a full-screen, black, monospace console with a single shell prompt. It has no toolbar, side drawer, shortcut rail, cards, or graphical desktop controls.
- **NEXORA Shell:** the terminal frontend sends built-in commands to NMR and keeps command output in a scrollable terminal buffer.
- **NPK:** the first NEXORA package manager. It installs and removes versioned package payloads in the NEXORA prefix.
- **NEXORA Prefix:** `files/nexora-runtime/prefix`, with package payloads stored under `packages/<name>/<version>`.
- **Optional VM:** QEMU/Ubuntu remains an optional separate feature. It is not the default shell or a dependency of NMR.

## Current commands

```text
runtime
help
pwd
ls [path]
cd [path]
mkdir <path>
touch <file>
cat <file>
echo <text>
whoami
uname
env
pkg list
pkg install <file.npk>
pkg info <name>
pkg remove <name>
```

The initial workspace is isolated to the app-private `nexora-runtime` directory. Path canonicalization prevents built-in filesystem commands and package extraction from escaping that workspace.

## NPK archive format (v1)

An NPK is a ZIP archive with this structure:

```text
hello.npk
├── nexora-package.json
└── payload/
    └── share/
        └── hello/
            └── README.txt
```

Manifest example:

```json
{
  "name": "hello",
  "version": "1.0.0",
  "description": "Example NEXORA data package"
}
```

Run `npk-import` in the TTY to open Android's system file picker for a local `.npk` archive. The app copies it into the private `packages-inbox` directory and installs it. Run `folder-connect` to grant access to a shared Android folder through the system picker. Alternatively, place the archive in the NEXORA home directory and run:

```text
pkg install hello.npk
pkg list
pkg info hello
pkg remove hello
```

Package names and versions are validated. Archive entries with absolute paths or parent-directory traversal are rejected. Payload files are staged before being moved into the package prefix. The Android import flow and extractor cap the archive size at 64 MiB; extraction also limits the number of entries and total expanded payload size.

## Execution model and limitations

NMR v1 executes built-in NEXORA commands directly in the Android app process. NPK v1 installs package data/resources; it does **not** execute arbitrary Linux ELF binaries, shell scripts, or APKs. Android's application sandbox and executable-loading rules mean that a portable package ABI must be designed before third-party executable packages are enabled.

Future work:
1. Connect the shared Rust command engine through JNI.
2. Define a versioned NEXORA package manifest, repository index, signatures, checksums, and dependency metadata.
3. Add a controlled portable execution target (for example, a NEXORA/WASM module ABI) rather than pretending an Android app can run every Linux binary.
4. Add repository sync, package search, update, and rollback.
5. Add storage-provider access through Android's Storage Access Framework with explicit user permission.

## Security boundaries

- No root access is requested.
- No host shell is invoked by NMR.
- Built-in paths are constrained to the private runtime workspace.
- NPK archives are checked for path traversal before extraction.
- Network repository installation and executable package loading are not enabled in NPK v1. The repository service is currently a development bootstrap; NMR must not install from it until Ed25519 signatures and a pinned trust key are implemented.
- Android system pickers are invoked only by explicit TTY commands (`npk-import` and `folder-connect`); no in-app graphical menu is required.

## Standard ARM64 startup

On first launch choose Install Ubuntu or stay in NMR. The archive downloads only after consent. After installation the app opens Bash automatically. Use exit to return to NMR or :nmr to stop an unresponsive session. From NMR, use startup nmr or startup ubuntu to persist a choice. A missing rootfs or failed startup leaves NMR accessible. F-Droid starts in NMR.

Smoke test: install, create ~/check in Bash, exit, reopen and verify the file, switch to startup nmr and reopen. Test recovery by running sleep 60 and entering :nmr. Verify that startup ubuntu restores automatic login.
