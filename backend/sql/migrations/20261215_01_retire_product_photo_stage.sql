-- Run with the mysql client in a write-free maintenance window after a verified backup.
-- Keep stage IDs, photographs, receipts and movements. Only positive seq_no values form the route.
SET NAMES utf8mb4;
DROP PROCEDURE IF EXISTS forgeflow_retire_product_photo_stage;
DELIMITER $$
CREATE PROCEDURE forgeflow_retire_product_photo_stage()
SQL SECURITY INVOKER
BEGIN
    DECLARE v_now DATETIME DEFAULT NOW();
    DECLARE v_order BIGINT;
    DECLARE v_message VARCHAR(128);
    DECLARE EXIT HANDLER FOR SQLEXCEPTION BEGIN ROLLBACK; RESIGNAL; END;

    DROP TEMPORARY TABLE IF EXISTS forgeflow_n018_cutover;
    CREATE TEMPORARY TABLE forgeflow_n018_cutover (
        flow_id BIGINT PRIMARY KEY, workorder_id BIGINT NOT NULL,
        photo_id BIGINT NOT NULL, photo_seq INT NOT NULL, archive_seq INT NOT NULL,
        move_current BOOLEAN NOT NULL, next_id BIGINT NULL
    );
    START TRANSACTION;
    UPDATE md_workshop
    SET enable_flag='N', attr1='RETIRED_FLOW', update_by='migration', update_time=v_now
    WHERE workshop_code='FORGEFLOW-N018' AND NOT (enable_flag <=> 'N' AND attr1 <=> 'RETIRED_FLOW');

    INSERT INTO forgeflow_n018_cutover
    SELECT f.flow_id, f.workorder_id, s.stage_id, s.seq_no,
        (SELECT LEAST(0,MIN(a.seq_no))-1 FROM badge_order_stage a WHERE a.flow_id=f.flow_id),
        f.current_stage_id <=> s.stage_id, n.stage_id
    FROM badge_order_flow f
    JOIN pro_workorder w ON w.workorder_id=f.workorder_id
    JOIN badge_order_stage s ON s.flow_id=f.flow_id AND s.workorder_id=f.workorder_id
    LEFT JOIN badge_order_stage n ON n.flow_id=f.flow_id AND n.workorder_id=f.workorder_id AND n.seq_no=s.seq_no+1
    WHERE s.workshop_code_snapshot='FORGEFLOW-N018' AND s.seq_no>0
      AND f.flow_status IN ('ACTIVE','ON_HOLD','WAIT_CLOSE') AND f.closed_at IS NULL
      AND COALESCE(w.status,'') NOT IN ('FINISHED','CANCELED')
    FOR UPDATE;

    -- A real receipt cannot be reassigned to a different department. Resolve live disputes first.
    SELECT MIN(c.workorder_id) INTO v_order
    FROM forgeflow_n018_cutover c
    JOIN mes_stage_exception_case x ON x.workorder_id=c.workorder_id
        AND (x.source_stage_id=c.photo_id OR x.target_stage_id=c.photo_id)
    JOIN badge_order_stage t ON t.stage_id=x.target_stage_id AND t.attempt_no=x.target_attempt_no
    WHERE x.status='PENDING'
       OR EXISTS (SELECT 1 FROM mes_stage_delivery_correction d WHERE d.case_id=x.case_id AND d.status='PENDING')
       OR (x.kind='EXCEPTION' AND x.status='REJECTED' AND NOT EXISTS (
            SELECT 1 FROM mes_stage_exception_case r WHERE r.workorder_id=x.workorder_id
            AND r.target_stage_id=x.target_stage_id AND r.target_attempt_no=x.target_attempt_no
            AND r.kind='EXCEPTION' AND r.original_reference=x.original_reference
            AND r.case_id>x.case_id AND r.status='APPROVED'));
    IF v_order IS NOT NULL THEN
        SET v_message=CONCAT('N018 工单 ',v_order,' 请先由原交接双方处理异常实收、驳回补报或待确认更正');
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT=v_message;
    END IF;

    SELECT MIN(c.workorder_id) INTO v_order
    FROM forgeflow_n018_cutover c
    WHERE EXISTS (SELECT 1 FROM mes_plating_route_confirmation r JOIN badge_order_stage p ON p.stage_id=r.stage_id
                  WHERE r.next_stage_id=c.photo_id AND p.stage_status NOT IN ('DONE','SKIPPED'))
       OR EXISTS (SELECT 1 FROM mes_plating_handoff h LEFT JOIN mes_plating_correction d ON d.handoff_id=h.handoff_id
                  WHERE h.next_stage_id=c.photo_id
                  AND (h.status IN ('PENDING_CONFIRM','PARTIAL_CONFIRM') OR d.status='PENDING_RECEIVER'));
    IF v_order IS NOT NULL THEN
        SET v_message=CONCAT('N018 工单 ',v_order,' 请先由电镀主管核对已指定的接收工序及未结交接');
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT=v_message;
    END IF;

    -- Do not approve rework, guess a missing destination or overwrite an existing packaging receipt.
    SELECT MIN(c.workorder_id) INTO v_order
    FROM forgeflow_n018_cutover c JOIN badge_order_flow f ON f.flow_id=c.flow_id
    JOIN badge_order_stage s ON s.stage_id=c.photo_id
    LEFT JOIN badge_order_stage n ON n.stage_id=c.next_id
    LEFT JOIN md_workshop m ON m.workshop_id=n.workshop_id AND m.enable_flag='Y' AND m.workshop_code='FORGEFLOW-N020'
    WHERE (NOT c.move_current AND s.stage_status NOT IN ('BLOCKED','DONE','SKIPPED'))
       OR (c.move_current AND (f.flow_status<>'ACTIVE' OR s.stage_status NOT IN ('WAIT_RECEIVE','IN_PROGRESS')
           OR m.workshop_id IS NULL OR n.workshop_code_snapshot<>'FORGEFLOW-N020' OR n.stage_status<>'BLOCKED'
           OR n.received_at IS NOT NULL OR n.completed_at IS NOT NULL OR n.received_by IS NOT NULL OR n.completed_by IS NOT NULL
           OR EXISTS (SELECT 1 FROM badge_order_stage p WHERE p.flow_id=c.flow_id AND p.seq_no>0 AND p.seq_no<c.photo_seq
                      AND p.stage_status NOT IN ('DONE','SKIPPED')
                      AND NOT (p.seq_no=1 AND p.workshop_code_snapshot='FORGEFLOW-N001' AND p.stage_status='HISTORICAL_UNKNOWN'))));
    IF v_order IS NOT NULL THEN
        SET v_message=CONCAT('N018 工单 ',v_order,' 请主管核对返工、上游完工状态和包装品检接收工序');
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT=v_message;
    END IF;

    -- Mirror the quantity check for an exception receipt on the retiring stage.
    SELECT MIN(CONCAT('N018 工单 ',q.workorder_id,' 已确认实收 ',q.receipts,' 件，订单 ',q.planned,' 件，请先核对交接'))
    INTO v_message FROM (
        SELECT c.workorder_id,CAST(w.quantity AS SIGNED) AS planned,
            SUM(IF(x.status='APPROVED',x.quantity,0)) AS receipts
        FROM forgeflow_n018_cutover c JOIN pro_workorder w ON w.workorder_id=c.workorder_id
        JOIN badge_order_stage s ON s.stage_id=c.photo_id
        JOIN mes_stage_exception_case x ON x.workorder_id=c.workorder_id AND x.target_stage_id=s.stage_id
            AND x.target_attempt_no=s.attempt_no AND x.kind IN ('EXCEPTION','DELIVERY')
        WHERE c.move_current
        GROUP BY c.workorder_id,w.quantity HAVING SUM(x.kind='EXCEPTION')>0 AND receipts<>planned
    ) q;
    IF v_message IS NOT NULL THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT=v_message;
    END IF;

    -- Compare only actual movements from the current attempts. Older orders may have no movement ledger.
    SELECT MIN(CONCAT('N018 工单 ',q.workorder_id,' 请印刷核对送出 ',q.sent,' 件与回厂 ',q.returned,' 件'))
    INTO v_message FROM (
        SELECT c.workorder_id,
            SUM(IF(s.workshop_code_snapshot='FORGEFLOW-N016',m.quantity,0)) AS sent,
            SUM(IF(s.workshop_code_snapshot='FORGEFLOW-N017',m.quantity,0)) AS returned
        FROM forgeflow_n018_cutover c
        JOIN badge_order_stage s ON s.flow_id=c.flow_id AND s.seq_no>0 AND s.seq_no<c.photo_seq
        JOIN mes_print_production_movement m ON m.stage_id=s.stage_id AND m.attempt_no=s.attempt_no
        WHERE c.move_current AND s.workshop_code_snapshot IN ('FORGEFLOW-N016','FORGEFLOW-N017')
        GROUP BY c.workorder_id HAVING sent<>returned
    ) q;
    IF v_message IS NOT NULL THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT=v_message;
    END IF;

    -- Free the slot first, then shift in ascending order to respect uk_stage_sequence.
    UPDATE badge_order_stage s JOIN forgeflow_n018_cutover c ON c.photo_id=s.stage_id
    SET s.seq_no=c.archive_seq, s.updated_at=v_now;
    UPDATE badge_order_stage s SET s.seq_no=s.seq_no-1
    WHERE EXISTS (SELECT 1 FROM forgeflow_n018_cutover c WHERE c.flow_id=s.flow_id AND s.seq_no>c.photo_seq)
    ORDER BY s.seq_no;

    UPDATE badge_order_stage n JOIN forgeflow_n018_cutover c ON c.next_id=n.stage_id AND c.move_current
    SET n.stage_status='WAIT_RECEIVE', n.handed_off_at=v_now, n.updated_at=v_now;
    UPDATE badge_order_flow f JOIN forgeflow_n018_cutover c ON c.flow_id=f.flow_id
    SET f.current_stage_id=IF(c.move_current,c.next_id,f.current_stage_id), f.version=f.version+1, f.updated_at=v_now;

    INSERT INTO badge_order_flow_event(flow_id,workorder_id,stage_id,event_type,attempt_no,remark,operation_id,source,created_at)
    SELECT c.flow_id,c.workorder_id,s.stage_id,'FLOW_RECONFIGURED',s.attempt_no,
        CONCAT('归档大货照片工序，原顺序 ',c.photo_seq,'，原状态 ',s.stage_status,'，保留历史记录'),
        CONCAT('retire-n018-20261215:',s.stage_id),'SYSTEM',v_now
    FROM forgeflow_n018_cutover c JOIN badge_order_stage s ON s.stage_id=c.photo_id;

    INSERT INTO badge_order_flow_event(flow_id,workorder_id,stage_id,event_type,attempt_no,from_status,to_status,
        remark,operation_id,source,created_at)
    SELECT c.flow_id,c.workorder_id,n.stage_id,'HANDOFF_READY',n.attempt_no,'BLOCKED','WAIT_RECEIVE',
        '工序调整，包装品检待核对实物并签收',CONCAT('arrival-n018-20261215:',n.stage_id),'SYSTEM',v_now
    FROM forgeflow_n018_cutover c JOIN badge_order_stage n ON n.stage_id=c.next_id WHERE c.move_current;

    DROP TEMPORARY TABLE forgeflow_n018_cutover;
    COMMIT;
END$$
DELIMITER ;
CALL forgeflow_retire_product_photo_stage();
DROP PROCEDURE forgeflow_retire_product_photo_stage;
