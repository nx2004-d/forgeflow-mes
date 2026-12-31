-- Apply after 20261024_02. Additive and repeatable; no data or permission grants are changed.
CREATE TABLE IF NOT EXISTS badge_order_flow_operation (
  workorder_id BIGINT NOT NULL,
  operation_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  actor_user_id BIGINT NOT NULL,
  action_name VARCHAR(32) NOT NULL,
  scope_stage_id BIGINT NULL,
  request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  result_version BIGINT NOT NULL,
  result_flow_status VARCHAR(32) NOT NULL,
  result_current_stage_id BIGINT NULL,
  created_at DATETIME NOT NULL,
  PRIMARY KEY (workorder_id, operation_id),
  CONSTRAINT fk_flow_operation_order FOREIGN KEY (workorder_id) REFERENCES badge_order_flow(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Register action permissions for explicit role assignment; do not grant any roles automatically.
INSERT INTO sys_menu(menu_name,parent_id,order_num,menu_type,visible,status,perms,create_by,create_time)
SELECT '流转接单',COALESCE((SELECT MIN(parent_id) FROM sys_menu WHERE perms='mes:pro:workorder:list'),0),90,'F','0','0','badge:flow:receive','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms='badge:flow:receive');
INSERT INTO sys_menu(menu_name,parent_id,order_num,menu_type,visible,status,perms,create_by,create_time)
SELECT '流转完工',COALESCE((SELECT MIN(parent_id) FROM sys_menu WHERE perms='mes:pro:workorder:list'),0),90,'F','0','0','badge:flow:complete','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms='badge:flow:complete');
INSERT INTO sys_menu(menu_name,parent_id,order_num,menu_type,visible,status,perms,create_by,create_time)
SELECT '申请返工',COALESCE((SELECT MIN(parent_id) FROM sys_menu WHERE perms='mes:pro:workorder:list'),0),90,'F','0','0','badge:flow:rework:request','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms='badge:flow:rework:request');
INSERT INTO sys_menu(menu_name,parent_id,order_num,menu_type,visible,status,perms,create_by,create_time)
SELECT '审批返工',COALESCE((SELECT MIN(parent_id) FROM sys_menu WHERE perms='mes:pro:workorder:list'),0),90,'F','0','0','badge:flow:rework:approve','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms='badge:flow:rework:approve');
INSERT INTO sys_menu(menu_name,parent_id,order_num,menu_type,visible,status,perms,create_by,create_time)
SELECT '确认关单',COALESCE((SELECT MIN(parent_id) FROM sys_menu WHERE perms='mes:pro:workorder:list'),0),90,'F','0','0','badge:flow:close','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms='badge:flow:close');
INSERT INTO sys_menu(menu_name,parent_id,order_num,menu_type,visible,status,perms,create_by,create_time)
SELECT '取消流转订单',COALESCE((SELECT MIN(parent_id) FROM sys_menu WHERE perms='mes:pro:workorder:list'),0),90,'F','0','0','badge:flow:override','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms='badge:flow:override');
