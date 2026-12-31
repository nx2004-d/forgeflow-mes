-- A change of shift never rewrites who received or inspected a batch.
CREATE TABLE IF NOT EXISTS mes_workshop_handover (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    operation_id CHAR(36) CHARACTER SET ascii NOT NULL UNIQUE,
    request_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    workorder_id BIGINT NOT NULL,
    stage_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    handoff_id BIGINT NULL,
    from_user BIGINT NOT NULL,
    to_user BIGINT NOT NULL,
    authorized_by BIGINT NOT NULL,
    reason VARCHAR(300) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_shift_order(workorder_id,id),
    KEY idx_shift_stage(stage_id,attempt_no,handoff_id,id),
    KEY idx_shift_receipt(handoff_id,id),
    FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id),
    FOREIGN KEY (stage_id) REFERENCES badge_order_stage(stage_id),
    FOREIGN KEY (handoff_id) REFERENCES mes_plating_handoff(handoff_id),
    CHECK (from_user <> to_user)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
