SET NAMES utf8mb4;

-- Run in a write-free maintenance window after a verified backup.
DROP PROCEDURE IF EXISTS forgeflow_retire_legacy_nodes;
DELIMITER $$
CREATE PROCEDURE forgeflow_retire_legacy_nodes()
BEGIN
 DECLARE v_mould BIGINT;
 DECLARE v_now DATETIME DEFAULT NOW();
 DECLARE EXIT HANDLER FOR SQLEXCEPTION BEGIN ROLLBACK; RESIGNAL; END;
 START TRANSACTION;

 IF (SELECT COUNT(*) FROM md_workshop WHERE workshop_code='FORGEFLOW-N002') <> 1 THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Expected one FORGEFLOW-N002 workshop';
 END IF;
 SELECT workshop_id INTO v_mould FROM md_workshop WHERE workshop_code='FORGEFLOW-N002';

 DROP TEMPORARY TABLE IF EXISTS cutover_stage;
 CREATE TEMPORARY TABLE cutover_stage AS
 SELECT s.stage_id,s.flow_id,s.seq_no AS old_seq,s.stage_status,
        s.workshop_id=v_mould AS is_mould,
        (s.workshop_id<>v_mould AND (s.workshop_code_snapshot='FORGEFLOW-N001'
         OR s.workshop_name_snapshot IN ('待接单','黑白稿','圆模比对','圆模对比')
         OR COALESCE(w.workshop_code='FORGEFLOW-N001'
         OR w.workshop_name IN ('待接单','黑白稿','圆模比对','圆模对比'),0))) AS retired
 FROM badge_order_stage s LEFT JOIN md_workshop w ON w.workshop_id=s.workshop_id
 WHERE s.seq_no>0;

 DROP TEMPORARY TABLE IF EXISTS cutover_flow;
 CREATE TEMPORARY TABLE cutover_flow AS
 SELECT f.flow_id,f.workorder_id,f.current_stage_id AS old_current,
        MAX(IF(s.retired=1 AND s.stage_id=f.current_stage_id,s.stage_status,NULL)) AS old_status,
        MAX(IF(s.is_mould=1,s.stage_id,NULL)) AS mould_stage,
        MAX(IF(s.is_mould=1,s.stage_status,NULL)) AS mould_status,
        COUNT(IF(s.is_mould=1,1,NULL)) AS mould_count,
        FLOOR(100*SUM(s.stage_status IN ('DONE','SKIPPED'))/COUNT(*)) AS old_progress
 FROM badge_order_flow f JOIN cutover_stage s ON s.flow_id=f.flow_id
 GROUP BY f.flow_id,f.workorder_id,f.current_stage_id
 HAVING SUM(s.retired)>0;

 IF EXISTS (SELECT 1 FROM cutover_flow WHERE mould_count<>1
             OR (old_status IS NOT NULL AND mould_status NOT IN ('BLOCKED','WAIT_RECEIVE')))
 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Conflicting stages on affected orders; review before cutover'; END IF;
 IF EXISTS (SELECT 1 FROM cutover_stage s JOIN cutover_flow c ON c.flow_id=s.flow_id
            WHERE c.old_status IS NOT NULL AND s.retired=0 AND s.is_mould=0 AND s.stage_status<>'BLOCKED')
 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='A migrated order has a later stage already started'; END IF;

 DROP TEMPORARY TABLE IF EXISTS cutover_sequence;
 CREATE TEMPORARY TABLE cutover_sequence AS
 SELECT s.stage_id,s.retired,
   ROW_NUMBER() OVER(PARTITION BY s.flow_id,s.retired ORDER BY s.is_mould DESC,s.old_seq) AS new_seq,
   COALESCE(a.min_seq,0)-s.old_seq AS archive_seq
 FROM cutover_stage s JOIN cutover_flow c ON c.flow_id=s.flow_id
 LEFT JOIN (SELECT flow_id,MIN(seq_no) AS min_seq FROM badge_order_stage WHERE seq_no<0 GROUP BY flow_id) a
 ON a.flow_id=s.flow_id;

 UPDATE badge_order_stage s JOIN cutover_sequence n ON n.stage_id=s.stage_id
 SET s.seq_no=n.archive_seq,s.updated_at=v_now;
 UPDATE badge_order_stage s JOIN cutover_sequence n ON n.stage_id=s.stage_id
 SET s.seq_no=n.new_seq WHERE n.retired=0;

 UPDATE badge_order_stage s JOIN cutover_flow c ON c.mould_stage=s.stage_id
 SET s.stage_status='WAIT_RECEIVE',s.handed_off_at=v_now,s.updated_at=v_now
 WHERE c.old_status IS NOT NULL;
 UPDATE badge_order_flow f JOIN cutover_flow c ON c.flow_id=f.flow_id
 SET f.current_stage_id=IF(c.old_status IS NOT NULL,c.mould_stage,f.current_stage_id),
     f.flow_status=IF(c.old_status IS NOT NULL,'ACTIVE',f.flow_status),
     f.version=f.version+1,f.updated_at=v_now;
 
 INSERT INTO badge_order_flow_event(flow_id,workorder_id,stage_id,event_type,attempt_no,from_status,to_status,remark,operation_id,source,created_at)
 SELECT c.flow_id,c.workorder_id,f.current_stage_id,'FLOW_RECONFIGURED',n.attempt_no,o.stage_status,n.stage_status,
   CONCAT('流程工序调整，原工序：',COALESCE(o.workshop_name_snapshot,'—'),'，新工序：',
          COALESCE(n.workshop_name_snapshot,'—'),'，总进度：',c.old_progress,'% → ',p.new_progress,'%'),
   CONCAT('flow-node-cutover-20261123-',c.flow_id),'SYSTEM',v_now
 FROM cutover_flow c JOIN badge_order_flow f ON f.flow_id=c.flow_id
 LEFT JOIN badge_order_stage o ON o.stage_id=c.old_current
 LEFT JOIN badge_order_stage n ON n.stage_id=f.current_stage_id
 JOIN (SELECT flow_id,FLOOR(100*SUM(stage_status IN ('DONE','SKIPPED'))/COUNT(*)) AS new_progress
       FROM badge_order_stage WHERE seq_no>0 GROUP BY flow_id) p ON p.flow_id=c.flow_id;

 UPDATE md_workshop SET enable_flag='N',attr1='RETIRED_FLOW',update_by='migration',update_time=v_now
 WHERE workshop_id<>v_mould AND (workshop_code='FORGEFLOW-N001'
       OR workshop_name IN ('待接单','黑白稿','圆模比对','圆模对比'))
       AND (enable_flag<>'N' OR NOT (attr1 <=> 'RETIRED_FLOW'));
 UPDATE md_workshop SET enable_flag='Y',attr3=1,update_by='migration',update_time=v_now
 WHERE workshop_id=v_mould AND (enable_flag<>'Y' OR NOT (attr3 <=> 1));

 DROP TEMPORARY TABLE IF EXISTS cutover_menu;
 CREATE TEMPORARY TABLE cutover_menu AS
 WITH RECURSIVE removed AS (
   SELECT menu_id FROM sys_menu WHERE menu_name IN ('圆模比对','圆模对比') OR path IN ('mould-review','/mould-review')
   UNION DISTINCT SELECT m.menu_id FROM sys_menu m JOIN removed r ON m.parent_id=r.menu_id
 ) SELECT menu_id FROM removed;
 DELETE rm FROM sys_role_menu rm JOIN cutover_menu m ON m.menu_id=rm.menu_id;
 DELETE sm FROM sys_menu sm JOIN cutover_menu m ON m.menu_id=sm.menu_id;

 IF EXISTS (SELECT 1 FROM cutover_flow c JOIN badge_order_flow f ON f.flow_id=c.flow_id
            JOIN badge_order_stage s ON s.stage_id=c.mould_stage
            WHERE s.seq_no<>1 OR (c.old_status IS NOT NULL AND
              (NOT (f.current_stage_id <=> c.mould_stage) OR s.stage_status<>'WAIT_RECEIVE')))
 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Cutover postcondition failed'; END IF;
 COMMIT;

 SELECT COUNT(*) AS resequenced_orders,COUNT(old_status) AS moved_to_mould_photos FROM cutover_flow;
 SELECT w.serial_no,w.workorder_code,c.old_current,f.current_stage_id AS new_current,
        c.old_status AS moved_from,e.from_status,e.to_status,e.remark
 FROM cutover_flow c JOIN pro_workorder w ON w.workorder_id=c.workorder_id
 JOIN badge_order_flow f ON f.flow_id=c.flow_id
 JOIN badge_order_flow_event e ON e.workorder_id=c.workorder_id
   AND e.operation_id=CONCAT('flow-node-cutover-20261123-',c.flow_id)
 ORDER BY w.serial_no,w.workorder_id;
END$$
DELIMITER ;
CALL forgeflow_retire_legacy_nodes();
DROP PROCEDURE forgeflow_retire_legacy_nodes;
