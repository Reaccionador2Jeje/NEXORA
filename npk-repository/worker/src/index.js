const INDEX_URL = "https://raw.githubusercontent.com/Reaccionador2Jeje/NEXORA/main/npk-repository/v1/index.json";
const SERVICE = "nexora-npk-repository";

function json(data, status = 200, extra = {}) {
  return new Response(JSON.stringify(data), { status, headers: {
    "content-type": "application/json; charset=utf-8",
    "cache-control": status === 200 ? "public, max-age=60, s-maxage=300" : "no-store",
    "access-control-allow-origin": "*",
    "access-control-allow-methods": "GET, HEAD, OPTIONS",
    "access-control-allow-headers": "Accept, Content-Type",
    "x-content-type-options": "nosniff", ...extra
  }});
}
async function readIndex() {
  const r = await fetch(INDEX_URL, { headers: { accept: "application/json" }, cf: { cacheTtl: 30, cacheEverything: true } });
  if (!r.ok) throw new Error("catalog upstream unavailable");
  const index = await r.json();
  if (index?.schemaVersion !== 1 || !Array.isArray(index.packages)) throw new Error("invalid catalog");
  return index;
}
function hex(bytes) { return [...new Uint8Array(bytes)].map(b => b.toString(16).padStart(2, "0")).join(""); }
async function sha256(value) { return hex(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(value))); }
async function hmac(key, value) { return new Uint8Array(await crypto.subtle.sign("HMAC", key, new TextEncoder().encode(value))); }
async function signingKey(secret, date, region) {
  const raw = new TextEncoder().encode("AWS4" + secret);
  const importKey = async bytes => crypto.subtle.importKey("raw", bytes, { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  const kDate = await hmac(await importKey(raw), date);
  const kRegion = await hmac(await importKey(kDate), region);
  const kService = await hmac(await importKey(kRegion), "s3");
  return importKey(await hmac(await importKey(kService), "aws4_request"));
}
function enc(value) { return encodeURIComponent(value).replace(/[!'()*]/g, c => "%" + c.charCodeAt(0).toString(16).toUpperCase()); }
async function tigrisObjectUrl(key, env) {
  if (!env.TIGRIS_ACCESS_KEY_ID || !env.TIGRIS_SECRET_ACCESS_KEY || !env.TIGRIS_BUCKET) throw new Error("Tigris read credentials are not configured");
  const region = env.TIGRIS_REGION || "auto";
  const host = env.TIGRIS_BUCKET + ".t3.storage.dev";
  const uri = "/" + key.split("/").map(enc).join("/");
  const now = new Date();
  const amzDate = now.toISOString().replace(/[:-]|\.\d{3}/g, "");
  const day = amzDate.slice(0, 8);
  const scope = day + "/" + region + "/s3/aws4_request";
  const params = {
    "X-Amz-Algorithm": "AWS4-HMAC-SHA256",
    "X-Amz-Credential": env.TIGRIS_ACCESS_KEY_ID + "/" + scope,
    "X-Amz-Date": amzDate,
    "X-Amz-Expires": "300",
    "X-Amz-SignedHeaders": "host"
  };
  const canonicalQuery = Object.keys(params).sort().map(k => enc(k) + "=" + enc(params[k])).join("&");
  const canonicalRequest = ["GET", uri, canonicalQuery, "host:" + host + "\n", "host", "UNSIGNED-PAYLOAD"].join("\n");
  const stringToSign = ["AWS4-HMAC-SHA256", amzDate, scope, await sha256(canonicalRequest)].join("\n");
  const keyMaterial = await signingKey(env.TIGRIS_SECRET_ACCESS_KEY, day, region);
  const signature = hex(await hmac(keyMaterial, stringToSign));
  return "https://" + host + uri + "?" + canonicalQuery + "&X-Amz-Signature=" + signature;
}
export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (request.method === "OPTIONS") return new Response(null, { status: 204, headers: {
      "access-control-allow-origin": "*", "access-control-allow-methods": "GET, HEAD, OPTIONS",
      "access-control-allow-headers": "Accept, Content-Type", "access-control-max-age": "86400"
    }});
    if (request.method !== "GET" && request.method !== "HEAD") return json({ error: "method not allowed" }, 405, { allow: "GET, HEAD, OPTIONS" });
    if (url.pathname === "/health") return json({ status: "ok", service: SERVICE, apiVersion: 1, storage: "tigris-private-bucket", signing: "sigv4-presigned-proxy" });
    if (url.pathname === "/" || url.pathname === "/api/v1/index") {
      try {
        const r = await fetch(INDEX_URL, { cf: { cacheTtl: 30, cacheEverything: true } });
        if (!r.ok) return json({ error: "catalog upstream unavailable", upstreamStatus: r.status }, 502);
        return new Response(request.method === "HEAD" ? null : r.body, { status: 200, headers: {
          "content-type": "application/json; charset=utf-8", "cache-control": "public, max-age=60, s-maxage=300",
          "access-control-allow-origin": "*", "x-content-type-options": "nosniff"
        }});
      } catch { return json({ error: "catalog upstream unavailable" }, 502); }
    }
    const artifact = url.pathname.match(/^\/api\/v1\/artifacts\/([a-z0-9][a-z0-9+.-]{1,63})\/([0-9]+\.[0-9]+\.[0-9]+(?:[-+][0-9A-Za-z.-]+)?)$/);
    if (artifact) {
      try {
        const index = await readIndex();
        const entry = index.packages.find(p => p.name === artifact[1] && p.version === artifact[2]);
        if (!entry) return json({ error: "package artifact not found" }, 404);
        const key = "packages/" + entry.name + "/" + entry.version + "/" + entry.artifact.filename;
        const signed = await tigrisObjectUrl(key, env);
        const upstream = await fetch(signed, { method: request.method });
        if (!upstream.ok) return json({ error: "package artifact unavailable", upstreamStatus: upstream.status }, upstream.status === 404 ? 404 : 502);
        const headers = new Headers(upstream.headers);
        headers.set("cache-control", "public, max-age=300");
        headers.set("access-control-allow-origin", "*");
        headers.set("x-content-type-options", "nosniff");
        headers.set("content-disposition", 'attachment; filename="' + entry.artifact.filename.replace(/["\\]/g, "") + '"');
        return new Response(request.method === "HEAD" ? null : upstream.body, { status: 200, headers });
      } catch (error) { return json({ error: "artifact service unavailable", detail: error.message }, 503); }
    }
    const match = url.pathname.match(/^\/api\/v1\/packages\/([^/]+)(?:\/([^/]+))?$/);
    if (!match) return json({ error: "not found" }, 404);
    let name, version;
    try { name = decodeURIComponent(match[1]); version = match[2] ? decodeURIComponent(match[2]) : null; }
    catch { return json({ error: "invalid package path" }, 400); }
    if (!/^[a-z0-9][a-z0-9+.-]{1,63}$/.test(name)) return json({ error: "invalid package name" }, 400);
    try {
      const index = await readIndex();
      let packages = index.packages.filter(p => p.name === name);
      if (version !== null) {
        packages = packages.filter(p => p.version === version);
        if (!packages.length) return json({ error: "package version not found" }, 404);
        return json(packages[0]);
      }
      if (!packages.length) return json({ error: "package not found", name }, 404);
      packages.sort((a, b) => b.version.localeCompare(a.version, undefined, { numeric: true }));
      return json({ name, versions: packages });
    } catch { return json({ error: "repository index unavailable" }, 503); }
  }
};
