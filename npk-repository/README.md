# NEXORA Package Repository (NPK)

Official remote package repository for NEXORA Runtime (NMR) and NPK.

**Repository status: development.** The index is intentionally empty until packages are reviewed and published. NPK v1 remote archives remain data-only; executable payloads are not enabled.

## Hosting architecture

- **Cloudflare Workers** serves the read-only API and proxies private package downloads.
- **Tigris** stores versioned `.npk` artifacts in the private `nexora-packages` bucket.
- **GitHub main branch** stores the versioned JSON catalogue at `v1/index.json`.
- **GitHub Actions** validates package archives, uploads them to Tigris, and commits the updated catalogue.
- The Worker uses a dedicated read-only Tigris key and short-lived AWS Signature V4 requests. The write key is only available to GitHub Actions.

## Package format

```
example.npk
├── nexora-package.json
└── payload/
    └── share/
        └── example/
            └── README.txt
```

The current NPK v1 remote repository accepts data/resources only. It rejects arbitrary executable code, shell scripts, ELF binaries, APKs, and elevated privileges.

## Public endpoints

- `https://nexora-npk-api.cristopheriguaran-7.workers.dev/health`
- `https://nexora-npk-api.cristopheriguaran-7.workers.dev/api/v1/index`
- `https://nexora-npk-api.cristopheriguaran-7.workers.dev/api/v1/packages/{name}`
- `https://nexora-npk-api.cristopheriguaran-7.workers.dev/api/v1/packages/{name}/{version}`
- `https://nexora-npk-api.cristopheriguaran-7.workers.dev/api/v1/artifacts/{name}/{version}`

## Configure secrets

GitHub Actions repository secrets:

- `TIGRIS_ACCESS_KEY_ID`: Tigris publisher key ID (read/write on this bucket).
- `TIGRIS_SECRET_ACCESS_KEY`: matching publisher secret.
- `TIGRIS_BUCKET`: `nexora-packages`.
- `TIGRIS_ENDPOINT`: `https://t3.storage.dev`.

Cloudflare Worker secrets (use the separate read-only downloader key):

- `TIGRIS_ACCESS_KEY_ID`
- `TIGRIS_SECRET_ACCESS_KEY`

The non-secret bucket and region are in `worker/wrangler.toml`. Never commit or paste access keys into Git, package archives, or chat.

## Publish a package

1. Place a reviewed `.npk` archive in `npk-repository/packages/`, or use the workflow's manual dispatch input with a repository-relative path.
2. In GitHub Actions, run **NPK Tigris Publisher** (or push a new archive under `npk-repository/packages/`).
3. The workflow validates the archive, uploads it to the private bucket, updates `v1/index.json`, validates the catalogue, and commits the catalogue.
4. The Worker serves the artifact through the public API without exposing the bucket or long-lived credentials.

Manual local validation:

```sh
python3 npk-repository/publisher/npk_repo.py check-package ./example.npk
python3 npk-repository/publisher/npk_repo.py validate-index --index npk-repository/v1/index.json
```

## Integrity and trust

Every indexed package records its byte size and SHA-256 digest. SHA-256 detects accidental or transport corruption; it does not authenticate the publisher. Ed25519 metadata signing and a pinned public key are not yet configured. Do not automate remote installation until signature verification is implemented. Remote archives remain data-only.

## Local Worker development

Run `npx wrangler dev` from `npk-repository/worker`. Deploy with `npx wrangler deploy` after configuring the two read-only Tigris Worker secrets.
