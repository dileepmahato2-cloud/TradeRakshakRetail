-- Chart menu, phase 3: indicators made with the no-code builder ("My indicators").
--
-- The definition is a list of steps from a fixed list of blocks, checked and rebuilt by the server
-- (ChartBuilder) before it is stored; it is never run as code. "shared" shows it to everyone in the
-- owner's institute (permission chart_share.assign), read-only.

CREATE TABLE chart_custom_indicator (
    id           BIGSERIAL   PRIMARY KEY,
    owner_id     BIGINT      NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    institute_id BIGINT,
    name         TEXT        NOT NULL CHECK (char_length(name) BETWEEN 1 AND 40),
    definition   JSONB       NOT NULL,
    shared       BOOLEAN     NOT NULL DEFAULT FALSE,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (owner_id, name)
);
CREATE INDEX idx_chart_custom_indicator_shared ON chart_custom_indicator (institute_id) WHERE shared;
