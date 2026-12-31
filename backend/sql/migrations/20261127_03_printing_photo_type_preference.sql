CREATE TABLE IF NOT EXISTS mes_print_photo_type_preference (
    workorder_id BIGINT NOT NULL PRIMARY KEY,
    production_type VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    updated_by BIGINT NOT NULL,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT fk_print_photo_type_order FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id),
    CONSTRAINT chk_print_photo_pref_type CHECK (production_type IN ('SAMPLE','BULK'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
