-- The people a ticketing suspension is placed on (2026-12-26).
--
-- Suspending a business's ticketing (V53) withholds the organizer role, at the
-- mint, from the people who run it. This table lists who they were at the moment
-- of the suspension (ServiceSuspensionService.reachOf), as
-- suspended_loyalty_merchants (V53) lists the merchants. The suspension stays on
-- them until ticketing is reinstated, whoever owns the business meanwhile.
--
-- The backfill lists the current owners of every business whose ticketing is
-- suspended now, who are the people the previous build withholds it from. It is
-- safe to run again: a row already there is left alone.
--
-- Additive: the previous image ignores the table and reads the owners as
-- before. Creating the foreign keys takes a brief lock on users and
-- organizations; lock_timeout makes the migration fail rather than hold up
-- sign-ins behind a long transaction.
SET LOCAL lock_timeout = '5s';

CREATE TABLE suspended_organizers (
    organization_id  UUID      NOT NULL REFERENCES organizations(id) ON DELETE CASCADE,
    user_id          BIGINT    NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    suspended_at     TIMESTAMP NOT NULL,
    PRIMARY KEY (organization_id, user_id)
);
CREATE INDEX idx_suspended_organizers_user ON suspended_organizers (user_id);

INSERT INTO suspended_organizers (organization_id, user_id, suspended_at)
SELECT p.organization_id, m.user_id, COALESCE(p.suspended_at, now() AT TIME ZONE 'UTC')
  FROM organization_products p
  JOIN organization_members m ON m.organization_id = p.organization_id
 WHERE p.product = 'ticketing'
   AND p.status = 'SUSPENDED'
   AND m.role = 'OWNER'
ON CONFLICT (organization_id, user_id) DO NOTHING;
