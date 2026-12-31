-- Printing photos attach to formal orders without changing production stages.
CREATE TABLE IF NOT EXISTS mes_print_order_photo (
    photo_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    workorder_id BIGINT NOT NULL,
    design_no VARCHAR(128) NOT NULL,
    operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    original_name VARCHAR(255) NOT NULL,
    storage_key VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    mime_type VARCHAR(32) NOT NULL,
    sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    size_bytes BIGINT NOT NULL,
    created_by BIGINT NOT NULL,
    operator_name VARCHAR(64) NOT NULL,
    remark VARCHAR(500) NOT NULL DEFAULT '',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_print_order_photo_operation (created_by,operation_id),
    UNIQUE KEY uk_print_order_photo_storage (storage_key),
    KEY idx_print_order_photo_order (workorder_id,photo_id),
    CONSTRAINT fk_print_order_photo_order FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
