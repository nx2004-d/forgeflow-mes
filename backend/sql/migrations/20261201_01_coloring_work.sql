SET NAMES utf8mb4;

-- Coloring work: one receipt batch per upstream handoff; detail actions are immutable events.
CREATE TABLE IF NOT EXISTS mes_coloring_batch (
 batch_id BIGINT NOT NULL AUTO_INCREMENT,
 workorder_id BIGINT NOT NULL,
 stage_id BIGINT NOT NULL,
 source_type VARCHAR(32) NOT NULL,
 source_record_id VARCHAR(96) NOT NULL,
 order_no VARCHAR(64) NOT NULL,
 design_no VARCHAR(128) NULL,
 style_name VARCHAR(255) NULL,
 batch_no VARCHAR(96) NOT NULL,
 production_type VARCHAR(16) NOT NULL,
 source_name VARCHAR(128) NOT NULL,
 source_order_no VARCHAR(96) NULL,
 handoff_qty INT NOT NULL,
 handoff_date DATE NOT NULL,
 due_date DATE NULL,
 destination_name VARCHAR(128) NULL,
 process_note TEXT NULL,
 color_name VARCHAR(128) NULL,
 color_code VARCHAR(128) NULL,
 color_position VARCHAR(255) NULL,
 reference_json MEDIUMTEXT NULL,
 remark VARCHAR(1000) NULL,
 status VARCHAR(24) NOT NULL DEFAULT 'WAIT_RECEIVE',
 version BIGINT NOT NULL DEFAULT 0,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
 PRIMARY KEY (batch_id),
 UNIQUE KEY uk_coloring_source (source_type,source_record_id),
 KEY idx_coloring_order_batch (workorder_id,batch_no),
 KEY idx_coloring_stage (stage_id),
 KEY idx_coloring_status_date (status,handoff_date),
 CONSTRAINT fk_coloring_workorder FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id),
 CONSTRAINT ck_coloring_handoff_qty CHECK (handoff_qty > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_coloring_action (
 action_id BIGINT NOT NULL AUTO_INCREMENT,
 batch_id BIGINT NOT NULL,
 operation_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 action_type VARCHAR(24) NOT NULL,
 related_action_id BIGINT NULL,
 quantity INT NOT NULL DEFAULT 0,
 received_qty INT NULL,
 available_qty INT NULL,
 passed_qty INT NULL,
 rejected_qty INT NULL,
 rework_qty INT NULL,
 exception_qty INT NULL,
 reason VARCHAR(1000) NULL,
 actor_user_id BIGINT NOT NULL,
 actor_name VARCHAR(128) NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 PRIMARY KEY (action_id),
 UNIQUE KEY uk_coloring_operation (operation_id),
 KEY idx_coloring_action_batch_type (batch_id,action_type,action_id),
 KEY idx_coloring_action_relation (related_action_id),
 CONSTRAINT fk_coloring_action_batch FOREIGN KEY (batch_id) REFERENCES mes_coloring_batch(batch_id),
 CONSTRAINT fk_coloring_action_related FOREIGN KEY (related_action_id) REFERENCES mes_coloring_action(action_id),
 CONSTRAINT ck_coloring_action_qty CHECK (quantity >= 0 AND (received_qty IS NULL OR received_qty >= 0)
   AND (available_qty IS NULL OR available_qty >= 0) AND (passed_qty IS NULL OR passed_qty >= 0)
   AND (rejected_qty IS NULL OR rejected_qty >= 0) AND (rework_qty IS NULL OR rework_qty >= 0))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_coloring_photo (
 photo_id BIGINT NOT NULL AUTO_INCREMENT,
 report_action_id BIGINT NULL,
 inspection_action_id BIGINT NULL,
 original_name VARCHAR(255) NOT NULL,
 storage_key VARCHAR(255) NOT NULL,
 mime_type VARCHAR(64) NOT NULL,
 sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 size_bytes BIGINT NOT NULL,
 created_by BIGINT NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 removed_at DATETIME NULL,
 removed_by BIGINT NULL,
 PRIMARY KEY (photo_id),
 UNIQUE KEY uk_coloring_photo_storage (storage_key),
 KEY idx_coloring_photo_report (report_action_id,removed_at),
 KEY idx_coloring_photo_inspection (inspection_action_id,removed_at),
 CONSTRAINT fk_coloring_photo_report FOREIGN KEY (report_action_id) REFERENCES mes_coloring_action(action_id),
 CONSTRAINT fk_coloring_photo_inspection FOREIGN KEY (inspection_action_id) REFERENCES mes_coloring_action(action_id),
 CONSTRAINT ck_coloring_photo_owner CHECK ((report_action_id IS NOT NULL) <> (inspection_action_id IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

INSERT INTO sys_menu(menu_name,parent_id,order_num,menu_type,visible,status,perms,create_by,create_time,remark)
SELECT '上色作业',0,99,'F','0','0','mes:coloring:work','migration',NOW(),'单页上色作业权限'
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms='mes:coloring:work');
INSERT INTO sys_role(role_name,role_key,role_sort,data_scope,status,del_flag,create_by,create_time)
SELECT '上色作业员','coloring_operator',99,'5','0','0','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_role WHERE role_key='coloring_operator' AND del_flag='0');
INSERT INTO sys_role_menu(role_id,menu_id)
SELECT r.role_id,m.menu_id FROM sys_role r JOIN sys_menu m ON m.perms='mes:coloring:work'
WHERE r.role_key='coloring_operator' AND r.del_flag='0'
AND NOT EXISTS (SELECT 1 FROM sys_role_menu rm WHERE rm.role_id=r.role_id AND rm.menu_id=m.menu_id);

