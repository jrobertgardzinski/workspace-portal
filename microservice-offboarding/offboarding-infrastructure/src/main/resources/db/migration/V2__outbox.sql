-- Transactional outbox (com.jrobertgardzinski:transactional-outbox), the table every word of the
-- saga leaves through since 2026-11-28: the commands to the participants and the verdict to
-- identity are rows written in the SAME transaction as the saga change that decides them, so a
-- rollback takes them with it and a crash after the commit loses nothing — the relay re-sends
-- whatever stayed unpublished. The row's id IS the id inside the payload, so a redelivery is a
-- recognisable duplicate rather than a second message.
--
-- A file of its own rather than an edit of V1: a dev database that already ran V1 would refuse a
-- changed checksum, and nothing here needs V1 to change. V1's outcome_announced column is no longer
-- written or read — this table replaced the hand-made outbox it belonged to — and it stays, because
-- dropping a column is not a thing to do in passing (see todo.md).
--
-- The shape is OutboxTable.named("offboarding_outbox").ddl(), column for column. event_key holds the
-- leaver's id (or, for a saga older than that id, the saga's own) and never an address: the library
-- names the key in every line it logs about a send that failed, and the verdict used to be keyed by
-- the leaver's e-mail (SagaMessages#keyOf says why it is not any more).
create table offboarding_outbox (
    id              varchar(36) primary key,  -- also the payload's event id
    topic           varchar(64) not null,
    event_type      varchar(64) not null,
    event_key       varchar(64) not null,     -- partition key
    cid             varchar(64),              -- correlation id, stamped at announce
    payload         text        not null,
    created_at      timestamp   not null,
    published_at    timestamp,                -- NULL = still owed
    attempts        int         not null default 0,
    next_attempt_at timestamp                 -- NULL = eligible now
);

-- the republisher polls "unsent and old enough" every few seconds, and reaps "sent and old enough"
-- in the same pass — keep both off a table scan
create index idx_offboarding_outbox_pending on offboarding_outbox (published_at, created_at);
