-- Append-only decisions. One batch can be held, then reviewed without erasing its intake history.
CREATE TABLE IF NOT EXISTS mes_plating_intake (
    intake_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    workorder_id BIGINT NOT NULL,
    stage_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    source_batch VARCHAR(120) COLLATE utf8mb4_bin NOT NULL,
    quantity BIGINT NOT NULL,
    decision VARCHAR(16) NOT NULL,
    reason VARCHAR(500) NOT NULL DEFAULT '',
    actor_id BIGINT NOT NULL,
    operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_plating_intake_operation (operation_id),
    KEY idx_plating_intake_source (stage_id,attempt_no,source_batch,intake_id),
    KEY idx_plating_intake_history (workorder_id,intake_id),
    CONSTRAINT fk_plating_intake_order FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id),
    CONSTRAINT fk_plating_intake_stage FOREIGN KEY (stage_id) REFERENCES badge_order_stage(stage_id),
    CONSTRAINT ck_plating_intake_qty CHECK (quantity>0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
