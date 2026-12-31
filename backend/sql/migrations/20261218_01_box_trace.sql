-- Per-order box revisions are append-only. Empty revisions represent voided boxes.
CREATE TABLE IF NOT EXISTS mes_box_revision (
    revision_id BIGINT NOT NULL AUTO_INCREMENT,
    workorder_id BIGINT NOT NULL,
    box_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    revision_no INT NOT NULL,
    operation_id CHAR(36) CHARACTER SET ascii NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    reason VARCHAR(300) NOT NULL,
    created_by BIGINT NOT NULL,
    created_at DATETIME NOT NULL,
    PRIMARY KEY (revision_id),
    UNIQUE KEY uk_box_revision (workorder_id, box_no, revision_no),
    UNIQUE KEY uk_box_request (workorder_id, operation_id),
    KEY idx_box_lookup (box_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_box_source (
    revision_id BIGINT NOT NULL,
    line_no INT NOT NULL,
    batch_id BIGINT NOT NULL,
    batch_label VARCHAR(160) NOT NULL,
    handoff_line_id BIGINT NULL,
    handoff_label VARCHAR(255) NULL,
    quantity INT NOT NULL,
    PRIMARY KEY (revision_id, line_no),
    KEY idx_box_batch (batch_id),
    KEY idx_box_handoff (handoff_line_id),
    CONSTRAINT fk_box_revision FOREIGN KEY (revision_id) REFERENCES mes_box_revision (revision_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
