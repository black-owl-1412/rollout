-- Metric sums reported by SDKs: count, sum and sum of squares per flag version, variation and metric. Enough for
-- means and variances, and they add, so SDKs pre-aggregate and no raw event is stored. "$exposure" counts users.
create table metric (
    flag_key     text             not null,
    flag_version bigint           not null,
    variation    int              not null,
    metric       text             not null,
    n            bigint           not null,
    sum          double precision not null,
    sum_sq       double precision not null,
    primary key (flag_key, flag_version, variation, metric)
);

-- The latest guarded rollout of each flag. Earlier ones live on in the audit log.
create table rollout (
    flag_key         text primary key,
    spec             jsonb       not null,
    status           text        not null,
    stage            int         not null,
    started_at       timestamptz not null,
    stage_started_at timestamptz not null,
    finished_at      timestamptz,
    last_decision    text        not null,
    -- The last check's comparison per guard metric, for the dashboard.
    evidence         jsonb
);
create index rollout_running on rollout (flag_key) where status = 'RUNNING';
