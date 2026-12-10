# MOOD Cloud Backend v4.0

Production-ready three-tier cloud architecture powering MOOD's official-first hybrid recommendations, incremental trust registry sync, resilient stream fallback, community-synced lyrics offsets, idempotent telemetry ingestion, and cross-device listening insights.

## Architecture Overview

```
Android App (MOOD v4)
   │  HTTPS + Firebase ID Token + Firebase App Check (Play Integrity)
   ▼
Cloudflare Edge Worker (`backend/edge-worker`)
   ├── Web Crypto RS256 JWKS verification (Firebase Auth + App Check)
   ├── Upstash Redis REST sliding-window rate limiter
   ├── Edge cache (`caches.default`) + ETag / `If-None-Match` 304
   ├── Security headers + explicit CORS origin allowlist
   └── Trusted hop (`X-Mood-User-Id` + `X-Mood-Edge-Secret`)
   ▼
Google Cloud Run Kotlin/Ktor API (`backend/api`)
   ├── Strict boundary validation & unified `APIError` envelope
   ├── Multi-centroid + geometric skip-pivot (`s_t - 0.6 * e_skip`) recommender
   ├── Circuit-breaker & SSRF-protected fallback stream resolver
   ├── Outlier-resistant robust median lyrics offset aggregator
   └── Atomic SHA-256 idempotency guard (`202` / `200 replay` / `409` / `422`)
   ▼
Supabase PostgreSQL + pgvector (`backend/supabase/migrations`)
   ├── HNSW cosine index (`vector(128)`) & `match_recommended_tracks()` RPC
   ├── Row-Level Security (RLS) on every table using `(select auth.uid())`
   └── Composite-PK `idempotency_keys` & indexed foreign keys
```

## Shared `/v1/*` API Contract

All errors return a uniform JSON envelope:
```json
{ "error": { "code": "VALIDATION_ERROR", "message": "...", "details": { "field": "..." } } }
```

| Method & Path | Auth | Caching / Idempotency | Purpose |
|---|---|---|---|
| `GET /v1/health` | Public | `no-cache` | Liveness & version (`4.0.0`) probe |
| `GET /v1/config/client` | Public | `ETag` + `304` | Remote flags & recommender weights |
| `GET /v1/catalog/registry/delta?since=&limit=` | Public | `ETag` + `304` | Incremental channel trust registry sync |
| `GET /v1/catalog/resolve/{videoId}` | Public | `max-age=300` | Canonical track & audio metadata resolution |
| `POST /v1/recommendations/next` | Required | — | Hybrid official-first / liked-only recommender with skip-pivot & core-title dedup |
| `GET /v1/streams/fallback/{videoId}?quality=` | Required | `no-store` | Circuit-breaker & SSRF-guarded audio stream fallback |
| `GET /v1/lyrics/{trackId}` | Public | `max-age=60` | Cloud synced/plain lyrics + community median offset |
| `PUT /v1/lyrics/{trackId}/offset` | Required | Per-user upsert | Submit `-5000..5000` ms timing vote, recompute median |
| `POST /v1/events/playback/batch` | Required | `Idempotency-Key` | Batch playback ingestion (`1..100` events), atomic dedup & replay |
| `GET /v1/insights/summary?window=30d\|365d\|all` | Required | `no-store` | Per-user listening minutes, top artists/tracks & time buckets |

## Local Development & Verification

1. Copy `backend/.env.example` to `backend/.env` and populate development values (never commit `.env`).
2. Run the Ktor API test suite (requires JDK 17):
   ```powershell
   .\gradlew.bat -p backend\api test
   ```
3. Run the Ktor API locally:
   ```powershell
   .\gradlew.bat -p backend\api run
   ```

## Production Deployment

### 1. Supabase PostgreSQL (`pgvector` + RLS)
```bash
supabase link --project-ref <your-project-ref>
supabase db push --file backend/supabase/migrations/0001_mood_v4_initial.sql
```
- Use the Supabase **Transaction Pooler** (`:6543`, `prepareThreshold=0`) connection string in Cloud Run.
- Verify RLS is active on all 7 tables and service-role keys are stored only in Secret Manager.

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

### 3. Cloudflare Edge Worker (`backend/edge-worker`)
```bash
cd backend/edge-worker
npm install
npx wrangler secret put EDGE_SHARED_SECRET
npx wrangler secret put UPSTASH_REDIS_REST_URL
npx wrangler secret put UPSTASH_REDIS_REST_TOKEN
npx wrangler deploy
```

### 4. Firebase App Check + Google Play Integrity
1. In Firebase Console -> **App Check** -> register the Android app with **Play Integrity** provider (add release SHA-256 certificate fingerprints from Google Play App Signing).
2. Enable enforcement for Firestore & custom backend endpoints; set `FIREBASE_APP_CHECK_ENFORCE="true"` in `wrangler.toml`.
3. Rotate `EDGE_SHARED_SECRET` identically in both Google Secret Manager and Cloudflare Workers secrets.
