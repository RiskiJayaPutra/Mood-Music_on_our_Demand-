-- ============================================================================
-- MOOD Cloud Backend v5.2 — Shared Lyric Translations & Dynamic Release Config
-- ============================================================================

begin;

-- 1. Shared Lyric Translations & Romanizations Cache
-- First user translating a JP/KR/EN track populates this table so every subsequent
-- MOOD client receives instant aligned translations with zero external API calls.
create table if not exists public.shared_lyric_translations (
    track_id            text not null,
    target_lang         text not null default 'id',
    source_lang         text not null default 'auto',
    line_count          integer not null check (line_count > 0 and line_count <= 500),
    translated_lines    jsonb not null,
    romanized_lines     jsonb not null,
    updated_at          timestamptz not null default now(),
    primary key (track_id, target_lang)
);

create index if not exists idx_shared_lyric_translations_updated_at
    on public.shared_lyric_translations (updated_at desc);

-- 2. Dynamic App Release Manifest & Remote Stream Itag Overrides
create table if not exists public.app_releases (
    version_code                integer primary key check (version_code > 0),
    version_name                text not null,
    min_required_version_code   integer not null default 1,
    mandatory                   boolean not null default false,
    title                       text not null,
    message                     text not null,
    release_notes               text not null default '',
    download_url                text not null,
    apk_url                     text not null default '',
    sha256                      text not null default '',
    data_saver_itags            integer[] not null default '{250,140,251,141}',
    high_quality_itags          integer[] not null default '{251,141,140,250}',
    active                      boolean not null default true,
    published_at                timestamptz not null default now()
);

create index if not exists idx_app_releases_active_version
    on public.app_releases (active, version_code desc)
    where active = true;

-- 3. Row-Level Security (RLS)
alter table public.shared_lyric_translations enable row level security;
alter table public.app_releases enable row level security;

create policy "shared_lyric_translations_public_read"
    on public.shared_lyric_translations
    for select
    to anon, authenticated
    using (true);

create policy "app_releases_public_read"
    on public.app_releases
    for select
    to anon, authenticated
    using (active = true);

commit;
