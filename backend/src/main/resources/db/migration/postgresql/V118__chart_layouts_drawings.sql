-- Chart menu, phase 2: saved layouts and drawings.
--
-- Both hold only the user's own choices, never prices. The server builds the stored JSON from
-- checked fields (ChartSavedService); nothing typed by a user is stored as it came.

CREATE TABLE chart_layout (
    id           BIGSERIAL   PRIMARY KEY,
    owner_id     BIGINT      NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    institute_id BIGINT,
    name         TEXT        NOT NULL CHECK (char_length(name) BETWEEN 1 AND 40),
    settings     JSONB       NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (owner_id, name)
);
CREATE INDEX idx_chart_layout_institute ON chart_layout (institute_id);

-- One row per login and stock: every drawing on that stock's chart.
CREATE TABLE chart_drawing (
    id           BIGSERIAL   PRIMARY KEY,
    owner_id     BIGINT      NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    institute_id BIGINT,
    symbol       TEXT        NOT NULL CHECK (symbol ~ '^[A-Z0-9&._-]{1,30}$'),
    items        JSONB       NOT NULL,
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (owner_id, symbol)
);
CREATE INDEX idx_chart_drawing_institute ON chart_drawing (institute_id);
