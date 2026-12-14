-- F&O Volume Sell Signals: the secondary layer (OI buildup, confidence score, PE suggestion,
-- outcome). The existing rule and the columns V75 created are unchanged; these are extra columns
-- on the same rows, filled only for the stocks the 15:15 lock already stores. Rows locked before
-- this migration keep NULLs here and count only as "existing logic" in the stats.

ALTER TABLE fno_volume_sell_signals
    ADD COLUMN IF NOT EXISTS buildup              TEXT,             -- SHORT_BUILDUP, LONG_UNWINDING, LONG_BUILDUP, SHORT_COVERING, NEUTRAL, UNKNOWN
    ADD COLUMN IF NOT EXISTS fut_price_change_pct DOUBLE PRECISION, -- near-month future vs its previous close
    ADD COLUMN IF NOT EXISTS fut_oi_change_pct    DOUBLE PRECISION, -- near-month future OI vs the previous session
    ADD COLUMN IF NOT EXISTS vwap                 DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS score                INTEGER,          -- 0-100
    ADD COLUMN IF NOT EXISTS score_label          TEXT,             -- Strong, Moderate, Weak
    ADD COLUMN IF NOT EXISTS checklist            TEXT,             -- JSON: [{key,label,status,points,detail}]
    ADD COLUMN IF NOT EXISTS pe_suggestions       TEXT,             -- JSON: best 1-2 put strikes
    ADD COLUMN IF NOT EXISTS stop_loss            DOUBLE PRECISION, -- on the underlying
    ADD COLUMN IF NOT EXISTS target               DOUBLE PRECISION, -- on the underlying
    ADD COLUMN IF NOT EXISTS stop_basis           TEXT,
    ADD COLUMN IF NOT EXISTS first_seen           TEXT,             -- HH:MM:SS the stock first qualified that day
    ADD COLUMN IF NOT EXISTS atm_iv               DOUBLE PRECISION, -- ATM put IV, for later IV percentiles
    ADD COLUMN IF NOT EXISTS outcome              TEXT,             -- TARGET_HIT, SL_HIT, TIME_EXIT, OPEN, NO_PLAN
    ADD COLUMN IF NOT EXISTS outcome_date         DATE,
    ADD COLUMN IF NOT EXISTS outcome_price        DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS outcome_r            DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS outcome_updated_at   TIMESTAMP;

CREATE INDEX IF NOT EXISTS idx_fno_vol_sell_symbol ON fno_volume_sell_signals(symbol, signal_date);

-- Every point and threshold, editable in System Settings > FNO_VOLUME_SELL.
INSERT INTO application_settings
    (category, setting_key, setting_name, setting_value, data_type, default_value, description,
     is_editable, is_active, display_order, config_version, created_at)
SELECT 'FNO_VOLUME_SELL', v.k, v.n, v.val, 'DOUBLE', v.val, v.d, 1, 1, v.o, 1, to_char(now(), 'YYYY-MM-DD"T"HH24:MI:SS')
FROM (VALUES
    ('fno.sell.buildup.neutral_oi_pct', 'Buildup: neutral OI band (%)', '3', 'OI change smaller than this (either way) is tagged Neutral.', 10),
    ('fno.sell.score.base', 'Score: base points for an existing signal', '50', 'Every signal the existing rule produces starts here.', 20),
    ('fno.sell.score.short_buildup', 'Score: short buildup', '15', 'Futures price down, OI up.', 30),
    ('fno.sell.score.long_unwinding', 'Score: long unwinding', '8', 'Futures price down, OI down.', 40),
    ('fno.sell.score.short_covering', 'Score: short covering (penalty)', '-20', 'Futures price up, OI down - against a sell.', 50),
    ('fno.sell.volume.multiple', 'Volume check: multiple of the 20-day average', '1.5', 'Shown in the checklist.', 60),
    ('fno.sell.score.volume', 'Score: volume check', '0', '0 because the existing rule already checks volume against the 20-day average.', 70),
    ('fno.sell.score.below_vwap', 'Score: price below VWAP', '5', '', 80),
    ('fno.sell.score.below_low', 'Score: below previous-day or opening-range low', '5', '', 90),
    ('fno.sell.score.below_ema', 'Score: daily close below the EMA', '5', '', 100),
    ('fno.sell.ema.period', 'EMA period (days)', '20', '', 110),
    ('fno.sell.score.index_falling', 'Score: NIFTY or sector index falling', '5', '', 120),
    ('fno.sell.score.option_chain', 'Score: call OI rising and put OI falling', '5', 'ATM and the next 2 strikes.', 130),
    ('fno.sell.score.next_candle', 'Score: still valid at the next candle close', '5', '', 140),
    ('fno.sell.candle.minutes', 'Next-candle check: candle width (minutes)', '15', '', 150),
    ('fno.sell.penalty.timing', 'Penalty: signal in the opening or closing window', '-5', '', 160),
    ('fno.sell.timing.opening_minutes', 'Opening window (minutes after 09:15)', '15', '', 170),
    ('fno.sell.timing.closing_minutes', 'Closing window (minutes before 15:30)', '30', '', 180),
    ('fno.sell.penalty.event', 'Penalty: results or event day', '-10', 'From the Events Calendar.', 190),
    ('fno.sell.event.market_wide', 'Count market-wide high-impact events (1 = yes, 0 = no)', '1', '', 200),
    ('fno.sell.label.strong_min', 'Label: Strong from score', '75', '', 210),
    ('fno.sell.label.moderate_min', 'Label: Moderate from score', '60', 'Below this the signal is Weak.', 220),
    ('fno.sell.pe.min_score', 'PE suggestion: minimum score', '60', '', 230),
    ('fno.sell.pe.delta_min', 'PE suggestion: preferred |delta| from', '0.45', '', 240),
    ('fno.sell.pe.delta_max', 'PE suggestion: preferred |delta| to', '0.60', '', 250),
    ('fno.sell.pe.min_days_to_expiry', 'PE suggestion: use the next expiry below (trading days)', '2', '', 260),
    ('fno.sell.pe.iv_percentile_max', 'PE suggestion: preferred IV percentile below', '60', '', 270),
    ('fno.sell.pe.max_spread_pct', 'PE suggestion: maximum bid-ask spread (% of premium)', '1', '', 280),
    ('fno.sell.pe.min_oi_lots', 'PE suggestion: minimum OI (lots)', '50', '', 290),
    ('fno.sell.pe.min_volume_lots', 'PE suggestion: minimum volume (lots)', '10', '', 300),
    ('fno.sell.pe.max_theta_pct', 'PE suggestion: maximum theta (% of premium a day)', '5', '', 310),
    ('fno.sell.pe.iv_min_history', 'PE suggestion: stored days needed for an IV percentile', '20', '', 320),
    ('fno.sell.plan.rr_min', 'Trade plan: minimum reward-to-risk', '2', '', 330),
    ('fno.sell.plan.swing_lookback', 'Trade plan: swing high over the last N sessions', '3', 'Including today.', 340),
    ('fno.sell.outcome.max_hold_days', 'Win-rate tracking: time exit after N sessions', '3', '', 350)
) AS v(k, n, val, d, o)
WHERE NOT EXISTS (SELECT 1 FROM application_settings s WHERE s.setting_key = v.k);
