# AtDev Store — initial architecture

AtDev Store is the proposed independent application catalog for the AtDev ecosystem. It is a separate product from NEXORA and must not be coupled to the NEXORA runtime.

## Product direction

Start with a public web catalog and a standards-based Android repository. Add a dedicated Android client only after the repository format, signing, update behavior, and review process are stable.

The first catalog can list AtDev applications for Android, Linux, and Windows. Each app page should show its developer, source repository, license, supported platforms, current version, release notes, permissions, and verified download sources.

## Distribution architecture

1. **Catalog frontend:** static website hosted from a public repository or AtDev web hosting. It reads a versioned catalog index.
2. **Android repository:** an F-Droid-compatible repository generated with fdroidserver. Users can add the repository to a compatible F-Droid client.
3. **Desktop downloads:** link to the project's official GitHub Releases instead of copying binaries into an opaque mirror.
4. **Package metadata:** each entry includes a stable package ID, version, platform, architecture, license, source URL, release URL, SHA-256 checksum, and signing identity.
5. **Trust:** sign repository metadata; verify APK signatures and checksums before publishing. Keep repository signing keys separate from Android APK signing keys.
6. **Review:** require source code, a license, maintainer identity, changelog, permission disclosure, and a reproducible build or documented build process before listing a stable release.

## Initial catalog format

A future catalog index can use a simple versioned JSON document:

    {
      "schema_version": 1,
      "catalog": "AtDev Store",
      "packages": [
        {
          "id": "dev.atdev.nexora",
          "name": "NEXORA",
          "platforms": ["android", "linux", "windows"],
          "source": "https://github.com/Reaccionador2Jeje/NEXORA",
          "license": "MIT"
        }
      ]
    }

This is an illustrative schema only. Production entries must also contain version-specific artifact URLs, SHA-256 hashes, signing information, and release notes. The catalog must not accept unsigned or unverifiable package entries.

## Android installation and updates

Android controls installation through its package installer and user confirmation. AtDev Store must never attempt silent installation, hide permission prompts, or bypass Android's security checks. Updates must preserve the app's signing identity and clearly show the version and source before the user confirms installation.

For the first Android repository, prefer the existing F-Droid repository format over inventing a package index and signing protocol. This gives users access through an established client and allows AtDev to build a custom client later without changing the repository backend.

## NEXORA's role

NEXORA can be one of the first AtDev Store entries. Its NPK packages are a separate in-app package format and must not be confused with Android APK distribution. NPK v1 currently installs data/resources only; it is not a general Linux binary package format.

## Initial milestones

- [ ] Create a dedicated AtDev Store repository.
- [ ] Choose and publish the repository domain or hosting URL.
- [ ] Set up a signed F-Droid-compatible repository.
- [ ] Build a static catalog frontend with search and app detail pages.
- [ ] Publish NEXORA after its release and F-Droid checks are complete.
- [ ] Add additional AtDev apps only after their maintainers provide source, license, release notes, and checksums.
- [ ] Consider a dedicated Android store client after the repository has real packages and users.

## Non-goals for the first version

- No paid listings or mandatory purchases.
- No hidden analytics or installation tracking.
- No silent APK installation or automatic execution.
- No unverified third-party binaries.
- No replacement for upstream source repositories or GitHub Releases.
