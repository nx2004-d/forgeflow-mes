-- Gallery removals preserve the original evidence and file for audit.
CREATE TABLE IF NOT EXISTS badge_order_stage_photo_removal (
 photo_id BIGINT NOT NULL PRIMARY KEY,
 operation_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 removed_by BIGINT NOT NULL,
 removed_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE KEY uk_stage_photo_removal_operation(operation_id),
 CONSTRAINT fk_stage_photo_removal_photo FOREIGN KEY(photo_id) REFERENCES badge_order_stage_photo(photo_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
