# NPK Repository API

Read-only JSON API for the NEXORA package index. It is intentionally separate from the package publisher: publishing requires GitHub Release permissions and is performed by the trusted maintainer CLI, never by this public API.

## Run locally

```bash
python3 npk-repository/backend/server.py
```

The service listens on `0.0.0.0:8080` by default. Set `PORT` and optionally `NPK_REPOSITORY_INDEX` to override.

## Routes

- `GET /health`
- `GET /api/v1/index`
- `GET /api/v1/packages/{name}`
- `GET /api/v1/packages/{name}/{version}`

Unknown routes and package versions return JSON 404 responses. A missing or malformed index returns 503. Only GET and OPTIONS are implemented; there is no public write or upload route.

## Container

Build from the repository root:

`docker build -f npk-repository/backend/Dockerfile -t nexora-npk-api npk-repository`

Run:

`docker run --rm -p 8080:8080 nexora-npk-api`
