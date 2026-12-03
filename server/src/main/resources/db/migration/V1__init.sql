-- Flags and segments are stored as JSON documents, the same shape SDKs receive. The version column is the
-- authority: every change adds one, and a write must name the version it replaces (optimistic concurrency).
-- Deleting keeps the row as a tombstone, so a flag re-created under the same key continues from the last version
-- and SDKs never mistake it for an older one.
create table flag (
    key         text primary key,
    version     bigint      not null,
    deleted     boolean     not null default false,
    data        jsonb       not null,
    -- The version since which the fallthrough split (variations, salt, fallthrough) is unchanged. Experiment data
    -- is counted from this version on, so users bucketed under an earlier split never mix with the current one.
    split_since bigint      not null,
    updated_at  timestamptz not null default now()
);

create table segment (
    key        text primary key,
    version    bigint      not null,
    deleted    boolean     not null default false,
    data       jsonb       not null,
    updated_at timestamptz not null default now()
);

-- Every change: who, what, and the document before and after.
create table audit (
    id      bigserial primary key,
    at      timestamptz not null default now(),
    actor   text        not null,
    kind    text        not null,
    key     text        not null,
    action  text        not null,
    version bigint      not null,
    before  jsonb,
    after   jsonb,
    note    text
);
create index audit_by_entity on audit (kind, key, id desc);
