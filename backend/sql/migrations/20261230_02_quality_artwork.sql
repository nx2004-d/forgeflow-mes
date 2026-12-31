-- Append-only rules and one verification per existing quality check. No default grants or new approvals.
CREATE TABLE IF NOT EXISTS mes_quality_art_rule (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    workorder_id BIGINT NOT NULL,
    stage_id BIGINT NOT NULL,
    stage_code VARCHAR(64) NOT NULL,
    phase VARCHAR(12) NOT NULL,
    revision BIGINT NOT NULL,
    artwork_id BIGINT NOT NULL,
    artwork_sha CHAR(64) CHARACTER SET ascii NOT NULL,
    design_no VARCHAR(128) NOT NULL,
    product_name VARCHAR(255) NOT NULL,
    craft VARCHAR(500) NOT NULL,
    context_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    items_json JSON NOT NULL,
    enabled TINYINT NOT NULL,
    actor BIGINT NOT NULL,
    operation_id CHAR(36) CHARACTER SET ascii NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_quality_art_operation(operation_id),
    KEY idx_quality_art_scope(workorder_id,stage_code,phase,id),
    KEY idx_quality_art_original(artwork_id),
    FOREIGN KEY(workorder_id) REFERENCES pro_workorder(workorder_id),
    FOREIGN KEY(stage_id) REFERENCES badge_order_stage(stage_id),
    FOREIGN KEY(artwork_id) REFERENCES pro_workorder_artwork(artwork_id),
    CHECK (phase IN ('LEGACY','SAMPLE','BULK') AND revision>=0),
    CHECK ((enabled=1 AND JSON_LENGTH(items_json) BETWEEN 1 AND 20)
           OR (enabled=0 AND JSON_LENGTH(items_json)=0))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_quality_art_result (
    check_id BIGINT NOT NULL PRIMARY KEY,
    rule_id BIGINT NOT NULL,
    lot_id BIGINT NULL,
    sample_round INT NOT NULL,
    scope_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    verdicts_json JSON NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY(check_id) REFERENCES mes_quality_check(id),
    FOREIGN KEY(rule_id) REFERENCES mes_quality_art_rule(id),
    FOREIGN KEY(lot_id) REFERENCES mes_route_lot(lot_id),
    CHECK (sample_round>=0 AND JSON_LENGTH(verdicts_json) BETWEEN 1 AND 20)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
