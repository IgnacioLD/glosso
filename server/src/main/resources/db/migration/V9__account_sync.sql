-- Progress on every device of a signed-in learner.
--
-- A session is what a device keeps after a sign-in: a random token, stored
-- here only as its SHA-256, pointing at the account. Several devices hold one
-- each, so the account is no longer tied to the last phone that signed in.
-- Signing out deletes the row; deleting the account cascades.
--
-- A sync record is one named piece of the learner's own state (course steps,
-- review schedule, ...). The body is opaque to the server: the apps merge, the
-- server only refuses a write based on a version that is no longer current.
-- Idempotent like the rest.

create table if not exists glosso.account_sessions (
    token_hash text primary key,
    user_id    uuid not null references glosso.users(id) on delete cascade,
    created_at timestamptz not null default now()
);
create index if not exists account_sessions_user_idx on glosso.account_sessions (user_id);

create table if not exists glosso.sync_records (
    user_id    uuid not null references glosso.users(id) on delete cascade,
    name       text not null,
    version    bigint not null,
    body       text not null,
    updated_at timestamptz not null default now(),
    primary key (user_id, name)
);
