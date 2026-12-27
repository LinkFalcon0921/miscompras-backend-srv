-- V3__anonymous_auth_sessions.sql (SQLite / Turso libSQL)
-- Anonymous device-bound sessions with DB-persisted expiration (max 72h / 3 days).

CREATE TABLE IF NOT EXISTS anonymous_auth_sessions (
    id VARCHAR(36) PRIMARY KEY,
    device_hash VARCHAR(128) NOT NULL UNIQUE,
    user_id VARCHAR(36) NOT NULL,
    refresh_token_hash VARCHAR(128) NOT NULL UNIQUE,
    created_at_epoch_ms BIGINT NOT NULL,
    expires_at_epoch_ms BIGINT NOT NULL,
    revoked_at_epoch_ms BIGINT,
    CONSTRAINT chk_anon_sessions_expires_after_created CHECK (
        expires_at_epoch_ms > created_at_epoch_ms
    )
);

CREATE INDEX IF NOT EXISTS idx_anon_sessions_user_id
    ON anonymous_auth_sessions (user_id);

CREATE INDEX IF NOT EXISTS idx_anon_sessions_expires_at
    ON anonymous_auth_sessions (expires_at_epoch_ms);
