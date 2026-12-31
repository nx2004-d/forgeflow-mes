-- Isolated trial enrollment. Orders are never enrolled automatically.
CREATE TABLE IF NOT EXISTS mes_stage_exception_trial (
    workorder_id BIGINT NOT NULL PRIMARY KEY,
    enrolled_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_stage_exception_case (
    case_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    workorder_id BIGINT NOT NULL,
    kind VARCHAR(16) NOT NULL,
    source_stage_id BIGINT NULL,
    source_attempt_no INT NULL,
    target_stage_id BIGINT NOT NULL,
    target_attempt_no INT NOT NULL,
    original_quantity BIGINT NOT NULL,
    quantity BIGINT NOT NULL,
    original_reference VARCHAR(120) COLLATE utf8mb4_bin NOT NULL,
    reference VARCHAR(120) COLLATE utf8mb4_bin NOT NULL,
    status VARCHAR(16) NOT NULL,
    reason VARCHAR(500) NOT NULL,
    requested_by BIGINT NOT NULL,
    requested_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    reviewed_by BIGINT NULL,
    reviewed_at DATETIME NULL,
    review_reason VARCHAR(500) NULL,
    KEY idx_stage_exception_boundary (workorder_id,target_stage_id,target_attempt_no,kind,status),
    FOREIGN KEY (workorder_id) REFERENCES mes_stage_exception_trial(workorder_id),
    FOREIGN KEY (source_stage_id) REFERENCES badge_order_stage(stage_id),
    FOREIGN KEY (target_stage_id) REFERENCES badge_order_stage(stage_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_stage_delivery_correction (
    correction_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    case_id BIGINT NOT NULL,
    workorder_id BIGINT NOT NULL,
    target_workorder_id BIGINT NOT NULL,
    old_quantity BIGINT NOT NULL,
    new_quantity BIGINT NOT NULL,
    old_reference VARCHAR(120) COLLATE utf8mb4_bin NOT NULL,
    new_reference VARCHAR(120) COLLATE utf8mb4_bin NOT NULL,
    status VARCHAR(16) NOT NULL,
    reason VARCHAR(500) NOT NULL,
    requested_by BIGINT NOT NULL,
    requested_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    upstream_confirmed_by BIGINT NULL,
    downstream_confirmed_by BIGINT NULL,
    closed_at DATETIME NULL,
    KEY idx_stage_correction_order (workorder_id,status),
    KEY idx_stage_correction_target_order (target_workorder_id,status),
    FOREIGN KEY (case_id) REFERENCES mes_stage_exception_case(case_id),
    FOREIGN KEY (workorder_id) REFERENCES mes_stage_exception_trial(workorder_id),
    FOREIGN KEY (target_workorder_id) REFERENCES mes_stage_exception_trial(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_stage_exception_operation (
    audit_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    workorder_id BIGINT NOT NULL,
    operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    action VARCHAR(32) NOT NULL,
    record_id BIGINT NOT NULL,
    actor_id BIGINT NOT NULL,
    actor_name VARCHAR(64) NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    reason VARCHAR(500) NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_stage_exception_operation (workorder_id,operation_id),
    FOREIGN KEY (workorder_id) REFERENCES mes_stage_exception_trial(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
