ALTER TABLE kb_document
    ADD COLUMN version_label VARCHAR(100) NULL,
    ADD COLUMN change_note VARCHAR(2000) NULL,
    ADD COLUMN created_by VARCHAR(64) NULL;

-- Historical actor/time is unknown. Do not fabricate backfilled events.
CREATE TABLE kb_version_event (
    id VARCHAR(32) PRIMARY KEY,
    user_id VARCHAR(64) NOT NULL,
    logical_document_id VARCHAR(64) NOT NULL,
    version_id VARCHAR(64) NOT NULL,
    previous_version_id VARCHAR(64) NULL,
    action VARCHAR(32) NOT NULL,
    actor_type VARCHAR(16) NOT NULL,
    actor_id VARCHAR(64) NULL,
    created_at DATETIME(6) NOT NULL,
    INDEX idx_version_event_owner (user_id, logical_document_id, created_at)
);
