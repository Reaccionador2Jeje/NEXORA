# NEXORA Package Repository (NPK)

Official remote package repository for NEXORA Runtime (NMR) and NPK.

**Repository status: bootstrap / development.** The index is intentionally empty until packages are reviewed and published. This repository does not claim that remote installation is enabled in NMR yet.

## Architecture

- `v1/index.json`: versioned package catalogue, served as static JSON.
- `backend/`: read-only HTTP API for health, catalogue and package metadata.
- `publisher/`: validates existing NPK v1 archives and publishes assets to GitHub Releases.
- `schemas/`: machine-readable repository index schema.
- `tests/`: offline validation tests.

Package payloads remain `.npk` ZIP archives using the existing NPK v1 layout:

```
example.npk
├── nexora-package.json
└── payload/
    └── share/
        └── example/
            └── README.txt
```

The current NMR package format installs data/resources only. This repository does not enable arbitrary executable code, shell scripts, ELF binaries, APKs, or elevated privileges.

## Public endpoints

Static index (works without deploying the API):

`https://raw.githubusercontent.com/Reaccionador2Jeje/NEXORA/main/npk-repository/v1/index.json`

Read-only API (after deploying `backend/`):

- `GET /health`
- `GET /api/v1/index`
- `GET /api/v1/packages/{name}`
- `GET /api/v1/packages/{name}/{version}`

The API never accepts uploads or package publication requests.

## Publish a package

Requirements: Python 3.11+, GitHub CLI (`gh`) authenticated with permission to create/update Releases in the NEXORA repository.

1. Build a valid NPK v1 ZIP archive.
2. Validate it:
   `python3 npk-repository/publisher/npk_repo.py check-package ./example.npk`
3. Publish its asset and update the local index:
   `python3 npk-repository/publisher/npk_repo.py publish --package ./example.npk --repo Reaccionador2Jeje/NEXORA --index npk-repository/v1/index.json`
4. Review the changed index, then commit and push it to `main`.

The publisher uses the GitHub CLI process directly (no shell interpolation), uploads the package to a versioned GitHub Release, computes SHA-256, and adds the exact asset URL to the index. The index update is a local file change; review it before committing.

To validate the catalogue:
`python3 npk-repository/publisher/npk_repo.py validate-index --index npk-repository/v1/index.json`

## Integrity and trust

Every indexed package records its exact byte size and SHA-256 digest. NPK clients must verify both before opening an archive, and must retain the existing path-traversal, archive-size, and expanded-size protections.

**Important:** the bootstrap repository does not yet have an Ed25519 signing key configured. SHA-256 detects accidental or transport corruption; it does not authenticate who published a package. Do not treat this development index as a trusted production source until repository metadata signatures and a pinned public key are implemented in the client. Never put a private signing key in Git.

## Compatibility

The package manifest retains the NPK v1 required fields: `name`, `version`, and `description`. Optional metadata is additive. Existing local `pkg install file.npk` behavior remains valid.
