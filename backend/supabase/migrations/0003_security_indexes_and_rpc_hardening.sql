-- ============================================================================
-- MOOD Cloud Backend — Security Hardening, Index Optimization & RPC Lockdown
-- Additive migration compliant with supabase-postgres-best-practices:
--   * Restricts recompute_lyrics_community_offset(text) to service_role only
--     with SECURITY DEFINER + locked search_path
--   * Adds updated_by audit column & JSONB array CHECK constraints to
--     shared_lyric_translations
--   * Optimizes partial indexes on app_releases and playback_events
-- ============================================================================

begin;

-- 1. Lock down community offset recomputation RPC to service_role only
alter function public.recompute_lyrics_community_offset(text)
    security definer
    set search_path = public;

revoke all on function public.recompute_lyrics_community_offset(text)
    from public, anon, authenticated;

grant execute on function public.recompute_lyrics_community_offset(text)
    to service_role;

-- 2. Harden shared_lyric_translations with audit attribution & JSONB array CHECKs
alter table public.shared_lyric_translations
    add column if not exists updated_by text;

alter table public.shared_lyric_translations
    drop constraint if exists chk_shared_lyric_translations_updated_by_len;
alter table public.shared_lyric_translations
    add constraint chk_shared_lyric_translations_updated_by_len
    check (updated_by is null or char_length(updated_by) <= 128);

alter table public.shared_lyric_translations
    drop constraint if exists chk_shared_lyric_translations_translated_is_array;
alter table public.shared_lyric_translations
    add constraint chk_shared_lyric_translations_translated_is_array
    check (
        jsonb_typeof(translated_lines) = 'array'
        and jsonb_array_length(translated_lines) between 1 and 500
    );

alter table public.shared_lyric_translations
    drop constraint if exists chk_shared_lyric_translations_romanized_is_array;
alter table public.shared_lyric_translations
    add constraint chk_shared_lyric_translations_romanized_is_array
    check (
        jsonb_typeof(romanized_lines) = 'array'
        and jsonb_array_length(romanized_lines) <= 500
    );

-- 3. Optimize partial index on app_releases (drop redundant leading boolean column)
drop index if exists public.idx_app_releases_active_version;
create index idx_app_releases_active_version
    on public.app_releases (version_code desc)
    where active = true;

-- 4. Convert playback_events.canonical_id index to partial index (skip NULL rows)
drop index if exists public.idx_playback_events_canonical_id;
create index idx_playback_events_canonical_id
    on public.playback_events (canonical_id)
    where canonical_id is not null;

commit;
