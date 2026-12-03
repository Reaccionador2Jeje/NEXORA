# NEXORA release process

NEXORA releases are published through GitHub Releases. Android release APKs must be signed with the project's long-term upload key so that future versions can update an existing installation.

## Release checklist

1. Update versionName and versionCode in android/app/build.gradle.kts.
2. Update the matching Fastlane changelog at fastlane/metadata/android/<locale>/changelogs/<versionCode>.txt.
3. Run CI checks on the exact commit to be released.
4. Create an annotated Git tag matching the Android version, for example v0.4.0.
5. Push the tag. The NEXORA Release workflow builds Linux and Windows CLI binaries and a signed Android release APK, then creates a GitHub Release with SHA-256 checksums.

The release workflow intentionally stops if the Android signing secrets are missing. It must never publish an unsigned APK as an official installable update.

## Android signing secrets

Create a long-lived Android upload keystore locally and keep a secure backup. Never commit the keystore, passwords, or private signing material to Git.

Generate it on your Lubuntu PC with Java's keytool:

    keytool -genkeypair -v -keystore nexora-release.jks -alias nexora-release -keyalg RSA -keysize 4096 -validity 10000

Keep the keystore file and its passwords in a safe, separate backup. Losing this key means you cannot publish an in-place update signed with the same identity. Do not send the keystore or passwords in this chat.

Configure these repository Actions secrets:

- NEXORA_RELEASE_KEYSTORE_BASE64: Base64-encoded keystore file.
- NEXORA_RELEASE_STORE_PASSWORD: keystore password.
- NEXORA_RELEASE_KEY_ALIAS: key alias.
- NEXORA_RELEASE_KEY_PASSWORD: key password.

On Linux, encode the keystore file with:

    base64 -w 0 nexora-release.jks

Copy the output directly into the GitHub Actions secret. Do not paste it into issues, pull requests, chat messages, or source files.

The release workflow decodes the keystore only into the temporary GitHub Actions runner. It builds the `standard` flavor and requires a successful QEMU Android bundle build from the exact tagged source commit. Add the four secrets in the repository's Settings → Secrets and variables → Actions page; the Base64 value is produced with `base64 -w 0 nexora-release.jks`.

## F-Droid

F-Droid builds and signs its own APK from source. Do not upload a privately signed GitHub APK as a substitute for the F-Droid build. See FDROID.md for the separate review checklist.

## Release assets

Each GitHub Release is expected to contain:

- Signed Android APK.
- Linux x86_64 CLI binary.
- Windows x86_64 CLI executable.
- SHA256SUMS for the published binaries.

GitHub-generated source archives remain available from the release tag.