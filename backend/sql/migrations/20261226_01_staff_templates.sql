-- Organization templates never alter existing roles, assignments or production nodes.
CREATE TABLE IF NOT EXISTS mes_staff_department (
 code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
 name VARCHAR(50) NOT NULL, enabled TINYINT(1) NOT NULL DEFAULT 1,
 sort_no INT NOT NULL DEFAULT 0, workshop_codes JSON NOT NULL, version BIGINT NOT NULL DEFAULT 1
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_staff_template (
 id BIGINT AUTO_INCREMENT PRIMARY KEY,
 department_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 name VARCHAR(50) NOT NULL, enabled TINYINT(1) NOT NULL DEFAULT 1,
 role_ids JSON NOT NULL, workshop_ids JSON NOT NULL, version BIGINT NOT NULL DEFAULT 1,
 UNIQUE KEY uk_staff_template_name(department_code,name),
 FOREIGN KEY(department_code) REFERENCES mes_staff_department(code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_staff_employee (
 user_id BIGINT PRIMARY KEY,
 department_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL,
 template_id BIGINT NULL, mode VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 version BIGINT NOT NULL DEFAULT 1, updated_by VARCHAR(64) NOT NULL,
 updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 KEY idx_staff_department(department_code,template_id,user_id),
 FOREIGN KEY(department_code) REFERENCES mes_staff_department(code),
 FOREIGN KEY(template_id) REFERENCES mes_staff_template(id),
 CHECK (mode IN ('DEFAULT','CUSTOM','LEGACY'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

INSERT IGNORE INTO mes_staff_department(code,name,sort_no,workshop_codes) VALUES
 ('ORDER','开单部',10,JSON_ARRAY()),
 ('SALES','业务部',20,JSON_ARRAY()),
 ('ARTWORK','图稿部',30,JSON_ARRAY('FORGEFLOW-N001')),
 ('MOULD','刻模部',40,JSON_ARRAY('FORGEFLOW-N002')),
 ('STAMPING','冲压部',50,JSON_ARRAY('FORGEFLOW-N005')),
 ('PLATING','电镀部',60,JSON_ARRAY('FORGEFLOW-N008','FORGEFLOW-N009')),
 ('COLORING','上色部',70,JSON_ARRAY('FORGEFLOW-N011','FORGEFLOW-N013','FORGEFLOW-N014')),
 ('PRINTING','印刷部',80,JSON_ARRAY('FORGEFLOW-N015','FORGEFLOW-N016','FORGEFLOW-N017')),
 ('QUALITY','品质部',90,JSON_ARRAY('FORGEFLOW-N025','FORGEFLOW-N026')),
 ('PACKAGING','包装部',100,JSON_ARRAY('FORGEFLOW-N020')),
 ('SHIPPING','出货部',110,JSON_ARRAY('FORGEFLOW-N021')),
 ('PRODUCTION','生产管理部',120,JSON_ARRAY());

-- Only grant permissions to previously absent roles. A retry or collision with
-- an existing role key never changes the grants on that role.
CREATE TEMPORARY TABLE tmp_staff_roles (
 role_key VARCHAR(100) COLLATE utf8mb4_0900_ai_ci PRIMARY KEY, role_name VARCHAR(30) NOT NULL,
 permissions JSON NOT NULL
) DEFAULT CHARSET=utf8mb4;
INSERT INTO tmp_staff_roles VALUES
 ('staff_v1_order','开单操作',JSON_ARRAY('mes:pro:workorder:list','mes:pro:workorder:query','mes:pro:workorder:add','mes:pro:workorder:edit','mes:order:edit:production','mes:order:artwork:read','mes:order:artwork:upload','mes:order:print')),
 ('staff_v1_sales','客户确认与售后反馈',JSON_ARRAY('mes:sales:work','mes:order:artwork:read')),
 ('staff_v1_artwork','图稿登记与核对',JSON_ARRAY('mes:pro:workorder:list','mes:pro:workorder:query','mes:order:artwork:read','mes:order:artwork:upload','badge:flow:receive','badge:flow:complete')),
 ('staff_v1_receive','本工序交接签收',JSON_ARRAY('badge:flow:receive')),
 ('staff_v1_stamp_iron','铁件冲压生产',JSON_ARRAY('mes:stamping:produce:iron')),
 ('staff_v1_stamp_other','铜铝冲压生产',JSON_ARRAY('mes:stamping:produce:other')),
 ('staff_v1_color_assign','上色分工管理',JSON_ARRAY('mes:coloring:assign')),
 ('staff_v1_print_manage','印刷生产管理',JSON_ARRAY('mes:printing:manage')),
 ('staff_v1_board','生产看板与订单查询',JSON_ARRAY('badge:progress:board','mes:pro:workorder:list','mes:pro:workorder:query')),
 ('staff_v1_order_review','生产单变更审批',JSON_ARRAY('mes:order:approve')),
 ('staff_v1_finance_read','查看订单财务',JSON_ARRAY('mes:pro:workorder:query','mes:order:finance:read')),
 ('staff_v1_plating_qc','电镀质检与异常管理',JSON_ARRAY('mes:plating:manage')),
 ('staff_v1_rework_request','申请返工',JSON_ARRAY('badge:flow:rework:request'));
DELETE t FROM tmp_staff_roles t JOIN sys_role r ON r.role_key=t.role_key;
INSERT INTO sys_role(role_name,role_key,role_sort,data_scope,status,del_flag,create_by,create_time)
 SELECT role_name,role_key,130,'5','0','0','staff-template-migration',NOW() FROM tmp_staff_roles;
INSERT IGNORE INTO sys_role_menu(role_id,menu_id)
 SELECT r.role_id,m.menu_id FROM tmp_staff_roles t JOIN sys_role r ON r.role_key=t.role_key
 JOIN sys_menu m ON JSON_CONTAINS(t.permissions,JSON_QUOTE(m.perms)) AND m.status='0'
 WHERE r.status='0' AND r.del_flag='0' AND r.create_by='staff-template-migration';
DROP TEMPORARY TABLE tmp_staff_roles;

CREATE TEMPORARY TABLE tmp_staff_templates (
 department_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 name VARCHAR(50) NOT NULL, role_keys JSON NOT NULL, workshop_codes JSON NOT NULL
) DEFAULT CHARSET=utf8mb4;
INSERT INTO tmp_staff_templates VALUES
 ('ORDER','开单员',JSON_ARRAY('staff_v1_order'),JSON_ARRAY()),
 ('SALES','业务员',JSON_ARRAY('staff_v1_sales'),JSON_ARRAY()),
 ('ARTWORK','图稿员',JSON_ARRAY('staff_v1_artwork'),JSON_ARRAY('FORGEFLOW-N001')),
 ('MOULD','刻模员',JSON_ARRAY('mould_intake','staff_v1_receive'),JSON_ARRAY('FORGEFLOW-N002')),
 ('STAMPING','铁件冲压员',JSON_ARRAY('staff_v1_stamp_iron','staff_v1_receive'),JSON_ARRAY('FORGEFLOW-N005')),
 ('STAMPING','铜铝冲压员',JSON_ARRAY('staff_v1_stamp_other','staff_v1_receive'),JSON_ARRAY('FORGEFLOW-N005')),
 ('STAMPING','铁件冲压品检员',JSON_ARRAY('stamping_operator','staff_v1_receive'),JSON_ARRAY('FORGEFLOW-N005')),
 ('STAMPING','其他冲压品检员',JSON_ARRAY('stamping_other_operator','staff_v1_receive'),JSON_ARRAY('FORGEFLOW-N005')),
 ('PLATING','电镀员',JSON_ARRAY('plating_operator','staff_v1_receive'),JSON_ARRAY('FORGEFLOW-N008','FORGEFLOW-N009')),
 ('PLATING','电镀主管',JSON_ARRAY('plating_manager','route_inspector','route_department_review'),JSON_ARRAY('FORGEFLOW-N008','FORGEFLOW-N009')),
 ('COLORING','上色员',JSON_ARRAY('coloring_operator','staff_v1_receive'),JSON_ARRAY('FORGEFLOW-N011','FORGEFLOW-N013','FORGEFLOW-N014')),
 ('COLORING','上色主管',JSON_ARRAY('coloring_operator','staff_v1_color_assign','staff_v1_receive','route_department_review'),JSON_ARRAY('FORGEFLOW-N011','FORGEFLOW-N013','FORGEFLOW-N014')),
 ('PRINTING','印刷员',JSON_ARRAY('printing_operator','staff_v1_receive'),JSON_ARRAY('FORGEFLOW-N015','FORGEFLOW-N016','FORGEFLOW-N017')),
 ('PRINTING','印刷负责人',JSON_ARRAY('printing_operator','staff_v1_print_manage','route_inspector'),JSON_ARRAY('FORGEFLOW-N015','FORGEFLOW-N016','FORGEFLOW-N017')),
 ('QUALITY','合金胚子品检员',JSON_ARRAY('stamping_alloy_operator','staff_v1_receive'),JSON_ARRAY('FORGEFLOW-N005','FORGEFLOW-N025')),
 ('QUALITY','上色样品品检员',JSON_ARRAY('route_inspector','staff_v1_rework_request'),JSON_ARRAY('FORGEFLOW-N026')),
 ('PACKAGING','包装品检员',JSON_ARRAY('packaging_qc_operator','staff_v1_receive'),JSON_ARRAY('FORGEFLOW-N020')),
 ('SHIPPING','出货员',JSON_ARRAY('shipping_operator','staff_v1_receive'),JSON_ARRAY('FORGEFLOW-N021')),
 ('PRODUCTION','生产主管',JSON_ARRAY('route_supervisor','staff_v1_board','staff_v1_order_review'),JSON_ARRAY()),
 ('PRODUCTION','生产统筹员',JSON_ARRAY('staff_v1_board'),JSON_ARRAY());

-- A seeded template with missing or duplicate role/node codes is disabled.
INSERT IGNORE INTO mes_staff_template(department_code,name,enabled,role_ids,workshop_ids)
 SELECT t.department_code,t.name,
 (JSON_LENGTH(t.role_keys)=(SELECT COUNT(*) FROM sys_role r WHERE r.del_flag='0' AND r.status='0'
   AND JSON_CONTAINS(t.role_keys,JSON_QUOTE(r.role_key))))
 AND (JSON_LENGTH(t.workshop_codes)=(SELECT COUNT(*) FROM md_workshop w WHERE w.enable_flag='Y'
   AND JSON_CONTAINS(t.workshop_codes,JSON_QUOTE(w.workshop_code)))),
 COALESCE((SELECT JSON_ARRAYAGG(r.role_id) FROM sys_role r WHERE r.del_flag='0' AND r.status='0'
   AND JSON_CONTAINS(t.role_keys,JSON_QUOTE(r.role_key))),JSON_ARRAY()),
 COALESCE((SELECT JSON_ARRAYAGG(w.workshop_id) FROM md_workshop w WHERE w.enable_flag='Y'
   AND JSON_CONTAINS(t.workshop_codes,JSON_QUOTE(w.workshop_code))),JSON_ARRAY())
 FROM tmp_staff_templates t;
DROP TEMPORARY TABLE tmp_staff_templates;

