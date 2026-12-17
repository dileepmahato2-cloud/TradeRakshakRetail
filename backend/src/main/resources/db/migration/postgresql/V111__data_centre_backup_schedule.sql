-- Data Warehouse as business centres (D:\System Devlopment logic for data wherehouse.txt, section 8):
-- daily, weekly and monthly backups on a schedule. One row per kind; the backups themselves are
-- ordinary backup_set rows (reason DAILY / WEEKLY / MONTHLY), so they appear in the same catalogue,
-- verify, download and restore the same way as a manual one.

CREATE TABLE IF NOT EXISTS dw_backup_schedule (
    kind            VARCHAR(10)  PRIMARY KEY CHECK (kind IN ('DAILY', 'WEEKLY', 'MONTHLY')),
    enabled         BOOLEAN      NOT NULL DEFAULT FALSE,
    last_period     VARCHAR(10),                 -- the period last backed up: a date, or YYYY-MM for monthly
    last_run_at     TIMESTAMPTZ,
    last_message    TEXT,
    updated_by      BIGINT,
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now()
);

INSERT INTO dw_backup_schedule (kind) VALUES ('DAILY'), ('WEEKLY'), ('MONTHLY')
ON CONFLICT (kind) DO NOTHING;
