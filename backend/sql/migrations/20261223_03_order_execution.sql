-- Existing flow rows keep their route snapshots. Only new explicitly planned orders receive a row.
CREATE TABLE IF NOT EXISTS mes_order_execution (
    workorder_id BIGINT PRIMARY KEY,
    phase VARCHAR(12) NOT NULL,
    sample_round INT NOT NULL,
    revision INT NOT NULL DEFAULT 1,
    state VARCHAR(24) NOT NULL,
    spec_json JSON NOT NULL,
    issues_json JSON NOT NULL,
    source VARCHAR(16) NOT NULL,
    content_hash CHAR(64) NOT NULL,
    artwork_id BIGINT NULL,
    mould_user_id BIGINT NULL,
    mould_count INT NULL,
    sample_quantity INT NULL,
    confirmation VARCHAR(12) NULL,
    opened_by BIGINT NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    KEY idx_execution_owner(opened_by,state),
    KEY idx_execution_mould(mould_user_id,state),
    FOREIGN KEY(workorder_id) REFERENCES pro_workorder(workorder_id),
    FOREIGN KEY(artwork_id) REFERENCES pro_workorder_artwork(artwork_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_execution_version (
    workorder_id BIGINT NOT NULL,
    revision INT NOT NULL,
    artwork_id BIGINT NULL,
    snapshot_json JSON NOT NULL,
    route_json JSON NOT NULL,
    created_by BIGINT NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY(workorder_id,revision),
    FOREIGN KEY(workorder_id) REFERENCES mes_order_execution(workorder_id),
    FOREIGN KEY(artwork_id) REFERENCES pro_workorder_artwork(artwork_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_execution_change (
    change_id BIGINT PRIMARY KEY AUTO_INCREMENT,
    workorder_id BIGINT NOT NULL,
    revision INT NOT NULL,
    draft_json JSON NOT NULL,
    first_seq INT NOT NULL,
    requested_by BIGINT NOT NULL,
    reason VARCHAR(500) NOT NULL,
    status VARCHAR(16) NOT NULL,
    requested_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    decided_at DATETIME NULL,
    decided_by BIGINT NULL,
    decision VARCHAR(500) NULL,
    KEY idx_execution_change(workorder_id,status),
    FOREIGN KEY(workorder_id) REFERENCES mes_order_execution(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_execution_receipt (
    operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    workorder_id BIGINT NOT NULL,
    actor BIGINT NOT NULL,
    action VARCHAR(24) NOT NULL,
    request_hash CHAR(64) NOT NULL,
    result_version BIGINT NOT NULL,
    reason VARCHAR(500) NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_execution_action(workorder_id,action),
    FOREIGN KEY(workorder_id) REFERENCES pro_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_artwork_search (
    search_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    actor BIGINT NOT NULL,
    image_hash CHAR(64) NOT NULL,
    candidates_json JSON NOT NULL,
    new_order_id BIGINT NULL,
    source_order_id BIGINT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    decided_at DATETIME NULL,
    FOREIGN KEY(new_order_id) REFERENCES pro_workorder(workorder_id),
    FOREIGN KEY(source_order_id) REFERENCES pro_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

INSERT INTO sys_menu(menu_name, parent_id, order_num, menu_type, visible, status, perms, create_by, create_time)
SELECT '生产单变更审批',0,115,'F','0','0','mes:order:approve','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms='mes:order:approve');
