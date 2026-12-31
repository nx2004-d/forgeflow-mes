-- Config only. Never infer a person from their name or change an existing grant.
-- Keep production separate from inspection, assignment from execution and
-- reconciliation from receipt. Resolve generated IDs in this installation.
START TRANSACTION;
CREATE TEMPORARY TABLE tmp_flow_role (
 role_key VARCHAR(100) COLLATE utf8mb4_0900_ai_ci PRIMARY KEY,
 permissions JSON NOT NULL, new_name VARCHAR(30)
) DEFAULT CHARSET=utf8mb4;
INSERT INTO tmp_flow_role VALUES
 ('staff_v1_stamp_iron',JSON_ARRAY('mes:stamping:produce:iron'),NULL),
 ('staff_v1_stamp_other',JSON_ARRAY('mes:stamping:produce:other'),NULL),
 ('staff_v1_receive',JSON_ARRAY('badge:flow:receive'),NULL),
 ('staff_v1_color_assign',JSON_ARRAY('mes:coloring:assign'),NULL),
 ('route_inspector',JSON_ARRAY('badge:flow:receive','mes:route:inspect'),NULL),
 ('plating_manager',JSON_ARRAY('mes:plating:work','mes:plating:manage'),NULL),
 ('staff_v1_coating_review',JSON_ARRAY('mes:coating:review'),'电镀复核'),
 ('staff_v1_coating_reconcile',JSON_ARRAY('mes:coating:reconcile'),'电镀补报审批'),
 ('staff_v1_service_judge',JSON_ARRAY('mes:service:judge'),'售后判责');

-- Only the three single-permission roles may be created. Skip key collisions
-- (including deleted roles) and ambiguous or missing menu entries.
UPDATE tmp_flow_role t SET new_name=NULL
 WHERE EXISTS (SELECT 1 FROM sys_role r WHERE r.role_key=t.role_key)
 OR (SELECT COUNT(*) FROM sys_menu m WHERE m.status='0' AND m.menu_type='F'
     AND JSON_CONTAINS(t.permissions,JSON_QUOTE(m.perms)))<>1;
INSERT INTO sys_role(role_name,role_key,role_sort,data_scope,status,del_flag,create_by,create_time)
 SELECT new_name,role_key,130,'5','0','0','flow-position-migration',NOW()
 FROM tmp_flow_role WHERE new_name IS NOT NULL;
INSERT INTO sys_role_menu(role_id,menu_id)
 SELECT r.role_id,m.menu_id FROM tmp_flow_role t JOIN sys_role r ON r.role_key=t.role_key
 JOIN sys_menu m ON JSON_CONTAINS(t.permissions,JSON_QUOTE(m.perms))
 WHERE t.new_name IS NOT NULL AND r.create_by='flow-position-migration'
 AND m.status='0' AND m.menu_type='F';

-- Ensure every key resolves unambiguously to precisely the intended grants.
CREATE TEMPORARY TABLE tmp_flow_valid_role AS
 SELECT t.role_key,r.role_id FROM tmp_flow_role t JOIN sys_role r
 ON BINARY r.role_key=BINARY t.role_key
 WHERE r.role_id<>1 AND r.data_scope='5' AND r.status='0' AND r.del_flag='0'
 AND (SELECT COUNT(*) FROM sys_role r2 WHERE r2.role_key=t.role_key)=1
 AND (SELECT COUNT(*) FROM sys_role_menu sm WHERE sm.role_id=r.role_id)=JSON_LENGTH(t.permissions)
 AND (SELECT COUNT(DISTINCT BINARY m.perms) FROM sys_role_menu sm JOIN sys_menu m USING(menu_id)
      WHERE sm.role_id=r.role_id AND m.status='0' AND m.menu_type='F'
      AND JSON_CONTAINS(t.permissions,JSON_QUOTE(m.perms)))=JSON_LENGTH(t.permissions);

CREATE TEMPORARY TABLE tmp_flow_position (
 department_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 name VARCHAR(50) NOT NULL, role_keys JSON NOT NULL, workshop_codes JSON NOT NULL
) DEFAULT CHARSET=utf8mb4;
INSERT INTO tmp_flow_position VALUES
 ('STAMPING','铁铜制胚员',JSON_ARRAY('staff_v1_stamp_iron','staff_v1_stamp_other','staff_v1_receive'),JSON_ARRAY('FORGEFLOW-N005')),
 ('COLORING','上色派工员',JSON_ARRAY('staff_v1_color_assign'),JSON_ARRAY('FORGEFLOW-N011')),
 ('PRINTING','印刷回厂品检员',JSON_ARRAY('route_inspector'),JSON_ARRAY('FORGEFLOW-N017')),
 ('PLATING','电镀前补报审批员',JSON_ARRAY('staff_v1_coating_reconcile'),JSON_ARRAY('FORGEFLOW-N008')),
 ('PLATING','电镀后补报审批员',JSON_ARRAY('staff_v1_coating_reconcile'),JSON_ARRAY('FORGEFLOW-N009')),
 ('PLATING','电镀作业及复核员',JSON_ARRAY('plating_manager','route_inspector','staff_v1_coating_review'),JSON_ARRAY('FORGEFLOW-N008','FORGEFLOW-N009')),
 ('COLORING','上色异常收货员',JSON_ARRAY('staff_v1_receive'),JSON_ARRAY('FORGEFLOW-N011')),
 ('SALES','售后判责员',JSON_ARRAY('staff_v1_service_judge'),JSON_ARRAY());

-- Preserve previously configured positions. Missing, ambiguous or expanded
-- dependencies leave a disabled position for the maintainer to review.
INSERT INTO mes_staff_template(department_code,name,enabled,role_ids,workshop_ids)
 SELECT t.department_code,t.name,
 d.enabled=1 AND JSON_LENGTH(t.role_keys)=JSON_LENGTH(t.role_ids)
 AND JSON_LENGTH(t.workshop_codes)=JSON_LENGTH(t.workshop_ids)
 AND JSON_LENGTH(t.workshop_codes)=(SELECT COUNT(DISTINCT BINARY w.workshop_code)
   FROM md_workshop w WHERE w.enable_flag='Y' AND JSON_CONTAINS(t.workshop_codes,JSON_QUOTE(w.workshop_code))),
 t.role_ids,t.workshop_ids
 FROM (
   SELECT p.*,
   COALESCE((SELECT JSON_ARRAYAGG(r.role_id) FROM tmp_flow_valid_role r
     WHERE JSON_CONTAINS(p.role_keys,JSON_QUOTE(r.role_key))),JSON_ARRAY()) AS role_ids,
   COALESCE((SELECT JSON_ARRAYAGG(w.workshop_id) FROM md_workshop w
     WHERE w.enable_flag='Y' AND JSON_CONTAINS(p.workshop_codes,JSON_QUOTE(w.workshop_code))),JSON_ARRAY()) AS workshop_ids
   FROM tmp_flow_position p
 ) t JOIN mes_staff_department d ON d.code=t.department_code
 LEFT JOIN mes_staff_template old ON old.department_code=t.department_code AND old.name=t.name
 WHERE old.id IS NULL;
DROP TEMPORARY TABLE tmp_flow_position,tmp_flow_valid_role,tmp_flow_role;
COMMIT;
