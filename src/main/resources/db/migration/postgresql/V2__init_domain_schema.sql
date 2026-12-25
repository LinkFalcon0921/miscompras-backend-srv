-- V2__init_domain_schema.sql (PostgreSQL)
-- Zero-Knowledge E2EE domain schema normalized in 3NF/BCNF with composite anti-IDOR FKs
-- and portable numeric/relational CHECK invariants (ADR-001, Phase 2.1).

CREATE TABLE IF NOT EXISTS rooms (
    id VARCHAR(36) PRIMARY KEY,
    lifecycle_mode VARCHAR(32) NOT NULL,
    owner_user_id VARCHAR(36) NOT NULL,
    status VARCHAR(32) NOT NULL,
    encrypted_metadata TEXT NOT NULL,
    is_immutable BOOLEAN NOT NULL DEFAULT FALSE,
    current_sequence BIGINT NOT NULL DEFAULT 0,
    expires_at_epoch_ms BIGINT,
    created_at_epoch_ms BIGINT NOT NULL,
    updated_at_epoch_ms BIGINT NOT NULL,
    deleted_at_epoch_ms BIGINT,
    restore_cooldown_until_epoch_ms BIGINT,
    version BIGINT NOT NULL DEFAULT 1,
    CONSTRAINT chk_rooms_version CHECK (version >= 1),
    CONSTRAINT chk_rooms_current_sequence CHECK (current_sequence >= 0),
    CONSTRAINT chk_rooms_expires_after_created CHECK (
        expires_at_epoch_ms IS NULL OR expires_at_epoch_ms > created_at_epoch_ms
    )
);

CREATE TABLE IF NOT EXISTS room_members (
    room_id VARCHAR(36) NOT NULL,
    user_id VARCHAR(36) NOT NULL,
    permission_role VARCHAR(32) NOT NULL,
    operational_role VARCHAR(32) NOT NULL,
    payment_status VARCHAR(32) NOT NULL,
    payment_proof_blob_id VARCHAR(128),
    status VARCHAR(32) NOT NULL,
    encrypted_member_key TEXT NOT NULL,
    joined_at_epoch_ms BIGINT NOT NULL,
    updated_at_epoch_ms BIGINT NOT NULL,
    deleted_at_epoch_ms BIGINT,
    PRIMARY KEY (room_id, user_id),
    CONSTRAINT fk_room_members_room FOREIGN KEY (room_id)
        REFERENCES rooms(id) ON DELETE RESTRICT
);

CREATE TABLE IF NOT EXISTS room_invites (
    id VARCHAR(36) PRIMARY KEY,
    room_id VARCHAR(36) NOT NULL,
    created_by_user_id VARCHAR(36) NOT NULL,
    token_hash VARCHAR(128) NOT NULL UNIQUE,
    max_uses INTEGER NOT NULL,
    current_uses INTEGER NOT NULL DEFAULT 0,
    expires_at_epoch_ms BIGINT NOT NULL,
    revoked_at_epoch_ms BIGINT,
    created_at_epoch_ms BIGINT NOT NULL,
    CONSTRAINT fk_room_invites_room FOREIGN KEY (room_id)
        REFERENCES rooms(id) ON DELETE RESTRICT,
    CONSTRAINT fk_room_invites_creator_member FOREIGN KEY (room_id, created_by_user_id)
        REFERENCES room_members(room_id, user_id) ON DELETE RESTRICT,
    CONSTRAINT chk_room_invites_uses CHECK (
        max_uses > 0 AND current_uses >= 0 AND current_uses <= max_uses
    ),
    CONSTRAINT chk_room_invites_expires_after_created CHECK (
        expires_at_epoch_ms > created_at_epoch_ms
    )
);

CREATE TABLE IF NOT EXISTS cards (
    id VARCHAR(36) PRIMARY KEY,
    room_id VARCHAR(36) NOT NULL,
    created_by_user_id VARCHAR(36) NOT NULL,
    encrypted_envelope TEXT NOT NULL,
    envelope_byte_size INTEGER NOT NULL,
    schema_version INTEGER NOT NULL DEFAULT 1,
    is_immutable BOOLEAN NOT NULL DEFAULT FALSE,
    created_at_epoch_ms BIGINT NOT NULL,
    updated_at_epoch_ms BIGINT NOT NULL,
    deleted_at_epoch_ms BIGINT,
    restore_cooldown_until_epoch_ms BIGINT,
    version BIGINT NOT NULL DEFAULT 1,
    CONSTRAINT fk_cards_room FOREIGN KEY (room_id)
        REFERENCES rooms(id) ON DELETE RESTRICT,
    CONSTRAINT fk_cards_creator_member FOREIGN KEY (room_id, created_by_user_id)
        REFERENCES room_members(room_id, user_id) ON DELETE RESTRICT,
    CONSTRAINT chk_cards_envelope_byte_size CHECK (envelope_byte_size > 0),
    CONSTRAINT chk_cards_schema_version CHECK (schema_version >= 1),
    CONSTRAINT chk_cards_version CHECK (version >= 1)
);

CREATE TABLE IF NOT EXISTS timeline_events (
    id VARCHAR(36) PRIMARY KEY,
    room_id VARCHAR(36) NOT NULL,
    actor_user_id VARCHAR(36) NOT NULL,
    sequence_number BIGINT NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    target_entity_id VARCHAR(36),
    encrypted_payload TEXT NOT NULL,
    occurred_at_epoch_ms BIGINT NOT NULL,
    CONSTRAINT uq_timeline_events_room_sequence UNIQUE (room_id, sequence_number),
    CONSTRAINT fk_timeline_events_room FOREIGN KEY (room_id)
        REFERENCES rooms(id) ON DELETE RESTRICT,
    CONSTRAINT fk_timeline_events_actor_member FOREIGN KEY (room_id, actor_user_id)
        REFERENCES room_members(room_id, user_id) ON DELETE RESTRICT,
    CONSTRAINT chk_timeline_events_sequence_number CHECK (sequence_number >= 1)
);

CREATE TABLE IF NOT EXISTS settlements (
    id VARCHAR(36) PRIMARY KEY,
    room_id VARCHAR(36) NOT NULL,
    payer_user_id VARCHAR(36) NOT NULL,
    payee_user_id VARCHAR(36) NOT NULL,
    payment_status VARCHAR(32) NOT NULL,
    encrypted_summary TEXT NOT NULL,
    is_immutable BOOLEAN NOT NULL DEFAULT FALSE,
    created_at_epoch_ms BIGINT NOT NULL,
    updated_at_epoch_ms BIGINT NOT NULL,
    settled_at_epoch_ms BIGINT,
    version BIGINT NOT NULL DEFAULT 1,
    CONSTRAINT fk_settlements_room FOREIGN KEY (room_id)
        REFERENCES rooms(id) ON DELETE RESTRICT,
    CONSTRAINT fk_settlements_payer_member FOREIGN KEY (room_id, payer_user_id)
        REFERENCES room_members(room_id, user_id) ON DELETE RESTRICT,
    CONSTRAINT fk_settlements_payee_member FOREIGN KEY (room_id, payee_user_id)
        REFERENCES room_members(room_id, user_id) ON DELETE RESTRICT,
    CONSTRAINT chk_settlements_distinct_parties CHECK (payer_user_id <> payee_user_id),
    CONSTRAINT chk_settlements_version CHECK (version >= 1)
);

CREATE INDEX IF NOT EXISTS idx_room_members_user_id
    ON room_members(user_id);

CREATE INDEX IF NOT EXISTS idx_room_invites_room_id
    ON room_invites(room_id);

CREATE INDEX IF NOT EXISTS idx_cards_room_id_deleted_at
    ON cards(room_id, deleted_at_epoch_ms);

CREATE INDEX IF NOT EXISTS idx_timeline_events_room_id_occurred_at
    ON timeline_events(room_id, occurred_at_epoch_ms);

CREATE INDEX IF NOT EXISTS idx_settlements_room_id_payment_status
    ON settlements(room_id, payment_status);
