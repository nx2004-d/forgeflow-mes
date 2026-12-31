-- Explicit iron scope and reviewed batches for the N005 stamping station.
CREATE TABLE IF NOT EXISTS mes_stamping_order (
    workorder_id BIGINT NOT NULL,
    iron_quantity INT NOT NULL,
    PRIMARY KEY (workorder_id),
    CONSTRAINT fk_stamping_scope_order FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id),
    CONSTRAINT ck_stamping_scope_quantity CHECK (iron_quantity > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_stamping_batch (
    batch_id BIGINT NOT NULL AUTO_INCREMENT,
    workorder_id BIGINT NOT NULL,
    stage_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    batch_no VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
    expected_quantity INT NOT NULL,
    actual_quantity INT NOT NULL,
    photo_pass TINYINT NOT NULL,
    quantity_pass TINYINT NOT NULL,
    reason VARCHAR(500) NOT NULL,
    shortage_quantity INT NOT NULL,
    reviewed_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    reviewed_by BIGINT NOT NULL,
    next_stage_id BIGINT NULL,
    PRIMARY KEY (batch_id),
    UNIQUE KEY uk_stamping_stage_attempt_batch (stage_id, attempt_no, batch_no),
    KEY idx_stamping_batch_next (next_stage_id, stage_id, attempt_no),
    CONSTRAINT fk_stamping_batch_order FOREIGN KEY (workorder_id) REFERENCES mes_stamping_order(workorder_id),
    CONSTRAINT fk_stamping_batch_stage FOREIGN KEY (stage_id) REFERENCES badge_order_stage(stage_id),
    CONSTRAINT fk_stamping_batch_next_stage FOREIGN KEY (next_stage_id) REFERENCES badge_order_stage(stage_id),
    CONSTRAINT ck_stamping_batch_quantity CHECK (
        expected_quantity > 0 AND actual_quantity BETWEEN 0 AND expected_quantity
        AND shortage_quantity = expected_quantity - actual_quantity
        AND quantity_pass = (shortage_quantity = 0)
    ),
    CONSTRAINT ck_stamping_batch_decision CHECK (
        photo_pass IN (0, 1) AND (
            (photo_pass = 1 AND quantity_pass = 1 AND next_stage_id IS NOT NULL)
            OR ((photo_pass = 0 OR quantity_pass = 0) AND next_stage_id IS NULL AND CHAR_LENGTH(TRIM(reason)) > 0)
        )
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Assign this role and the enabled N005 department to authorized iron inspectors.
INSERT INTO sys_menu(menu_name,parent_id,order_num,menu_type,visible,status,perms,create_by,create_time)
SELECT '冲压品检',0,101,'F','0','0','mes:stamping:work','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms='mes:stamping:work');

INSERT INTO sys_role(role_name,role_key,role_sort,data_scope,status,del_flag,create_by,create_time)
SELECT '冲压品检员','stamping_operator',101,'5','0','0','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_role WHERE role_key='stamping_operator' AND del_flag='0');

INSERT INTO sys_role_menu(role_id,menu_id)
SELECT r.role_id,m.menu_id FROM sys_role r JOIN sys_menu m ON m.perms='mes:stamping:work'
WHERE r.role_key='stamping_operator' AND r.del_flag='0'
AND NOT EXISTS (SELECT 1 FROM sys_role_menu rm WHERE rm.role_id=r.role_id AND rm.menu_id=m.menu_id);
