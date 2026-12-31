-- The caller holds a single transaction across this check and the optional seed.
SELECT COUNT(*) INTO @sample_bootstrap
FROM sys_config WHERE config_key = 'forgeflow.collaboration.bootstrap.ready' AND config_value = '1'
    AND DATABASE() IN ('forgeflow_dev', 'forgeflow_test') AND SUBSTRING_INDEX(CURRENT_USER(), '@', 1) = 'forgeflow_local';
SELECT COUNT(*), COALESCE(SUM(config_value = '1'), 0) INTO @sample_marker_count, @sample_marker
FROM sys_config WHERE config_key = 'forgeflow.collaboration.samples.version';

-- The standard install seeds only reference data. Check every other table instead
-- of trusting a short list that could miss an attachment or a new business module.
SET SESSION group_concat_max_len = 262144;
SELECT GROUP_CONCAT(CONCAT('EXISTS (SELECT 1 FROM `', REPLACE(table_name, '`', '``'), '`)') SEPARATOR ' + ')
INTO @sample_table_checks
FROM information_schema.tables
WHERE table_schema = DATABASE() AND table_name NOT IN (
    'badge_user_department', 'md_item', 'md_item_type', 'md_unit_measure', 'md_workshop', 'md_workstation', 'pro_process',
    'pro_workorder_serial_sequence', 'schema_migration', 'sys_auto_code_part', 'sys_auto_code_rule', 'sys_config', 'sys_dept',
    'sys_dict_data', 'sys_dict_type', 'sys_logininfor', 'sys_menu', 'sys_oper_log', 'sys_role', 'sys_role_dept',
    'sys_role_menu', 'sys_user', 'sys_user_role',
    'md_client', 'pro_workorder', 'pro_workorder_finance', 'badge_order_flow', 'badge_order_stage',
    'badge_order_flow_event', 'badge_order_flow_operation', 'mes_mould_intake', 'mes_print_person', 'mes_print_assignment',
    'mes_print_task', 'mes_print_order_state', 'mes_print_event',
    'mes_coloring_batch', 'mes_coloring_action', 'mes_coloring_defect',
    'mes_coloring_rework_source', 'mes_coloring_photo',
    -- The view projects the workorders checked below. Only the exact shipped defaults are reference data.
    'mes_route_source_v', 'mes_route_template', 'mes_route_preset',
    'mes_order_dict_category', 'mes_order_dict_item',
    'mes_staff_department', 'mes_staff_template'
);
SET @sample_check_sql = CONCAT('SELECT ', COALESCE(@sample_table_checks, '0'), ' INTO @sample_foreign_tables');
PREPARE sample_count_tables FROM @sample_check_sql;
EXECUTE sample_count_tables;
DEALLOCATE PREPARE sample_count_tables;

SELECT COUNT(*) INTO @sample_orders FROM pro_workorder;
SELECT COUNT(*) INTO @sample_customers FROM md_client;
SELECT COUNT(*) INTO @sample_mould FROM mes_mould_intake;
SELECT COUNT(*) INTO @sample_people FROM mes_print_person;
SELECT COUNT(*) INTO @sample_assignments FROM mes_print_assignment;
SELECT COUNT(*) INTO @sample_tasks FROM mes_print_task;

-- Recognize only the organization defaults shipped by 20261226_01_staff_templates.sql.
-- Employee classifications remain in the generic nonempty-table guard above.
WITH standard_departments AS (
    SELECT 'ORDER' AS code, '开单部' AS name, 10 AS sort_no, JSON_ARRAY() AS workshop_codes
    UNION ALL SELECT 'SALES', '业务部', 20, JSON_ARRAY()
    UNION ALL SELECT 'ARTWORK', '图稿部', 30, JSON_ARRAY('FORGEFLOW-N001')
    UNION ALL SELECT 'MOULD', '刻模部', 40, JSON_ARRAY('FORGEFLOW-N002')
    UNION ALL SELECT 'STAMPING', '冲压部', 50, JSON_ARRAY('FORGEFLOW-N005')
    UNION ALL SELECT 'PLATING', '电镀部', 60, JSON_ARRAY('FORGEFLOW-N008','FORGEFLOW-N009')
    UNION ALL SELECT 'COLORING', '上色部', 70, JSON_ARRAY('FORGEFLOW-N011','FORGEFLOW-N013','FORGEFLOW-N014')
    UNION ALL SELECT 'PRINTING', '印刷部', 80, JSON_ARRAY('FORGEFLOW-N015','FORGEFLOW-N016','FORGEFLOW-N017')
    UNION ALL SELECT 'QUALITY', '品质部', 90, JSON_ARRAY('FORGEFLOW-N025','FORGEFLOW-N026')
    UNION ALL SELECT 'PACKAGING', '包装部', 100, JSON_ARRAY('FORGEFLOW-N020')
    UNION ALL SELECT 'SHIPPING', '出货部', 110, JSON_ARRAY('FORGEFLOW-N021')
    UNION ALL SELECT 'PRODUCTION', '生产管理部', 120, JSON_ARRAY()
)
SELECT ((SELECT COUNT(*) FROM mes_staff_department) <> (SELECT COUNT(*) FROM standard_departments))
    + COUNT(*) INTO @sample_staff_department_errors
FROM standard_departments e LEFT JOIN mes_staff_department d ON BINARY d.code = BINARY e.code
WHERE d.code IS NULL OR BINARY d.name <> BINARY e.name OR d.sort_no <> e.sort_no
    OR d.enabled <> 1 OR d.version <> 1
    OR BINARY CAST(d.workshop_codes AS CHAR) <> BINARY CAST(e.workshop_codes AS CHAR);

-- Generated role/workshop IDs can differ between clean and upgraded installations.
-- Compare exact sets of active stable keys and codes, rejecting duplicates, disabled
-- or unknown IDs, and nested/string IDs rather than accepting JSON containment alone.
SET @sample_id_list = '{"type":"array","items":{"type":"integer","minimum":1},"uniqueItems":true}';
WITH standard_templates AS (
    SELECT 'ORDER' AS department_code, '开单员' AS name,
        JSON_ARRAY('staff_v1_order') AS role_keys, JSON_ARRAY() AS workshop_codes
    UNION ALL SELECT 'SALES', '业务员', JSON_ARRAY('staff_v1_sales'), JSON_ARRAY()
    UNION ALL SELECT 'ARTWORK', '图稿员', JSON_ARRAY('staff_v1_artwork'), JSON_ARRAY('FORGEFLOW-N001')
    UNION ALL SELECT 'MOULD', '刻模员', JSON_ARRAY('mould_intake','staff_v1_receive'), JSON_ARRAY('FORGEFLOW-N002')
    UNION ALL SELECT 'STAMPING', '铁件冲压员', JSON_ARRAY('staff_v1_stamp_iron','staff_v1_receive'), JSON_ARRAY('FORGEFLOW-N005')
    UNION ALL SELECT 'STAMPING', '铜铝冲压员', JSON_ARRAY('staff_v1_stamp_other','staff_v1_receive'), JSON_ARRAY('FORGEFLOW-N005')
    UNION ALL SELECT 'STAMPING', '铁件冲压品检员', JSON_ARRAY('stamping_operator','staff_v1_receive'), JSON_ARRAY('FORGEFLOW-N005')
    UNION ALL SELECT 'STAMPING', '其他冲压品检员', JSON_ARRAY('stamping_other_operator','staff_v1_receive'), JSON_ARRAY('FORGEFLOW-N005')
    UNION ALL SELECT 'PLATING', '电镀员', JSON_ARRAY('plating_operator','staff_v1_receive'), JSON_ARRAY('FORGEFLOW-N008','FORGEFLOW-N009')
    UNION ALL SELECT 'PLATING', '电镀主管', JSON_ARRAY('plating_manager','route_inspector','route_department_review'), JSON_ARRAY('FORGEFLOW-N008','FORGEFLOW-N009')
    UNION ALL SELECT 'COLORING', '上色员', JSON_ARRAY('coloring_operator','staff_v1_receive'), JSON_ARRAY('FORGEFLOW-N011','FORGEFLOW-N013','FORGEFLOW-N014')
    UNION ALL SELECT 'COLORING', '上色主管', JSON_ARRAY('coloring_operator','staff_v1_color_assign','staff_v1_receive','route_department_review'), JSON_ARRAY('FORGEFLOW-N011','FORGEFLOW-N013','FORGEFLOW-N014')
    UNION ALL SELECT 'PRINTING', '印刷员', JSON_ARRAY('printing_operator','staff_v1_receive'), JSON_ARRAY('FORGEFLOW-N015','FORGEFLOW-N016','FORGEFLOW-N017')
    UNION ALL SELECT 'PRINTING', '印刷负责人', JSON_ARRAY('printing_operator','staff_v1_print_manage','route_inspector'), JSON_ARRAY('FORGEFLOW-N015','FORGEFLOW-N016','FORGEFLOW-N017')
    UNION ALL SELECT 'QUALITY', '合金胚子品检员', JSON_ARRAY('stamping_alloy_operator','staff_v1_receive'), JSON_ARRAY('FORGEFLOW-N005','FORGEFLOW-N025')
    UNION ALL SELECT 'QUALITY', '上色样品品检员', JSON_ARRAY('route_inspector','staff_v1_rework_request'), JSON_ARRAY('FORGEFLOW-N026')
    UNION ALL SELECT 'PACKAGING', '包装品检员', JSON_ARRAY('packaging_qc_operator','staff_v1_receive'), JSON_ARRAY('FORGEFLOW-N020')
    UNION ALL SELECT 'SHIPPING', '出货员', JSON_ARRAY('shipping_operator','staff_v1_receive'), JSON_ARRAY('FORGEFLOW-N021')
    UNION ALL SELECT 'PRODUCTION', '生产主管', JSON_ARRAY('route_supervisor','staff_v1_board','staff_v1_order_review'), JSON_ARRAY()
    UNION ALL SELECT 'PRODUCTION', '生产统筹员', JSON_ARRAY('staff_v1_board'), JSON_ARRAY()
    UNION ALL SELECT 'STAMPING', '铁铜制胚员', JSON_ARRAY('staff_v1_stamp_iron','staff_v1_stamp_other','staff_v1_receive'), JSON_ARRAY('FORGEFLOW-N005')
    UNION ALL SELECT 'COLORING', '上色派工员', JSON_ARRAY('staff_v1_color_assign'), JSON_ARRAY('FORGEFLOW-N011')
    UNION ALL SELECT 'PRINTING', '印刷回厂品检员', JSON_ARRAY('route_inspector'), JSON_ARRAY('FORGEFLOW-N017')
    UNION ALL SELECT 'PLATING', '电镀前补报审批员', JSON_ARRAY('staff_v1_coating_reconcile'), JSON_ARRAY('FORGEFLOW-N008')
    UNION ALL SELECT 'PLATING', '电镀后补报审批员', JSON_ARRAY('staff_v1_coating_reconcile'), JSON_ARRAY('FORGEFLOW-N009')
    UNION ALL SELECT 'PLATING', '电镀作业及复核员', JSON_ARRAY('plating_manager','route_inspector','staff_v1_coating_review'), JSON_ARRAY('FORGEFLOW-N008','FORGEFLOW-N009')
    UNION ALL SELECT 'COLORING', '上色异常收货员', JSON_ARRAY('staff_v1_receive'), JSON_ARRAY('FORGEFLOW-N011')
    UNION ALL SELECT 'SALES', '售后判责员', JSON_ARRAY('staff_v1_service_judge'), JSON_ARRAY()
)
SELECT ((SELECT COUNT(*) FROM mes_staff_template) <> (SELECT COUNT(*) FROM standard_templates))
    + COUNT(*) INTO @sample_staff_template_errors
FROM standard_templates e LEFT JOIN mes_staff_template t
    ON BINARY t.department_code = BINARY e.department_code AND BINARY t.name = BINARY e.name
WHERE t.id IS NULL OR t.enabled <> 1 OR t.version <> 1
    OR NOT JSON_SCHEMA_VALID(@sample_id_list, t.role_ids)
    OR JSON_LENGTH(t.role_ids) <> JSON_LENGTH(e.role_keys)
    OR NOT JSON_SCHEMA_VALID(@sample_id_list, t.workshop_ids)
    OR JSON_LENGTH(t.workshop_ids) <> JSON_LENGTH(e.workshop_codes)
    OR (SELECT COUNT(*) FROM sys_role r WHERE r.status = '0' AND r.del_flag = '0'
        AND JSON_CONTAINS(e.role_keys, JSON_QUOTE(r.role_key))) <> JSON_LENGTH(e.role_keys)
    -- An assigned role may never use the reserved administrator ID, even after a rename.
    OR (SELECT COUNT(DISTINCT BINARY r.role_key) FROM sys_role r WHERE r.role_id <> 1 AND r.status = '0' AND r.del_flag = '0'
        AND JSON_CONTAINS(e.role_keys, JSON_QUOTE(r.role_key))
        AND JSON_OVERLAPS(t.role_ids, JSON_ARRAY(r.role_id))) <> JSON_LENGTH(e.role_keys)
    OR (SELECT COUNT(*) FROM md_workshop w WHERE BINARY w.enable_flag = 'Y'
        AND JSON_CONTAINS(e.workshop_codes, JSON_QUOTE(w.workshop_code))) <> JSON_LENGTH(e.workshop_codes)
    OR (SELECT COUNT(DISTINCT BINARY w.workshop_code) FROM md_workshop w WHERE BINARY w.enable_flag = 'Y'
        AND JSON_CONTAINS(e.workshop_codes, JSON_QUOTE(w.workshop_code))
        AND JSON_OVERLAPS(t.workshop_ids, JSON_ARRAY(w.workshop_id))) <> JSON_LENGTH(e.workshop_codes);

-- Template role keys can survive an authorization change. Include each referenced role's
-- scope and menu grants, independent of generated IDs and grant order.
WITH role_grants AS (
    SELECT rm.role_id, SHA2(JSON_ARRAY(m.menu_id IS NULL, m.menu_type, m.perms, m.status), 256) AS grant_hash
    FROM sys_role_menu rm LEFT JOIN sys_menu m ON m.menu_id = rm.menu_id
), template_roles AS (
    SELECT r.role_key, r.data_scope,
        (SELECT GROUP_CONCAT(g.grant_hash ORDER BY g.grant_hash SEPARATOR '')
         FROM role_grants g WHERE g.role_id = r.role_id) AS grants_digest
    FROM sys_role r
    WHERE EXISTS (SELECT 1 FROM mes_staff_template t WHERE JSON_OVERLAPS(t.role_ids, JSON_ARRAY(r.role_id)))
)
SELECT SHA2(GROUP_CONCAT(SHA2(JSON_ARRAY(role_key, data_scope, grants_digest), 256)
    ORDER BY BINARY role_key SEPARATOR ''), 256) INTO @sample_staff_grants
FROM template_roles;

SELECT
    (SELECT COUNT(*) FROM sys_user u WHERE ((u.user_id <> 1 OR BINARY u.user_name <> BINARY 'admin')
        AND NOT REGEXP_LIKE(u.user_name, '^test_[a-z0-9_]{1,24}$', 'c'))
        OR CHAR_LENGTH(CONCAT_WS('', u.email, u.phonenumber)) <> 0
        OR ((u.user_id <> 1 OR BINARY u.user_name <> BINARY 'admin') AND (NOT EXISTS (
            SELECT 1 FROM sys_user_role ur JOIN sys_role r USING (role_id)
            WHERE ur.user_id = u.user_id AND r.role_key = 'sample_viewer' AND r.status = '0' AND r.del_flag = '0'
        ) OR EXISTS (
            SELECT 1 FROM sys_user_role ur JOIN sys_role r USING (role_id)
            WHERE ur.user_id = u.user_id AND r.role_key <> 'sample_viewer'
        ))))
    + ((SELECT COUNT(*) FROM mes_route_template) <> 8)
    + (SELECT COUNT(*) FROM mes_route_template WHERE enabled <> 1 OR version <> 0 OR updated_by IS NOT NULL
        OR JSON_TYPE(extras) <> 'ARRAY' OR JSON_LENGTH(extras) <> 0
        OR BINARY name <> BINARY CONCAT(craft, ' · ', method, IF(needs_print=1, ' · 加印刷', ' · 无印刷')))
    + ((SELECT COUNT(*) FROM mes_route_preset) <> 3)
    + (SELECT COUNT(*) FROM mes_route_preset WHERE created_by IS NOT NULL OR name NOT IN ('补色','激光刻字','加波丽'))
    -- Verify the shipped dictionary after customer unification. Exclude generated IDs and
    -- timestamps from the fingerprint, but include user-editable fields and audit authors.
    -- Update these fingerprints whenever an incremental migration changes the default dictionary.
    + (SELECT COUNT(*) <> 21 OR COALESCE(SHA2(GROUP_CONCAT(
        SHA2(JSON_ARRAY(category_code, category_name, target_field, field_label, sort_order,
            enabled, remark, create_by, update_by), 256)
        ORDER BY BINARY category_code SEPARATOR ''), 256), '')
        <> '41712afcde8b80fd9d0ab5df938ec35ca302bfd92f86af8660a92c8ae3d8b573'
        FROM mes_order_dict_category)
    + (SELECT COUNT(*) <> 36 OR COALESCE(SHA2(GROUP_CONCAT(
        SHA2(JSON_ARRAY(category_code, zh_name, en_name, customer_number, aliases, group_name,
            sort_order, enabled, source, remark, create_by, update_by), 256)
        ORDER BY BINARY category_code, BINARY zh_name SEPARATOR ''), 256), '')
        <> '12d269f88337ba762c9539dc63f70abda235bccf0d5bfc3abc8a7a9ea8a4f116'
        FROM mes_order_dict_item)
    + @sample_staff_department_errors + @sample_staff_template_errors
    + (COALESCE(@sample_staff_grants, '') <> '4deb1d34a3d2300740304ddf69fe6de6cf5d4c77ebb5269bd13f8c361aa3e720')
    + (SELECT COUNT(*) FROM md_client WHERE client_code <> 'TEST-SAMPLE-CUSTOMER' OR COALESCE(create_by, '') <> 'team-fixtures'
        OR CHAR_LENGTH(CONCAT_WS('', address, website, email, tel, contact1, contact1_tel, contact1_email,
            contact2, contact2_tel, contact2_email, credit_code, client_logo)) <> 0)
    + (SELECT COUNT(*) FROM pro_workorder w WHERE w.serial_no IS NULL OR w.serial_no NOT BETWEEN 990001 AND 990006
        OR w.workorder_code <> CONCAT('TEST-SAMPLE-', LPAD(w.serial_no - 990000, 2, '0'))
        OR COALESCE(w.design_no, '') <> CONCAT('991201T', LPAD(w.serial_no - 990000, 2, '0'))
        OR COALESCE(w.source_code, '') <> 'TEST-SAMPLE-V1' OR COALESCE(w.client_code, '') <> 'TEST-SAMPLE-CUSTOMER')
    + (SELECT COUNT(*) FROM badge_order_flow WHERE create_operation_id NOT LIKE 'team-fixture-v1:%')
    + (SELECT COUNT(*) FROM mes_mould_intake WHERE order_key NOT IN ('team-fixture-v1:mould:02', 'team-fixture-v1:mould:04'))
    + (SELECT COUNT(*) FROM mes_print_person WHERE person_name NOT IN ('测试派送甲', '测试派送乙'))
    + (SELECT COUNT(*) FROM mes_print_assignment WHERE record_key NOT IN (
           SHA2('team-fixture-v1:printing:04', 256), SHA2('team-fixture-v1:printing:05', 256),
           SHA2('team-fixture-v1:printing:06', 256)
      ))
    + (SELECT COUNT(*) FROM mes_coloring_batch WHERE source_record_id NOT LIKE 'team-coloring-v1:%')
    + (SELECT COUNT(*) FROM mes_coloring_action a LEFT JOIN mes_coloring_batch b ON b.batch_id = a.batch_id
       WHERE b.batch_id IS NULL OR b.source_record_id NOT LIKE 'team-coloring-v1:%')
    + (SELECT COUNT(*) FROM mes_coloring_defect d LEFT JOIN mes_coloring_action a ON a.action_id = d.inspection_action_id
       LEFT JOIN mes_coloring_batch b ON b.batch_id = a.batch_id
       WHERE b.batch_id IS NULL OR b.source_record_id NOT LIKE 'team-coloring-v1:%')
INTO @sample_foreign_rows;

SELECT @sample_orders + @sample_customers + @sample_mould + @sample_people + @sample_assignments + @sample_tasks
    + EXISTS (SELECT 1 FROM pro_workorder_finance) + EXISTS (SELECT 1 FROM badge_order_flow)
    + EXISTS (SELECT 1 FROM badge_order_stage) + EXISTS (SELECT 1 FROM badge_order_flow_event)
    + EXISTS (SELECT 1 FROM mes_print_order_state) + EXISTS (SELECT 1 FROM mes_print_event)
INTO @sample_business_rows;
