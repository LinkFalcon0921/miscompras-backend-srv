-- V1__init_health_check.sql (PostgreSQL)
-- Initial metadata table for backend schema verification and readiness diagnostics.

CREATE TABLE IF NOT EXISTS system_metadata (
    key VARCHAR(128) PRIMARY KEY,
    value TEXT NOT NULL,
    updated_at_epoch_ms BIGINT NOT NULL DEFAULT (EXTRACT(EPOCH FROM NOW()) * 1000)::BIGINT
);

INSERT INTO system_metadata (key, value)
VALUES ('schema_foundation', 'phase-1-postgresql')
ON CONFLICT (key) DO NOTHING;
