-- Private current-round photographs; does not initialize flows or change production state.
CREATE TABLE IF NOT EXISTS badge_order_stage_photo (
 photo_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 workorder_id BIGINT NOT NULL,
 stage_id BIGINT NOT NULL,
 attempt_no INT NOT NULL,
 operation_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 original_name VARCHAR(255) NOT NULL,
 storage_key VARCHAR(255) NOT NULL,
 mime_type VARCHAR(64) NOT NULL,
 sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 size_bytes BIGINT NOT NULL,
 width_px INT NOT NULL,
 height_px INT NOT NULL,
 created_by BIGINT NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE KEY uk_stage_photo_operation(operation_id),
 UNIQUE KEY uk_stage_photo_storage(storage_key),
 KEY idx_stage_photo_round(workorder_id,stage_id,attempt_no,photo_id),
 CONSTRAINT fk_stage_photo_order FOREIGN KEY(workorder_id) REFERENCES pro_workorder(workorder_id),
 CONSTRAINT fk_stage_photo_stage FOREIGN KEY(stage_id) REFERENCES badge_order_stage(stage_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
