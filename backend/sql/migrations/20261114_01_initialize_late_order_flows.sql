SET NAMES utf8mb4;

-- Initialize orders imported after the first historical flow backfill.
-- Existing flow rows are preserved and only orders without a flow are added.
DROP PROCEDURE IF EXISTS forgeflow_initialize_late_order_flows;
DELIMITER $$
CREATE PROCEDURE forgeflow_initialize_late_order_flows()
BEGIN
 DECLARE v_missing BIGINT;
 DECLARE EXIT HANDLER FOR SQLEXCEPTION BEGIN ROLLBACK; RESIGNAL; END;
 SELECT COUNT(*) INTO v_missing FROM pro_workorder w LEFT JOIN badge_order_flow f ON f.workorder_id=w.workorder_id WHERE f.workorder_id IS NULL;
 IF (SELECT COUNT(*) FROM md_workshop WHERE workshop_code LIKE 'FORGEFLOW-N%' AND enable_flag='Y') <> 13 THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Expected 13 enabled launch-schedule nodes';
 END IF;
 IF v_missing = 0 THEN
  DROP TEMPORARY TABLE IF EXISTS forgeflow_late_flow_ids;
 ELSE
  START TRANSACTION;
  CREATE TEMPORARY TABLE forgeflow_late_flow_ids(workorder_id BIGINT PRIMARY KEY,flow_id BIGINT NOT NULL);
  INSERT INTO badge_order_flow(workorder_id,flow_status,qr_payload,create_operation_id,created_by,version,created_at,started_at,updated_at,template_version)
  SELECT w.workorder_id,'ACTIVE',CONCAT('https://forgeflow.local/scan/upload?orderNo=',w.workorder_code),CONCAT('legacy-flow-20261114-',w.workorder_id),1,0,NOW(),NOW(),NOW(),'launch-schedule-1'
  FROM pro_workorder w LEFT JOIN badge_order_flow f ON f.workorder_id=w.workorder_id WHERE f.workorder_id IS NULL;
  INSERT INTO forgeflow_late_flow_ids(workorder_id,flow_id) SELECT workorder_id,flow_id FROM badge_order_flow WHERE create_operation_id LIKE 'legacy-flow-20261114-%';
  INSERT INTO badge_order_stage(flow_id,workorder_id,seq_no,workshop_id,workshop_code_snapshot,workshop_name_snapshot,stage_status,handed_off_at,updated_at)
  SELECT f.flow_id,f.workorder_id,n.seq_no,n.workshop_id,n.workshop_code,n.workshop_name,IF(n.seq_no=1,'WAIT_RECEIVE','BLOCKED'),IF(n.seq_no=1,NOW(),NULL),NOW()
  FROM badge_order_flow f JOIN forgeflow_late_flow_ids x ON x.flow_id=f.flow_id CROSS JOIN (
    SELECT workshop_id,workshop_code,workshop_name,ROW_NUMBER() OVER (ORDER BY attr3,workshop_id) seq_no
    FROM md_workshop WHERE workshop_code LIKE 'FORGEFLOW-N%' AND enable_flag='Y'
  ) n;
  UPDATE badge_order_flow f JOIN badge_order_stage s ON s.flow_id=f.flow_id AND s.seq_no=1 JOIN forgeflow_late_flow_ids x ON x.flow_id=f.flow_id SET f.current_stage_id=s.stage_id;
  INSERT INTO badge_order_flow_event(flow_id,workorder_id,stage_id,event_type,attempt_no,from_status,to_status,actor_user_id,remark,operation_id,source,created_at)
  SELECT f.flow_id,f.workorder_id,NULL,'ORDER_CREATED',1,NULL,'CONFIRMED',1,'历史订单补充启用上线安排1节点',CONCAT('legacy-flow-20261114-',f.workorder_id,':created'),'SYSTEM',NOW() FROM badge_order_flow f JOIN forgeflow_late_flow_ids x ON x.flow_id=f.flow_id;
  INSERT INTO badge_order_flow_event(flow_id,workorder_id,stage_id,event_type,attempt_no,from_status,to_status,actor_user_id,remark,operation_id,source,created_at)
  SELECT f.flow_id,f.workorder_id,NULL,'FLOW_STARTED',1,'CONFIRMED','ACTIVE',1,'历史订单补充启用上线安排1节点',CONCAT('legacy-flow-20261114-',f.workorder_id,':started'),'SYSTEM',NOW() FROM badge_order_flow f JOIN forgeflow_late_flow_ids x ON x.flow_id=f.flow_id;
  INSERT INTO badge_order_flow_event(flow_id,workorder_id,stage_id,event_type,attempt_no,from_status,to_status,actor_user_id,remark,operation_id,source,created_at)
  SELECT f.flow_id,f.workorder_id,s.stage_id,'HANDOFF_READY',1,NULL,'WAIT_RECEIVE',1,'历史订单补充启用上线安排1节点',CONCAT('legacy-flow-20261114-',f.workorder_id,':handoff'),'SYSTEM',NOW()
  FROM badge_order_flow f JOIN forgeflow_late_flow_ids x ON x.flow_id=f.flow_id JOIN badge_order_stage s ON s.flow_id=f.flow_id AND s.seq_no=1;
  DROP TEMPORARY TABLE forgeflow_late_flow_ids;
  COMMIT;
 END IF;
END$$
DELIMITER ;
CALL forgeflow_initialize_late_order_flows();
DROP PROCEDURE forgeflow_initialize_late_order_flows;
