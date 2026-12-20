-- Undo V134. Both tables are new in V134 and nothing else reads them, so dropping them returns
-- the platform to the hard-coded segment list. market_segment goes first: it references exchange.
DROP TABLE IF EXISTS market_segment;
DROP TABLE IF EXISTS exchange;
