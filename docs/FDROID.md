# F-Droid preparation

NEXORA provides a dedicated `fdroid` Android product flavor. It is designed to keep the F-Droid build independent of hosted account services and optional bundled QEMU binaries.

## App identity

- Application ID: `dev.atdev.nexora`
- Display name: `NEXORA`
- Version: `0.4.0`
- Version code: `4`
- License: MIT
- Source: https://github.com/Reaccionador2Jeje/NEXORA
- F-Droid flavor: `fdroid`
- Build task: `assembleFdroidRelease`
- Metadata: `android/src/fdroid/fastlane/metadata/android/` (flavor-specific), with the generic fallback under `android/fastlane/metadata/android/`

## F-Droid flavor isolation

The `fdroid` flavor:

- Uses NEXORA Mobile Runtime (NMR) and the local NPK manager.
- Uses a local no-network account adapter; the hosted Supabase OAuth implementation exists only in the `standard` source set.
- Does not declare Android's INTERNET permission. The permission and OAuth callback are added only by the `standard` flavor manifest.
- Does not include the optional QEMU VM controls or require the separately built QEMU executable and firmware.
- Keeps the same application ID so a user can move to the F-Droid build only by uninstalling an differently signed upstream APK first; Android signing rules still apply.

## Build locally

From the repository root, with JDK 17, Android SDK platform 35, and Gradle 8.9 installed:

    cd android
    gradle testFdroidReleaseUnitTest
    gradle assembleFdroidRelease

The expected unsigned APK is:

    app/build/outputs/apk/fdroid/release/app-fdroid-release-unsigned.apk

F-Droid builds and signs its own APK from source. Do not upload a privately signed GitHub APK as a substitute for the F-Droid build.

## Review checklist before submission

1. Build the exact source commit from a clean environment using the F-Droid build server toolchain.
2. Run F-Droid metadata linting and source scanning.
3. Confirm the merged F-Droid manifest has no INTERNET permission or OAuth callback.
4. Confirm the APK does not contain QEMU binaries or firmware.
5. Add properly licensed screenshots and app artwork to Fastlane metadata.
6. Confirm all Gradle dependencies are available from allowed source repositories and do not include proprietary SDKs.
7. Confirm the app's local runtime works without network access.
8. Prepare a full-hash commit entry in fdroiddata and submit a merge request.

## Submission status

The F-Droid flavor and upstream metadata are prepared, but NEXORA is **not yet listed in the official F-Droid repository**. Publication requires successful independent build and review by F-Droid maintainers.

The official metadata entry belongs in the separate `fdroiddata` repository. The candidate metadata file is maintained in this repository under `contrib/fdroid/dev.atdev.nexora.yml` for review and submission preparation.
