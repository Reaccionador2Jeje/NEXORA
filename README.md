# NEXORA

**Your Terminal. Your Universe.**

NEXORA is an independent, cross-platform terminal environment project targeting **Android, Windows, and Linux desktop systems**.

The project is developed as a modular terminal engine first, so its command system can be reused by platform-specific interfaces without tying the core to one UI framework.

## Android application

The Android frontend is now a **pure TTY console**: black terminal screen, monospace output, a shell prompt, and no toolbar, drawer, desktop, cards, or graphical action controls. It runs **NEXORA Mobile Runtime (NMR)** as its default environment. Android builds are split into a `standard` flavor (hosted account integration) and an `fdroid` flavor (offline account adapter, no INTERNET permission). The app currently provides a bootstrap workspace; the independent AArch64/musl Linux userspace is built separately by `scripts/build-nexora-runtime.sh`. The standard ARM64 CI APK includes optional Ubuntu Base 24.04 via PRoot. Run `nexora install ubuntu`, then `nexora login ubuntu`. Use `exit` to return to NMR. PRoot shares app permissions and is not a security sandbox. The text console does not emulate full-screen ANSI programs.

See [NEXORA Android Runtime](docs/ANDROID_RUNTIME.md) for architecture, commands, NPK v1 archive format, security boundaries, and the roadmap.\n\nThe first [NPK remote repository implementation](npk-repository/README.md) is now in the repository: a versioned JSON index, read-only API, GitHub Release publisher, SHA-256 package records, and CI validation. Remote package installation is not yet enabled in NMR; metadata signing and client-side verification must be completed first.

## Releases and distribution

- **GitHub Releases:** official tagged releases for Android and desktop builds. See [release instructions](docs/RELEASING.md).
- **F-Droid:** metadata and compatibility work is underway. NEXORA is not yet published in the official F-Droid repository. See [F-Droid preparation](docs/FDROID.md).
- **AtDev Store:** planned independent AtDev application catalog and repository. It will use signed repository metadata, checksums, source links, and transparent update provenance. See [AtDev Store architecture](docs/ATDEV_STORE.md).

Google Play is not a distribution target for NEXORA.

## Continuous integration

GitHub Actions validates pushes and pull requests targeting main on Ubuntu and Windows. It checks Rust formatting, compiles the Rust workspace, runs its tests on Ubuntu and Windows, and builds the Android debug APK.

## PC QEMU integration

The desktop QEMU integration has started. A dedicated GitHub Actions workflow installs and validates native qemu-system-x86_64 on Windows and Linux. This is the host-toolchain validation stage only: the NEXORA userspace integration and terminal lifecycle commands are still pending. See [QEMU PC integration](docs/QEMU_PC_INTEGRATION.md).

The desktop CLI includes qemu-check, qemu-version, qemu-install, and qemu-start. First-boot cloud-init setup and managed VM lifecycle remain in progress; see [QEMU PC integration](docs/QEMU_PC_INTEGRATION.md).

## Optional Android virtual machine

NEXORA Runtime is being built as an independent AArch64/musl userspace from upstream sources. It does not import or boot an Ubuntu guest image. Android ELF execution will only be enabled after the native execution backend passes device tests.

## Project status

**Early development — Android 0.4.0; Rust CLI version is tracked separately.**

Current foundation:
- Rust workspace with a reusable command-engine library.
- Interactive CLI named nex.
- Built-in commands: help, version, clear, echo, pwd, ls, cd, history, complete, sysinfo, whoami, hostname, env, which, mkdir, touch, cat, cp, mv, stat, and tree.
- Persistent command history (up to 500 entries).
- History recall using !N.
- Command suggestions from built-ins and executables found in PATH.
- External program launching through the operating system, without passing input through a shell.
- Platform-neutral Rust core with no third-party Rust dependencies.
- Native Android TTY with NMR, an isolated app-private workspace, NPK v1 local package manager, command history, and terminal-first controls.

History and completion are currently command-based. Interactive Tab-key editing, arrow-key history navigation, and the full Windows desktop application are not implemented yet.

## Requirements

- Rust stable toolchain (1.75 or newer recommended).
- Windows, Linux, or macOS for developing the CLI.
- Android builds use a dedicated application frontend and Android-targeted builds.
- Desktop QEMU host-tool validation is separate from the Android NEXORA Runtime.

## Build and run

    cargo run -p nexora-cli
    cargo test --workspace

## License

NEXORA is distributed under the MIT License. See [LICENSE](LICENSE).

## Command reference

See [docs/COMMAND_REFERENCE.md](docs/COMMAND_REFERENCE.md) for the built-in command reference and platform notes.
