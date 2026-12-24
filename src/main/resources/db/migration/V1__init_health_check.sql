-- V1__init_health_check.sql
-- Initial metadata table for backend schema verification and readiness diagnostics.

CREATE TABLE IF NOT EXISTS system_metadata (
    key VARCHAR(128) PRIMARY KEY,
    value TEXT NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

INSERT INTO system_metadata (key, value)
VALUES ('schema_foundation', 'phase-0')
ON CONFLICT (key) DO NOTHING;
