SET NAMES utf8mb4;

-- Restore artwork as a production stage without moving orders backwards.
DROP PROCEDURE IF EXISTS forgeflow_restore_artwork_stage;
DELIMITER $$
CREATE PROCEDURE forgeflow_restore_artwork_stage()
BEGIN
 DECLARE v_artwork BIGINT;
 DECLARE v_now DATETIME DEFAULT NOW();
 DECLARE EXIT HANDLER FOR SQLEXCEPTION BEGIN ROLLBACK; RESIGNAL; END;
 START TRANSACTION;
 IF (SELECT COUNT(*) FROM md_workshop WHERE workshop_code='FORGEFLOW-N001')<>1
    OR (SELECT COUNT(*) FROM md_workshop WHERE workshop_code='FORGEFLOW-N002' AND enable_flag='Y')<>1
 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Required artwork or mould-photo workshop is missing or duplicated'; END IF;
 SELECT workshop_id INTO v_artwork FROM md_workshop WHERE workshop_code='FORGEFLOW-N001';
 UPDATE md_workshop SET enable_flag='Y',attr1=NULL,attr3=10,update_by='migration',update_time=v_now
 WHERE workshop_id=v_artwork AND (enable_flag<>'Y' OR attr1 IS NOT NULL OR NOT (attr3 <=> 10));
 UPDATE md_workshop SET attr3=20,update_by='migration',update_time=v_now
 WHERE workshop_code='FORGEFLOW-N002' AND NOT (attr3 <=> 20);

 DROP TEMPORARY TABLE IF EXISTS restore_artwork_flow;
 CREATE TEMPORARY TABLE restore_artwork_flow AS
 SELECT f.flow_id,f.workorder_id,f.current_stage_id,f.flow_status,
        MAX(IF(s.workshop_code_snapshot='FORGEFLOW-N001' AND s.seq_no<0,s.stage_id,NULL)) AS saved_stage_id,
        MAX(IF(s.workshop_code_snapshot='FORGEFLOW-N001' AND s.seq_no<0,s.stage_status,NULL)) AS saved_status,
        COUNT(IF(s.workshop_code_snapshot='FORGEFLOW-N001' AND s.seq_no<0,1,NULL)) AS saved_count
 FROM badge_order_flow f
 JOIN badge_order_stage s ON s.flow_id=f.flow_id
 GROUP BY f.flow_id,f.workorder_id,f.current_stage_id,f.flow_status
 HAVING SUM(s.seq_no>0 AND s.workshop_code_snapshot='FORGEFLOW-N001')=0
    AND SUM(s.seq_no=1 AND s.workshop_code_snapshot='FORGEFLOW-N002')=1;
 IF EXISTS (SELECT 1 FROM restore_artwork_flow WHERE saved_count>1 OR
       (saved_status IS NOT NULL AND saved_status NOT IN ('WAIT_RECEIVE','BLOCKED','DONE','SKIPPED','HISTORICAL_UNKNOWN')))
 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Conflicting archived artwork stages'; END IF;
 IF EXISTS (SELECT 1 FROM badge_order_stage WHERE seq_no>=100000)
 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Stage sequence outside supported range'; END IF;

 UPDATE badge_order_stage s JOIN restore_artwork_flow f ON f.flow_id=s.flow_id
 SET s.seq_no=s.seq_no+100000 WHERE s.seq_no>0;
 UPDATE badge_order_stage s JOIN restore_artwork_flow f ON f.flow_id=s.flow_id
 SET s.seq_no=s.seq_no-99999 WHERE s.seq_no>=100000;

 UPDATE badge_order_stage s JOIN restore_artwork_flow f ON f.saved_stage_id=s.stage_id
 SET s.seq_no=1,
     s.stage_status=IF(s.stage_status IN ('WAIT_RECEIVE','BLOCKED'),'SKIPPED',s.stage_status),
     s.updated_at=v_now;
 INSERT INTO badge_order_stage(flow_id,workorder_id,seq_no,workshop_id,workshop_code_snapshot,
     workshop_name_snapshot,stage_status,updated_at)
 SELECT f.flow_id,f.workorder_id,1,w.workshop_id,w.workshop_code,w.workshop_name,'SKIPPED',v_now
 FROM restore_artwork_flow f JOIN md_workshop w ON w.workshop_id=v_artwork
 WHERE f.saved_stage_id IS NULL;

 UPDATE badge_order_flow f JOIN restore_artwork_flow r ON r.flow_id=f.flow_id
 SET f.version=f.version+1,f.updated_at=v_now;
 INSERT INTO badge_order_flow_event(flow_id,workorder_id,stage_id,event_type,attempt_no,from_status,to_status,
     remark,operation_id,source,created_at)
 SELECT r.flow_id,r.workorder_id,s.stage_id,
        IF(s.stage_status='SKIPPED' AND (r.saved_status IS NULL OR r.saved_status<>'SKIPPED'),'STAGE_SKIPPED','FLOW_RECONFIGURED'),
        s.attempt_no,r.saved_status,s.stage_status,
        IF(s.stage_status='SKIPPED' AND (r.saved_status IS NULL OR r.saved_status<>'SKIPPED'),
           '恢复黑白稿工序。此订单已进入模具照片或后续工序，黑白稿标记为跳过。',
           '恢复黑白稿工序，原状态及当前工序保持不变。'),
        CONCAT('artwork-stage-restore-20261123-',r.flow_id),'SYSTEM',v_now
 FROM restore_artwork_flow r JOIN badge_order_stage s ON s.flow_id=r.flow_id AND s.seq_no=1;

 IF EXISTS (SELECT 1 FROM restore_artwork_flow r JOIN badge_order_flow f ON f.flow_id=r.flow_id
            LEFT JOIN badge_order_stage a ON a.flow_id=r.flow_id AND a.seq_no=1
            LEFT JOIN badge_order_stage m ON m.flow_id=r.flow_id AND m.seq_no=2
            WHERE NOT (f.current_stage_id <=> r.current_stage_id) OR f.flow_status<>r.flow_status
               OR NOT (a.workshop_code_snapshot <=> 'FORGEFLOW-N001') OR NOT (m.workshop_code_snapshot <=> 'FORGEFLOW-N002'))
 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Restored flow does not match its original current stage'; END IF;
 COMMIT;
 SELECT COUNT(*) AS restored_orders,COUNT(saved_stage_id) AS recovered_original,
        SUM(CASE WHEN saved_stage_id IS NULL THEN 1 ELSE 0 END) AS added_skip_for_already_started
 FROM restore_artwork_flow;
 SELECT w.serial_no,r.saved_status,s.stage_status,r.current_stage_id AS previous_current_stage_id,
        f.current_stage_id AS current_stage_id
 FROM restore_artwork_flow r JOIN pro_workorder w ON w.workorder_id=r.workorder_id
 JOIN badge_order_flow f ON f.flow_id=r.flow_id JOIN badge_order_stage s ON s.flow_id=r.flow_id AND s.seq_no=1
 ORDER BY w.serial_no;
END$$
DELIMITER ;
CALL forgeflow_restore_artwork_stage();
DROP PROCEDURE forgeflow_restore_artwork_stage;
