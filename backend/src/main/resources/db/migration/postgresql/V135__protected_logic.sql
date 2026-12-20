-- Phase 3B: protected logic. A scan whose filters are the platform's own, not the user's.
--
-- Until now, sharing a scan sent its whole rule tree to everyone it was shared with: the Scanner's
-- own screen reads "definition" from /api/rules/strategies and draws the clauses. That is right for
-- a scan a student wrote and shared with their class, and wrong for logic the platform owns, which
-- the brief says users may use but never read.
--
-- is_protected = TRUE means: the holder may RUN this scan and see its results, and may not see what
-- it asks. The server never puts the definition in a reply for anyone but the owner and a Super
-- Admin. Running is unaffected, because a scan is already run by id - RuleScanService.prepare reads
-- the definition from this table server-side and the browser never needs a copy.
--
-- Additive: one new column with a default, no existing column altered or dropped. Every scan that
-- exists today is FALSE, so nothing that works today changes.
--
-- Reversible: db/rollback/postgresql/V135__protected_logic_down.sql.

ALTER TABLE rule_strategy ADD COLUMN IF NOT EXISTS is_protected BOOLEAN NOT NULL DEFAULT FALSE;

COMMENT ON COLUMN rule_strategy.is_protected IS
    'TRUE: holders may run this scan and see results, never its clauses. Only a Super Admin may set it.';

-- Protected scans are looked up by the sharing code, so the list query can skip the rest.
CREATE INDEX IF NOT EXISTS ix_rule_strategy_protected ON rule_strategy (is_protected) WHERE is_protected;
