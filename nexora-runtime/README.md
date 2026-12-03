# NEXORA Runtime

NEXORA Runtime is an independently assembled Linux userspace for NEXORA. It does not use an Ubuntu, Debian, Alpine, Arch, or other distribution root filesystem.

## Runtime design

- **Kernel provider:** the Linux kernel already running on the Android device. NEXORA does not pretend that an Android app can replace the device kernel.
- **Userspace ABI:** AArch64 Linux + musl libc.
- **Build system:** upstream Buildroot is used strictly as a cross-build and package-integration tool. Its output is a NEXORA-built root filesystem, not a Buildroot distribution image.
- **Shell and utilities:** upstream BusyBox, Bash, GNU and other upstream projects.
- **Package format:** NPK, with package metadata, checksums, dependency declarations and repository indexes. NPK packages must contain real upstream software; names or placeholder command stubs are not packages.

## First target

The first reproducible target is AArch64 userspace for ARM64 Android devices. The build produces a root filesystem archive and a package build manifest. It does not include or boot a guest kernel, virtual machine, cloud image, or third-party distribution rootfs.

The Android TTY can import the resulting `rootfs.tar` with `rootfs-import`. The importer checks the NEXORA identity in `/etc/issue`, the BusyBox executable path, the AArch64 musl loader path, archive entry limits and path traversal before accepting the archive. Importing is not the same as executing the ELF programs.

## Build

Run `bash scripts/build-nexora-runtime.sh` from the repository root. The script checks out the pinned Buildroot release, applies `nexora-runtime/buildroot.config`, validates the selected upstream package options, builds the target and stages:

- `artifacts/nexora-runtime-aarch64/rootfs.tar`
- `artifacts/nexora-runtime-aarch64/packages.lock`
- `artifacts/nexora-runtime-aarch64/SHA256SUMS`
- `artifacts/nexora-runtime-aarch64/BUILD_INFO.txt`

## Execution boundary

Building a Linux rootfs and executing it inside an unrooted Android application are separate engineering problems. Android application sandboxing and executable-file policy mean that a successful rootfs build alone does not prove that its ELF programs can be launched from app storage. The Android execution backend must pass on-device tests before NEXORA advertises general Linux binary compatibility. No fake shell fallback is presented as a Linux userspace.

## Package policy

Only packages built from their upstream projects for the NEXORA AArch64/musl target may be published. The repository index must identify upstream project, source version, license, architecture, dependency list, archive digest and package file URL. A package is not considered available merely because it appears in a list.
