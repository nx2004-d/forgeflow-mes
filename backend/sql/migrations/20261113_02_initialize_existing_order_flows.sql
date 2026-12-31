SET NAMES utf8mb4;

-- Initialize the existing imported orders with the enabled launch-schedule nodes.
-- The original order status and source data remain unchanged.
DROP PROCEDURE IF EXISTS forgeflow_initialize_existing_order_flows;
DELIMITER $$
CREATE PROCEDURE forgeflow_initialize_existing_order_flows()
BEGIN
 DECLARE v_orders BIGINT;
 DECLARE v_flows BIGINT;
 DECLARE EXIT HANDLER FOR SQLEXCEPTION BEGIN ROLLBACK; RESIGNAL; END;

 SELECT COUNT(*) INTO v_orders FROM pro_workorder;
 SELECT COUNT(*) INTO v_flows FROM badge_order_flow;
 IF v_orders = 0 THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='No orders found; review before initializing flows';
 END IF;
 IF v_flows <> 0 OR (SELECT COUNT(*) FROM badge_order_stage) <> 0 OR (SELECT COUNT(*) FROM badge_order_flow_event) <> 0 THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Flow tables are not empty; review before initializing existing orders';
 END IF;
 IF (SELECT COUNT(*) FROM md_workshop WHERE workshop_code LIKE 'FORGEFLOW-N%' AND enable_flag='Y') <> 13 THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Expected 13 enabled launch-schedule nodes';
 END IF;
 IF NOT EXISTS (SELECT 1 FROM sys_user WHERE user_id=1 AND status='0' AND del_flag='0') THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Built-in administrator is unavailable';
 END IF;

 START TRANSACTION;

 INSERT INTO badge_order_flow(
   workorder_id,flow_status,qr_payload,create_operation_id,created_by,version,
   created_at,started_at,updated_at,template_version
 )
 SELECT w.workorder_id,'ACTIVE',
   CONCAT('https://forgeflow.local/scan/upload?orderNo=',w.workorder_code),
   CONCAT('legacy-flow-20261113-',w.workorder_id),1,0,NOW(),NOW(),NOW(),'launch-schedule-1'
 FROM pro_workorder w;

 INSERT INTO badge_order_stage(
   flow_id,workorder_id,seq_no,workshop_id,workshop_code_snapshot,
   workshop_name_snapshot,stage_status,handed_off_at,updated_at
 )
 SELECT f.flow_id,f.workorder_id,n.seq_no,n.workshop_id,n.workshop_code,n.workshop_name,
   IF(n.seq_no=1,'WAIT_RECEIVE','BLOCKED'),IF(n.seq_no=1,NOW(),NULL),NOW()
 FROM badge_order_flow f
 CROSS JOIN (
   SELECT workshop_id,workshop_code,workshop_name,
          ROW_NUMBER() OVER (ORDER BY attr3,workshop_id) AS seq_no
   FROM md_workshop
   WHERE workshop_code LIKE 'FORGEFLOW-N%' AND enable_flag='Y'
 ) n;

 UPDATE badge_order_flow f
 JOIN badge_order_stage s ON s.flow_id=f.flow_id AND s.seq_no=1
 SET f.current_stage_id=s.stage_id;

 INSERT INTO badge_order_flow_event(
   flow_id,workorder_id,stage_id,event_type,attempt_no,from_status,to_status,
   actor_user_id,remark,operation_id,source,created_at
 )
 SELECT f.flow_id,f.workorder_id,NULL,'ORDER_CREATED',1,NULL,'CONFIRMED',1,
   '历史订单批量启用上线安排1节点',CONCAT('legacy-flow-20261113-',f.workorder_id,':created'),'SYSTEM',NOW()
 FROM badge_order_flow f;

 INSERT INTO badge_order_flow_event(
   flow_id,workorder_id,stage_id,event_type,attempt_no,from_status,to_status,
   actor_user_id,remark,operation_id,source,created_at
 )
 SELECT f.flow_id,f.workorder_id,NULL,'FLOW_STARTED',1,'CONFIRMED','ACTIVE',1,
   '历史订单批量启用上线安排1节点',CONCAT('legacy-flow-20261113-',f.workorder_id,':started'),'SYSTEM',NOW()
 FROM badge_order_flow f;

 INSERT INTO badge_order_flow_event(
   flow_id,workorder_id,stage_id,event_type,attempt_no,from_status,to_status,
   actor_user_id,remark,operation_id,source,created_at
 )
 SELECT f.flow_id,f.workorder_id,s.stage_id,'HANDOFF_READY',1,NULL,'WAIT_RECEIVE',1,
   '历史订单批量启用上线安排1节点',CONCAT('legacy-flow-20261113-',f.workorder_id,':handoff'),'SYSTEM',NOW()
 FROM badge_order_flow f
 JOIN badge_order_stage s ON s.flow_id=f.flow_id AND s.seq_no=1;

 COMMIT;
END$$
DELIMITER ;
CALL forgeflow_initialize_existing_order_flows();
DROP PROCEDURE forgeflow_initialize_existing_order_flows;
