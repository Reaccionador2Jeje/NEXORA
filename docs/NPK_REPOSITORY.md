# NPK remote repository

NPK's remote repository is a separate subsystem from AtDev Store. It distributes NEXORA Runtime data packages in the existing NPK v1 ZIP format.

## Durable service layout

- Cloudflare Worker `nexora-npk-api`: read-only API, deployed from `npk-repository/worker/src/index.js`.
- GitHub main branch: canonical `v1/index.json` catalogue.
- GitHub Releases: versioned `.npk` binary assets, retained independently of the API runtime.
- `publisher/npk_repo.py`: validates archives, computes SHA-256, uploads release assets, and updates the catalogue.
- `schemas/index.schema.json`: machine-readable index schema.
- `backend/server.py`: legacy local/Docker API for development and offline testing; it is not the production host.

The API is stateless. It does not write package data to an ephemeral container filesystem. A Worker redeploy therefore cannot delete package assets or the source catalogue.

## Public API

Base URL: `https://nexora-npk-api.cristopheriguaran-7.workers.dev`

- `GET /health`
- `GET /api/v1/index`
- `GET /api/v1/packages/{name}`
- `GET /api/v1/packages/{name}/{version}`

Static fallback:
`https://raw.githubusercontent.com/Reaccionador2Jeje/NEXORA/main/npk-repository/v1/index.json`

## Existing NPK v1 compatibility

The archive manifest still requires only `name`, `version`, and `description`. The publisher accepts optional `architecture`, `dependencies`, and `type` metadata. Remote NPK v1 currently accepts `type=data` only. This deliberately matches NMR's current behavior: packages install resources into the private NEXORA prefix and do not run executable code.

## Publishing

1. Validate a local package with `publisher/npk_repo.py check-package`.
2. Publish its immutable versioned asset to a GitHub Release.
3. Commit the updated `v1/index.json` to `main`.
4. The Worker reads the latest committed index automatically; no backend filesystem upload or manual package migration is required.

Every entry carries its release URL, exact byte size, and SHA-256 digest. The Android standard-build client verifies size and SHA-256 before saving a downloaded archive. `pkg fetch <name> [version]` downloads to `packages-inbox`; the user must explicitly run `pkg install packages-inbox/<file>.npk` to install its data payload.

## Security status

The bootstrap index has no Ed25519 metadata signature yet. SHA-256 detects corruption but does not authenticate the publisher. Remote catalogue browsing and verified downloads are available. Automatic remote installation remains disabled until signature verification and a pinned public key are implemented.

## Local development

From `npk-repository/worker`, run `npx wrangler dev`; deploy with `npx wrangler deploy`. The old Docker backend remains a local compatibility/testing option, not the production API.
