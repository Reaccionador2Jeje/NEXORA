# NEXORA Package Repository (NPK)

Official remote package repository for NEXORA Runtime (NMR) and NPK.

**Repository status: bootstrap / development.** The index is intentionally empty until packages are reviewed and published. This repository does not claim that remote installation is enabled in NMR yet.

## Durable hosting architecture

- **Cloudflare Workers** hosts the read-only API. It does not keep package files on a local server disk and does not sleep like a free container service.
- **GitHub Releases** stores immutable, versioned `.npk` package assets.
- **GitHub main branch** stores the versioned JSON catalogue at `v1/index.json`.
- The Worker fetches the catalogue from GitHub and exposes the stable API routes below.

Package data is deliberately separate from the API runtime. Redeploying or replacing the Worker cannot erase a published release asset or the catalogue in Git.

## Package format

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

Production API (Cloudflare Workers):

- `https://nexora-npk-api.cristopheriguaran-7.workers.dev/health`
- `https://nexora-npk-api.cristopheriguaran-7.workers.dev/api/v1/index`
- `https://nexora-npk-api.cristopheriguaran-7.workers.dev/api/v1/packages/{name}`
- `https://nexora-npk-api.cristopheriguaran-7.workers.dev/api/v1/packages/{name}/{version}`

Static catalogue fallback:

`https://raw.githubusercontent.com/Reaccionador2Jeje/NEXORA/main/npk-repository/v1/index.json`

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

## Local Worker development

Install Wrangler and run `npx wrangler dev` from this directory. Deploy with `npx wrangler deploy`. The same source is deployed by the Cloudflare Workers API integration.
