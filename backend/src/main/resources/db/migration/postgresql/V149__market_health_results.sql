-- Results of the evening runs: Health Score, Sector Strength and Stock Picks (docs/02).
-- Full precision is stored; the API rounds.
CREATE TABLE IF NOT EXISTS hs_factor_daily (
    trade_date DATE NOT NULL, factor_code VARCHAR(20) NOT NULL, methodology_version VARCHAR(10) NOT NULL,
    raw_value DOUBLE PRECISION, mean_45 DOUBLE PRECISION, sd_45 DOUBLE PRECISION, z DOUBLE PRECISION,
    score DOUBLE PRECISION CHECK (score BETWEEN 0 AND 100),
    PRIMARY KEY (trade_date, factor_code, methodology_version)
);
CREATE TABLE IF NOT EXISTS hs_daily (
    trade_date DATE NOT NULL, methodology_version VARCHAR(10) NOT NULL,
    score DOUBLE PRECISION NOT NULL CHECK (score BETWEEN 0 AND 100),
    zone VARCHAR(20) NOT NULL, came_from_zone VARCHAR(20), trajectory_key VARCHAR(20) NOT NULL,
    nifty500_close DOUBLE PRECISION,
    factors_used SMALLINT NOT NULL DEFAULT 6, is_provisional BOOLEAN NOT NULL DEFAULT FALSE,
    run_id VARCHAR(40) NOT NULL, computed_at TIMESTAMP NOT NULL DEFAULT now(), published_at TIMESTAMP,
    PRIMARY KEY (trade_date, methodology_version)
);
CREATE TABLE IF NOT EXISTS hs_markers (
    methodology_version VARCHAR(10) NOT NULL,
    marker_type VARCHAR(6) NOT NULL CHECK (marker_type IN ('TOP','BOTTOM')),
    episode_start DATE NOT NULL, episode_end DATE, marker_date DATE NOT NULL,
    score DOUBLE PRECISION NOT NULL, nifty500_close DOUBLE PRECISION,
    PRIMARY KEY (methodology_version, episode_start, marker_type)
);

CREATE TABLE IF NOT EXISTS sector_signal_daily (
    trade_date DATE NOT NULL, sector VARCHAR(160) NOT NULL,
    liquid_stocks SMALLINT NOT NULL,
    ret_1m_vs_mkt DOUBLE PRECISION, ret_3m_vs_mkt DOUBLE PRECISION,
    strength DOUBLE PRECISION, momentum DOUBLE PRECISION,
    breadth_pct DOUBLE PRECISION, breadth_chg DOUBLE PRECISION,
    volume_ratio DOUBLE PRECISION, delivery_chg DOUBLE PRECISION,
    rank_strength DOUBLE PRECISION, rank_momentum DOUBLE PRECISION, rank_breadth DOUBLE PRECISION,
    rank_breadth_chg DOUBLE PRECISION, rank_volume DOUBLE PRECISION, rank_delivery DOUBLE PRECISION,
    score_week DOUBLE PRECISION NOT NULL, score_month DOUBLE PRECISION NOT NULL,
    rank_week SMALLINT NOT NULL, rank_month SMALLINT NOT NULL,
    stage VARCHAR(10) NOT NULL CHECK (stage IN ('LEADING','WEAKENING','EMERGING','LAGGING')),
    PRIMARY KEY (trade_date, sector)
);
CREATE TABLE IF NOT EXISTS sector_outlook_snapshot (
    trade_date DATE NOT NULL, sector VARCHAR(160) NOT NULL,
    stage VARCHAR(10) NOT NULL, rank_week SMALLINT NOT NULL, rank_month SMALLINT NOT NULL,
    fwd_5d_vs_mkt DOUBLE PRECISION, fwd_20d_vs_mkt DOUBLE PRECISION,
    source VARCHAR(10) NOT NULL DEFAULT 'BACKTEST' CHECK (source IN ('BACKTEST','LIVE')),
    published_at TIMESTAMP NOT NULL DEFAULT now(),
    PRIMARY KEY (trade_date, sector)
);
CREATE TABLE IF NOT EXISTS sector_track_record (
    as_of_date DATE NOT NULL, horizon SMALLINT NOT NULL CHECK (horizon IN (5, 20)),
    source VARCHAR(10) NOT NULL CHECK (source IN ('BACKTEST','LIVE')),
    top3_hit_rate DOUBLE PRECISION, chance_rate DOUBLE PRECISION,
    top3_avg_vs_mkt DOUBLE PRECISION, bottom3_avg_vs_mkt DOUBLE PRECISION,
    emerging_hit_rate DOUBLE PRECISION, days_tested INTEGER NOT NULL,
    PRIMARY KEY (as_of_date, horizon, source)
);

CREATE TABLE IF NOT EXISTS stock_pick (
    pick_id BIGSERIAL PRIMARY KEY,
    symbol VARCHAR(40) NOT NULL, run_date DATE NOT NULL, strategy VARCHAR(60) NOT NULL DEFAULT 'RSI 45',
    market_cap VARCHAR(60), volume_prediction VARCHAR(60),
    entry_price NUMERIC(16,4) NOT NULL,
    run_volume BIGINT, run_delivery_pct NUMERIC(7,2), volume_ratio NUMERIC(8,2),
    rsi14 NUMERIC(6,2), sma60 NUMERIC(16,4),
    sector VARCHAR(160), stage VARCHAR(12), rank_week SMALLINT, outlook_date DATE,
    horizon_days SMALLINT NOT NULL DEFAULT 22,
    status VARCHAR(8) NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','CLOSED')),
    exit_date DATE, exit_price NUMERIC(16,4),
    uploaded_by BIGINT NOT NULL, upload_id BIGINT,
    created_at TIMESTAMP NOT NULL DEFAULT now(),
    UNIQUE (symbol, run_date, strategy)
);
