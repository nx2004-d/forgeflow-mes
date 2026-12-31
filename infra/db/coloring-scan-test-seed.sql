SET NAMES utf8mb4;

-- Run after the team sample seed. A repeat invocation leaves the scan order and all work intact.
-- Only a dedicated local database provisioned with the synthetic team fixtures is eligible.
CREATE TEMPORARY TABLE scan_guard (passed TINYINT NOT NULL CHECK (passed=1));
INSERT INTO scan_guard VALUES
    (DATABASE() IN ('forgeflow_dev','forgeflow_test')),
    (SUBSTRING_INDEX(CURRENT_USER(),'@',1)='forgeflow_local'),
    (EXISTS (SELECT 1 FROM sys_config WHERE config_key='forgeflow.collaboration.samples.version' AND config_value='1')),
    ((SELECT COUNT(*) FROM pro_workorder WHERE source_code='TEST-SAMPLE-V1'
        AND client_code='TEST-SAMPLE-CUSTOMER' AND workorder_code REGEXP '^TEST-SAMPLE-0[1-6]$')=6);

SET @scan_source = (SELECT workorder_id FROM pro_workorder WHERE workorder_code='TEST-SAMPLE-01'
    AND source_code='TEST-SAMPLE-V1' AND client_code='TEST-SAMPLE-CUSTOMER');
SET @scan_stage = (SELECT seq_no FROM badge_order_stage WHERE workorder_id=@scan_source
    AND workshop_code_snapshot='FORGEFLOW-N011' AND seq_no > 0);
INSERT INTO scan_guard VALUES (@scan_stage IS NOT NULL);
SET @scan_write = NOT EXISTS (SELECT 1 FROM pro_workorder WHERE workorder_code='SCAN-TEST-01');
INSERT INTO scan_guard VALUES (@scan_write OR EXISTS (
    SELECT 1 FROM pro_workorder w JOIN badge_order_flow f USING(workorder_id)
    WHERE w.workorder_code='SCAN-TEST-01' AND w.source_code='TEST-SAMPLE-V1'
      AND f.create_operation_id='team-fixture-v1:flow:scan-test'));

INSERT INTO pro_workorder (
    workorder_code, workorder_name, order_source, source_code, product_id, product_code,
    product_name, product_spc, unit_of_measure, unit_name, quantity, quantity_produced,
    quantity_changed, quantity_scheduled, client_id, client_code, client_name,
    request_date, parent_id, ancestors, status, remark, attr1, attr2, attr3, attr4,
    create_by, create_time, update_by, update_time
)
SELECT
    'SCAN-TEST-01', '扫码录入测试工单', order_source, source_code, product_id, product_code,
    product_name, product_spc, unit_of_measure, unit_name, quantity, 0,
    0, quantity_scheduled, client_id, client_code, client_name,
    NOW(), parent_id, ancestors, 'CONFIRMED', '扫码录入测试用', attr1, attr2, attr3, attr4,
    'system', NOW(), 'system', NOW()
FROM pro_workorder
WHERE workorder_id=@scan_source AND @scan_write;

SET @scan_workorder_id = (SELECT workorder_id FROM pro_workorder WHERE workorder_code='SCAN-TEST-01');

-- 建立工单流程，并写上与生产图稿一致的二维码载荷。
INSERT INTO badge_order_flow (
    workorder_id, flow_status, current_stage_id, qr_payload, create_operation_id,
    created_by, version, created_at, started_at, updated_at
)
SELECT
    @scan_workorder_id, 'ACTIVE', NULL,
    CONCAT('https://forgeflow.invalid/scan/upload?orderNo=SCAN-TEST-01'),
    'team-fixture-v1:flow:scan-test', 1, 0, NOW(), NOW(), NOW()
WHERE @scan_write;

SET @scan_flow_id = (SELECT flow_id FROM badge_order_flow WHERE workorder_id=@scan_workorder_id);

-- 复制工序流：把「上色」（FORGEFLOW-N011）置为待接收，其余前置工序已完成。
INSERT INTO badge_order_stage (
    flow_id, workorder_id, seq_no, workshop_id, workshop_code_snapshot, workshop_name_snapshot,
    workstation_id, stage_status, attempt_no, handed_off_at, received_at, completed_at,
    received_by, completed_by, updated_at
)
SELECT
    @scan_flow_id, @scan_workorder_id, s.seq_no, s.workshop_id, s.workshop_code_snapshot, s.workshop_name_snapshot,
    s.workstation_id,
    CASE
        WHEN s.workshop_code_snapshot = 'FORGEFLOW-N011' THEN 'WAIT_RECEIVE'
        WHEN s.seq_no < @scan_stage THEN 'DONE'
        ELSE 'BLOCKED'
    END,
    1, IF(s.seq_no<=@scan_stage,NOW(),NULL),
    IF(s.seq_no<@scan_stage,NOW(),NULL), IF(s.seq_no<@scan_stage,NOW(),NULL),
    IF(s.seq_no<@scan_stage,1,NULL), IF(s.seq_no<@scan_stage,1,NULL), NOW()
FROM badge_order_stage s
WHERE @scan_write AND s.workorder_id=@scan_source AND s.seq_no>0;

-- 把流程的当前工序指向待接收的上色工序。
UPDATE badge_order_flow
SET current_stage_id = (
    SELECT stage_id FROM badge_order_stage
    WHERE workorder_id = @scan_workorder_id AND workshop_code_snapshot = 'FORGEFLOW-N011'
)
WHERE @scan_write AND flow_id=@scan_flow_id;
DROP TEMPORARY TABLE scan_guard;

SELECT @scan_workorder_id AS scan_workorder_id, 'SCAN-TEST-01' AS workorder_code;
