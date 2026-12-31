SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS mes_plating_dispatch (
 dispatch_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 dispatch_no VARCHAR(32) NOT NULL,
 stage_key VARCHAR(12) NOT NULL,
 parent_dispatch_id BIGINT NULL,
 source_resolution_id BIGINT NULL,
 supplier_name VARCHAR(120) NOT NULL,
 sent_at DATETIME NOT NULL,
 expected_return_at DATETIME NULL,
 status VARCHAR(24) NOT NULL,
 created_by BIGINT NOT NULL,
 operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE KEY uk_plating_dispatch_no (dispatch_no),
 UNIQUE KEY uk_plating_dispatch_operation (operation_id),
 KEY idx_plating_dispatch_stage_status (stage_key,status,dispatch_id),
 KEY idx_plating_dispatch_parent (parent_dispatch_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_plating_dispatch_line (
 dispatch_line_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 dispatch_id BIGINT NOT NULL,
 workorder_id BIGINT NOT NULL,
 stage_id BIGINT NOT NULL,
 stage_attempt_no INT NOT NULL,
 stage_version BIGINT NOT NULL,
 sent_quantity BIGINT NOT NULL,
 source_batch VARCHAR(120) NOT NULL DEFAULT '',
 is_remake TINYINT(1) NOT NULL DEFAULT 0,
 remake_parent_line_id BIGINT NULL,
 remake_resolution_id BIGINT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 KEY idx_plating_dispatch_line_dispatch (dispatch_id,dispatch_line_id),
 KEY idx_plating_dispatch_line_order (workorder_id,stage_id),
 KEY idx_plating_remake_parent (remake_parent_line_id),
 CONSTRAINT fk_plating_line_dispatch FOREIGN KEY (dispatch_id) REFERENCES mes_plating_dispatch(dispatch_id),
 CONSTRAINT fk_plating_line_order FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id),
 CONSTRAINT fk_plating_line_stage FOREIGN KEY (stage_id) REFERENCES badge_order_stage(stage_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_plating_return (
 return_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 dispatch_id BIGINT NOT NULL,
 received_at DATETIME NOT NULL,
 created_by BIGINT NOT NULL,
 operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE KEY uk_plating_return_operation (operation_id),
 KEY idx_plating_return_dispatch (dispatch_id,return_id),
 CONSTRAINT fk_plating_return_dispatch FOREIGN KEY (dispatch_id) REFERENCES mes_plating_dispatch(dispatch_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_plating_return_line (
 return_line_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 return_id BIGINT NOT NULL,
 dispatch_line_id BIGINT NOT NULL,
 source_return_line_id BIGINT NULL,
 is_replate TINYINT(1) NOT NULL DEFAULT 0,
 quantity BIGINT NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 KEY idx_plating_return_line_batch (return_id,return_line_id),
 KEY idx_plating_return_line_dispatch (dispatch_line_id,is_replate),
 KEY idx_plating_return_line_replate (source_return_line_id,is_replate),
 CONSTRAINT fk_plating_return_line_return FOREIGN KEY (return_id) REFERENCES mes_plating_return(return_id),
 CONSTRAINT fk_plating_return_line_dispatch_line FOREIGN KEY (dispatch_line_id) REFERENCES mes_plating_dispatch_line(dispatch_line_id),
 CONSTRAINT fk_plating_return_line_source FOREIGN KEY (source_return_line_id) REFERENCES mes_plating_return_line(return_line_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_plating_inspection (
 inspection_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 return_line_id BIGINT NOT NULL,
 quantity BIGINT NOT NULL,
 qualified_quantity BIGINT NOT NULL,
 replate_quantity BIGINT NOT NULL,
 defect_quantity BIGINT NOT NULL,
 remark VARCHAR(500) NOT NULL DEFAULT '',
 inspected_at DATETIME NOT NULL,
 created_by BIGINT NOT NULL,
 operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 KEY idx_plating_inspection_line (return_line_id,inspection_id),
 KEY idx_plating_inspection_operation (operation_id),
 CONSTRAINT fk_plating_inspection_return_line FOREIGN KEY (return_line_id) REFERENCES mes_plating_return_line(return_line_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_plating_handoff (
 handoff_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 dispatch_id BIGINT NOT NULL,
 return_id BIGINT NOT NULL,
 handoff_at DATETIME NOT NULL,
 next_stage_id BIGINT NOT NULL,
 next_stage_name VARCHAR(255) NOT NULL,
 status VARCHAR(24) NOT NULL,
 created_by BIGINT NOT NULL,
 operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 confirmed_at DATETIME NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE KEY uk_plating_handoff_operation (operation_id),
 KEY idx_plating_handoff_status (status,handoff_id),
 KEY idx_plating_handoff_dispatch (dispatch_id,handoff_id),
 CONSTRAINT fk_plating_handoff_dispatch FOREIGN KEY (dispatch_id) REFERENCES mes_plating_dispatch(dispatch_id),
 CONSTRAINT fk_plating_handoff_return FOREIGN KEY (return_id) REFERENCES mes_plating_return(return_id),
 CONSTRAINT fk_plating_handoff_next_stage FOREIGN KEY (next_stage_id) REFERENCES badge_order_stage(stage_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_plating_handoff_line (
 handoff_line_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 handoff_id BIGINT NOT NULL,
 inspection_id BIGINT NOT NULL,
 quantity BIGINT NOT NULL,
 received_quantity BIGINT NOT NULL DEFAULT 0,
 receiver_remark VARCHAR(500) NOT NULL DEFAULT '',
 received_by BIGINT NULL,
 received_at DATETIME NULL,
 KEY idx_plating_handoff_line_batch (handoff_id,handoff_line_id),
 KEY idx_plating_handoff_line_inspection (inspection_id,handoff_id),
 CONSTRAINT fk_plating_handoff_line_handoff FOREIGN KEY (handoff_id) REFERENCES mes_plating_handoff(handoff_id),
 CONSTRAINT fk_plating_handoff_line_inspection FOREIGN KEY (inspection_id) REFERENCES mes_plating_inspection(inspection_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_plating_shortage_resolution (
 resolution_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 dispatch_line_id BIGINT NOT NULL,
 resolution_type VARCHAR(16) NOT NULL,
 settled_quantity BIGINT NOT NULL DEFAULT 0,
 confirmed_no_more_supply TINYINT(1) NOT NULL,
 reason VARCHAR(500) NOT NULL,
 created_by BIGINT NOT NULL,
 operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 status VARCHAR(16) NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE KEY uk_plating_shortage_operation (operation_id),
 KEY idx_plating_shortage_line (dispatch_line_id,resolution_id),
 CONSTRAINT fk_plating_shortage_line FOREIGN KEY (dispatch_line_id) REFERENCES mes_plating_dispatch_line(dispatch_line_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_plating_correction (
 correction_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 record_type VARCHAR(24) NOT NULL,
 record_id BIGINT NOT NULL,
 field_name VARCHAR(64) NOT NULL,
 old_value VARCHAR(1000) NOT NULL,
 new_value VARCHAR(1000) NOT NULL,
 reason VARCHAR(500) NOT NULL,
 status VARCHAR(24) NOT NULL,
 handoff_id BIGINT NULL,
 created_by BIGINT NOT NULL,
 operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 confirmed_by BIGINT NULL,
 confirmed_at DATETIME NULL,
 confirmation_reason VARCHAR(500) NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE KEY uk_plating_correction_operation (operation_id),
 KEY idx_plating_correction_pending (status,correction_id),
 CONSTRAINT fk_plating_correction_handoff FOREIGN KEY (handoff_id) REFERENCES mes_plating_handoff(handoff_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_plating_exception_decision (
 decision_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 inspection_id BIGINT NOT NULL,
 note VARCHAR(500) NOT NULL,
 created_by BIGINT NOT NULL,
 operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE KEY uk_plating_exception_decision_operation (operation_id),
 KEY idx_plating_exception_decision_inspection (inspection_id,decision_id),
 CONSTRAINT fk_plating_exception_decision_inspection FOREIGN KEY (inspection_id) REFERENCES mes_plating_inspection(inspection_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_plating_return_photo (
 photo_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 return_id BIGINT NOT NULL,
 operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 original_name VARCHAR(255) NOT NULL,
 storage_key VARCHAR(128) NOT NULL,
 mime_type VARCHAR(32) NOT NULL,
 size_bytes BIGINT NOT NULL,
 created_by BIGINT NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE KEY uk_plating_return_photo_operation (operation_id),
 KEY idx_plating_return_photo_batch (return_id,photo_id),
 CONSTRAINT fk_plating_return_photo_return FOREIGN KEY (return_id) REFERENCES mes_plating_return(return_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_plating_event (
 event_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 dispatch_id BIGINT NOT NULL,
 entity_type VARCHAR(24) NOT NULL,
 entity_id VARCHAR(40) NOT NULL,
 event_type VARCHAR(40) NOT NULL,
 details_json MEDIUMTEXT NOT NULL,
 actor_id BIGINT NOT NULL,
 actor_name VARCHAR(64) NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 KEY idx_plating_event_dispatch (dispatch_id,event_id),
 KEY idx_plating_event_entity (entity_type,entity_id,event_id),
 CONSTRAINT fk_plating_event_dispatch FOREIGN KEY (dispatch_id) REFERENCES mes_plating_dispatch(dispatch_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_plating_operation (
 operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
 actor_id BIGINT NOT NULL,
 payload_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 result_json MEDIUMTEXT NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

INSERT INTO sys_menu(menu_name,parent_id,order_num,menu_type,visible,status,perms,create_by,create_time)
SELECT '电镀报工',0,99,'F','0','0','mes:plating:work','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms='mes:plating:work');
INSERT INTO sys_menu(menu_name,parent_id,order_num,menu_type,visible,status,perms,create_by,create_time)
SELECT '电镀异常与更正管理',0,100,'F','0','0','mes:plating:manage','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms='mes:plating:manage');
INSERT INTO sys_role(role_name,role_key,role_sort,data_scope,status,del_flag,create_by,create_time)
SELECT '电镀人员','plating_operator',99,'5','0','0','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_role WHERE role_key='plating_operator' AND del_flag='0');
INSERT INTO sys_role_menu(role_id,menu_id)
SELECT r.role_id,m.menu_id FROM sys_role r JOIN sys_menu m ON m.perms='mes:plating:work'
WHERE r.role_key='plating_operator' AND r.del_flag='0'
AND NOT EXISTS (SELECT 1 FROM sys_role_menu rm WHERE rm.role_id=r.role_id AND rm.menu_id=m.menu_id);
INSERT INTO sys_role(role_name,role_key,role_sort,data_scope,status,del_flag,create_by,create_time)
SELECT '电镀主管','plating_manager',100,'5','0','0','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_role WHERE role_key='plating_manager' AND del_flag='0');
INSERT INTO sys_role_menu(role_id,menu_id)
SELECT r.role_id,m.menu_id FROM sys_role r JOIN sys_menu m ON m.perms IN ('mes:plating:work','mes:plating:manage')
WHERE r.role_key='plating_manager' AND r.del_flag='0'
AND NOT EXISTS (SELECT 1 FROM sys_role_menu rm WHERE rm.role_id=r.role_id AND rm.menu_id=m.menu_id);
