-- Support desk (Feedback and System Issue design): FR-10 known-incident banner that users follow instead of raising
-- duplicates, FR-09 merge duplicates (support_tickets.merged_into exists since V95), FR-14 reports (read-only, no table).

CREATE TABLE IF NOT EXISTS support_incident (
    id           BIGSERIAL PRIMARY KEY,
    title        VARCHAR(160) NOT NULL,
    message      TEXT         NOT NULL,
    module       VARCHAR(40),
    ticket_id    BIGINT       REFERENCES support_tickets(id),   -- the issue the desk works on, if any
    status       VARCHAR(10)  NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'RESOLVED')),
    created_by   BIGINT       NOT NULL,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    resolved_by  BIGINT,
    resolved_at  TIMESTAMPTZ,
    resolution   TEXT
);
CREATE INDEX IF NOT EXISTS idx_support_incident_active ON support_incident (status, created_at DESC);

-- "This affects me too": followers are told when the incident is resolved.
CREATE TABLE IF NOT EXISTS support_incident_follow (
    incident_id BIGINT      NOT NULL REFERENCES support_incident(id),
    user_id     BIGINT      NOT NULL,
    followed_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (incident_id, user_id)
);
