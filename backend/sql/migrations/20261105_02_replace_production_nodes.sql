SET NAMES utf8mb4;

-- One-time cutover. Run during a write-free maintenance window after a verified backup.
-- Old stage rows are retained with negative sequence numbers for their existing event links.
-- Existing orders must still be entirely unstarted; otherwise the migration aborts.
DROP PROCEDURE IF EXISTS forgeflow_replace_production_nodes;
DELIMITER $$
CREATE PROCEDURE forgeflow_replace_production_nodes()
BEGIN
 DECLARE EXIT HANDLER FOR SQLEXCEPTION BEGIN ROLLBACK; RESIGNAL; END;
 START TRANSACTION;
 IF (SELECT COUNT(*) FROM md_workshop WHERE workshop_id IN (211,212,213,216) AND enable_flag='Y') <> 4
    OR (SELECT COUNT(*) FROM md_workshop WHERE enable_flag='Y') <> 4
    OR EXISTS (SELECT 1 FROM md_workshop WHERE workshop_code LIKE 'FORGEFLOW-N%')
    OR EXISTS (SELECT 1 FROM badge_order_flow WHERE flow_status <> 'ACTIVE')
    OR EXISTS (SELECT 1 FROM badge_order_stage WHERE seq_no<=0 OR workshop_id NOT IN (211,212,213,216)
       OR stage_status NOT IN ('WAIT_RECEIVE','BLOCKED') OR received_at IS NOT NULL OR completed_at IS NOT NULL)
    OR EXISTS (SELECT 1 FROM badge_order_flow f WHERE (SELECT COUNT(*) FROM badge_order_stage s WHERE s.flow_id=f.flow_id)<>4
       OR NOT EXISTS (SELECT 1 FROM badge_order_stage s WHERE s.stage_id=f.current_stage_id AND s.flow_id=f.flow_id AND s.seq_no=1 AND s.stage_status='WAIT_RECEIVE'))
 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Production flow changed: cutover requires review'; END IF;

 INSERT INTO md_workshop(workshop_code,workshop_name,enable_flag,attr3,remark,create_by,create_time) VALUES
 ('FORGEFLOW-N001','黑白稿','Y',10,'上线优先级 1','migration',NOW()),
 ('FORGEFLOW-N002','模具照片','Y',20,'上线优先级 1','migration',NOW()),
 ('FORGEFLOW-N003','锌合金胚','N',30,'上线优先级 2','migration',NOW()),
 ('FORGEFLOW-N004','冲压过程','N',40,'上线优先级 3','migration',NOW()),
 ('FORGEFLOW-N005','冲压品检','Y',50,'上线优先级 1','migration',NOW()),
 ('FORGEFLOW-N006','抛光','N',60,'上线优先级 3','migration',NOW()),
 ('FORGEFLOW-N007','磨石','N',70,'上线优先级 3','migration',NOW()),
 ('FORGEFLOW-N008','电镀前','Y',80,'上线优先级 1','migration',NOW()),
 ('FORGEFLOW-N009','电镀后','Y',90,'上线优先级 1','migration',NOW()),
 ('FORGEFLOW-N010','胚子清洗','N',100,'上线优先级 2','migration',NOW()),
 ('FORGEFLOW-N011','上色过程','Y',110,'上线优先级 1','migration',NOW()),
 ('FORGEFLOW-N012','加主剂','N',120,'上线优先级 3','migration',NOW()),
 ('FORGEFLOW-N013','上色打样过程','Y',130,'上线优先级 1','migration',NOW()),
 ('FORGEFLOW-N014','上色打样样品','Y',140,'上线优先级 1','migration',NOW()),
 ('FORGEFLOW-N015','印刷样品','Y',150,'上线优先级 1','migration',NOW()),
 ('FORGEFLOW-N016','去印刷','Y',160,'上线优先级 1','migration',NOW()),
 ('FORGEFLOW-N017','印刷回','Y',170,'上线优先级 1','migration',NOW()),
 ('FORGEFLOW-N018','大货照片','Y',180,'上线优先级 1','migration',NOW()),
 ('FORGEFLOW-N019','电镀品检','N',190,'上线优先级 2','migration',NOW()),
 ('FORGEFLOW-N020','包装品检','Y',200,'上线优先级 1','migration',NOW()),
 ('FORGEFLOW-N021','出货','N',210,'上线优先级 2','migration',NOW()),
 ('FORGEFLOW-N022','入UV','N',220,'上线优先级 2','migration',NOW()),
 ('FORGEFLOW-N023','UV打印','N',230,'上线优先级 2','migration',NOW()),
 ('FORGEFLOW-N024','出UV','N',240,'上线优先级 2','migration',NOW());
 UPDATE md_workshop SET enable_flag='N',attr1='RETIRED_FLOW',update_by='migration',update_time=NOW() WHERE workshop_id IN (211,212,213,216);
 UPDATE badge_order_stage SET seq_no=-seq_no WHERE seq_no>0;
 INSERT INTO badge_order_stage(flow_id,workorder_id,seq_no,workshop_id,workshop_code_snapshot,workshop_name_snapshot,stage_status,handed_off_at,updated_at)
 SELECT f.flow_id,f.workorder_id,n.seq_no,n.workshop_id,n.workshop_code,n.workshop_name,
        IF(n.seq_no=1,'WAIT_RECEIVE','BLOCKED'),IF(n.seq_no=1,NOW(),NULL),NOW()
 FROM badge_order_flow f CROSS JOIN
  (SELECT workshop_id,workshop_code,workshop_name,ROW_NUMBER() OVER (ORDER BY attr3,workshop_id) seq_no
   FROM md_workshop WHERE workshop_code LIKE 'FORGEFLOW-N%' AND enable_flag='Y') n;
 UPDATE badge_order_flow f JOIN badge_order_stage s ON s.flow_id=f.flow_id AND s.seq_no=1
 SET f.current_stage_id=s.stage_id,f.version=f.version+1,f.updated_at=NOW();
 INSERT INTO badge_order_flow_event(flow_id,workorder_id,stage_id,event_type,attempt_no,to_status,actor_user_id,remark,operation_id,source,created_at)
 SELECT flow_id,workorder_id,current_stage_id,'FLOW_RECONFIGURED',1,'WAIT_RECEIVE',NULL,'旧工序已归档，改用新生产节点','node-cutover-20261105','SYSTEM',NOW()
 FROM badge_order_flow;
 COMMIT;
END$$
DELIMITER ;
CALL forgeflow_replace_production_nodes();
DROP PROCEDURE forgeflow_replace_production_nodes;
