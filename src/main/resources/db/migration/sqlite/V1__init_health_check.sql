-- V1__init_health_check.sql (SQLite / Turso libSQL)
-- Initial metadata table for backend schema verification and readiness diagnostics.

CREATE TABLE IF NOT EXISTS system_metadata (
    key VARCHAR(128) PRIMARY KEY,
    value TEXT NOT NULL,
    updated_at_epoch_ms INTEGER NOT NULL DEFAULT (CAST(strftime('%s', 'now') AS INTEGER) * 1000)
);

INSERT OR IGNORE INTO system_metadata (key, value)
VALUES ('schema_foundation', 'phase-1-sqlite');
