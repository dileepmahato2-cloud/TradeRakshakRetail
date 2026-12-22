-- Who moved a manual upload batch through submit, review and apply, and when (Data Warehouse
-- Task 6, R8 / MU-5). Rows were moved one at a time before; batch actions now move every valid
-- row of an upload in one step, and the batch records each step's user and time.
--
-- V145, not V142: V142, V143 and V144 are already taken by the 22 Dec 2026 release (F&O short
-- selling backtest, market capitalisation, Stock Upload & Performance menu). Flyway runs with
-- out-of-order enabled, so this applies on a database at V141 as well.
ALTER TABLE dw_manual_batch
    ADD COLUMN IF NOT EXISTS submitted_by BIGINT,
    ADD COLUMN IF NOT EXISTS submitted_at TIMESTAMP,
    ADD COLUMN IF NOT EXISTS reviewed_by  BIGINT,
    ADD COLUMN IF NOT EXISTS reviewed_at  TIMESTAMP,
    ADD COLUMN IF NOT EXISTS applied_by   BIGINT,
    ADD COLUMN IF NOT EXISTS applied_at   TIMESTAMP;
