export interface Env {
  ENVIRONMENT: string;
  FIREBASE_PROJECT_ID: string;
  FIREBASE_PROJECT_NUMBER?: string;
  FIREBASE_APP_CHECK_ENFORCE?: string;
  ALLOWED_CORS_ORIGINS: string;
  CLOUD_RUN_ORIGIN: string;
  EDGE_SHARED_SECRET: string;
  UPSTASH_REDIS_REST_URL?: string;
  UPSTASH_REDIS_REST_TOKEN?: string;
  RATE_LIMIT_WINDOW_SEC?: string;
  RATE_LIMIT_MAX_REQUESTS?: string;
}

interface JwkKey extends JsonWebKey {
  kid?: string;
  alg?: string;
  use?: string;
}

interface JwksDocument {
  keys: JwkKey[];
}

interface CachedJwks {
  keys: Map<string, CryptoKey>;
  expiresAtMs: number;
  lastRefreshAttemptMs: number;
}

interface JwtHeader {
  alg?: string;
  kid?: string;
  typ?: string;
}

interface JwtPayload {
  iss?: string;
  aud?: string | string[];
  sub?: string;
  exp?: number;
  iat?: number;
  auth_time?: number;
}

const FIREBASE_AUTH_JWKS_URL =
  "https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com";
const FIREBASE_APP_CHECK_JWKS_URL =
  "https://firebaseappcheck.googleapis.com/v1/jwks";

const jwksCache = new Map<string, CachedJwks>();
const jwksInFlight = new Map<string, Promise<Map<string, CryptoKey>>>();
const JWKS_TTL_MS = 10 * 60 * 1000;
const JWKS_MIN_REFRESH_INTERVAL_MS = 30 * 1000;
const MAX_JWKS_BODY_BYTES = 64 * 1024;
const LYRICS_TRANSLATION_PATH_REGEX = /^\/v1\/lyrics\/[A-Za-z0-9_:-]{4,64}\/translation$/;

const CACHEABLE_PUBLIC_GET_PREFIXES = [
  "/v1/app/release",
  "/v1/config/client",
  "/v1/catalog/registry/delta",
  "/v1/catalog/resolve/",
  "/v1/lyrics/",
  "/v1/playlists/shared/",
  "/share/playlist/",
];

const PUBLIC_GET_PATTERNS: RegExp[] = [
  /^\/v1\/health$/,
  /^\/v1\/app\/release$/,
  /^\/v1\/config\/client$/,
  /^\/v1\/catalog\/registry\/delta$/,
  /^\/v1\/catalog\/resolve\/[A-Za-z0-9_-]{6,16}$/,
  /^\/v1\/lyrics\/[A-Za-z0-9_:-]{4,64}$/,
  /^\/v1\/lyrics\/[A-Za-z0-9_:-]{4,64}\/translation$/,
  /^\/v1\/playlists\/shared\/[A-Za-z0-9_-]{8,16}$/,
  /^\/share\/playlist\/[A-Za-z0-9_-]{8,16}$/,
];

const JAM_WS_PATH_REGEX = /^\/v1\/jam\/rooms\/[A-Za-z0-9]{6}\/ws$/;

function isAllowedOriginPath(pathname: string): boolean {
  return pathname.startsWith("/v1/") || pathname.startsWith("/share/playlist/");
}

function isNoStoreRoute(method: string, pathname: string): boolean {
  return pathname.startsWith("/v1/jam/") || method === "POST";
}

function isSharedPlaylistPublicGet(method: string, pathname: string): boolean {
  return (
    method === "GET" &&
    (pathname.startsWith("/share/playlist/") || pathname.startsWith("/v1/playlists/shared/"))
  );
}

function isPublicRoute(method: string, pathname: string): boolean {
  if (method !== "GET") return false;
  return PUBLIC_GET_PATTERNS.some((pattern) => pattern.test(pathname));
}

function isEdgeCacheable(method: string, pathname: string): boolean {
  if (method !== "GET") return false;
  return CACHEABLE_PUBLIC_GET_PREFIXES.some((prefix) => pathname.startsWith(prefix));
}

function buildCanonicalCacheKey(url: URL): Request {
  const canonical = new URL(url.origin + url.pathname);
  if (url.pathname === "/v1/catalog/registry/delta") {
    const since = url.searchParams.get("since");
    const limit = url.searchParams.get("limit");
    if (since !== null) canonical.searchParams.set("since", since);
    if (limit !== null) canonical.searchParams.set("limit", limit);
  } else if (LYRICS_TRANSLATION_PATH_REGEX.test(url.pathname)) {
    const lang = url.searchParams.get("lang");
    if (lang !== null) canonical.searchParams.set("lang", lang.trim().toLowerCase());
  }
  return new Request(canonical.toString(), { method: "GET" });
}

function stripNonCacheableHeaders(headers: Headers): void {
  headers.delete("Vary");
  headers.delete("Set-Cookie");
  headers.delete("X-RateLimit-Remaining");
  headers.delete("X-Mood-Edge-Cache");
  const keysToDelete: string[] = [];
  headers.forEach((_value, key) => {
    if (key.toLowerCase().startsWith("access-control-")) {
      keysToDelete.push(key);
    }
  });
  for (const key of keysToDelete) {
    headers.delete(key);
  }
}

function parseAllowedOrigins(raw: string | undefined): Set<string> {
  if (!raw) return new Set();
  return new Set(
    raw
      .split(",")
      .map((item) => item.trim())
      .filter((item) => item.length > 0 && item !== "*")
  );
}

function applySecurityAndCorsHeaders(
  headers: Headers,
  origin: string | null,
  allowedOrigins: Set<string>,
  isHtmlPreview = false
): void {
  headers.set("X-Content-Type-Options", "nosniff");
  headers.set("X-Frame-Options", "DENY");
  headers.set("Referrer-Policy", "no-referrer");
  headers.set("Strict-Transport-Security", "max-age=31536000; includeSubDomains");
  headers.set(
    "Content-Security-Policy",
    isHtmlPreview
      ? "default-src 'none'; style-src 'unsafe-inline'; img-src https:; frame-ancestors 'none'"
      : "default-src 'none'; frame-ancestors 'none'"
  );
  headers.set("Vary", appendVary(headers.get("Vary"), "Origin"));

  headers.delete("Access-Control-Allow-Origin");
  headers.delete("Access-Control-Allow-Credentials");
  headers.delete("Access-Control-Allow-Methods");
  headers.delete("Access-Control-Allow-Headers");
  headers.delete("Access-Control-Max-Age");

  if (origin && allowedOrigins.has(origin)) {
    headers.set("Access-Control-Allow-Origin", origin);
    headers.set("Access-Control-Allow-Methods", "GET, POST, PUT, OPTIONS");
    headers.set(
      "Access-Control-Allow-Headers",
      "Authorization, Content-Type, Idempotency-Key, If-None-Match, X-Firebase-AppCheck"
    );
    headers.set("Access-Control-Max-Age", "600");
  }
}

function appendVary(existing: string | null, value: string): string {
  if (!existing) return value;
  const tokens = existing.split(",").map((t) => t.trim().toLowerCase());
  if (tokens.includes(value.toLowerCase())) return existing;
  return `${existing}, ${value}`;
}

function apiErrorResponse(
  status: number,
  code: string,
  message: string,
  origin: string | null,
  allowedOrigins: Set<string>,
  extraHeaders?: Record<string, string>
): Response {
  const headers = new Headers({ "Content-Type": "application/json; charset=utf-8" });
  if (extraHeaders) {
    for (const [key, value] of Object.entries(extraHeaders)) {
      headers.set(key, value);
    }
  }
  applySecurityAndCorsHeaders(headers, origin, allowedOrigins);
  return new Response(
    JSON.stringify({
      error: {
        code,
        message,
      },
    }),
    { status, headers }
  );
}

function base64UrlToUint8Array(input: string): Uint8Array {
  const normalized = input.replace(/-/g, "+").replace(/_/g, "/");
  const padding = normalized.length % 4 === 0 ? "" : "=".repeat(4 - (normalized.length % 4));
  const binary = atob(normalized + padding);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) {
    bytes[i] = binary.charCodeAt(i);
  }
  return bytes;
}

function decodeJwtJson<T>(segment: string): T {
  const decoded = new TextDecoder().decode(base64UrlToUint8Array(segment));
  return JSON.parse(decoded) as T;
}

async function readBoundedText(response: Response, maxBytes: number): Promise<string> {
  const contentLength = Number.parseInt(response.headers.get("Content-Length") ?? "", 10);
  if (Number.isFinite(contentLength) && contentLength > maxBytes) {
    throw new Error(`Response body exceeds ${maxBytes} byte limit`);
  }
  if (!response.body) {
    return "";
  }
  const reader = response.body.getReader();
  const chunks: Uint8Array[] = [];
  let totalBytes = 0;
  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      if (!value) continue;
      totalBytes += value.byteLength;
      if (totalBytes > maxBytes) {
        await reader.cancel();
        throw new Error(`Response body exceeds ${maxBytes} byte limit`);
      }
      chunks.push(value);
    }
  } finally {
    reader.releaseLock();
  }
  const combined = new Uint8Array(totalBytes);
  let offset = 0;
  for (const chunk of chunks) {
    combined.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return new TextDecoder().decode(combined);
}

async function getJwksKeys(jwksUrl: string, forceRefresh = false): Promise<Map<string, CryptoKey>> {
  const now = Date.now();
  const cached = jwksCache.get(jwksUrl);
  if (!forceRefresh && cached && cached.expiresAtMs > now) {
    return cached.keys;
  }

  // Cooldown guard prevents unknown-kid amplification DoS against JWKS endpoints
  if (cached && now - cached.lastRefreshAttemptMs < JWKS_MIN_REFRESH_INTERVAL_MS) {
    return cached.keys;
  }

  const existingInFlight = jwksInFlight.get(jwksUrl);
  if (existingInFlight) {
    return existingInFlight;
  }

  const fetchPromise = (async (): Promise<Map<string, CryptoKey>> => {
    const attemptMs = Date.now();
    jwksCache.set(jwksUrl, {
      keys: cached?.keys ?? new Map<string, CryptoKey>(),
      expiresAtMs: cached?.expiresAtMs ?? 0,
      lastRefreshAttemptMs: attemptMs,
    });

    const response = await fetch(jwksUrl, {
      cf: { cacheTtl: 600, cacheEverything: true },
    });
    if (!response.ok) {
      throw new Error(`JWKS fetch failed (${response.status})`);
    }

    const rawText = await readBoundedText(response, MAX_JWKS_BODY_BYTES);
    const doc = JSON.parse(rawText) as JwksDocument;
    const keys = new Map<string, CryptoKey>();
    for (const jwk of doc.keys ?? []) {
      if (!jwk.kid || jwk.kty !== "RSA") continue;
      const cryptoKey = await crypto.subtle.importKey(
        "jwk",
        jwk,
        { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
        false,
        ["verify"]
      );
      keys.set(jwk.kid, cryptoKey);
    }

    jwksCache.set(jwksUrl, {
      keys,
      expiresAtMs: attemptMs + JWKS_TTL_MS,
      lastRefreshAttemptMs: attemptMs,
    });
    return keys;
  })().finally(() => {
    jwksInFlight.delete(jwksUrl);
  });

  jwksInFlight.set(jwksUrl, fetchPromise);
  return fetchPromise;
}

async function verifyRs256Jwt(
  token: string,
  jwksUrl: string,
  expectedIssuer: string,
  expectedAudience: string
): Promise<JwtPayload | null> {
  const parts = token.split(".");
  if (parts.length !== 3) return null;

  let header: JwtHeader;
  let payload: JwtPayload;
  try {
    header = decodeJwtJson<JwtHeader>(parts[0]);
    payload = decodeJwtJson<JwtPayload>(parts[1]);
  } catch {
    return null;
  }

  if (header.alg !== "RS256" || !header.kid) return null;

  const nowSec = Math.floor(Date.now() / 1000);
  if (typeof payload.exp !== "number" || payload.exp <= nowSec - 30) return null;
  if (typeof payload.iat !== "number" || payload.iat > nowSec + 60) return null;
  if (payload.iss !== expectedIssuer) return null;

  const audMatch = Array.isArray(payload.aud)
    ? payload.aud.includes(expectedAudience)
    : payload.aud === expectedAudience;
  if (!audMatch) return null;
  if (!payload.sub || payload.sub.trim().length === 0) return null;

  let keys = await getJwksKeys(jwksUrl, false);
  let key = keys.get(header.kid);
  if (!key) {
    keys = await getJwksKeys(jwksUrl, true);
    key = keys.get(header.kid);
  }
  if (!key) return null;

  const signingInput = new TextEncoder().encode(`${parts[0]}.${parts[1]}`);
  const signature = base64UrlToUint8Array(parts[2]);
  const valid = await crypto.subtle.verify("RSASSA-PKCS1-v1_5", key, signature, signingInput);
  return valid ? payload : null;
}

async function verifyFirebaseIdToken(
  authHeader: string | null,
  projectId: string
): Promise<string | null> {
  if (!authHeader || !authHeader.startsWith("Bearer ")) return null;
  const token = authHeader.slice("Bearer ".length).trim();
  if (!token) return null;

  const payload = await verifyRs256Jwt(
    token,
    FIREBASE_AUTH_JWKS_URL,
    `https://securetoken.google.com/${projectId}`,
    projectId
  );
  return payload?.sub ?? null;
}

async function verifyAppCheckToken(
  appCheckHeader: string | null,
  projectNumber: string
): Promise<boolean> {
  if (!appCheckHeader || appCheckHeader.trim().length === 0) return false;
  const payload = await verifyRs256Jwt(
    appCheckHeader.trim(),
    FIREBASE_APP_CHECK_JWKS_URL,
    `https://firebaseappcheck.googleapis.com/${projectNumber}`,
    `projects/${projectNumber}`
  );
  return payload !== null;
}

async function checkSlidingWindowRateLimit(
  env: Env,
  subjectKey: string
): Promise<{ allowed: boolean; retryAfterSec: number; remaining: number }> {
  const windowSec = Math.max(1, Number.parseInt(env.RATE_LIMIT_WINDOW_SEC ?? "60", 10) || 60);
  const maxRequests = Math.max(1, Number.parseInt(env.RATE_LIMIT_MAX_REQUESTS ?? "120", 10) || 120);

  if (!env.UPSTASH_REDIS_REST_URL || !env.UPSTASH_REDIS_REST_TOKEN) {
    return { allowed: true, retryAfterSec: 0, remaining: maxRequests };
  }

  const nowMs = Date.now();
  const windowStartMs = nowMs - windowSec * 1000;
  const redisKey = `mood:rl:v4:${subjectKey}`;
  const member = `${nowMs}-${crypto.randomUUID()}`;

  const pipelineBody = [
    ["ZREMRANGEBYSCORE", redisKey, "0", String(windowStartMs)],
    ["ZADD", redisKey, String(nowMs), member],
    ["ZCARD", redisKey],
    ["PEXPIRE", redisKey, String(windowSec * 1000)],
  ];

  try {
    const res = await fetch(`${env.UPSTASH_REDIS_REST_URL.replace(/\/$/, "")}/pipeline`, {
      method: "POST",
      headers: {
        Authorization: `Bearer ${env.UPSTASH_REDIS_REST_TOKEN}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify(pipelineBody),
    });

    if (!res.ok) {
      // Fail open on transient Redis outage so playback is not interrupted
      return { allowed: true, retryAfterSec: 0, remaining: maxRequests };
    }

    const results = (await res.json()) as Array<{ result?: number }>;
    const count = Number(results[2]?.result ?? 0);
    const remaining = Math.max(0, maxRequests - count);
    return {
      allowed: count <= maxRequests,
      retryAfterSec: count > maxRequests ? windowSec : 0,
      remaining,
    };
  } catch {
    return { allowed: true, retryAfterSec: 0, remaining: maxRequests };
  }
}

function normalizeEtag(etag: string | null): string | null {
  if (!etag) return null;
  return etag.trim().replace(/^W\//i, "").replace(/^"|"$/g, "");
}

function etagsMatch(ifNoneMatch: string | null, currentEtag: string | null): boolean {
  const target = normalizeEtag(currentEtag);
  if (!ifNoneMatch || !target) return false;
  return ifNoneMatch
    .split(",")
    .map((candidate) => normalizeEtag(candidate))
    .some((candidate) => candidate === "*" || candidate === target);
}

export default {
  async fetch(request: Request, env: Env, ctx: ExecutionContext): Promise<Response> {
    const url = new URL(request.url);
    const origin = request.headers.get("Origin");
    const allowedOrigins = parseAllowedOrigins(env.ALLOWED_CORS_ORIGINS);

    // Handle CORS preflight strictly against allowlist
    if (request.method === "OPTIONS") {
      if (origin && !allowedOrigins.has(origin)) {
        return apiErrorResponse(403, "CORS_ORIGIN_FORBIDDEN", "Origin is not allowed", null, allowedOrigins);
      }
      const headers = new Headers();
      applySecurityAndCorsHeaders(headers, origin, allowedOrigins);
      return new Response(null, { status: 204, headers });
    }

    if (!isAllowedOriginPath(url.pathname)) {
      return apiErrorResponse(404, "NOT_FOUND", "Endpoint not found", origin, allowedOrigins);
    }

    const isWebSocketUpgrade =
      request.headers.get("Upgrade")?.toLowerCase() === "websocket" &&
      JAM_WS_PATH_REGEX.test(url.pathname);
    const isHtmlPreviewRoute =
      request.method === "GET" && url.pathname.startsWith("/share/playlist/");
    const publicRoute = isPublicRoute(request.method, url.pathname);

    // Pre-auth IP sliding-window rate limit runs BEFORE JWT/JWKS verification to stop auth floods
    const clientIp = request.headers.get("CF-Connecting-IP") ?? "unknown";
    let rateLimit = await checkSlidingWindowRateLimit(env, `ip:${clientIp}`);
    if (!rateLimit.allowed) {
      return apiErrorResponse(
        429,
        "RATE_LIMITED",
        "Too many requests. Please retry shortly.",
        origin,
        allowedOrigins,
        { "Retry-After": String(rateLimit.retryAfterSec) }
      );
    }

    let verifiedUid: string | null = null;
    let appCheckVerified = false;

    if (!publicRoute) {
      const wsQueryToken = isWebSocketUpgrade ? url.searchParams.get("token")?.trim() : null;
      const effectiveAuthHeader =
        request.headers.get("Authorization") ??
        (wsQueryToken ? `Bearer ${wsQueryToken}` : null);

      try {
        verifiedUid = await verifyFirebaseIdToken(
          effectiveAuthHeader,
          env.FIREBASE_PROJECT_ID
        );
      } catch {
        return apiErrorResponse(
          503,
          "AUTH_PROVIDER_UNAVAILABLE",
          "Unable to verify identity token",
          origin,
          allowedOrigins
        );
      }

      if (!verifiedUid) {
        return apiErrorResponse(
          401,
          "UNAUTHORIZED",
          "Valid Firebase ID token required",
          origin,
          allowedOrigins
        );
      }

      const enforceAppCheck = (env.FIREBASE_APP_CHECK_ENFORCE ?? "false").toLowerCase() === "true";
      const appCheckProjectNumber = env.FIREBASE_PROJECT_NUMBER?.trim() ?? "";
      const hasValidProjectNumber = /^\d+$/.test(appCheckProjectNumber);

      if (enforceAppCheck && !hasValidProjectNumber) {
        return apiErrorResponse(
          500,
          "SERVER_MISCONFIGURED",
          "App Check enforcement requires a numeric FIREBASE_PROJECT_NUMBER",
          origin,
          allowedOrigins
        );
      }

      const appCheckToken = request.headers.get("X-Firebase-AppCheck");
      if (appCheckToken && hasValidProjectNumber) {
        try {
          appCheckVerified = await verifyAppCheckToken(appCheckToken, appCheckProjectNumber);
        } catch {
          appCheckVerified = false;
        }
      }

      if (enforceAppCheck && !appCheckVerified) {
        return apiErrorResponse(
          401,
          "APP_CHECK_REQUIRED",
          "Valid Firebase App Check attestation required",
          origin,
          allowedOrigins
        );
      }

      const uidRateLimit = await checkSlidingWindowRateLimit(env, `uid:${verifiedUid}`);
      if (!uidRateLimit.allowed) {
        return apiErrorResponse(
          429,
          "RATE_LIMITED",
          "Too many requests. Please retry shortly.",
          origin,
          allowedOrigins,
          { "Retry-After": String(uidRateLimit.retryAfterSec) }
        );
      }
      rateLimit = {
        allowed: true,
        retryAfterSec: 0,
        remaining: Math.min(rateLimit.remaining, uidRateLimit.remaining),
      };
    }

    // Edge cache check strictly gated on public cacheable GET routes + canonical cacheKey
    const cacheable = publicRoute && isEdgeCacheable(request.method, url.pathname);
    const cache = caches.default;
    const cacheKey = cacheable ? buildCanonicalCacheKey(url) : null;

    if (cacheable && cacheKey) {
      const cachedResponse = await cache.match(cacheKey);
      if (cachedResponse) {
        const cachedEtag = cachedResponse.headers.get("ETag");
        if (etagsMatch(request.headers.get("If-None-Match"), cachedEtag)) {
          const notModifiedHeaders = new Headers();
          if (cachedEtag) notModifiedHeaders.set("ETag", cachedEtag);
          const cc = cachedResponse.headers.get("Cache-Control");
          if (cc) notModifiedHeaders.set("Cache-Control", cc);
          notModifiedHeaders.set("X-RateLimit-Remaining", String(rateLimit.remaining));
          notModifiedHeaders.set("X-Mood-Edge-Cache", "HIT");
          applySecurityAndCorsHeaders(notModifiedHeaders, origin, allowedOrigins);
          return new Response(null, { status: 304, headers: notModifiedHeaders });
        }

        const hitHeaders = new Headers(cachedResponse.headers);
        stripNonCacheableHeaders(hitHeaders);
        if (isSharedPlaylistPublicGet(request.method, url.pathname)) {
          hitHeaders.set("Cache-Control", "public, max-age=120");
        }
        hitHeaders.set("X-RateLimit-Remaining", String(rateLimit.remaining));
        hitHeaders.set("X-Mood-Edge-Cache", "HIT");
        applySecurityAndCorsHeaders(hitHeaders, origin, allowedOrigins, isHtmlPreviewRoute);
        return new Response(cachedResponse.body, {
          status: cachedResponse.status,
          headers: hitHeaders,
        });
      }
    }

    // Proxy to Cloud Run Origin — always strip spoofable internal headers first
    const upstreamUrl = new URL(url.pathname + url.search, env.CLOUD_RUN_ORIGIN);
    const upstreamHeaders = new Headers(request.headers);
    upstreamHeaders.delete("X-Mood-User-Id");
    upstreamHeaders.delete("X-Mood-Edge-Secret");
    upstreamHeaders.delete("X-Mood-App-Check-Verified");
    upstreamHeaders.delete("Host");

    if (publicRoute) {
      upstreamHeaders.delete("Authorization");
      upstreamHeaders.delete("Cookie");
    }

    if (env.EDGE_SHARED_SECRET) {
      upstreamHeaders.set("X-Mood-Edge-Secret", env.EDGE_SHARED_SECRET);
      if (verifiedUid) {
        upstreamHeaders.set("X-Mood-User-Id", verifiedUid);
        upstreamHeaders.set("X-Mood-App-Check-Verified", String(appCheckVerified));
      }
    }

    const upstreamRequest = new Request(upstreamUrl.toString(), {
      method: request.method,
      headers: upstreamHeaders,
      body: request.method === "GET" || request.method === "HEAD" ? undefined : request.body,
      redirect: "manual",
    });

    let upstreamResponse: Response;
    try {
      upstreamResponse = await fetch(upstreamRequest);
    } catch {
      return apiErrorResponse(
        502,
        "UPSTREAM_UNAVAILABLE",
        "Backend origin temporarily unreachable",
        origin,
        allowedOrigins
      );
    }

    // Pass through WebSocket 101 upgrades directly so Cloudflare preserves the upgraded socket
    if (isWebSocketUpgrade && upstreamResponse.status === 101) {
      return upstreamResponse;
    }

    const responseHeaders = new Headers(upstreamResponse.headers);
    if (isNoStoreRoute(request.method, url.pathname)) {
      responseHeaders.set("Cache-Control", "private, no-store");
    } else if (isSharedPlaylistPublicGet(request.method, url.pathname) && upstreamResponse.status === 200) {
      responseHeaders.set("Cache-Control", "public, max-age=120");
    }

    const effectiveCacheControl = responseHeaders.get("Cache-Control")?.toLowerCase() ?? "";
    const shouldStoreInEdgeCache =
      cacheable &&
      cacheKey !== null &&
      upstreamResponse.status === 200 &&
      !isNoStoreRoute(request.method, url.pathname) &&
      !effectiveCacheControl.includes("private") &&
      !effectiveCacheControl.includes("no-store");

    responseHeaders.set("X-RateLimit-Remaining", String(rateLimit.remaining));
    if (cacheable) {
      responseHeaders.set("X-Mood-Edge-Cache", "MISS");
    }
    applySecurityAndCorsHeaders(responseHeaders, origin, allowedOrigins, isHtmlPreviewRoute);

    const clientResponse = new Response(upstreamResponse.body, {
      status: upstreamResponse.status,
      headers: responseHeaders,
    });

    if (shouldStoreInEdgeCache && cacheKey) {
      const cacheHeaders = new Headers(responseHeaders);
      stripNonCacheableHeaders(cacheHeaders);
      const toCache = new Response(clientResponse.clone().body, {
        status: upstreamResponse.status,
        headers: cacheHeaders,
      });
      ctx.waitUntil(cache.put(cacheKey, toCache));
    }

    return clientResponse;
  },
};
