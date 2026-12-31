-- Each quantity belongs to exactly one live balance. Parents and all movements are retained.
CREATE TABLE IF NOT EXISTS mes_route_lot (
    lot_id BIGINT PRIMARY KEY AUTO_INCREMENT,
    workorder_id BIGINT NOT NULL,
    parent_id BIGINT NULL,
    stage_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    phase VARCHAR(12) NOT NULL,
    sample_round INT NOT NULL,
    revision INT NOT NULL,
    round_no INT NOT NULL DEFAULT 1,
    state VARCHAR(20) NOT NULL,
    initial_qty INT NOT NULL,
    quantity INT NOT NULL,
    actor BIGINT NOT NULL,
    owner_id BIGINT NULL,
    supplier VARCHAR(100) NULL,
    check_id BIGINT NULL,
    paused_at DATETIME NULL,
    paused_by BIGINT NULL,
    paused_seconds BIGINT NOT NULL DEFAULT 0,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_route_order(workorder_id,phase,stage_id,attempt_no,quantity),
    KEY idx_route_inbox(owner_id,state,quantity),
    FOREIGN KEY(workorder_id) REFERENCES mes_order_execution(workorder_id),
    FOREIGN KEY(parent_id) REFERENCES mes_route_lot(lot_id),
    FOREIGN KEY(stage_id) REFERENCES badge_order_stage(stage_id),
    FOREIGN KEY(check_id) REFERENCES mes_quality_check(id),
    CHECK (quantity BETWEEN 0 AND initial_qty AND initial_qty>0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_route_merge (
    lot_id BIGINT NOT NULL,
    source_id BIGINT NOT NULL,
    quantity INT NOT NULL,
    PRIMARY KEY(lot_id,source_id),
    FOREIGN KEY(lot_id) REFERENCES mes_route_lot(lot_id),
    FOREIGN KEY(source_id) REFERENCES mes_route_lot(lot_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_packaging_route_lot (
    batch_id BIGINT PRIMARY KEY,
    lot_id BIGINT NOT NULL UNIQUE,
    FOREIGN KEY(lot_id) REFERENCES mes_route_lot(lot_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_route_movement (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    operation_id CHAR(36) CHARACTER SET ascii UNIQUE NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    workorder_id BIGINT NOT NULL,
    stage_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    phase VARCHAR(12) NOT NULL,
    sample_round INT NOT NULL,
    lot_id BIGINT NULL,
    action VARCHAR(20) NOT NULL,
    actor BIGINT NOT NULL,
    quantity INT NOT NULL,
    request_json JSON NOT NULL,
    result_json JSON NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_move_order(workorder_id,phase,stage_id),
    FOREIGN KEY(lot_id) REFERENCES mes_route_lot(lot_id),
    FOREIGN KEY(stage_id) REFERENCES badge_order_stage(stage_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_route_issue (
    issue_id BIGINT PRIMARY KEY AUTO_INCREMENT,
    workorder_id BIGINT NOT NULL,
    lot_id BIGINT NOT NULL,
    kind VARCHAR(24) NOT NULL,
    status VARCHAR(12) NOT NULL,
    quantity INT NOT NULL,
    reason VARCHAR(300) NOT NULL,
    actor BIGINT NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    decision VARCHAR(300) NULL,
    decided_by BIGINT NULL,
    decided_at DATETIME NULL,
    KEY idx_issue_order(workorder_id,status,lot_id),
    FOREIGN KEY(lot_id) REFERENCES mes_route_lot(lot_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_route_photo (
    photo_id BIGINT PRIMARY KEY AUTO_INCREMENT,
    workorder_id BIGINT NOT NULL,
    stage_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    lot_id BIGINT NOT NULL,
    revision INT NOT NULL,
    actor BIGINT NOT NULL,
    purpose VARCHAR(12) NOT NULL,
    storage_key VARCHAR(120) NOT NULL,
    mime_type VARCHAR(32) NOT NULL,
    sha256 CHAR(64) CHARACTER SET ascii NOT NULL,
    operation_id CHAR(36) CHARACTER SET ascii UNIQUE NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    used_by CHAR(36) CHARACTER SET ascii NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_route_photo(workorder_id,stage_id,attempt_no),
    FOREIGN KEY(lot_id) REFERENCES mes_route_lot(lot_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

INSERT INTO sys_menu(menu_name,parent_id,order_num,path,menu_type,visible,status,perms,create_by,create_time)
SELECT '铁件冲压生产',0,120,'','F','0','0','mes:stamping:produce:iron','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms='mes:stamping:produce:iron');
INSERT INTO sys_menu(menu_name,parent_id,order_num,path,menu_type,visible,status,perms,create_by,create_time)
SELECT '铜铝冲压生产',0,121,'','F','0','0','mes:stamping:produce:other','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms='mes:stamping:produce:other');
INSERT INTO sys_menu(menu_name,parent_id,order_num,path,menu_type,visible,status,perms,create_by,create_time)
SELECT '上色人员派单',0,122,'','F','0','0','mes:coloring:assign','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms='mes:coloring:assign');
INSERT INTO sys_menu(menu_name,parent_id,order_num,path,menu_type,visible,status,perms,create_by,create_time)
SELECT '上色人员作业',0,123,'','F','0','0','mes:coloring:work','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms='mes:coloring:work');
