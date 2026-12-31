SET NAMES utf8mb4;

SELECT COUNT(*) INTO @coloring_marker_count
FROM sys_config
WHERE config_key = 'forgeflow.coloring.samples.version' AND config_value = '1';
SET @coloring_write = @coloring_marker_count = 0;

SELECT w.workorder_id, f.flow_id, f.version, s3.stage_id, s4.stage_id, s5.stage_id
INTO @coloring_order_id, @coloring_flow_id, @coloring_flow_version,
     @coloring_previous_stage_id, @coloring_stage_id, @coloring_next_stage_id
FROM pro_workorder w
JOIN badge_order_flow f ON f.workorder_id = w.workorder_id
JOIN badge_order_stage s4 ON s4.flow_id = f.flow_id AND s4.workshop_code_snapshot = 'FORGEFLOW-N011'
JOIN badge_order_stage s3 ON s3.flow_id = f.flow_id AND s3.seq_no = s4.seq_no - 1
JOIN badge_order_stage s5 ON s5.flow_id = f.flow_id AND s5.seq_no = s4.seq_no + 1
WHERE w.workorder_code = 'TEST-SAMPLE-04' AND w.source_code = 'TEST-SAMPLE-V1' AND w.client_code = 'TEST-SAMPLE-CUSTOMER';

CREATE TEMPORARY TABLE coloring_sample_checks (
    label VARCHAR(64) NOT NULL,
    passed TINYINT NOT NULL,
    CONSTRAINT coloring_sample_guard CHECK (passed = 1)
) ENGINE=InnoDB;
INSERT INTO coloring_sample_checks VALUES
    ('sample lock', COALESCE(@coloring_lock, 0) = 1),
    ('local database', DATABASE() IN ('forgeflow_dev', 'forgeflow_test')),
    ('local account', SUBSTRING_INDEX(CURRENT_USER(), '@', 1) = 'forgeflow_local'),
    ('collaboration samples', @coloring_order_id IS NOT NULL AND @coloring_stage_id IS NOT NULL),
    ('coloring stage', @coloring_previous_stage_id IS NOT NULL AND @coloring_next_stage_id IS NOT NULL);

INSERT INTO mes_coloring_batch (
    workorder_id, stage_id, source_type, source_record_id, order_no, design_no, style_name,
    batch_no, production_type, source_name, source_order_no, handoff_qty, handoff_date,
    due_date, destination_name, process_note, color_name, color_code, color_position,
    reference_json, remark, status, version, created_at, updated_at
)
SELECT @coloring_order_id, @coloring_stage_id, 'STAGE', x.source_record_id, w.workorder_code,
    w.design_no, w.product_name, x.batch_no, x.production_type, x.source_name, w.source_code,
    x.handoff_qty, DATE_SUB(CURRENT_DATE(), INTERVAL x.age_days DAY),
    DATE_ADD(CURRENT_DATE(), INTERVAL 5 DAY), '质检包装',
    '合成上色样例：先确认收料，再上传质检照片并报工。', x.color_name, x.color_code,
    '正面', '{"sample":true}', x.remark, x.status, 0,
    DATE_SUB(@sample_time, INTERVAL x.age_hours HOUR), DATE_SUB(@sample_time, INTERVAL x.age_hours HOUR)
FROM pro_workorder w
JOIN (
    SELECT 'team-coloring-v1:01' source_record_id, 'COLOR-SAMPLE-01' batch_no, 'BULK' production_type,
        '胚件生产' source_name, 80 handoff_qty, 0 age_days, 0 age_hours, '亮红' color_name, '#E53935' color_code,
        '待收料批次，建议先走一次完整收料到报工流程。' remark, 'WAIT_RECEIVE' status
    UNION ALL SELECT 'team-coloring-v1:02', 'COLOR-SAMPLE-02', 'BULK', '电镀回厂品检', 96, 1, 5, '枪灰', '#4B5563',
        '实收数量少于来料数量的收料场景。', 'WAIT_INSPECT'
    UNION ALL SELECT 'team-coloring-v1:03', 'COLOR-SAMPLE-03', 'SAMPLE', '外发打胚回厂', 100, 2, 9, '湖蓝', '#0284C7',
        '已质检、等待报工的场景。', 'WAIT_REPORT'
    UNION ALL SELECT 'team-coloring-v1:04', 'COLOR-SAMPLE-04', 'BULK', '电镀回厂品检', 100, 3, 13, '哑黑', '#111827',
        '首检已报工，仍有待返工数量。', 'REWORK'
    UNION ALL SELECT 'team-coloring-v1:05', 'COLOR-SAMPLE-05', 'SAMPLE', '胚件生产', 60, 4, 18, '电镀银', '#CBD5E1',
        '已完成并保留历史动作。', 'DONE'
) x ON w.workorder_id = @coloring_order_id
WHERE @coloring_write;

UPDATE badge_order_stage
SET stage_status = 'DONE', completed_at = DATE_SUB(@sample_time, INTERVAL 2 HOUR), completed_by = 1, updated_at = @sample_time
WHERE @coloring_write AND stage_id = @coloring_previous_stage_id;
UPDATE badge_order_stage
SET stage_status = 'WAIT_RECEIVE', handed_off_at = DATE_SUB(@sample_time, INTERVAL 1 HOUR),
    received_at = NULL, received_by = NULL, completed_at = NULL, completed_by = NULL, updated_at = @sample_time
WHERE @coloring_write AND stage_id = @coloring_stage_id;
UPDATE badge_order_flow
SET flow_status = 'ACTIVE', current_stage_id = @coloring_stage_id, version = version + 1, updated_at = @sample_time
WHERE @coloring_write AND flow_id = @coloring_flow_id;

INSERT INTO badge_order_flow_event (
    flow_id, workorder_id, stage_id, event_type, attempt_no, from_status, to_status,
    actor_user_id, actor_workshop_id, remark, operation_id, source, created_at
)
SELECT @coloring_flow_id, @coloring_order_id, @coloring_previous_stage_id, 'STAGE_COMPLETED', 1,
    'IN_PROGRESS', 'DONE', 1, 212, '合成上色样例', 'team-coloring-v1:stage3-complete', 'SYSTEM',
    DATE_SUB(@sample_time, INTERVAL 2 HOUR)
WHERE @coloring_write;
INSERT INTO badge_order_flow_event (
    flow_id, workorder_id, stage_id, event_type, attempt_no, from_status, to_status,
    actor_user_id, actor_workshop_id, remark, operation_id, source, created_at
)
SELECT @coloring_flow_id, @coloring_order_id, @coloring_stage_id, 'HANDOFF_READY', 1,
    'BLOCKED', 'WAIT_RECEIVE', 1, 213, '合成上色样例', 'team-coloring-v1:coloring-handoff', 'SYSTEM',
    DATE_SUB(@sample_time, INTERVAL 1 HOUR)
WHERE @coloring_write;

SELECT batch_id INTO @coloring_batch_2 FROM mes_coloring_batch WHERE source_record_id = 'team-coloring-v1:02';
SELECT batch_id INTO @coloring_batch_3 FROM mes_coloring_batch WHERE source_record_id = 'team-coloring-v1:03';
SELECT batch_id INTO @coloring_batch_4 FROM mes_coloring_batch WHERE source_record_id = 'team-coloring-v1:04';
SELECT batch_id INTO @coloring_batch_5 FROM mes_coloring_batch WHERE source_record_id = 'team-coloring-v1:05';

INSERT INTO mes_coloring_action (
    batch_id, operation_id, request_hash, action_type, related_action_id, quantity,
    received_qty, available_qty, passed_qty, rejected_qty, rework_qty, exception_qty,
    reason, actor_user_id, actor_name, created_at
)
SELECT batch_id, '00000000-0000-0000-0000-00000000c021', SHA2('team-coloring-v1:c021', 256),
    'RECEIVE', NULL, 92, 92, 92, NULL, NULL, NULL, 4, '缺数', 1, '演示操作员', DATE_SUB(@sample_time, INTERVAL 4 HOUR)
FROM mes_coloring_batch WHERE batch_id = @coloring_batch_2 AND @coloring_write;
INSERT INTO mes_coloring_action (
    batch_id, operation_id, request_hash, action_type, related_action_id, quantity,
    received_qty, available_qty, passed_qty, rejected_qty, rework_qty, exception_qty,
    reason, actor_user_id, actor_name, created_at
)
SELECT batch_id, '00000000-0000-0000-0000-00000000c031', SHA2('team-coloring-v1:c031', 256),
    'RECEIVE', NULL, 100, 100, 100, NULL, NULL, NULL, 0, '', 1, '演示操作员', DATE_SUB(@sample_time, INTERVAL 3 DAY)
FROM mes_coloring_batch WHERE batch_id = @coloring_batch_3 AND @coloring_write;
INSERT INTO mes_coloring_action (
    batch_id, operation_id, request_hash, action_type, related_action_id, quantity,
    received_qty, available_qty, passed_qty, rejected_qty, rework_qty, exception_qty,
    reason, actor_user_id, actor_name, created_at
)
SELECT batch_id, '00000000-0000-0000-0000-00000000c032', SHA2('team-coloring-v1:c032', 256),
    'INSPECT', NULL, 100, NULL, NULL, 96, 4, 2, NULL, '色差与漏色', 1, '演示操作员', DATE_SUB(@sample_time, INTERVAL 2 DAY)
FROM mes_coloring_batch WHERE batch_id = @coloring_batch_3 AND @coloring_write;
INSERT INTO mes_coloring_action (
    batch_id, operation_id, request_hash, action_type, related_action_id, quantity,
    received_qty, available_qty, passed_qty, rejected_qty, rework_qty, exception_qty,
    reason, actor_user_id, actor_name, created_at
)
SELECT batch_id, '00000000-0000-0000-0000-00000000c041', SHA2('team-coloring-v1:c041', 256),
    'RECEIVE', NULL, 100, 100, 100, NULL, NULL, NULL, 0, '', 1, '演示操作员', DATE_SUB(@sample_time, INTERVAL 3 DAY)
FROM mes_coloring_batch WHERE batch_id = @coloring_batch_4 AND @coloring_write;
INSERT INTO mes_coloring_action (
    batch_id, operation_id, request_hash, action_type, related_action_id, quantity,
    received_qty, available_qty, passed_qty, rejected_qty, rework_qty, exception_qty,
    reason, actor_user_id, actor_name, created_at
)
SELECT batch_id, '00000000-0000-0000-0000-00000000c042', SHA2('team-coloring-v1:c042', 256),
    'INSPECT', NULL, 100, NULL, NULL, 95, 5, 3, NULL, '漏色', 1, '演示操作员', DATE_SUB(@sample_time, INTERVAL 2 DAY)
FROM mes_coloring_batch WHERE batch_id = @coloring_batch_4 AND @coloring_write;
INSERT INTO mes_coloring_action (
    batch_id, operation_id, request_hash, action_type, related_action_id, quantity,
    received_qty, available_qty, passed_qty, rejected_qty, rework_qty, exception_qty,
    reason, actor_user_id, actor_name, created_at
)
SELECT batch_id, '00000000-0000-0000-0000-00000000c043', SHA2('team-coloring-v1:c043', 256),
    'REPORT', action_id, 95, NULL, NULL, 95, NULL, NULL, NULL, '', 1, '演示操作员', DATE_SUB(@sample_time, INTERVAL 1 DAY)
FROM mes_coloring_action WHERE operation_id = '00000000-0000-0000-0000-00000000c042' AND @coloring_write;

INSERT INTO mes_coloring_action (
    batch_id, operation_id, request_hash, action_type, related_action_id, quantity,
    received_qty, available_qty, passed_qty, rejected_qty, rework_qty, exception_qty,
    reason, actor_user_id, actor_name, created_at
)
SELECT batch_id, '00000000-0000-0000-0000-00000000c051', SHA2('team-coloring-v1:c051', 256),
    'RECEIVE', NULL, 60, 60, 60, NULL, NULL, NULL, 0, '', 1, '演示操作员', DATE_SUB(@sample_time, INTERVAL 4 DAY)
FROM mes_coloring_batch WHERE batch_id = @coloring_batch_5 AND @coloring_write;
INSERT INTO mes_coloring_action (
    batch_id, operation_id, request_hash, action_type, related_action_id, quantity,
    received_qty, available_qty, passed_qty, rejected_qty, rework_qty, exception_qty,
    reason, actor_user_id, actor_name, created_at
)
SELECT batch_id, '00000000-0000-0000-0000-00000000c052', SHA2('team-coloring-v1:c052', 256),
    'INSPECT', NULL, 60, NULL, NULL, 60, 0, 0, NULL, '', 1, '演示操作员', DATE_SUB(@sample_time, INTERVAL 3 DAY)
FROM mes_coloring_batch WHERE batch_id = @coloring_batch_5 AND @coloring_write;
INSERT INTO mes_coloring_action (
    batch_id, operation_id, request_hash, action_type, related_action_id, quantity,
    received_qty, available_qty, passed_qty, rejected_qty, rework_qty, exception_qty,
    reason, actor_user_id, actor_name, created_at
)
SELECT batch_id, '00000000-0000-0000-0000-00000000c053', SHA2('team-coloring-v1:c053', 256),
    'REPORT', action_id, 60, NULL, NULL, 60, NULL, NULL, NULL, '', 1, '演示操作员', DATE_SUB(@sample_time, INTERVAL 2 DAY)
FROM mes_coloring_action WHERE operation_id = '00000000-0000-0000-0000-00000000c052' AND @coloring_write;

INSERT INTO mes_coloring_defect (inspection_action_id, line_no, reason, rejected_qty, rework_qty, remark)
SELECT action_id, 1, '漏色', 3, 2, '边缘区域需要补色'
FROM mes_coloring_action WHERE operation_id = '00000000-0000-0000-0000-00000000c032' AND @coloring_write;
INSERT INTO mes_coloring_defect (inspection_action_id, line_no, reason, rejected_qty, rework_qty, remark)
SELECT action_id, 2, '色差', 1, 0, '与标准色板比对'
FROM mes_coloring_action WHERE operation_id = '00000000-0000-0000-0000-00000000c032' AND @coloring_write;
INSERT INTO mes_coloring_defect (inspection_action_id, line_no, reason, rejected_qty, rework_qty, remark)
SELECT action_id, 1, '漏色', 5, 3, '合成返工记录'
FROM mes_coloring_action WHERE operation_id = '00000000-0000-0000-0000-00000000c042' AND @coloring_write;

INSERT INTO badge_order_flow_operation (
    workorder_id, operation_id, actor_user_id, action_name, scope_stage_id, request_hash,
    result_version, result_flow_status, result_current_stage_id, created_at
)
SELECT @coloring_order_id, '00000000-0000-0000-0000-00000000c053', 1, 'COLORING_REPORT_DONE',
    @coloring_stage_id, SHA2('team-coloring-v1:c053-flow', 256), @coloring_flow_version,
    'ACTIVE', @coloring_stage_id, DATE_SUB(@sample_time, INTERVAL 2 DAY)
WHERE @coloring_write;

INSERT INTO sys_config (config_name, config_key, config_value, config_type, create_by, create_time)
SELECT 'Coloring sample dataset version', 'forgeflow.coloring.samples.version', '1', 'Y', 'team-fixtures', @sample_time
WHERE @coloring_write;

SELECT JSON_OBJECT(
    'marker', (SELECT COUNT(*) FROM sys_config WHERE config_key = 'forgeflow.coloring.samples.version' AND config_value = '1'),
    'batches', (SELECT COUNT(*) FROM mes_coloring_batch WHERE source_record_id LIKE 'team-coloring-v1:%'),
    'actions', (SELECT COUNT(*) FROM mes_coloring_action a JOIN mes_coloring_batch b ON b.batch_id = a.batch_id WHERE b.source_record_id LIKE 'team-coloring-v1:%'),
    'defects', (SELECT COUNT(*) FROM mes_coloring_defect d JOIN mes_coloring_action a ON a.action_id = d.inspection_action_id JOIN mes_coloring_batch b ON b.batch_id = a.batch_id WHERE b.source_record_id LIKE 'team-coloring-v1:%'),
    'result', IF(@coloring_write, 'seeded', 'already-seeded'));
