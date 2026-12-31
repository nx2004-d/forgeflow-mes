-- Classified printing photos retain their original attachment and link to each confirmed order.
CREATE TABLE IF NOT EXISTS mes_print_order_photo_detail (
    photo_id BIGINT NOT NULL PRIMARY KEY,
    entry_workorder_id BIGINT NOT NULL,
    production_type VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    design_mode VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    capture_batch_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    design_count SMALLINT UNSIGNED NOT NULL,
    recognition_status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    recognized_designs TEXT NOT NULL,
    backup_key VARCHAR(40) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    backup_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    UNIQUE KEY uk_print_photo_backup (backup_key),
    KEY idx_print_photo_batch (capture_batch_id,photo_id),
    CONSTRAINT fk_print_photo_detail FOREIGN KEY (photo_id) REFERENCES mes_print_order_photo(photo_id),
    CONSTRAINT fk_print_photo_detail_entry FOREIGN KEY (entry_workorder_id) REFERENCES pro_workorder(workorder_id),
    CONSTRAINT chk_print_photo_production_type CHECK (production_type IN ('SAMPLE','BULK')),
    CONSTRAINT chk_print_photo_design_mode CHECK ((design_mode='SINGLE' AND design_count=1) OR (design_mode='MULTI' AND design_count BETWEEN 1 AND 30)),
    CONSTRAINT chk_print_photo_recognition CHECK (recognition_status IN ('NOT_RUN','OK','NO_MATCH','UNAVAILABLE'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_print_order_photo_target (
    photo_id BIGINT NOT NULL,
    workorder_id BIGINT NOT NULL,
    design_no VARCHAR(128) NOT NULL,
    serial_no VARCHAR(20) NULL,
    workorder_code VARCHAR(64) NOT NULL,
    PRIMARY KEY (photo_id,workorder_id),
    UNIQUE KEY uk_print_photo_design (photo_id,design_no),
    KEY idx_print_photo_target_order (workorder_id,photo_id),
    CONSTRAINT fk_print_photo_target_detail FOREIGN KEY (photo_id) REFERENCES mes_print_order_photo_detail(photo_id),
    CONSTRAINT fk_print_photo_target_order FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
