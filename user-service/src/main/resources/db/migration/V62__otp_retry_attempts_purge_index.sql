-- otp_retry_attempts holds one row per key that ever asked for a code (a phone,
-- an email address, or a prefixed key such as gate-sign-in:<phone>), and
-- nothing deleted them. OtpRetryAttemptPurgeJob (2026-12-16) now deletes, once
-- a day, the rows that decide nothing any more: window started more than two
-- days ago, no lockout in force, day over (OtpRetryAttemptRepository.purgeIdle).
-- This index finds them; without it every batch scanned the whole table.
--
-- Additive: an older image ignores it, so rolling the image back is safe. A
-- plain CREATE INDEX blocks code requests while it builds; the table holds one
-- narrow row per key, so that is brief, and the lock_timeout makes it fail fast
-- rather than queue behind (and block) live senders. A failed attempt is
-- retried on the next rollout.
SET LOCAL lock_timeout = '5s';

CREATE INDEX idx_otp_retry_attempts_window_starts ON otp_retry_attempts (window_starts_at);
