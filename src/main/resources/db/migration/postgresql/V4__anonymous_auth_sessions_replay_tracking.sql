-- V4__anonymous_auth_sessions_replay_tracking.sql (PostgreSQL)
-- Adds previous_refresh_token_hash (for refresh token replay detection) and updated_at_epoch_ms.

ALTER TABLE anonymous_auth_sessions
    ADD COLUMN IF NOT EXISTS previous_refresh_token_hash VARCHAR(128);

ALTER TABLE anonymous_auth_sessions
    ADD COLUMN IF NOT EXISTS updated_at_epoch_ms BIGINT NOT NULL DEFAULT 0;

UPDATE anonymous_auth_sessions
SET updated_at_epoch_ms = created_at_epoch_ms
WHERE updated_at_epoch_ms = 0;

CREATE INDEX IF NOT EXISTS idx_anon_sessions_prev_refresh_hash
    ON anonymous_auth_sessions (previous_refresh_token_hash);
