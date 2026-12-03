# F-Droid preparation

This document tracks the work required before submitting NEXORA to the official F-Droid repository.

## Current app identity

- Application ID: dev.atdev.nexora
- Display name: NEXORA
- Android version: 0.4.0
- Android version code: 4
- License: MIT
- Source: https://github.com/Reaccionador2Jeje/NEXORA
- Metadata: fastlane/metadata/android/

## What is prepared

- Public source repository and MIT license.
- Android version name and monotonically increasing version code.
- English and Spanish Fastlane descriptions.
- Version-code changelog files.
- No Google Play Services, Firebase, Crashlytics, or proprietary analytics SDK is declared in the Android Gradle dependencies.

## Items that still need review

1. Build from source: verify the exact tagged source can be built by the F-Droid build server using its supported Gradle toolchain.
2. QEMU variant: the normal F-Droid source build does not download GitHub Actions artifacts. Confirm that the app remains fully functional without bundled QEMU binaries, or create a clearly defined FOSS build flavor if the VM integration needs a separate build.
3. Account integration: NEXORA currently offers optional account sign-in through a hosted Supabase endpoint and external OAuth providers. Review whether this optional integration meets the current F-Droid inclusion policy. If not, add an F-Droid flavor that disables account sign-in without affecting the local terminal runtime.
4. Artwork: add a properly licensed PNG app icon and real device screenshots to the Fastlane metadata. Do not use mock screenshots as if they came from a working build.
5. Release tags: every submitted version must have a matching source tag, such as v0.4.0.
6. Validation: run F-Droid metadata linting and a clean source build before opening the merge request.

## Important distribution distinction

GitHub Releases are upstream developer releases. F-Droid independently builds and signs the app from source. The AtDev Store may later provide a separate catalog and repository, but it must preserve source links, signatures, checksums, and clear update provenance.

## Submission

When the checklist is complete, prepare a metadata entry for dev.atdev.nexora in the official fdroiddata repository and follow the current F-Droid submission guide. Do not claim official F-Droid availability until maintainers accept and publish the app.