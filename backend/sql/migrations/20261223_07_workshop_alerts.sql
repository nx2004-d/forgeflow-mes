SET NAMES utf8mb4;

-- No default durations. The factory sets all three cumulative thresholds together.
CREATE TABLE IF NOT EXISTS mes_workshop_policy (
    code VARCHAR(64) PRIMARY KEY,
    version BIGINT NOT NULL,
    operator_minutes INT NOT NULL,
    department_minutes INT NOT NULL,
    chief_minutes INT NOT NULL,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CHECK (operator_minutes>0 AND department_minutes>operator_minutes AND chief_minutes>department_minutes)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- The adjusted due date is the Beijing wall-clock value entered by a supervisor.
CREATE TABLE IF NOT EXISTS mes_workshop_deadline (
    workorder_id BIGINT NOT NULL,
    stage_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    due_at DATETIME NOT NULL,
    updated_at DATETIME NOT NULL,
    PRIMARY KEY(stage_id,attempt_no),
    KEY idx_workshop_deadline_due(workorder_id,due_at),
    FOREIGN KEY(workorder_id) REFERENCES mes_order_execution(workorder_id),
    FOREIGN KEY(stage_id) REFERENCES badge_order_stage(stage_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Only a pause opened here may be resumed here. Other ON_HOLD states are independent.
CREATE TABLE IF NOT EXISTS mes_workshop_pause (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    workorder_id BIGINT NOT NULL,
    started_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    started_by BIGINT NOT NULL,
    ended_at DATETIME NULL,
    ended_by BIGINT NULL,
    active_order BIGINT GENERATED ALWAYS AS (IF(ended_at IS NULL,workorder_id,NULL)) STORED,
    UNIQUE KEY uk_workshop_pause_open(active_order),
    KEY idx_workshop_pause_time(workorder_id,ended_at,started_at),
    FOREIGN KEY(workorder_id) REFERENCES mes_order_execution(workorder_id),
    CHECK (ended_at IS NULL OR ended_at>=started_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_workshop_alert_operation (
    operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    actor BIGINT NOT NULL,
    workorder_id BIGINT NULL,
    stage_id BIGINT NULL,
    attempt_no INT NULL,
    code VARCHAR(64) NOT NULL,
    action VARCHAR(16) NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    prior_json JSON NOT NULL,
    request_json JSON NOT NULL,
    reason VARCHAR(300) NOT NULL,
    result_version BIGINT NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_workshop_action_order(workorder_id,created_at),
    KEY idx_workshop_action_code(code,created_at),
    FOREIGN KEY(workorder_id) REFERENCES mes_order_execution(workorder_id),
    FOREIGN KEY(stage_id) REFERENCES badge_order_stage(stage_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Append once per live source and recipient level. Assignment changes create a new source.
CREATE TABLE IF NOT EXISTS mes_workshop_notice (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    source_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    level_name VARCHAR(16) NOT NULL,
    workorder_id BIGINT NOT NULL,
    stage_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    lot_id BIGINT NULL,
    issue_id BIGINT NULL,
    code VARCHAR(64) NOT NULL,
    kind VARCHAR(24) NOT NULL,
    owner_id BIGINT NULL,
    detail_json JSON NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    closed_at DATETIME NULL,
    UNIQUE KEY uk_workshop_notice_level(source_key,level_name),
    KEY idx_workshop_notice_active(closed_at,workorder_id),
    KEY idx_workshop_notice_order(workorder_id,created_at),
    KEY idx_workshop_notice_owner(owner_id,level_name,closed_at),
    FOREIGN KEY(workorder_id) REFERENCES mes_order_execution(workorder_id),
    FOREIGN KEY(stage_id) REFERENCES badge_order_stage(stage_id),
    CHECK (level_name IN ('OPERATOR','DEPARTMENT','CHIEF'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
