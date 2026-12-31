-- Versioned policy. No rule exists until a supervisor explicitly enables it.
CREATE TABLE IF NOT EXISTS mes_quality_policy (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    workorder_id BIGINT NULL,
    start_after BIGINT NOT NULL,
    enabled TINYINT NOT NULL,
    strict_photos TINYINT NOT NULL,
    modes JSON NOT NULL,
    actor BIGINT NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_quality_override(workorder_id),
    KEY idx_quality_activation(workorder_id, start_after, id),
    FOREIGN KEY(workorder_id) REFERENCES pro_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_quality_check (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    stage_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    batch_key VARCHAR(200) NOT NULL,
    check_key CHAR(64) CHARACTER SET ascii NOT NULL,
    round_no INT NOT NULL,
    policy_id BIGINT NOT NULL,
    mode VARCHAR(12) NOT NULL,
    origin VARCHAR(12) NOT NULL,
    quantity INT NOT NULL,
    rejected INT NOT NULL,
    status VARCHAR(12) NOT NULL,
    reason VARCHAR(32) NOT NULL,
    disposition VARCHAR(12) NOT NULL,
    target_stage_id BIGINT NULL,
    remark VARCHAR(300) NOT NULL,
    photo_key VARCHAR(80) NULL,
    photo_sha CHAR(64) CHARACTER SET ascii NULL,
    source_photo TINYINT NOT NULL DEFAULT 0,
    actor BIGINT NOT NULL,
    operation_id CHAR(36) CHARACTER SET ascii NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_quality_operation(operation_id),
    UNIQUE KEY uk_quality_round(check_key,round_no),
    KEY idx_quality_stage(stage_id,attempt_no,status),
    KEY idx_quality_target(target_stage_id,status),
    KEY idx_quality_inbox(status,id),
    FOREIGN KEY(stage_id) REFERENCES badge_order_stage(stage_id),
    FOREIGN KEY(target_stage_id) REFERENCES badge_order_stage(stage_id),
    FOREIGN KEY(policy_id) REFERENCES mes_quality_policy(id),
    CHECK (quantity>0 AND rejected BETWEEN 0 AND quantity),
    CHECK (status IN ('PASS','OPEN','REPAIRED','CLOSED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_quality_action (
    operation_id CHAR(36) CHARACTER SET ascii PRIMARY KEY,
    request_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    check_id BIGINT NOT NULL,
    actor BIGINT NOT NULL,
    action_name VARCHAR(12) NOT NULL,
    target_stage_id BIGINT NOT NULL,
    remark VARCHAR(300) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY(check_id) REFERENCES mes_quality_check(id),
    FOREIGN KEY(target_stage_id) REFERENCES badge_order_stage(stage_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
