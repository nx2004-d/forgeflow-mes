SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS mes_mould_intake (
    intake_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    order_key VARCHAR(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    order_no VARCHAR(128) NOT NULL,
    source VARCHAR(12) NOT NULL,
    workorder_id BIGINT NULL,
    created_by BIGINT NOT NULL,
    operator VARCHAR(64) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_mould_intake_order_key(order_key),
    UNIQUE KEY uk_mould_intake_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

INSERT INTO sys_menu(menu_name,parent_id,order_num,menu_type,visible,status,perms,create_by,create_time)
SELECT '刻模登记提交',0,95,'F','0','0','mes:mould:intake','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms='mes:mould:intake');

INSERT INTO sys_menu(menu_name,parent_id,order_num,menu_type,visible,status,perms,create_by,create_time)
SELECT '刻模登记查看',0,96,'F','0','0','mes:mould:intake:review','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms='mes:mould:intake:review');

INSERT INTO sys_role(role_name,role_key,role_sort,data_scope,status,del_flag,create_by,create_time)
SELECT '刻模登记员','mould_intake',95,'5','0','0','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_role WHERE role_key='mould_intake' AND del_flag='0');

INSERT INTO sys_role_menu(role_id,menu_id)
SELECT r.role_id,m.menu_id FROM sys_role r JOIN sys_menu m ON m.perms='mes:mould:intake'
WHERE r.role_key='mould_intake' AND r.del_flag='0'
AND NOT EXISTS (SELECT 1 FROM sys_role_menu rm WHERE rm.role_id=r.role_id AND rm.menu_id=m.menu_id);
