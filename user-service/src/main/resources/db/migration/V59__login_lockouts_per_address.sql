-- TIC-186 (owner decision, 2026-12-16): a wrong password locks the account ONLY
-- for the address it came from. Seven wrong passwords from one address used to
-- lock the whole account (users.locked_until), so anyone who knew a Foundry
-- sign-in email could keep its owner out for good, one junk password every few
-- seconds. A row here counts one (account, client address) pair; the address is
-- user-service's per-address limiter key (ClientAddress.rateLimitKey: nginx's
-- X-Real-IP, an IPv6 client by its /64).
--
-- Every write is one atomic INSERT ... ON CONFLICT DO UPDATE ... RETURNING
-- (LoginLockoutStore), so two wrong passwords at once can never both read 6
-- and both write 7. users.failed_login_attempts / locked_until are no longer
-- written or read by the password step; they stay as history (an old image
-- still reads them).
--
-- Additive: a new table. The previous image ignores it.

CREATE TABLE login_lockouts (
    user_id          BIGINT       NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    address_key      VARCHAR(80)  NOT NULL,
    failed_attempts  INTEGER      NOT NULL,
    locked_until     TIMESTAMPTZ,
    updated_at       TIMESTAMPTZ  NOT NULL,
    CONSTRAINT pk_login_lockouts PRIMARY KEY (user_id, address_key),
    CONSTRAINT chk_login_lockouts_attempts CHECK (failed_attempts >= 0)
);

-- The nightly purge deletes rows untouched for a day whose lock has ended.
CREATE INDEX idx_login_lockouts_updated_at ON login_lockouts (updated_at);
