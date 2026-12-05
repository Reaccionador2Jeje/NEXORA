const INDEX_URL = "https://raw.githubusercontent.com/Reaccionador2Jeje/NEXORA/main/npk-repository/v1/index.json";
const SERVICE = "nexora-npk-repository";

function json(data, status = 200, extra = {}) {
  return new Response(JSON.stringify(data), {
    status,
    headers: {
      "content-type": "application/json; charset=utf-8",
      "cache-control": status === 200 ? "public, max-age=60, s-maxage=300" : "no-store",
      "access-control-allow-origin": "*",
      "access-control-allow-methods": "GET, HEAD, OPTIONS",
      "access-control-allow-headers": "Accept, Content-Type",
      "x-content-type-options": "nosniff",
      ...extra,
    },
  });
}

async function readIndex() {
  const response = await fetch(INDEX_URL, {
    headers: { "accept": "application/json" },
    cf: { cacheTtl: 30, cacheEverything: true },
  });
  if (!response.ok) throw new Error(`catalog upstream returned HTTP ${response.status}`);
  const index = await response.json();
  if (index?.schemaVersion !== 1 || !Array.isArray(index.packages)) {
    throw new Error("catalog schema is invalid");
  }
  return index;
}

export default {
  async fetch(request) {
    const url = new URL(request.url);
    if (request.method === "OPTIONS") return new Response(null, {
      status: 204,
      headers: {
        "access-control-allow-origin": "*",
        "access-control-allow-methods": "GET, HEAD, OPTIONS",
        "access-control-allow-headers": "Accept, Content-Type",
        "access-control-max-age": "86400",
      },
    });
    if (request.method !== "GET" && request.method !== "HEAD") {
      return json({ error: "method not allowed" }, 405, { allow: "GET, HEAD, OPTIONS" });
    }

    if (url.pathname === "/health") {
      return json({ status: "ok", service: SERVICE, apiVersion: 1, storage: "github-releases-and-git-index" });
    }

    if (url.pathname === "/" || url.pathname === "/api/v1/index") {
      try {
        const response = await fetch(INDEX_URL, { cf: { cacheTtl: 30, cacheEverything: true } });
        if (!response.ok) return json({ error: "catalog upstream unavailable", upstreamStatus: response.status }, 502);
        const body = await response.text();
        return new Response(body, {
          status: 200,
          headers: {
            "content-type": "application/json; charset=utf-8",
            "cache-control": "public, max-age=60, s-maxage=300",
            "access-control-allow-origin": "*",
            "x-content-type-options": "nosniff",
          },
        });
      } catch {
        return json({ error: "catalog upstream unavailable" }, 502);
      }
    }

    const match = url.pathname.match(/^\/api\/v1\/packages\/([^/]+)(?:\/([^/]+))?$/);
    if (!match) return json({ error: "not found" }, 404);
    let name;
    let version;
    try {
      name = decodeURIComponent(match[1]);
      version = match[2] ? decodeURIComponent(match[2]) : null;
    } catch {
      return json({ error: "invalid package path" }, 400);
    }
    if (!/^[a-z0-9][a-z0-9+.-]{1,63}$/.test(name)) return json({ error: "invalid package name" }, 400);

    try {
      const index = await readIndex();
      let packages = index.packages.filter((entry) => entry.name === name);
      if (version !== null) {
        packages = packages.filter((entry) => entry.version === version);
        if (!packages.length) return json({ error: "package version not found" }, 404);
        return json(packages[0]);
      }
      if (!packages.length) return json({ error: "package not found", name }, 404);
      packages.sort((a, b) => b.version.localeCompare(a.version, undefined, { numeric: true }));
      return json({ name, versions: packages });
    } catch {
      return json({ error: "repository index unavailable" }, 503);
    }
  },
};
