-- Wave: User profiles and device/app registration schema with strict Row-Level Security (RLS)
-- Apply in Supabase SQL Editor:
-- https://supabase.com/dashboard/project/jfcszjyhlykswgpgrwsv/sql/new

create table if not exists public.profiles (
  id uuid primary key references auth.users (id) on delete cascade,
  email text not null default '',
  full_name text not null default '',
  display_name text not null default '',
  preferred_platform text not null default 'android'
    check (preferred_platform in ('android', 'android_tv', 'windows', 'macos', 'linux', 'other')),
  device_model text not null default '',
  favorite_genres text[] not null default '{}',
  beta_tester boolean not null default false,
  newsletter_opt_in boolean not null default false,
  notes text not null default '',
  registered_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);

-- Ensure Wave registration columns exist even if a starter public.profiles table already existed
alter table public.profiles add column if not exists email text not null default '';
alter table public.profiles add column if not exists full_name text not null default '';
alter table public.profiles add column if not exists display_name text not null default '';
alter table public.profiles add column if not exists preferred_platform text not null default 'android';
alter table public.profiles add column if not exists device_model text not null default '';
alter table public.profiles add column if not exists favorite_genres text[] not null default '{}';
alter table public.profiles add column if not exists beta_tester boolean not null default false;
alter table public.profiles add column if not exists newsletter_opt_in boolean not null default false;
alter table public.profiles add column if not exists notes text not null default '';
alter table public.profiles add column if not exists registered_at timestamptz not null default now();
alter table public.profiles add column if not exists updated_at timestamptz not null default now();

create table if not exists public.app_registrations (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null references auth.users (id) on delete cascade,
  device_name text not null check (char_length(trim(device_name)) > 0),
  platform text not null
    check (platform in ('android', 'android_tv', 'windows', 'macos', 'linux', 'other')),
  app_version text not null default '1.2.0',
  registered_from text not null default 'web',
  notes text not null default '',
  created_at timestamptz not null default now()
);

create index if not exists app_registrations_user_id_idx
  on public.app_registrations (user_id);

-- Explicit least-privilege table grants: only signed-in users access these tables via Data API
revoke all on public.profiles from public, anon;
revoke all on public.app_registrations from public, anon;
grant usage on schema public to anon, authenticated;
grant select, insert, update, delete on public.profiles to authenticated;
grant select, insert, update, delete on public.app_registrations to authenticated;

-- Enable Row-Level Security
alter table public.profiles enable row level security;
alter table public.app_registrations enable row level security;

-- profiles RLS policies (owner-only, subquery-cached auth.uid())
drop policy if exists "Users can view own profile" on public.profiles;
create policy "Users can view own profile"
  on public.profiles
  for select
  to authenticated
  using ((select auth.uid()) = id);

drop policy if exists "Users can insert own profile" on public.profiles;
create policy "Users can insert own profile"
  on public.profiles
  for insert
  to authenticated
  with check ((select auth.uid()) = id);

drop policy if exists "Users can update own profile" on public.profiles;
create policy "Users can update own profile"
  on public.profiles
  for update
  to authenticated
  using ((select auth.uid()) = id)
  with check ((select auth.uid()) = id);

drop policy if exists "Users can delete own profile" on public.profiles;
create policy "Users can delete own profile"
  on public.profiles
  for delete
  to authenticated
  using ((select auth.uid()) = id);

-- app_registrations RLS policies (owner-only, subquery-cached auth.uid())
drop policy if exists "Users can view own registrations" on public.app_registrations;
create policy "Users can view own registrations"
  on public.app_registrations
  for select
  to authenticated
  using ((select auth.uid()) = user_id);

drop policy if exists "Users can insert own registrations" on public.app_registrations;
create policy "Users can insert own registrations"
  on public.app_registrations
  for insert
  to authenticated
  with check ((select auth.uid()) = user_id);

drop policy if exists "Users can update own registrations" on public.app_registrations;
create policy "Users can update own registrations"
  on public.app_registrations
  for update
  to authenticated
  using ((select auth.uid()) = user_id)
  with check ((select auth.uid()) = user_id);

drop policy if exists "Users can delete own registrations" on public.app_registrations;
create policy "Users can delete own registrations"
  on public.app_registrations
  for delete
  to authenticated
  using ((select auth.uid()) = user_id);

-- Keep updated_at current (SECURITY INVOKER, empty search_path)
create or replace function public.set_profiles_updated_at()
returns trigger
language plpgsql
security invoker
set search_path = ''
as $$
begin
  new.updated_at = now();
  return new;
end;
$$;

drop trigger if exists profiles_set_updated_at on public.profiles;
create trigger profiles_set_updated_at
  before update on public.profiles
  for each row
  execute function public.set_profiles_updated_at();

-- Automatically provision a profile row when a user signs up via Supabase Auth.
-- Only populates non-privileged display/registration fields; never used for authorization roles.
create or replace function public.handle_new_user()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
declare
  raw_platform text;
  safe_platform text;
begin
  raw_platform := coalesce(new.raw_user_meta_data ->> 'preferred_platform', 'android');
  safe_platform := case
    when raw_platform in ('android', 'android_tv', 'windows', 'macos', 'linux', 'other') then raw_platform
    else 'android'
  end;

  insert into public.profiles (
    id,
    email,
    full_name,
    display_name,
    preferred_platform,
    device_model,
    beta_tester,
    newsletter_opt_in,
    notes
  )
  values (
    new.id,
    coalesce(new.email, ''),
    left(coalesce(new.raw_user_meta_data ->> 'full_name', ''), 120),
    left(coalesce(new.raw_user_meta_data ->> 'display_name', new.raw_user_meta_data ->> 'full_name', ''), 80),
    safe_platform,
    left(coalesce(new.raw_user_meta_data ->> 'device_model', ''), 120),
    coalesce((new.raw_user_meta_data ->> 'beta_tester')::boolean, false),
    coalesce((new.raw_user_meta_data ->> 'newsletter_opt_in')::boolean, false),
    left(coalesce(new.raw_user_meta_data ->> 'notes', ''), 500)
  )
  on conflict (id) do update
    set email = excluded.email;

  return new;
end;
$$;

revoke execute on function public.handle_new_user() from public, anon, authenticated;

drop trigger if exists on_auth_user_created on auth.users;
create trigger on_auth_user_created
  after insert on auth.users
  for each row
  execute function public.handle_new_user();
