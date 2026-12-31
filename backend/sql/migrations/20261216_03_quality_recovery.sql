-- Apply after 20261216_02_quality_checks.sql. Existing inspections and approvals stay intact.
-- Actor, timestamp, check_id, action and reason belong to the linked append-only action.
CREATE TABLE IF NOT EXISTS mes_quality_recovery (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    operation_id CHAR(36) CHARACTER SET ascii NOT NULL,
    original_disposition VARCHAR(12) NULL,
    assignee_id BIGINT NULL,
    external_no VARCHAR(80) NULL,
    approved_by VARCHAR(80) NULL,
    quantity INT NULL,
    source_json JSON NULL,
    UNIQUE KEY uk_quality_recovery_operation(operation_id),
    FOREIGN KEY(operation_id) REFERENCES mes_quality_action(operation_id),
    CHECK (quantity IS NULL OR quantity>0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
