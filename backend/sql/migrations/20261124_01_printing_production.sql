SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS mes_print_person (
    person_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    person_name VARCHAR(64) NOT NULL,
    aliases VARCHAR(512) NOT NULL DEFAULT '',
    active TINYINT(1) NOT NULL DEFAULT 1,
    UNIQUE KEY uk_print_person_name (person_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_print_import (
    import_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    file_hash CHAR(64) NOT NULL,
    filename VARCHAR(255) NOT NULL,
    created_by BIGINT NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_print_import_hash (file_hash)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_print_import_row (
    row_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    import_id BIGINT NOT NULL,
    source_json MEDIUMTEXT NOT NULL,
    classification VARCHAR(16) NOT NULL,
    reason VARCHAR(512) NULL,
    assignment_id BIGINT NULL,
    resolved_by BIGINT NULL,
    resolved_at DATETIME NULL,
    KEY idx_print_import_row (import_id,row_id),
    KEY idx_print_import_classification (classification),
    CONSTRAINT fk_print_import_row FOREIGN KEY (import_id) REFERENCES mes_print_import(import_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_print_assignment (
    assignment_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    record_key CHAR(64) NOT NULL,
    workorder_id BIGINT NOT NULL,
    related_workorder_id BIGINT NULL,
    design_no VARCHAR(128) NOT NULL,
    person_id BIGINT NOT NULL,
    source_date DATE NOT NULL,
    batch VARCHAR(80) NOT NULL DEFAULT '',
    product_version VARCHAR(64) NOT NULL DEFAULT '',
    part VARCHAR(96) NOT NULL DEFAULT '',
    print_position VARCHAR(128) NOT NULL DEFAULT '',
    notes VARCHAR(2000) NOT NULL DEFAULT '',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_print_assignment_key (record_key),
    KEY idx_print_assignment_order (workorder_id),
    KEY idx_print_dispatch_person_date (person_id,source_date),
    KEY idx_print_dispatch_date (source_date,assignment_id),
    CONSTRAINT fk_print_assignment_order FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id),
    CONSTRAINT fk_print_assignment_related FOREIGN KEY (related_workorder_id) REFERENCES pro_workorder(workorder_id),
    CONSTRAINT fk_print_assignment_person FOREIGN KEY (person_id) REFERENCES mes_print_person(person_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_print_task (
    task_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    assignment_id BIGINT NOT NULL,
    color_raw VARCHAR(128) NOT NULL,
    color_display VARCHAR(128) NOT NULL,
    color_key VARCHAR(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    production_type VARCHAR(16) NOT NULL,
    task_status VARCHAR(16) NOT NULL,
    row_version BIGINT NOT NULL DEFAULT 0,
    target_qty BIGINT NULL,
    completed_qty BIGINT NOT NULL DEFAULT 0,
    started_at DATETIME NULL,
    completed_at DATETIME NULL,
    due_date DATE NULL,
    UNIQUE KEY uk_print_task (assignment_id,color_key,production_type),
    KEY idx_print_task_queue (task_status,production_type,assignment_id),
    CONSTRAINT fk_print_task_assignment FOREIGN KEY (assignment_id) REFERENCES mes_print_assignment(assignment_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_print_order_state (
    workorder_id BIGINT NOT NULL PRIMARY KEY,
    print_status VARCHAR(16) NOT NULL,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT fk_print_state_order FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_print_operation (
    operator_id BIGINT NOT NULL,
    operation_id CHAR(36) NOT NULL,
    payload_hash CHAR(64) NOT NULL,
    receipt_count INT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (operator_id,operation_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_print_event (
    event_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    task_id BIGINT NOT NULL,
    workorder_id BIGINT NOT NULL,
    design_no VARCHAR(128) NOT NULL,
    operator_id BIGINT NOT NULL,
    operator_name VARCHAR(64) NOT NULL,
    person_id BIGINT NOT NULL,
    person_name VARCHAR(64) NOT NULL,
    color_raw VARCHAR(128) NOT NULL,
    production_type VARCHAR(16) NOT NULL,
    product_version VARCHAR(64) NOT NULL,
    batch VARCHAR(80) NOT NULL,
    event_type VARCHAR(24) NOT NULL,
    old_status VARCHAR(16) NULL,
    new_status VARCHAR(16) NOT NULL,
    quantity_delta BIGINT NOT NULL DEFAULT 0,
    started_at DATETIME NULL,
    completed_at DATETIME NULL,
    remark VARCHAR(1000) NULL,
    occurred_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_print_event_task (task_id,event_id),
    KEY idx_print_event_operator (occurred_at,operator_id),
    CONSTRAINT fk_print_event_task FOREIGN KEY (task_id) REFERENCES mes_print_task(task_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

SET NAMES utf8mb4;

INSERT INTO sys_menu(menu_name,parent_id,order_num,menu_type,visible,status,perms,create_by,create_time)
SELECT '印刷人员报工',0,97,'F','0','0','mes:printing:work','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms='mes:printing:work');

INSERT INTO sys_menu(menu_name,parent_id,order_num,menu_type,visible,status,perms,create_by,create_time)
SELECT '印刷生产管理',0,98,'F','0','0','mes:printing:manage','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms='mes:printing:manage');

INSERT INTO sys_role(role_name,role_key,role_sort,data_scope,status,del_flag,create_by,create_time)
SELECT '印刷人员','printing_operator',97,'5','0','0','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_role WHERE role_key='printing_operator' AND del_flag='0');

INSERT INTO sys_role_menu(role_id,menu_id)
SELECT r.role_id,m.menu_id FROM sys_role r JOIN sys_menu m ON m.perms='mes:printing:work'
WHERE r.role_key='printing_operator' AND r.del_flag='0'
AND NOT EXISTS (SELECT 1 FROM sys_role_menu rm WHERE rm.role_id=r.role_id AND rm.menu_id=m.menu_id);

