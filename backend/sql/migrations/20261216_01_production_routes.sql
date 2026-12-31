-- Additive only. Do not re-plan historical or in-flight orders.
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS mes_route_template (
    id BIGINT NOT NULL AUTO_INCREMENT,
    name VARCHAR(80) NOT NULL,
    craft VARCHAR(16) NOT NULL,
    method VARCHAR(16) NOT NULL,
    needs_print TINYINT NOT NULL,
    enabled TINYINT NOT NULL DEFAULT 0,
    active_key TINYINT GENERATED ALWAYS AS (IF(enabled=1,1,NULL)) STORED,
    version BIGINT NOT NULL DEFAULT 0,
    extras JSON NOT NULL,
    updated_by BIGINT NULL,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_mes_route_active (craft,method,needs_print,active_key),
    CHECK (needs_print IN (0,1) AND enabled IN (0,1)),
    CHECK (craft IN ('烤漆','仿珐琅') AND method IN ('压模','合金模'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_route_preset (
    name VARCHAR(40) NOT NULL PRIMARY KEY,
    created_by BIGINT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_order_route (
    workorder_id BIGINT PRIMARY KEY,
    craft VARCHAR(16) NULL,
    material VARCHAR(16) NULL,
    needs_print TINYINT NULL,
    reuse_mould TINYINT NOT NULL DEFAULT 0,
    mould_serial VARCHAR(64) NULL,
    template_id BIGINT NULL,
    template_version BIGINT NULL,
    source VARCHAR(16) NOT NULL,
    return_stage_id BIGINT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_mes_route_order FOREIGN KEY(workorder_id) REFERENCES pro_workorder(workorder_id),
    CONSTRAINT fk_mes_route_template FOREIGN KEY(template_id) REFERENCES mes_route_template(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_route_request (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    workorder_id BIGINT NOT NULL,
    stage_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    original_status VARCHAR(32) NOT NULL,
    kind VARCHAR(12) NOT NULL,
    name VARCHAR(64) NULL,
    workshop_id BIGINT NULL,
    target_stage_id BIGINT NULL,
    reason VARCHAR(300) NOT NULL,
    applicant BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    pending_key BIGINT GENERATED ALWAYS AS (IF(status='PENDING',workorder_id,NULL)) STORED,
    reviewer BIGINT NULL,
    review_note VARCHAR(300) NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    reviewed_at DATETIME NULL,
    UNIQUE KEY uk_mes_pending_route (pending_key),
    KEY idx_mes_route_requests (workorder_id,status),
    CONSTRAINT fk_mes_request_order FOREIGN KEY(workorder_id) REFERENCES mes_order_route(workorder_id),
    CONSTRAINT fk_mes_request_stage FOREIGN KEY(stage_id) REFERENCES badge_order_stage(stage_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_route_receipt (
    stage_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    sent INT NULL,
    got INT NULL,
    passed INT NULL,
    samples INT NULL,
    remark VARCHAR(300) NOT NULL DEFAULT '',
    status VARCHAR(10) NOT NULL,
    operator_id BIGINT NOT NULL,
    recorded_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY(stage_id,attempt_no),
    CONSTRAINT fk_mes_route_receipt_stage FOREIGN KEY(stage_id) REFERENCES badge_order_stage(stage_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_route_operation (
    operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    workorder_id BIGINT NULL,
    actor BIGINT NOT NULL,
    action_name VARCHAR(20) NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    summary VARCHAR(700) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_mes_route_operation (workorder_id,created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE OR REPLACE SQL SECURITY INVOKER VIEW mes_route_source_v AS
SELECT workorder_id,
    CASE WHEN process_requirements NOT REGEXP '烤漆|仿珐琅' THEN NULL
         WHEN process_requirements LIKE '%烤漆%' AND process_requirements LIKE '%仿珐琅%' THEN '待核对'
         WHEN process_requirements REGEXP '(不做|无需|不用|不需要|不要|取消|非|没有|无须|免|无)[[:space:]]*(烤漆|仿珐琅)' THEN '待核对'
         WHEN process_requirements LIKE '%烤漆%' THEN '烤漆'
         WHEN process_requirements LIKE '%仿珐琅%' THEN '仿珐琅' END AS craft,
    CASE WHEN TRIM(material_description) IN ('铜','铁','铝','锌合金','压合金') THEN TRIM(material_description) END AS material,
    CASE WHEN quantity_specified=1 AND quantity BETWEEN 1 AND 2147483647 AND quantity=FLOOR(quantity)
         THEN CAST(quantity AS SIGNED) END AS quantity,
    CASE WHEN REGEXP_LIKE(CONCAT_WS(',',process_requirements,production_instructions,remark),'(无需|不需要|不做|不用|不要|取消|没有|无须|无|免)[[:space:]]*(UV印刷|UV|印刷|丝印|移印|数码印|喷印)','i')
         THEN IF(REGEXP_REPLACE(CONCAT_WS(',',process_requirements,production_instructions,remark),
              '(无需|不需要|不做|不用|不要|取消|没有|无须|无|免)[[:space:]]*(UV印刷|UV|印刷|丝印|移印|数码印|喷印)','',1,0,'i')
              REGEXP '印刷|丝印|移印|数码印|喷印|UV',NULL,0)
         ELSE REGEXP_LIKE(CONCAT_WS(',',process_requirements,production_instructions,remark),'印刷|丝印|移印|数码印|喷印|UV','i') END AS needs_print
FROM pro_workorder;

INSERT INTO mes_route_template(name,craft,method,needs_print,enabled,extras)
SELECT CONCAT(c.craft,' · ',m.method,IF(p.pr=1,' · 加印刷',' · 无印刷')),c.craft,m.method,p.pr,1,JSON_ARRAY()
FROM (SELECT '烤漆' AS craft UNION ALL SELECT '仿珐琅') c
CROSS JOIN (SELECT '压模' AS method UNION ALL SELECT '合金模') m
CROSS JOIN (SELECT 0 AS pr UNION ALL SELECT 1) p
WHERE NOT EXISTS (SELECT 1 FROM mes_route_template t WHERE t.craft=c.craft AND t.method=m.method AND t.needs_print=p.pr);

INSERT INTO mes_route_preset(name)
SELECT s.name FROM (SELECT '补色' AS name UNION ALL SELECT '激光刻字' UNION ALL SELECT '加波丽') s
WHERE NOT EXISTS (SELECT 1 FROM mes_route_preset p WHERE p.name=s.name);

INSERT INTO md_workshop(workshop_code,workshop_name,enable_flag,attr1,attr3,create_by,create_time)
SELECT n.code,n.name,'Y','ROUTE_ONLY',n.priority,'migration',NOW()
FROM (SELECT 'FORGEFLOW-N025' AS code,'合金胚子品检' AS name,51 AS priority
      UNION ALL SELECT 'FORGEFLOW-N026','上色样品品检',141) n
WHERE NOT EXISTS (SELECT 1 FROM md_workshop w WHERE w.workshop_code=n.code);

INSERT INTO sys_menu(menu_name,parent_id,order_num,menu_type,visible,status,perms,create_by,create_time)
SELECT n.name,0,n.priority,'F','0','0',n.perm,'migration',NOW()
FROM (SELECT '路线模板管理' AS name,110 AS priority,'mes:route:manage' AS perm
      UNION ALL SELECT '路线品检及临时工序',111,'mes:route:inspect') n
WHERE NOT EXISTS (SELECT 1 FROM sys_menu m WHERE m.perms=n.perm);

-- No assignment to existing users. Administrators explicitly assign both the role and the workshop.
INSERT INTO sys_role(role_name,role_key,role_sort,data_scope,status,del_flag,create_by,create_time)
SELECT r.name,r.role_key,110,'5','0','0','migration',NOW()
FROM (SELECT '路线品检员' AS name,'route_inspector' AS role_key UNION ALL SELECT '工艺路线主管','route_supervisor') r
WHERE NOT EXISTS (SELECT 1 FROM sys_role s WHERE s.role_key=r.role_key AND s.del_flag='0');

INSERT INTO sys_role_menu(role_id,menu_id)
SELECT r.role_id,m.menu_id FROM sys_role r JOIN sys_menu m ON
    (r.role_key='route_inspector' AND m.perms IN ('mes:route:inspect','badge:flow:receive'))
    OR (r.role_key='route_supervisor' AND m.perms IN ('mes:route:manage','badge:flow:rework:approve'))
WHERE r.del_flag='0' AND NOT EXISTS (SELECT 1 FROM sys_role_menu a WHERE a.role_id=r.role_id AND a.menu_id=m.menu_id);
