-- Undo V135. Dropping the column makes every scan readable to whoever it is shared with again,
-- which is how it behaved before V135; do this only if protected logic is being withdrawn.
DROP INDEX IF EXISTS ix_rule_strategy_protected;
ALTER TABLE rule_strategy DROP COLUMN IF EXISTS is_protected;
