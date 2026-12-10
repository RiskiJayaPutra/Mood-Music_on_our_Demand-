# MOOD Cloud Backend v4.0

Three-tier optional cloud architecture powering MOOD's official-first hybrid recommendations, incremental channel trust registry sync, resilient audio stream fallback, community-calibrated lyric timing offsets, idempotent playback telemetry ingestion, and cross-device listening insights.

Return to the main project documentation: [../README.md](../README.md).

---

## Architecture Overview

```text
Android Client (MOOD v4.0.0)
   |  HTTPS + Firebase ID Token + Firebase App Check (Play Integrity)
   v
Cloudflare Edge Worker (backend/edge-worker)
   |-- Web Crypto RS256 JWKS verification (Firebase Auth + App Check)
   |-- Upstash Redis REST sliding-window rate limiter
   |-- Edge cache (caches.default) + ETag / If-None-Match 304
   |-- Security headers + explicit CORS origin allowlist
   +-- Trusted internal hop (X-Mood-User-Id + X-Mood-Edge-Secret)
   v
Google Cloud Run API - Kotlin / Ktor (backend/api)
   |-- Strict boundary validation and uniform APIError envelope
   |-- Multi-centroid + geometric skip-pivot (s_t - 0.6 * e_skip) recommender
   |-- Official-First or Liked-Only gate + core song title deduplication
   |-- Circuit-breaker and SSRF-protected fallback stream resolver
   |-- Outlier-resistant robust median lyrics offset aggregator
   +-- Atomic SHA-256 idempotency guard (202 / 200 replay / 409 / 422)
   v
Supabase PostgreSQL 16 + pgvector (backend/supabase/migrations)
   |-- HNSW cosine index (vector(128)) and match_recommended_tracks() RPC
   |-- Row-Level Security (RLS) on all tables using (select auth.uid())
   +-- Composite-PK idempotency_keys and indexed foreign keys
```

---

## Shared `/v1` API Contract

Every error response uses a single consistent JSON structure without exposing internal stack traces:

```json
{
  "error": {
    "code": "VALIDATION_ERROR",
    "message": "Invalid videoId format",
    "details": {
      "field": "videoId"
    }
  }
}
```

| Method & Endpoint | Auth | Caching / Idempotency | Description |
| :--- | :--- | :--- | :--- |
| `GET /v1/health` | Public | `no-cache` | Liveness and service version (`4.0.0`) probe |
| `GET /v1/config/client` | Public | `ETag` + `304` | Remote feature flags and recommender weights |
| `GET /v1/catalog/registry/delta?since=&limit=` | Public | `ETag` + `304` | Incremental channel trust registry delta sync |
| `GET /v1/catalog/resolve/{videoId}` | Public | `max-age=300` | Canonical track, ISRC, and acoustic metadata lookup |
| `POST /v1/recommendations/next` | Required | None | Hybrid official-first / liked-only candidate ranking with skip-pivot and core-title dedup |
| `GET /v1/streams/fallback/{videoId}?quality=` | Required | `no-store` | Circuit-breaker and SSRF-guarded fallback audio stream resolver |
| `GET /v1/lyrics/{trackId}` | Public | `max-age=60` | Cached synced/plain lyrics plus community median timing offset |
| `PUT /v1/lyrics/{trackId}/offset` | Required | Per-user upsert | Submit `-5000..5000` ms timing vote and recompute robust median |
| `POST /v1/events/playback/batch` | Required | `Idempotency-Key` | Batch playback ingestion (`1..100` events) with atomic dedup, payload-hash validation, and replay |
| `GET /v1/insights/summary?window=30d\|365d\|all` | Required | `no-store` | Per-user listening minutes, top artists, top tracks, and time-of-day distribution |

### Idempotency Semantics (`POST /v1/events/playback/batch`)

| Scenario | HTTP Status | Behavior |
| :--- | :---: | :--- |
| Missing `Idempotency-Key` header | `400` | Rejected at boundary |
| New key with valid payload | `202` | Atomically claimed, persisted, response cached |
| Retry with identical key and identical SHA-256 payload | `200` | Replays original response (`replayed: true`) without double-counting |
| Concurrent duplicate while original request is still executing | `409` | Rejected with `IDEMPOTENCY_IN_FLIGHT` |
| Same key reused with a different payload body | `422` | Rejected with `IDEMPOTENCY_KEY_REUSED` |

---

## Local Development and Verification

1. Copy [backend/.env.example](.env.example) to `backend/.env` and fill local development values (`.env` is gitignored and must never be committed).
2. Run the Ktor integration test suite (JDK 17 required):
   ```powershell
   .\gradlew.bat -p backend\api test
   ```
3. Run the Ktor API server locally on port `8080`:
   ```powershell
   .\gradlew.bat -p backend\api run
   ```

---

## Production Deployment

### 1. Supabase PostgreSQL (`pgvector` + RLS)

```bash
supabase link --project-ref <your-project-ref>
supabase db push --file backend/supabase/migrations/0001_mood_v4_initial.sql
```

- Configure Cloud Run to connect via the Supabase **Transaction Pooler** (`:6543`, `prepareThreshold=0`).
- Confirm Row-Level Security is active across all 7 tables and store the service-role key exclusively in Secret Manager.

### 2. Google Cloud Run (`backend/api`)

```bash
gcloud builds submit backend/api --tag gcr.io/<GCP_PROJECT_ID>/mood-backend-api:4.0.0
gcloud run deploy mood-backend-api \
  --image gcr.io/<GCP_PROJECT_ID>/mood-backend-api:4.0.0 \
  --region us-central1 \
  --allow-unauthenticated \
  --min-instances 0 \
  --max-instances 20 \
  --set-env-vars FIREBASE_PROJECT_ID=<FIREBASE_PROJECT_ID> \
  --set-secrets EDGE_SHARED_SECRET=mood-edge-shared-secret:latest
```

### 3. Cloudflare Workers Edge Gateway (`backend/edge-worker`)

```bash
cd backend/edge-worker
npm install
npx wrangler secret put EDGE_SHARED_SECRET
npx wrangler secret put UPSTASH_REDIS_REST_URL
npx wrangler secret put UPSTASH_REDIS_REST_TOKEN
npx wrangler deploy
```

### 4. Firebase App Check and Play Integrity

1. In Firebase Console under **App Check**, register the Android app with the **Play Integrity** provider and add release SHA-256 certificate fingerprints.
2. Enable App Check enforcement for Cloud Firestore and custom backend endpoints, then set `FIREBASE_APP_CHECK_ENFORCE = "true"` in `backend/edge-worker/wrangler.toml`.
3. Rotate `EDGE_SHARED_SECRET` identically in Google Secret Manager and Cloudflare Workers secrets.
