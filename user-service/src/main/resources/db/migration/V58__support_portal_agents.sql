-- TIC-158: the bank's customer support portal is the only support screen.
-- Its agents are not InnBucks staff accounts. The portal signs a short note per
-- call naming the agent, and user-service materialises that agent as a
-- service-managed account (users row + this row) the first time it sees them,
-- so JwtFilter, revocation, the support access log, the per-agent limit and the
-- audit chain all work unchanged.
--
-- users.email for these accounts is synthetic (<external id>@<portal>.support-portal.invalid):
-- .invalid never resolves, so no mail can reach it and no password reset can
-- land anywhere. The agent's REAL contact details live here and feed only the
-- support self-action rule.
--
-- Additive: a new table, nothing existing changes. The previous image ignores it.

CREATE TABLE support_portal_agents (
    user_id        BIGINT       PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    portal         VARCHAR(20)  NOT NULL,
    external_id    VARCHAR(64)  NOT NULL,
    display_name   VARCHAR(100) NOT NULL,
    contact_email  VARCHAR(254),
    contact_phone  VARCHAR(20),
    role           VARCHAR(20)  NOT NULL,
    fraud_desk     BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    last_token_at  TIMESTAMPTZ,
    CONSTRAINT uq_support_portal_agent UNIQUE (portal, external_id),
    CONSTRAINT chk_support_portal_agent_role CHECK (role IN ('AGENT', 'SUPERVISOR')),
    CONSTRAINT chk_support_portal_agent_external_id CHECK (external_id ~ '^[a-z0-9._-]{1,64}$')
);
