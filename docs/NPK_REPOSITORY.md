# NPK remote repository

NPK's remote repository is a separate subsystem from AtDev Store. It distributes NEXORA Runtime data packages in the existing NPK v1 ZIP format.

## Repository layout

The initial repository implementation lives in `npk-repository/`:

- `v1/index.json`: public, versioned repository index.
- `schemas/index.schema.json`: JSON Schema for index consumers and tooling.
- `publisher/npk_repo.py`: package inspection, SHA-256 calculation, GitHub Release upload, and index update.
- `backend/server.py`: read-only JSON API.
- `backend/Dockerfile`: minimal unprivileged API container.
- `tests/test_repo.py`: offline tests for the index and archive validation.

## Existing NPK v1 compatibility

The archive manifest still requires only `name`, `version`, and `description`. The publisher accepts optional `architecture`, `dependencies`, and `type` metadata. Remote NPK v1 currently accepts `type=data` only. This deliberately matches NMR's current behavior: packages install resources into the private NEXORA prefix and do not run executable code.

The archive validation limits match NMR's current 64 MiB compressed archive cap and 2,048-entry cap; the repository publisher additionally limits expanded content to 256 MiB.

## Client integration contract

NMR remote support should eventually:

1. Fetch the index over HTTPS and validate `schemaVersion`.
2. Resolve a package name and compatible version from the index.
3. Check architecture and dependency constraints before downloading.
4. Download the exact `artifact.url`.
5. Check exact byte size and SHA-256 before opening the ZIP.
6. Reuse the current NPK v1 extraction protections and private-prefix installation transaction.
7. Record installed package source, version, checksum, and dependencies for update and rollback support.

Do not add a network installer to NMR until repository metadata signing and a pinned public key are implemented. The bootstrap index explicitly marks signatures as not configured. SHA-256 alone is an integrity checksum, not publisher authentication.

## API

The API is read-only by design. Package publishing is a maintainer action performed with the GitHub CLI, outside the public service. See [the repository README](../npk-repository/README.md) for endpoints and publishing instructions.

## Deployment

Build the container from the `npk-repository` directory:

```sh
docker build -f backend/Dockerfile -t nexora-npk-api .
docker run --rm -p 8080:8080 nexora-npk-api
```

The service can be deployed to a container host using the same Dockerfile and a port supplied through `PORT`.
