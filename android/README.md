# NEXORA Android

Native Android TTY frontend for the independent NEXORA Linux userspace.

## Current architecture

- Android app UI: pure TTY terminal.
- Bootstrap workspace: app-private files and NPK workspace management.
- Linux userspace target: AArch64 Linux ABI with musl libc.
- Runtime build: `../scripts/build-nexora-runtime.sh`.
- Package source catalog: generated from real upstream Buildroot package recipes.
- Guest distribution images, Ubuntu cloud disks, QEMU VM provisioning and distro-based fallbacks are retired.

## Build the NEXORA userspace

From the repository root:

```bash
bash scripts/build-nexora-runtime.sh
```

The build creates `artifacts/nexora-runtime-aarch64/` containing the NEXORA rootfs archive, selected package lock, upstream source catalog, build information and SHA-256 checksums.

Buildroot is used only as a reproducible cross-build and upstream package integration framework. NEXORA does not import a Buildroot distribution image or another distribution's root filesystem.

## Import the built rootfs into the Android app

1. Download the `nexora-runtime-aarch64` artifact from the successful **Build NEXORA Runtime** Actions run.
2. Extract the artifact ZIP and locate its `rootfs.tar` file.
3. In the NEXORA TTY, run `rootfs-import` and select that `rootfs.tar`.
4. Run `runtime-status` to confirm the archive passed NEXORA identity, BusyBox and AArch64 musl-loader checks.

The importer validates archive paths and size limits, writes to a temporary file, and only replaces the active archive after validation. It does not extract or execute the root filesystem.

## Android execution status

The rootfs build and Android ELF execution are separate milestones. Android app sandbox rules can prevent ordinary Linux ELF programs from running from app-private writable storage. NEXORA will only expose full Linux command execution after its native execution backend passes tests on physical ARM64 Android devices.

The small Kotlin workspace shell is explicitly a bootstrap workspace, not a substitute for GNU/Linux. The app must not claim that a package is installed or a Linux command ran unless the real upstream executable was installed and executed.

## Android builds

Open this directory in Android Studio with JDK 17 and Android SDK Platform 35, or use the repository's Android CI workflow. The `standard` and `fdroid` flavors currently have guest VM support disabled.
