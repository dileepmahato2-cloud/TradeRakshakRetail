-- Reverses V145__manual_batch_workflow.sql: drops the six batch workflow columns.
-- Batch status values APPROVED / PARTIALLY_IMPORTED written meanwhile stay; the column is free text.
ALTER TABLE dw_manual_batch
    DROP COLUMN IF EXISTS submitted_by,
    DROP COLUMN IF EXISTS submitted_at,
    DROP COLUMN IF EXISTS reviewed_by,
    DROP COLUMN IF EXISTS reviewed_at,
    DROP COLUMN IF EXISTS applied_by,
    DROP COLUMN IF EXISTS applied_at;
DELETE FROM flyway_schema_history WHERE version = '145';
