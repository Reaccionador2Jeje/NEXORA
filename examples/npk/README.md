# NPK v2 example programs

## Android ARM64: hello-nexora

This example is a small Android shell program. Its interpreter is Android's
system shell at `/system/bin/sh`; it is not a Linux/glibc binary.

From the repository root, build it with:

```sh
cargo run -p nexora-cli --bin npk -- pack examples/npk/hello-nexora-android ./hello-nexora-1.0.0-android-aarch64.npk
```

Then verify and install it in an Android environment where the NEXORA CLI can
launch app/user-owned executable files:

```sh
npk verify ./hello-nexora-1.0.0-android-aarch64.npk
npk install ./hello-nexora-1.0.0-android-aarch64.npk
hello-nexora
```

The packer sets executable permission bits for paths declared in the manifest,
so the source file does not need to carry executable permissions in Git.

Android execution depends on the host application's sandbox and process
launching policy. This example is not proof that every Android app environment
permits launching package files from its private prefix.
