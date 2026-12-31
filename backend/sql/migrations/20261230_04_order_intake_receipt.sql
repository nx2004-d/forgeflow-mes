-- Only fully verified workbooks are registered. A file may contain several imported sheets.
CREATE TABLE IF NOT EXISTS mes_order_intake_batch (
    batch_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    actor BIGINT NOT NULL,
    sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    storage_key VARCHAR(140) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    size_bytes BIGINT NOT NULL,
    original_name VARCHAR(255) NOT NULL,
    sheet_name VARCHAR(31) COLLATE utf8mb4_bin NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_intake_file_sheet(actor,sha256,sheet_name),
    CHECK (size_bytes BETWEEN 1 AND 67108864)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- No business payloads or file paths in the receipt viewer. Review decisions use mes_execution_change.
CREATE TABLE IF NOT EXISTS mes_order_intake_receipt (
    receipt_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    actor BIGINT NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source VARCHAR(8) NOT NULL,
    batch_id BIGINT NULL,
    row_no INT NULL,
    workorder_id BIGINT NULL,
    serial_no BIGINT NULL,
    outcome VARCHAR(16) NOT NULL,
    issue VARCHAR(255) NULL,
    proposal_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    change_id BIGINT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_order_intake_operation(operation_id),
    KEY idx_order_intake_owner(actor,receipt_id),
    KEY idx_order_intake_batch(batch_id,row_no),
    KEY idx_order_intake_serial(serial_no,receipt_id),
    KEY idx_order_intake_review(workorder_id,outcome,proposal_hash),
    FOREIGN KEY(batch_id) REFERENCES mes_order_intake_batch(batch_id),
    FOREIGN KEY(workorder_id) REFERENCES pro_workorder(workorder_id),
    FOREIGN KEY(change_id) REFERENCES mes_execution_change(change_id),
    CHECK (source IN ('WEB','EXCEL') AND outcome IN ('CREATED','MATCHED','REVIEW','PARSE_ERROR')),
    CHECK ((batch_id IS NULL AND row_no IS NULL) OR (source='EXCEL' AND batch_id IS NOT NULL AND row_no BETWEEN 2 AND 20001))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
