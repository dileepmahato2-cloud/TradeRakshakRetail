-- student_fee_payments was never created by a migration: development databases had it from an older
-- build, so V96 (which adds receipt, balance and void columns to it) worked there and failed on a clean
-- server with: relation "student_fee_payments" does not exist.
-- Numbered 95.1 so that it runs before V96 on a database at V95 and on a fresh install. Flyway's
-- out-of-order setting lets a database already past V96 apply it too, where it changes nothing.
-- Columns as the development table had them before V96.
CREATE TABLE IF NOT EXISTS student_fee_payments (
    id              BIGSERIAL PRIMARY KEY,
    institution_id  BIGINT NOT NULL,
    student_user_id BIGINT NOT NULL,
    amount          DOUBLE PRECISION NOT NULL,
    payment_mode    VARCHAR(30) DEFAULT 'online',
    payment_ref     VARCHAR(255),
    payment_date    VARCHAR(30),
    fee_type        VARCHAR(50) DEFAULT 'tuition',
    notes           TEXT,
    paid_by         BIGINT NOT NULL,
    created_at      VARCHAR(30)
);
CREATE INDEX IF NOT EXISTS idx_sfp_inst    ON student_fee_payments (institution_id);
CREATE INDEX IF NOT EXISTS idx_sfp_student ON student_fee_payments (student_user_id);
