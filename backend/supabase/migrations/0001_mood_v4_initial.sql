-- ============================================================================
-- MOOD Cloud Backend v4.0 — Initial Supabase / PostgreSQL Schema
-- Compliant with supabase-postgres-best-practices:
--   * pgvector (HNSW cosine index) + pgcrypto
--   * Explicit bigint / timestamptz / text / smallint column types
--   * Every foreign key column explicitly indexed
--   * Row-Level Security (RLS) enabled on EVERY table with (select auth.jwt() ->> 'sub')
--   * Atomic idempotency_keys table with composite primary key
--   * match_recommended_tracks() RPC with Official-First OR Liked-Only gate
--     and geometric skip-pivot support
-- ============================================================================

begin;

-- 1. Required Extensions
create extension if not exists vector with schema extensions;
create extension if not exists pgcrypto with schema extensions;

-- 2. Channel Trust Registry (Synced to Android clients via ETag delta endpoint)
create table if not exists public.channel_trust_registry (
    channel_id      text primary key,
    channel_name    text not null,
    trust_tier      text not null check (trust_tier in ('OFFICIAL_ART_TRACK', 'OFFICIAL_CHANNEL', 'NON_OFFICIAL')),
    is_verified     boolean not null default false,
    deleted         boolean not null default false,
    updated_at      timestamptz not null default now(),
    updated_at_ms   bigint not null default ((extract(epoch from now()) * 1000)::bigint)
);

comment on table public.channel_trust_registry is
    'Authoritative channel trust tiers (Official Art Track, Official Channel, Non-Official) synced incrementally to MOOD clients.';

create index if not exists idx_channel_trust_registry_updated_at_ms
    on public.channel_trust_registry (updated_at_ms asc, channel_id asc);

create index if not exists idx_channel_trust_registry_active_tier
    on public.channel_trust_registry (trust_tier)
    where deleted = false;

-- 3. Canonical Track Catalog & 128-dim Acoustic/Co-Listening Embeddings
create table if not exists public.canonical_tracks (
    canonical_id        uuid primary key default gen_random_uuid(),
    primary_video_id    text not null unique check (primary_video_id ~ '^[A-Za-z0-9_-]{6,16}$'),
    isrc                text unique,
    title               text not null,
    normalized_title    text not null,
    artist_name         text not null,
    channel_id          text not null references public.channel_trust_registry (channel_id) on update cascade on delete restrict,
    trust_tier          text not null check (trust_tier in ('OFFICIAL_ART_TRACK', 'OFFICIAL_CHANNEL', 'NON_OFFICIAL')),
    release_year        smallint check (release_year is null or (release_year between 1900 and 2100)),
    duration_sec        integer not null check (duration_sec > 0),
    loudness_lufs       double precision,
    bpm                 double precision check (bpm is null or (bpm > 0 and bpm < 400)),
    energy              double precision check (energy is null or (energy >= 0 and energy <= 1)),
    valence             double precision check (valence is null or (valence >= 0 and valence <= 1)),
    embedding           extensions.vector(128),
    created_at          timestamptz not null default now(),
    updated_at          timestamptz not null default now()
);

-- Explicit FK index + lookup indexes
create index if not exists idx_canonical_tracks_channel_id
    on public.canonical_tracks (channel_id);

create index if not exists idx_canonical_tracks_normalized_title
    on public.canonical_tracks (normalized_title);

create index if not exists idx_canonical_tracks_trust_tier
    on public.canonical_tracks (trust_tier);

-- HNSW cosine index for fast top-K vector similarity search
create index if not exists idx_canonical_tracks_embedding_hnsw
    on public.canonical_tracks
    using hnsw (embedding extensions.vector_cosine_ops)
    with (m = 16, ef_construction = 64);

-- 4. Alternate Video ID Aliases -> Canonical Track Mapping
create table if not exists public.track_video_aliases (
    video_id        text primary key check (video_id ~ '^[A-Za-z0-9_-]{6,16}$'),
    canonical_id    uuid not null references public.canonical_tracks (canonical_id) on delete cascade,
    created_at      timestamptz not null default now()
);

create index if not exists idx_track_video_aliases_canonical_id
    on public.track_video_aliases (canonical_id);

-- 5. Cloud Lyrics Cache & Community Timing Offset Votes
create table if not exists public.cloud_lyrics (
    track_id                text primary key,
    synced_lrc              text,
    plain_lyrics            text,
    is_instrumental         boolean not null default false,
    community_offset_ms     integer not null default 0 check (community_offset_ms between -5000 and 5000),
    offset_vote_count       integer not null default 0 check (offset_vote_count >= 0),
    updated_at              timestamptz not null default now()
);

create table if not exists public.lyrics_offset_votes (
    track_id        text not null references public.cloud_lyrics (track_id) on delete cascade,
    user_id         text not null,
    offset_ms       integer not null check (offset_ms between -5000 and 5000),
    updated_at      timestamptz not null default now(),
    primary key (track_id, user_id)
);

create index if not exists idx_lyrics_offset_votes_user_id
    on public.lyrics_offset_votes (user_id);

-- 6. User Playback Events (Telemetry & Cloud Insights)
create table if not exists public.playback_events (
    user_id         text not null,
    event_id        text not null,
    video_id        text not null check (video_id ~ '^[A-Za-z0-9_-]{6,16}$'),
    canonical_id    uuid references public.canonical_tracks (canonical_id) on delete set null,
    title           text not null,
    artist_name     text not null,
    channel_id      text not null default '',
    played_ms       bigint not null check (played_ms >= 0),
    duration_ms     bigint not null default 0 check (duration_ms >= 0),
    local_hour      smallint not null check (local_hour between 0 and 23),
    outcome         text not null check (outcome in ('COMPLETED', 'POSITIVE', 'EARLY_SKIP', 'PARTIAL')),
    played_at       timestamptz not null,
    ingested_at     timestamptz not null default now(),
    primary key (user_id, event_id)
);

-- Explicit FK index + time-window aggregation indexes
create index if not exists idx_playback_events_canonical_id
    on public.playback_events (canonical_id);

create index if not exists idx_playback_events_user_played_at
    on public.playback_events (user_id, played_at desc);

create index if not exists idx_playback_events_user_video
    on public.playback_events (user_id, video_id);

-- 7. Atomic Idempotency Keys Table (Strict Idempotency Contract)
create table if not exists public.idempotency_keys (
    user_id             text not null,
    idempotency_key     text not null check (char_length(idempotency_key) between 8 and 128),
    payload_sha256      text not null,
    status              text not null check (status in ('IN_FLIGHT', 'COMPLETED')),
    response_status     smallint,
    response_body       jsonb,
    created_at          timestamptz not null default now(),
    updated_at          timestamptz not null default now(),
    expires_at          timestamptz not null default (now() + interval '7 days'),
    primary key (user_id, idempotency_key)
);

create index if not exists idx_idempotency_keys_expires_at
    on public.idempotency_keys (expires_at);

-- 8. Row-Level Security (RLS) on EVERY Table
-- Uses (select auth.jwt() ->> 'sub') so Firebase Auth 28-char non-UUID UIDs work natively
-- and Postgres evaluates the JWT subject once per statement (InitPlan), never per row.

alter table public.channel_trust_registry enable row level security;
alter table public.canonical_tracks enable row level security;
alter table public.track_video_aliases enable row level security;
alter table public.cloud_lyrics enable row level security;
alter table public.lyrics_offset_votes enable row level security;
alter table public.playback_events enable row level security;
alter table public.idempotency_keys enable row level security;

-- Public read-only catalog & lyrics policies (writes restricted to service_role)
create policy "channel_trust_registry_public_read"
    on public.channel_trust_registry
    for select
    to anon, authenticated
    using (true);

create policy "canonical_tracks_public_read"
    on public.canonical_tracks
    for select
    to anon, authenticated
    using (true);

create policy "track_video_aliases_public_read"
    on public.track_video_aliases
    for select
    to anon, authenticated
    using (true);

create policy "cloud_lyrics_public_read"
    on public.cloud_lyrics
    for select
    to anon, authenticated
    using (true);

-- Per-user isolated policies for votes, playback events, and idempotency keys
create policy "lyrics_offset_votes_owner_select"
    on public.lyrics_offset_votes
    for select
    to authenticated
    using (user_id = (select auth.jwt() ->> 'sub'));

create policy "lyrics_offset_votes_owner_insert"
    on public.lyrics_offset_votes
    for insert
    to authenticated
    with check (user_id = (select auth.jwt() ->> 'sub'));

create policy "lyrics_offset_votes_owner_update"
    on public.lyrics_offset_votes
    for update
    to authenticated
    using (user_id = (select auth.jwt() ->> 'sub'))
    with check (user_id = (select auth.jwt() ->> 'sub'));

create policy "playback_events_owner_select"
    on public.playback_events
    for select
    to authenticated
    using (user_id = (select auth.jwt() ->> 'sub'));

create policy "playback_events_owner_insert"
    on public.playback_events
    for insert
    to authenticated
    with check (user_id = (select auth.jwt() ->> 'sub'));

create policy "idempotency_keys_owner_select"
    on public.idempotency_keys
    for select
    to authenticated
    using (user_id = (select auth.jwt() ->> 'sub'));

create policy "idempotency_keys_owner_insert"
    on public.idempotency_keys
    for insert
    to authenticated
    with check (user_id = (select auth.jwt() ->> 'sub'));

create policy "idempotency_keys_owner_update"
    on public.idempotency_keys
    for update
    to authenticated
    using (user_id = (select auth.jwt() ->> 'sub'))
    with check (user_id = (select auth.jwt() ->> 'sub'));

-- 9. Hybrid Vector Recommendation RPC (Official-First OR Liked-Only + Core Title Dedup)
create or replace function public.match_recommended_tracks(
    query_embedding         extensions.vector(128),
    seed_video_id           text,
    seed_normalized_title   text,
    liked_video_ids         text[] default '{}',
    skipped_video_ids       text[] default '{}',
    match_limit             integer default 20
)
returns table (
    video_id        text,
    title           text,
    artist_name     text,
    channel_id      text,
    channel_name    text,
    trust_tier      text,
    release_year    smallint,
    similarity      double precision
)
language sql
stable
security invoker
set search_path = public, extensions
as $$
    with nearest_candidates as (
        select
            ct.primary_video_id as video_id,
            ct.title,
            ct.normalized_title,
            ct.artist_name,
            ct.channel_id,
            ct.trust_tier,
            ct.release_year,
            (ct.embedding <=> query_embedding)::double precision as distance
        from public.canonical_tracks ct
        where ct.embedding is not null
          and ct.primary_video_id <> seed_video_id
          and ct.normalized_title <> seed_normalized_title
          and not (ct.primary_video_id = any(skipped_video_ids))
          and (
              ct.trust_tier in ('OFFICIAL_ART_TRACK', 'OFFICIAL_CHANNEL')
              or ct.primary_video_id = any(liked_video_ids)
          )
        order by ct.embedding <=> query_embedding asc
        limit (greatest(1, least(match_limit, 50)) * 5)
    ),
    ranked as (
        select
            nc.video_id,
            nc.title,
            nc.artist_name,
            nc.channel_id,
            ctr.channel_name,
            nc.trust_tier,
            nc.release_year,
            (1.0 - nc.distance)::double precision as similarity,
            row_number() over (
                partition by nc.normalized_title
                order by nc.distance asc
            ) as title_rank
        from nearest_candidates nc
        inner join public.channel_trust_registry ctr
            on ctr.channel_id = nc.channel_id
        where ctr.deleted = false
    )
    select
        r.video_id,
        r.title,
        r.artist_name,
        r.channel_id,
        r.channel_name,
        r.trust_tier,
        r.release_year,
        r.similarity
    from ranked r
    where r.title_rank = 1
    order by r.similarity desc
    limit greatest(1, least(match_limit, 50));
$$;

-- 10. Robust Median Recalculation Helper for Lyrics Offset Votes
create or replace function public.recompute_lyrics_community_offset(p_track_id text)
returns table (
    community_offset_ms integer,
    offset_vote_count   integer
)
language plpgsql
security invoker
set search_path = public
as $$
declare
    v_median integer;
    v_count  integer;
begin
    select
        coalesce(round(percentile_cont(0.5) within group (order by offset_ms))::integer, 0),
        count(*)::integer
    into v_median, v_count
    from public.lyrics_offset_votes
    where track_id = p_track_id;

    update public.cloud_lyrics
    set community_offset_ms = v_median,
        offset_vote_count = v_count,
        updated_at = now()
    where track_id = p_track_id;

    return query select v_median, v_count;
end;
$$;

commit;
