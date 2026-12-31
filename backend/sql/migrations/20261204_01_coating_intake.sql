CREATE TABLE IF NOT EXISTS mes_coat_route (
 source_stage_id BIGINT PRIMARY KEY,
 target_stage_id BIGINT NOT NULL,
 check_mode VARCHAR(12) NOT NULL,
 allow_split TINYINT NOT NULL DEFAULT 0,
 actor_id BIGINT NOT NULL,
 basis VARCHAR(500) NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE KEY uk_coat_target(target_stage_id),
 FOREIGN KEY(source_stage_id) REFERENCES badge_order_stage(stage_id),
 FOREIGN KEY(target_stage_id) REFERENCES badge_order_stage(stage_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_coat_receipt (
 receipt_id BIGINT PRIMARY KEY AUTO_INCREMENT,
 return_line_id BIGINT NOT NULL,
 quantity BIGINT NOT NULL,
 check_result VARCHAR(16) NOT NULL,
 pass_quantity BIGINT NOT NULL,
 exception_quantity BIGINT NOT NULL DEFAULT 0,
 package_code VARCHAR(120) NOT NULL DEFAULT '',
 hold_package_code VARCHAR(120) NOT NULL DEFAULT '',
 already_processed TINYINT NOT NULL DEFAULT 0,
 status VARCHAR(24) NOT NULL,
 location VARCHAR(160) NOT NULL DEFAULT '',
 basis VARCHAR(500) NOT NULL,
 actual_at DATETIME NOT NULL,
 entered_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 actor_id BIGINT NOT NULL,
 operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 UNIQUE KEY uk_coat_receipt_operation(operation_id),
 KEY idx_coat_receipt_lot(return_line_id,receipt_id),
 FOREIGN KEY(return_line_id) REFERENCES mes_plating_return_line(return_line_id),
 CHECK(quantity>0 AND pass_quantity BETWEEN 0 AND quantity AND exception_quantity BETWEEN 0 AND quantity)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_coat_allocation (
 receipt_id BIGINT NOT NULL,
 handoff_line_id BIGINT NOT NULL,
 quantity BIGINT NOT NULL,
 PRIMARY KEY(receipt_id,handoff_line_id),
 FOREIGN KEY(receipt_id) REFERENCES mes_coat_receipt(receipt_id),
 FOREIGN KEY(handoff_line_id) REFERENCES mes_plating_handoff_line(handoff_line_id),
 CHECK(quantity>0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_coat_event (
 event_id BIGINT PRIMARY KEY AUTO_INCREMENT,
 return_line_id BIGINT NOT NULL,
 receipt_id BIGINT NULL,
 event_type VARCHAR(24) NOT NULL,
 quantity BIGINT NOT NULL,
 actual_at DATETIME NOT NULL,
 entered_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 actor_id BIGINT NOT NULL,
 actor_name VARCHAR(64) NOT NULL,
 basis VARCHAR(500) NOT NULL,
 evidence_type VARCHAR(24) NOT NULL DEFAULT '',
 location VARCHAR(160) NOT NULL DEFAULT '',
 operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 KEY idx_coat_event_lot(return_line_id,event_id),
 KEY idx_coat_event_receipt(receipt_id,event_type),
 FOREIGN KEY(return_line_id) REFERENCES mes_plating_return_line(return_line_id),
 FOREIGN KEY(receipt_id) REFERENCES mes_coat_receipt(receipt_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
