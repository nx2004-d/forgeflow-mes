CREATE TABLE IF NOT EXISTS mes_print_production_movement (
    stage_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    operation_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    workorder_id BIGINT NOT NULL,
    quantity INT UNSIGNED NOT NULL,
    actor_id BIGINT NOT NULL,
    recorded_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (stage_id, attempt_no, operation_id),
    CHECK (quantity > 0),
    FOREIGN KEY (stage_id) REFERENCES badge_order_stage(stage_id),
    FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
