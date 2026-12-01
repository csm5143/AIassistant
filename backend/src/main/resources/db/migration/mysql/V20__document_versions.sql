-- Each kb_document row is an immutable source/index version. Existing IDs and chunks stay valid.
ALTER TABLE kb_document
    ADD COLUMN logical_document_id VARCHAR(32) NULL,
    ADD COLUMN version_number INT NOT NULL DEFAULT 1,
    ADD COLUMN active_version BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN activation_epoch BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN base_epoch BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN auto_activate BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN content_hash VARCHAR(64) NULL;
UPDATE kb_document SET logical_document_id = id;
ALTER TABLE kb_document
    MODIFY logical_document_id VARCHAR(32) NOT NULL,
    ADD UNIQUE KEY uk_document_version (logical_document_id, version_number),
    ADD COLUMN active_logical_id VARCHAR(32) GENERATED ALWAYS AS
        (CASE WHEN active_version THEN logical_document_id ELSE NULL END) STORED,
    ADD UNIQUE KEY uk_active_document (active_logical_id),
    ADD INDEX idx_document_active (user_id, active_version, status);
