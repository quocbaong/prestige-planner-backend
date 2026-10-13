-- The login page's "remember me" box was dead UI: ticking it changed nothing, and every session got
-- the same seven-day cookie. It now decides whether the refresh cookie outlives the browser, and the
-- choice is stored here rather than taken from the request that made it -- because refresh() re-issues
-- the cookie on every rotation, long after that login request is gone. Without this column a browser
-- that asked to be remembered would silently downgrade to a session cookie at its first access-token
-- expiry, which is the bug this column exists to prevent.
ALTER TABLE refresh_sessions
    ADD COLUMN is_remembered BOOLEAN NOT NULL DEFAULT TRUE;

-- Backfill is the DEFAULT above, and TRUE is the honest value: every row that already exists was
-- written by a build that always sent Max-Age, so those browsers are in fact being remembered. The
-- default also covers the legacy raw-token rows the lookup in RefreshSessionRepository still matches
-- -- they predate the flag and were persistent too. Every new row states the flag explicitly.
