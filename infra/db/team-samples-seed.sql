-- The caller started a SERIALIZABLE transaction and evaluated team-samples-check.sql.
-- An unsuccessful check ends mysql batch mode and rolls back this transaction.
CREATE TEMPORARY TABLE sample_fixture_checks (
    label VARCHAR(64) NOT NULL,
    passed TINYINT NOT NULL,
    CONSTRAINT sample_fixture_guard CHECK (passed = 1)
) ENGINE=InnoDB;

INSERT INTO sample_fixture_checks VALUES
    ('local bootstrap', COALESCE(@sample_lock, 0) = 1 AND DATABASE() IN ('forgeflow_dev', 'forgeflow_test')
        AND SUBSTRING_INDEX(CURRENT_USER(), '@', 1) = 'forgeflow_local' AND @sample_bootstrap = 1),
    ('no unrelated data', @sample_foreign_tables = 0 AND @sample_foreign_rows = 0),
    ('empty or already seeded', (@sample_marker_count = 0 AND @sample_business_rows = 0)
        OR (@sample_marker_count = 1 AND @sample_marker = 1));

SET @sample_write = @sample_marker_count = 0;
SET @sample_result = IF(@sample_write, 'seeded', 'already-seeded');
SET @sample_time = NOW();

CREATE TEMPORARY TABLE sample_order_plan (
    n CHAR(2) PRIMARY KEY,
    title VARCHAR(80) NOT NULL,
    quantity INT NOT NULL,
    current_workshop_code VARCHAR(64) NULL,
    position_in_flow INT NULL,
    current_status VARCHAR(20) NULL
) ENGINE=InnoDB;
INSERT INTO sample_order_plan (n, title, quantity, current_workshop_code, current_status) VALUES
    ('01', '测试样例｜黑白稿待接单', 18, 'FORGEFLOW-N001', 'WAIT_RECEIVE'),
    ('02', '测试样例｜模具照片待接单', 24, 'FORGEFLOW-N002', 'WAIT_RECEIVE'),
    ('03', '测试样例｜模具照片进行中', 30, 'FORGEFLOW-N002', 'IN_PROGRESS'),
    ('04', '测试样例｜印刷样品进行中', 42, 'FORGEFLOW-N015', 'IN_PROGRESS'),
    ('05', '测试样例｜印刷完成待包装品检', 36, 'FORGEFLOW-N020', 'WAIT_RECEIVE'),
    ('06', '测试样例｜生产已完成', 12, NULL, NULL);

-- Apply the same workshop ordering as BadgeOrderFlowMapper.departments().
CREATE TEMPORARY TABLE sample_flow_plan ENGINE=InnoDB AS
SELECT workshop_id, workshop_code, workshop_name,
    ROW_NUMBER() OVER (ORDER BY CASE workshop_code WHEN 'FORGEFLOW-N001' THEN 0 WHEN 'FORGEFLOW-N002' THEN 1 ELSE 2 END,
        CASE WHEN attr3 IS NULL OR attr3 <= 0 THEN 9223372036854775807 ELSE attr3 END, workshop_id) AS stage_no
FROM md_workshop WHERE enable_flag = 'Y' AND (
    workshop_code IN ('FORGEFLOW-N001', 'FORGEFLOW-N002') OR (COALESCE(attr1, '') NOT IN ('RETIRED_FLOW','ROUTE_ONLY')
        AND workshop_name NOT IN ('待接单', '黑白稿', '圆模比对', '圆模对比'))
);
INSERT INTO sample_fixture_checks
SELECT 'standard sample workshops', NOT @sample_write OR (
    SUM(stage_no = 1 AND workshop_code = 'FORGEFLOW-N001') = 1
    AND SUM(stage_no = 2 AND workshop_code = 'FORGEFLOW-N002') = 1
    AND SUM(workshop_code = 'FORGEFLOW-N015') = 1
    AND SUM(workshop_code = 'FORGEFLOW-N020') = 1
    AND SUM(workshop_code = 'FORGEFLOW-N021') = 1
    AND MAX(CASE WHEN workshop_code = 'FORGEFLOW-N015' THEN stage_no END)
        < MAX(CASE WHEN workshop_code = 'FORGEFLOW-N020' THEN stage_no END)
    AND MAX(CASE WHEN workshop_code = 'FORGEFLOW-N020' THEN stage_no END) < COUNT(*)
    AND MAX(CASE WHEN workshop_code = 'FORGEFLOW-N021' THEN stage_no END) = COUNT(*)
) FROM sample_flow_plan;
SELECT COUNT(*) INTO @sample_stage_count FROM sample_flow_plan;

UPDATE sample_order_plan p JOIN sample_flow_plan f ON BINARY f.workshop_code = BINARY p.current_workshop_code
SET p.position_in_flow = f.stage_no;
INSERT INTO sample_fixture_checks
SELECT 'sample current stages', NOT @sample_write OR COUNT(*) = 0
FROM sample_order_plan WHERE current_workshop_code IS NOT NULL AND position_in_flow IS NULL;

INSERT INTO sample_fixture_checks
SELECT 'standard placeholder product', NOT @sample_write OR COUNT(*) = 1 FROM md_item
WHERE item_id = 10022 AND item_code = 'CUSTOM-ORDER' AND unit_of_measure = 'PCS' AND enable_flag = 'Y';

INSERT INTO md_client (client_code, client_name, client_nick, remark, create_by, create_time)
SELECT 'TEST-SAMPLE-CUSTOMER', '测试样例客户', '测试客户', '合成示例，无实际客户或联系人', 'team-fixtures', @sample_time
WHERE @sample_write;

INSERT INTO pro_workorder (
    workorder_code, workorder_name, order_source, source_code, product_id, product_code, product_name,
    unit_of_measure, unit_name, quantity, quantity_specified, client_id, client_code, client_name, request_date,
    parent_id, ancestors, status, remark, create_by, create_time, finish_date, workorder_type, serial_no,
    serial_origin, design_no, order_date, purchase_order_no, size_description, material_description, production_instructions
)
SELECT CONCAT('TEST-SAMPLE-', p.n), p.title, 'ORDER', 'TEST-SAMPLE-V1', 10022, 'CUSTOM-ORDER', p.title,
    'PCS', '个', p.quantity, 1, c.client_id, c.client_code, c.client_name, DATE_ADD(CURRENT_DATE(), INTERVAL 14 DAY),
    0, '0', IF(p.position_in_flow IS NULL, 'FINISHED', 'CONFIRMED'), '仅供协作环境测试', 'team-fixtures',
    DATE_SUB(@sample_time, INTERVAL 3 DAY), IF(p.position_in_flow IS NULL, @sample_time, NULL), 'SELF',
    990000 + CAST(p.n AS UNSIGNED), 'NORMAL', CONCAT('991201T', p.n), DATE_SUB(CURRENT_DATE(), INTERVAL 3 DAY),
    CONCAT('TEST-SAMPLE-PO-', p.n), '测试尺寸 25 mm', '测试合金', '合成生产说明：核对测试图号并记录工序。'
FROM sample_order_plan p JOIN md_client c ON c.client_code = 'TEST-SAMPLE-CUSTOMER'
WHERE @sample_write ORDER BY p.n;

INSERT INTO pro_workorder_finance (workorder_id, unit_price, amount, paid_amount, currency_code, finance_note, updated_by, updated_at)
SELECT workorder_id, 4.20, quantity * 4.20, 0, 'CNY', '测试金额', 1, @sample_time
FROM pro_workorder WHERE @sample_write AND source_code = 'TEST-SAMPLE-V1';

INSERT INTO badge_order_flow (workorder_id, flow_status, qr_payload, create_operation_id, created_by, version,
    created_at, started_at, closed_at, updated_at)
SELECT w.workorder_id, IF(p.position_in_flow IS NULL, 'CLOSED', 'ACTIVE'),
    CONCAT('https://forgeflow.invalid/scan/upload?orderNo=', w.workorder_code),
    CONCAT('team-fixture-v1:flow:', p.n), 1,
    IF(p.position_in_flow IS NULL, 2 * @sample_stage_count + 1, (p.position_in_flow - 1) * 2 + IF(p.current_status = 'IN_PROGRESS', 1, 0)),
    w.create_time, w.create_time, w.finish_date, @sample_time
FROM sample_order_plan p JOIN pro_workorder w ON w.workorder_code = CONCAT('TEST-SAMPLE-', p.n)
WHERE @sample_write ORDER BY p.n;

INSERT INTO badge_order_stage (flow_id, workorder_id, seq_no, workshop_id, workshop_code_snapshot, workshop_name_snapshot,
    stage_status, handed_off_at, received_at, completed_at, received_by, completed_by, updated_at)
SELECT f.flow_id, f.workorder_id, s.stage_no, s.workshop_id, s.workshop_code, s.workshop_name,
    CASE WHEN p.position_in_flow IS NULL OR s.stage_no < p.position_in_flow THEN 'DONE'
        WHEN s.stage_no = p.position_in_flow THEN p.current_status ELSE 'BLOCKED' END,
    IF(p.position_in_flow IS NULL OR s.stage_no <= p.position_in_flow,
        TIMESTAMPADD(HOUR, s.stage_no, f.started_at), NULL),
    IF(p.position_in_flow IS NULL OR s.stage_no < p.position_in_flow
        OR s.stage_no = p.position_in_flow AND p.current_status = 'IN_PROGRESS',
        TIMESTAMPADD(MINUTE, 60 * s.stage_no + 10, f.started_at), NULL),
    IF(p.position_in_flow IS NULL OR s.stage_no < p.position_in_flow,
        TIMESTAMPADD(MINUTE, 60 * s.stage_no + 40, f.started_at), NULL),
    IF(p.position_in_flow IS NULL OR s.stage_no < p.position_in_flow
        OR s.stage_no = p.position_in_flow AND p.current_status = 'IN_PROGRESS', 1, NULL),
    IF(p.position_in_flow IS NULL OR s.stage_no < p.position_in_flow, 1, NULL), @sample_time
FROM sample_order_plan p JOIN badge_order_flow f ON f.create_operation_id = CONCAT('team-fixture-v1:flow:', p.n)
CROSS JOIN sample_flow_plan s WHERE @sample_write ORDER BY p.n, s.stage_no;

UPDATE badge_order_flow f JOIN badge_order_stage s ON s.flow_id = f.flow_id
JOIN sample_order_plan p ON f.create_operation_id = CONCAT('team-fixture-v1:flow:', p.n)
SET f.current_stage_id = s.stage_id
WHERE @sample_write AND s.seq_no = p.position_in_flow;

INSERT INTO badge_order_flow_event (flow_id, workorder_id, event_type, to_status, actor_user_id, remark,
    operation_id, source, created_at)
SELECT f.flow_id, f.workorder_id, e.event_type, e.to_status, 1, '合成测试流程',
    CONCAT(CONVERT(f.create_operation_id USING utf8mb4), ':', e.suffix), 'SYSTEM', f.started_at
FROM badge_order_flow f CROSS JOIN (
    SELECT 'ORDER_CREATED' AS event_type, 'CONFIRMED' AS to_status, 'created' AS suffix
    UNION ALL SELECT 'FLOW_STARTED', 'ACTIVE', 'started'
) e WHERE @sample_write AND f.create_operation_id LIKE 'team-fixture-v1:flow:%';

INSERT INTO badge_order_flow_event (flow_id, workorder_id, stage_id, event_type, attempt_no, from_status, to_status,
    actor_user_id, actor_workshop_id, remark, operation_id, source, created_at)
SELECT f.flow_id, f.workorder_id, s.stage_id, e.event_type, 1, e.from_status, e.to_status, 1, s.workshop_id,
    '合成测试流程', CONCAT(CONVERT(f.create_operation_id USING utf8mb4), ':stage:', s.seq_no, ':', e.suffix), 'SYSTEM',
    CASE e.suffix WHEN 'handoff' THEN s.handed_off_at WHEN 'receive' THEN s.received_at ELSE s.completed_at END
FROM badge_order_flow f JOIN badge_order_stage s ON s.flow_id = f.flow_id CROSS JOIN (
    SELECT 'HANDOFF_READY' AS event_type, 'BLOCKED' AS from_status, 'WAIT_RECEIVE' AS to_status, 'handoff' AS suffix
    UNION ALL SELECT 'RECEIVED_STARTED', 'WAIT_RECEIVE', 'IN_PROGRESS', 'receive'
    UNION ALL SELECT 'STAGE_COMPLETED', 'IN_PROGRESS', 'DONE', 'complete'
) e WHERE @sample_write AND f.create_operation_id LIKE 'team-fixture-v1:flow:%'
    AND CASE e.suffix WHEN 'handoff' THEN s.handed_off_at WHEN 'receive' THEN s.received_at ELSE s.completed_at END IS NOT NULL
ORDER BY f.flow_id, s.seq_no, FIELD(e.suffix, 'handoff', 'receive', 'complete');

INSERT INTO badge_order_flow_event (flow_id, workorder_id, event_type, from_status, to_status, actor_user_id,
    remark, operation_id, source, created_at)
SELECT flow_id, workorder_id, 'ORDER_CLOSED', 'ACTIVE', 'CLOSED', 1, '合成测试流程',
    CONCAT(CONVERT(create_operation_id USING utf8mb4), ':closed'), 'SYSTEM', closed_at
FROM badge_order_flow WHERE @sample_write AND create_operation_id = 'team-fixture-v1:flow:06';

INSERT INTO mes_mould_intake (order_key, order_no, serial_no, design_no, review_status, source,
    workorder_id, created_by, operator, created_at)
SELECT CONCAT('team-fixture-v1:mould:', RIGHT(w.workorder_code, 2)), w.design_no, w.serial_no, w.design_no, 'PENDING',
    'MANUAL', w.workorder_id, 1, '测试录入员', @sample_time
FROM pro_workorder w WHERE @sample_write AND w.workorder_code IN ('TEST-SAMPLE-02', 'TEST-SAMPLE-04');

INSERT INTO mes_print_person (person_name, aliases)
SELECT '测试派送甲', '样例甲' WHERE @sample_write
UNION ALL SELECT '测试派送乙', '样例乙' WHERE @sample_write;

INSERT INTO mes_print_assignment (record_key, workorder_id, design_no, person_id, source_date,
    batch, product_version, part, print_position, notes, created_at)
SELECT SHA2(CONCAT('team-fixture-v1:printing:', RIGHT(w.workorder_code, 2)), 256),
    w.workorder_id, w.design_no, p.person_id, CURRENT_DATE(), 'TEST-BATCH-01', 'A', '测试件', '正面', '合成印刷任务', @sample_time
FROM pro_workorder w JOIN mes_print_person p ON p.person_name = IF(w.serial_no = 990005, '测试派送乙', '测试派送甲')
WHERE @sample_write AND w.serial_no BETWEEN 990004 AND 990006 ORDER BY w.serial_no;

INSERT INTO mes_print_task (assignment_id, color_raw, color_display, color_key, production_type, task_status,
    row_version, target_qty, completed_qty, started_at, completed_at, due_date)
SELECT a.assignment_id, p.color, p.color, UPPER(p.color), p.production_type, p.status,
    IF(p.status = 'READY', 0, 1), w.quantity, p.completed,
    IF(p.status IN ('IN_PROGRESS', 'DONE'), DATE_SUB(@sample_time, INTERVAL 1 HOUR), NULL),
    IF(p.status = 'DONE', @sample_time, NULL), DATE(w.request_date)
FROM mes_print_assignment a JOIN pro_workorder w USING (workorder_id) JOIN (
    SELECT 990004 AS serial_no, 'Black' AS color, 'SAMPLE' AS production_type, 'READY' AS status, 0 AS completed
    UNION ALL SELECT 990004, 'Blue', 'BULK', 'IN_PROGRESS', 12
    UNION ALL SELECT 990005, 'White', 'BULK', 'DONE', 36
    UNION ALL SELECT 990006, 'Gray', 'SAMPLE', 'SKIPPED', 0
) p USING (serial_no) WHERE @sample_write ORDER BY w.serial_no, p.color;

INSERT INTO mes_print_order_state (workorder_id, print_status)
SELECT workorder_id, CASE serial_no WHEN 990004 THEN 'IN_PROGRESS' WHEN 990005 THEN 'DONE' ELSE 'SKIPPED' END
FROM pro_workorder WHERE @sample_write AND serial_no BETWEEN 990004 AND 990006;

INSERT INTO mes_print_event (task_id, workorder_id, design_no, operator_id, operator_name, person_id, person_name,
    color_raw, production_type, product_version, batch, event_type, old_status, new_status, quantity_delta,
    started_at, completed_at, remark, occurred_at)
SELECT t.task_id, a.workorder_id, a.design_no, 1, '测试录入员', p.person_id, p.person_name,
    t.color_raw, t.production_type, a.product_version, a.batch, 'REPORT', 'READY', t.task_status, t.completed_qty,
    t.started_at, t.completed_at, '合成测试报工', @sample_time
FROM mes_print_task t JOIN mes_print_assignment a USING (assignment_id) JOIN mes_print_person p USING (person_id)
WHERE @sample_write AND t.task_status <> 'READY';

INSERT INTO sys_config (config_name, config_key, config_value, config_type, create_by, create_time)
SELECT 'Collaboration sample dataset version', 'forgeflow.collaboration.samples.version', '1', 'Y', 'team-fixtures', @sample_time
WHERE @sample_write;
