-- Chart menu, phases 4 to 6: condition markers and their Telegram alerts.
--
-- chart_marker_rule: a person's own condition (a builder definition, checked and rebuilt by the server
-- before it is stored, never run as code), the condition step the markers show, and how they look.
-- chart_alert: "Send to Telegram" for one marker rule or one Qualified Stocks strategy on one timeframe,
-- over the owner's chart watchlist.
-- chart_alert_sent: one row per alert, stock and candle, so a stock is posted once per candle.

CREATE TABLE chart_marker_rule (
    id           BIGSERIAL   PRIMARY KEY,
    owner_id     BIGINT      NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    institute_id BIGINT,
    name         TEXT        NOT NULL CHECK (char_length(name) BETWEEN 1 AND 40),
    definition   JSONB       NOT NULL,
    step         TEXT        NOT NULL CHECK (step ~ '^[a-z0-9_]{1,20}$'),
    style        JSONB       NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (owner_id, name)
);
CREATE INDEX idx_chart_marker_rule_institute ON chart_marker_rule (institute_id);

CREATE TABLE chart_alert (
    id           BIGSERIAL   PRIMARY KEY,
    owner_id     BIGINT      NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    institute_id BIGINT,
    kind         TEXT        NOT NULL CHECK (kind IN ('rule', 'strategy')),
    ref_id       BIGINT      NOT NULL,
    timeframe    TEXT        NOT NULL CHECK (timeframe IN ('15m', '1H', '1D', '1W')),
    active       BOOLEAN     NOT NULL DEFAULT TRUE,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (owner_id, kind, ref_id, timeframe)
);
CREATE INDEX idx_chart_alert_active ON chart_alert (id) WHERE active;

CREATE TABLE chart_alert_sent (
    alert_id     BIGINT      NOT NULL REFERENCES chart_alert(id) ON DELETE CASCADE,
    symbol       TEXT        NOT NULL,
    candle_at    TIMESTAMP   NOT NULL,
    posted_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (alert_id, symbol, candle_at)
);

-- A deleted marker rule takes its alerts with it (a strategy's alerts stay and say "(deleted)").
CREATE FUNCTION chart_marker_rule_drop_alerts() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    DELETE FROM chart_alert WHERE kind = 'rule' AND ref_id = OLD.id;
    RETURN OLD;
END $$;
CREATE TRIGGER trg_chart_marker_rule_drop_alerts AFTER DELETE ON chart_marker_rule
    FOR EACH ROW EXECUTE FUNCTION chart_marker_rule_drop_alerts();
