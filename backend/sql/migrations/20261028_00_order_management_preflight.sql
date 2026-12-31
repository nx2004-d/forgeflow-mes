-- Read-only preflight. Confirm target database identity before applying the additive migration.
SELECT DATABASE() AS target_database,VERSION() AS mysql_version;
SELECT table_name,engine FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name IN ('pro_workorder','badge_order_flow','badge_order_stage','badge_order_flow_event');
SELECT COUNT(*) AS existing_orders,MAX(workorder_id) AS max_internal_id FROM pro_workorder;
SELECT rule_id,rule_code FROM sys_auto_code_rule WHERE rule_code='WORKORDER_CODE';
SELECT COUNT(*) AS orphan_flows FROM badge_order_flow f LEFT JOIN pro_workorder w ON w.workorder_id=f.workorder_id WHERE w.workorder_id IS NULL;
SELECT column_name,column_type FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pro_workorder' AND column_name IN ('serial_no','design_no','data_version');
-- No UPDATE/DELETE/INSERT, renumbering, migration runner or production connection.
