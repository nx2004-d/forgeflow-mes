SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS mes_packaging_qc_batch (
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
    reviewed_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    reviewed_by BIGINT NOT NULL,
    next_stage_id BIGINT NULL,
    PRIMARY KEY (batch_id),
    UNIQUE KEY uk_packaging_qc_stage_attempt_batch (stage_id, attempt_no, batch_no),
    CONSTRAINT fk_packaging_qc_order FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id),
    CONSTRAINT fk_packaging_qc_stage FOREIGN KEY (stage_id) REFERENCES badge_order_stage(stage_id),
    CONSTRAINT fk_packaging_qc_next_stage FOREIGN KEY (next_stage_id) REFERENCES badge_order_stage(stage_id),
    CONSTRAINT ck_packaging_qc_quantity CHECK (expected_quantity > 0 AND actual_quantity >= 0
        AND quantity_pass = (actual_quantity = expected_quantity)),
    CONSTRAINT ck_packaging_qc_decision CHECK (photo_pass IN (0, 1) AND (
        (photo_pass = 1 AND quantity_pass = 1)
        OR (next_stage_id IS NULL AND CHAR_LENGTH(TRIM(reason)) > 0)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

INSERT INTO sys_menu(menu_name,parent_id,order_num,menu_type,visible,status,perms,create_by,create_time)
SELECT '包装质检',0,104,'F','0','0','mes:packaging-qc:work','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms='mes:packaging-qc:work');

INSERT INTO sys_role(role_name,role_key,role_sort,data_scope,status,del_flag,create_by,create_time)
SELECT '包装质检员','packaging_qc_operator',104,'5','0','0','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_role WHERE role_key='packaging_qc_operator' AND del_flag='0');

INSERT INTO sys_role_menu(role_id,menu_id)
SELECT r.role_id,m.menu_id FROM sys_role r JOIN sys_menu m ON m.perms='mes:packaging-qc:work'
WHERE r.role_key='packaging_qc_operator' AND r.del_flag='0'
AND NOT EXISTS (SELECT 1 FROM sys_role_menu rm WHERE rm.role_id=r.role_id AND rm.menu_id=m.menu_id);
