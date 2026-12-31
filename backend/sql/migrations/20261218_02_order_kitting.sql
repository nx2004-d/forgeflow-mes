-- Quantities describe physical checks for this order only. No warehouse posting.
CREATE TABLE IF NOT EXISTS mes_order_kitting (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    workorder_id BIGINT NOT NULL,
    bom_line_id BIGINT NULL,
    material VARCHAR(255) NOT NULL,
    material_code VARCHAR(64) NULL,
    unit_name VARCHAR(64) NOT NULL,
    required_qty DECIMAL(16,4) NOT NULL,
    confirmed_qty DECIMAL(16,4) NULL,
    actual_cost DECIMAL(14,2) NULL COMMENT '本项实际总额，人民币元',
    owner_name VARCHAR(64) NOT NULL,
    substitution_status VARCHAR(12) NOT NULL DEFAULT 'NONE',
    substitute VARCHAR(255) NULL,
    substitute_code VARCHAR(64) NULL,
    old_scope VARCHAR(255) NULL,
    new_scope VARCHAR(255) NULL,
    revision INT NOT NULL DEFAULT 1,
    UNIQUE KEY uq_kitting_bom (workorder_id,bom_line_id),
    FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_order_kitting_event (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    workorder_id BIGINT NOT NULL,
    line_id BIGINT NOT NULL,
    revision INT NOT NULL,
    action_code VARCHAR(16) NOT NULL,
    evidence VARCHAR(500) NOT NULL,
    actor_id BIGINT NOT NULL,
    actor_name VARCHAR(64) NOT NULL,
    created_at DATETIME NOT NULL,
    request_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    snapshot_json JSON NOT NULL,
    UNIQUE KEY uq_kitting_request (workorder_id,request_id),
    UNIQUE KEY uq_kitting_revision (line_id,revision),
    KEY ix_kitting_history (workorder_id,id),
    FOREIGN KEY (line_id) REFERENCES mes_order_kitting(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
