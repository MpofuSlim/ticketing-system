-- A daily cap on SMS codes per key, beside the 10-minute quota (2026-12-16
-- bot-abuse review).
--
-- otp_retry_attempts counts the codes asked for each key (a phone, an email
-- address, or a prefixed key such as business-registration:<phone> or
-- gate-sign-in:<phone>): 3 in a 10-minute window, then 429. That window starts
-- again every 10 minutes, so a bot could have a key sent a code every few
-- minutes for ever, hundreds of SMS a day for one number. These two columns
-- count the codes of the current day, the 24 hours from the first code counted
-- in it; OtpService refuses past otp.daily-send-limit (default 20) with the same
-- 429 the quota answers, giving the wait until the day ends.
--
-- DEFAULT 0 and NULL are the truth for every existing row: no code has been
-- counted against a day yet, so the first code after the deploy starts one.
-- Both are metadata-only changes (no table rewrite). otp_retry_attempts is
-- written on every code sent, so fail fast rather than queue behind (and
-- block) live senders; a failed attempt is retried on the next rollout.
SET LOCAL lock_timeout = '5s';

ALTER TABLE otp_retry_attempts
    ADD COLUMN daily_send_count INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN daily_window_starts_at TIMESTAMP;

COMMENT ON COLUMN otp_retry_attempts.daily_send_count IS
    'Codes counted for this key in the current day (since daily_window_starts_at). Capped by otp.daily-send-limit.';
COMMENT ON COLUMN otp_retry_attempts.daily_window_starts_at IS
    'When the current day began: the first code counted in it. The day ends 24 hours later. NULL = none counted since V61.';
