-- Market data backup, restore and archive-and-clear (design v5 section 9 tools, data model backup_set).
-- A backup is a file (gzip CSV, AES-256-CTR + HMAC-SHA-256, a manifest beside it) outside the database;
-- this table is its catalogue. Restore and archive-and-clear reuse data_hub_request, whose action list
-- (CLEANUP, RESTORE, ARCHIVE_CLEAR) and "decided_by <> requested_by" check already exist since V93.
-- No new permission: data_hub.create takes a backup, data_hub.delete asks for restore or archive-and-clear,
-- data_hub.approve (a second person) lets it run.

CREATE TABLE IF NOT EXISTS backup_set (
    id           BIGSERIAL PRIMARY KEY,
    target       VARCHAR(64)  NOT NULL,                 -- the table
    scope        JSONB        NOT NULL,                 -- from, to and optional symbol / segment / timeframe
    file_name    VARCHAR(200),
    format       VARCHAR(20)  NOT NULL DEFAULT 'CSV_GZ_AES',
    rows         BIGINT,
    bytes        BIGINT,
    sha256       VARCHAR(64),
    status       VARCHAR(12)  NOT NULL DEFAULT 'RUNNING' CHECK (status IN ('RUNNING', 'VERIFIED', 'FAILED')),
    error        TEXT,
    reason       VARCHAR(30)  NOT NULL DEFAULT 'MANUAL',  -- MANUAL or ARCHIVE (taken by archive-and-clear)
    request_id   BIGINT,
    created_by   BIGINT       NOT NULL,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    verified_at  TIMESTAMPTZ,
    cleared_at   TIMESTAMPTZ                            -- archive-and-clear deleted these rows from the database
);
CREATE INDEX IF NOT EXISTS idx_backup_set_target ON backup_set (target, created_at DESC);
