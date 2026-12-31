package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.order.quality.QualityLots;
import com.forgeflow.mes.order.quality.QualityService;
import com.forgeflow.mes.order.routing.RouteWorkService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

/** Read-only trace for one work order. Images still use their existing, authorized content routes. */
@Service
public class WorkshopTrace {
    private final JdbcTemplate db;
    private final OrderAccess access;
    private final StagePhotoService photos;
    public WorkshopTrace(JdbcTemplate db,OrderAccess access,StagePhotoService photos) {
        this.db=db;this.access=access;this.photos=photos;
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> read(long order) {
        boolean manager=access.has("mes:route:manage");
        if(!manager) {
            if(!access.has("badge:progress:board")&&!access.has("mes:pro:workorder:list"))
                throw new ServiceException("请由有权查看生产进度的人员查询",403);
            access.read(order);
        }
        List<Map<String,Object>> info=db.queryForList("SELECT w.workorder_id AS orderId,w.workorder_code AS orderNo,"
            +"CAST(w.serial_no AS CHAR) AS serialNo,"+WorkshopQueue.QTY+" AS quantity,"
            +"DATE_FORMAT(w.request_date,'%Y-%m-%d') AS dueDate,f.flow_status AS flowStatus,"
            +"f.current_stage_id AS currentStageId,"+WorkshopTime.local("f.created_at")+" AS createdAt,"+WorkshopTime.local("f.closed_at")+" AS closedAt"
            +" FROM pro_workorder w JOIN badge_order_flow f ON f.workorder_id=w.workorder_id WHERE w.workorder_id=?",order);
        if(info.isEmpty())throw new ServiceException("未找到工单流程，请核对流水号",404);
        Map<String,Object> data=info.get(0);
        data.put("stages",db.queryForList("SELECT s.stage_id AS stageId,s.workshop_name_snapshot AS name,"
            +"s.workshop_code_snapshot AS code,s.seq_no AS step,s.stage_status AS status,s.attempt_no AS attemptNo,"
            +WorkshopTime.local("s.handed_off_at")+" AS arrivedAt,"+WorkshopTime.STAGE_RECEIPT+" AS receivedAt,"+WorkshopTime.local("s.completed_at")+" AS completedAt,"
            +"COALESCE(NULLIF(r.nick_name,''),r.user_name) AS receiver,COALESCE(NULLIF(p.nick_name,''),p.user_name) AS finisher"
            +" FROM badge_order_stage s LEFT JOIN sys_user r ON r.user_id=s.received_by"
            +" LEFT JOIN sys_user p ON p.user_id=s.completed_by WHERE s.workorder_id=?"
            +" ORDER BY s.seq_no<=0,s.seq_no,s.stage_id",order));
        List<Map<String,Object>> events=db.queryForList("SELECT e.stage_id AS stageId,e.attempt_no AS attemptNo,e.event_type AS type,"
            +"q.id AS pendingRequestId,m.phase,m.sample_round sampleRound,"
            +WorkshopTime.local("e.created_at")+" AS atTime,COALESCE(NULLIF(u.nick_name,''),u.user_name) AS actor,e.remark"
            +" FROM badge_order_flow_event e LEFT JOIN sys_user u ON u.user_id=e.actor_user_id"
            +" LEFT JOIN mes_route_movement m ON m.workorder_id=e.workorder_id AND m.operation_id=e.operation_id"
            +" LEFT JOIN mes_route_request q ON e.event_type='ROUTE_REQUEST' AND q.pending_key=e.workorder_id"
            +" AND q.stage_id=e.stage_id AND q.attempt_no=e.attempt_no AND q.applicant=e.actor_user_id"
            +" WHERE e.workorder_id=? ORDER BY e.event_id",order);
        // A rejected request can be resubmitted by the same person in the same attempt.
        Map<String,Object> pending=null;
        Number requestId=null;
        for(Map<String,Object> event:events) {
            Number id=(Number)event.remove("pendingRequestId");
            if("ROUTE_REQUEST".equals(event.get("type"))) {
                pending=event;
                requestId=id;
            }
        }
        if(manager && requestId!=null)
            pending.put("reviewerNames",RouteWorkService.reviewerNames(db,order,requestId.longValue()));
        data.put("events",events);
        if(manager || access.has("badge:progress:board")) execution(data,order,manager);
        // Production managers can see quality records. Board-only accounts keep their original scope.
        if(manager) {
            List<Map<String,Object>> checks=db.queryForList("SELECT c.id,s.workorder_id AS orderId,c.stage_id AS stageId,c.attempt_no AS attemptNo,"
                +"s.workshop_code_snapshot AS sourceCode,c.round_no AS roundNo,c.origin,c.quantity,c.rejected,c.batch_key AS batchKey,"
                +"c.status,c.disposition,c.reason,"+WorkshopTime.local("c.created_at")+" AS atTime,COALESCE(NULLIF(u.nick_name,''),u.user_name) AS actor,"
                +QualityService.CURRENT_ATTEMPT+" AS currentAttempt,(c.photo_key IS NOT NULL) AS hasPhoto,t.workshop_name_snapshot AS targetName"
                +QualityService.FROM+" WHERE w.workorder_id=? ORDER BY c.id",order);
            QualityLots.enrich(db,checks);
            if(data.containsKey("execution")) checks.addAll(db.queryForList(
                "SELECT c.id,c.stage_id stageId,c.attempt_no attemptNo,c.round_no roundNo,c.batch_key batchKey,"+
                "c.quantity,c.rejected,c.status,c.disposition,c.origin,c.remark reason,u.nick_name actor,"+
                WorkshopTime.local("c.created_at")+" atTime,t.workshop_name_snapshot handlingName,r.workshop_name_snapshot targetName "+
                "FROM mes_quality_check c JOIN badge_order_stage s ON s.stage_id=c.stage_id "+
                "LEFT JOIN sys_user u ON u.user_id=c.actor LEFT JOIN badge_order_stage t ON t.stage_id=c.target_stage_id AND t.workorder_id=s.workorder_id "+
                "LEFT JOIN mes_route_lot bad ON bad.check_id=c.id AND bad.workorder_id=s.workorder_id AND bad.state='DEFECT' "+
                "LEFT JOIN mes_route_movement m ON m.workorder_id=bad.workorder_id AND m.stage_id=c.stage_id "+
                "AND m.action IN ('DISPOSE','JUDGE') AND JSON_UNQUOTE(JSON_EXTRACT(m.request_json,'$.mode'))<>'DISPUTE' "+
                "AND bad.lot_id=CAST(JSON_UNQUOTE(JSON_EXTRACT(m.request_json,'$.lotId')) AS UNSIGNED) "+
                "LEFT JOIN badge_order_stage r ON r.workorder_id=s.workorder_id "+
                "AND r.stage_id=CAST(JSON_UNQUOTE(JSON_EXTRACT(m.request_json,'$.responsibleStageId')) AS UNSIGNED) "+
                "WHERE s.workorder_id=? AND c.origin='LOT' ORDER BY c.id",order));
            data.put("checks",checks);
            data.put("decisions",db.queryForList("SELECT c.stage_id AS stageId,c.attempt_no AS attemptNo,a.check_id AS checkId,"
                +"a.action_name AS type,"+WorkshopTime.local("a.created_at")+" AS atTime,a.remark,COALESCE(NULLIF(u.nick_name,''),u.user_name) AS actor,"
                +"r.original_disposition AS originalDisposition,r.approved_by AS approvedBy,r.external_no AS externalNo,r.quantity,"
                +"COALESCE(NULLIF(t.nick_name,''),t.user_name) AS assignee"
                +" FROM mes_quality_action a JOIN mes_quality_check c ON c.id=a.check_id JOIN badge_order_stage s ON s.stage_id=c.stage_id"
                +" LEFT JOIN mes_quality_recovery r ON r.operation_id=a.operation_id LEFT JOIN sys_user u ON u.user_id=a.actor"
                +" LEFT JOIN sys_user t ON t.user_id=r.assignee_id WHERE s.workorder_id=? ORDER BY a.created_at,r.id",order));
            data.put("shifts",db.queryForList("SELECT a.stage_id AS stageId,a.attempt_no AS attemptNo,"+WorkshopTime.local("a.created_at")+" AS atTime,"
                +"a.handoff_id AS handoffId,a.reason AS remark,COALESCE(NULLIF(u.nick_name,''),u.user_name) AS actor,"
                +"COALESCE(NULLIF(p.nick_name,''),p.user_name) AS fromPerson,COALESCE(NULLIF(t.nick_name,''),t.user_name) AS toPerson"
                +" FROM mes_workshop_handover a LEFT JOIN sys_user u ON u.user_id=a.authorized_by"
                +" LEFT JOIN sys_user t ON t.user_id=a.to_user LEFT JOIN sys_user p ON p.user_id=a.from_user"
                +" WHERE a.workorder_id=? ORDER BY a.id",order));
            movements(data,order);
        }
        boolean canSeePhotos=access.has("mes:order:artwork:read")&&(access.has("badge:progress:board")
            ||access.has("mes:pro:workorder:list")||access.has("mes:pro:workorder:query"));
        data.put("canSeePhotos",canSeePhotos);
        if(canSeePhotos) {
            List<Map<String,Object>> pictures=photos.list(order);
            WorkshopTime.localCreatedAt(db,pictures);
            if(manager)annotateUploaders(pictures);
            data.put("photos",pictures);
        }
        return data;
    }

    private void annotateUploaders(List<Map<String,Object>> pictures) {
        Map<Object,String> names=new HashMap<>();
        for(Map<String,Object> picture:pictures) {
            if(picture.get("createdBy")!=null)names.put(picture.get("createdBy"),null);
        }
        if(names.isEmpty())return;
        String marks=String.join(",",Collections.nCopies(names.size(),"?"));
        db.query("SELECT user_id,COALESCE(NULLIF(nick_name,''),user_name) FROM sys_user WHERE user_id IN ("+marks+")",
            rs->{ names.put(rs.getObject(1),rs.getString(2)); },names.keySet().toArray());
        for(Map<String,Object> picture:pictures)picture.put("operator",names.get(picture.get("createdBy")));
    }

    private void execution(Map<String,Object> data,long order,boolean manager) {
        List<Map<String,Object>> details=db.queryForList("SELECT e.phase,e.revision,e.source,e.state,e.sample_round sampleRound,"+
            "e.artwork_id artworkId,w.design_no designNo,src.serial_no sourceSerial,a.nick_name clerk,b.nick_name sales "+
            "FROM mes_order_execution e JOIN pro_workorder w USING(workorder_id) "+
            "LEFT JOIN pro_workorder src ON src.workorder_id=w.reorder_source_id LEFT JOIN sys_user a ON a.user_id=e.opened_by "+
            "LEFT JOIN mes_order_sales r ON r.workorder_id=e.workorder_id LEFT JOIN sys_user b ON b.user_id=r.sales_user_id "+
            "WHERE e.workorder_id=?",order);
        if(details.isEmpty()) return;
        data.put("execution",details.get(0));
        data.put("balances",db.queryForList("SELECT l.lot_id lotId,l.parent_id parentId,l.state,l.quantity,l.round_no roundNo,"+
            "s.workshop_name_snapshot name,u.nick_name owner,"+WorkshopTime.local("l.created_at")+" atTime,l.paused_at IS NOT NULL paused "+
            "FROM mes_route_lot l JOIN mes_order_execution e ON l.workorder_id=e.workorder_id AND l.phase=e.phase "+
            "JOIN badge_order_stage s ON s.stage_id=l.stage_id AND s.attempt_no=l.attempt_no AND s.seq_no>0 "+
            "LEFT JOIN sys_user u ON u.user_id=l.owner_id WHERE l.workorder_id=? AND l.quantity>0 ORDER BY l.lot_id",order));
        if("SAMPLE".equals(details.get(0).get("phase")))
            data.put("heldBulk",db.queryForList("SELECT l.lot_id lotId,l.state,l.quantity,s.workshop_name_snapshot name "+
                "FROM mes_sample_resume r JOIN mes_order_execution e ON e.workorder_id=r.workorder_id AND e.revision=r.revision "+
                "JOIN mes_route_lot l ON l.workorder_id=r.workorder_id AND l.phase='BULK' "+
                "JOIN badge_order_stage s ON s.stage_id=l.stage_id AND s.attempt_no=l.attempt_no AND s.seq_no>0 "+
                "WHERE r.workorder_id=? AND l.quantity>0 AND l.state NOT IN ('LOSS','ISOLATED') ORDER BY l.lot_id",order));
        if(!manager) return;
        data.put("samples",db.queryForList("SELECT c.stage_id stageId,c.sample_round sampleRound,c.status,c.sample_quantity quantity,"+
            "c.revision,c.feedback,s.workshop_name_snapshot name,a.nick_name sales,b.nick_name clerk "+
            "FROM mes_sample_checkpoint c JOIN badge_order_stage s ON s.stage_id=c.stage_id "+
            "LEFT JOIN sys_user a ON a.user_id=c.decided_by LEFT JOIN sys_user b ON b.user_id=c.released_by "+
            "WHERE c.workorder_id=? ORDER BY c.id",order));
        data.put("boxes",db.queryForList("SELECT r.box_no boxNo,r.revision_no revision,SUM(x.quantity) quantity "+
            "FROM mes_box_revision r JOIN mes_box_source x ON x.revision_id=r.revision_id WHERE r.workorder_id=? "+
            "AND NOT EXISTS(SELECT 1 FROM mes_box_revision newer WHERE newer.workorder_id=r.workorder_id "+
            "AND newer.box_no=r.box_no AND newer.revision_no>r.revision_no) GROUP BY r.box_no,r.revision_no ORDER BY r.box_no",order));
        data.put("serviceCases",db.queryForList("SELECT batch_ref batchRef,responsibility,judged_at IS NOT NULL judged,"+
            "resolved_at IS NOT NULL resolved,"+WorkshopTime.local("created_at")+" atTime FROM mes_after_sales_case "+
            "WHERE workorder_id=? ORDER BY id",order));
    }

    private void movements(Map<String,Object> data,long order) {
        data.put("dispatches",db.queryForList("SELECT d.stage_id AS stageId,d.stage_attempt_no AS attemptNo,"
            +"CAST(d.dispatch_line_id AS CHAR) AS dispatchLineId,d.source_batch AS batchKey,d.sent_quantity AS quantity,IF(t.source_resolution_id IS NULL,t.sent_at,"+WorkshopTime.local("t.sent_at")+") AS atTime,"
            +"COALESCE(NULLIF(u.nick_name,''),u.user_name) AS actor FROM mes_plating_dispatch_line d"
            +" JOIN mes_plating_dispatch t ON t.dispatch_id=d.dispatch_id LEFT JOIN sys_user u ON u.user_id=t.created_by"
            +" WHERE d.workorder_id=? ORDER BY d.dispatch_line_id",order));
        data.put("returns",db.queryForList("SELECT d.stage_id AS stageId,d.stage_attempt_no AS attemptNo,"
            +"CAST(d.dispatch_line_id AS CHAR) AS dispatchLineId,CAST(r.return_line_id AS CHAR) AS returnLineId,"
            +"CAST(src.return_line_id AS CHAR) AS sourceReturnLineId,d.source_batch AS batchKey,r.quantity,r.is_replate AS replate,t.received_at AS atTime,"
            +"COALESCE(NULLIF(u.nick_name,''),u.user_name) AS actor FROM mes_plating_dispatch_line d"
            +" JOIN mes_plating_return_line r ON r.dispatch_line_id=d.dispatch_line_id JOIN mes_plating_return t ON t.return_id=r.return_id"
            +" LEFT JOIN mes_plating_replate_dispatch rp ON rp.replate_dispatch_id=r.replate_dispatch_id"
            +" LEFT JOIN mes_plating_return_line src ON src.return_line_id=COALESCE(r.source_return_line_id,rp.source_return_line_id)"
            +" AND src.dispatch_line_id=d.dispatch_line_id"
            +" LEFT JOIN sys_user u ON u.user_id=t.created_by WHERE d.workorder_id=? ORDER BY r.return_line_id",order));
        data.put("platingInspections",db.queryForList("SELECT d.stage_id AS stageId,d.stage_attempt_no AS attemptNo,"
            +"CAST(r.return_line_id AS CHAR) AS returnLineId,CAST(i.inspection_id AS CHAR) AS inspectionId,"
            +"i.qualified_quantity AS qualified,i.replate_quantity AS replate,i.defect_quantity AS defects,"
            +"i.inspected_at AS atTime,COALESCE(NULLIF(u.nick_name,''),u.user_name) AS actor"
            +" FROM mes_plating_dispatch_line d JOIN mes_plating_return_line r ON r.dispatch_line_id=d.dispatch_line_id"
            +" JOIN mes_plating_inspection i ON i.return_line_id=r.return_line_id"
            +" LEFT JOIN sys_user u ON u.user_id=i.created_by WHERE d.workorder_id=? ORDER BY i.inspection_id",order));
        data.put("receipts",db.queryForList("SELECT d.stage_id AS stageId,d.stage_attempt_no AS attemptNo,h.handoff_id AS handoffId,"
            +"CAST(i.inspection_id AS CHAR) AS inspectionId,CAST(r.return_line_id AS CHAR) AS returnLineId,"
            +"h.handoff_at AS atTime,h.next_stage_name AS nextName,l.quantity,l.received_quantity AS received,"+WorkshopTime.receipt("l")+" AS receivedAt,"
            +"COALESCE(NULLIF(u.nick_name,''),u.user_name) AS actor,COALESCE(NULLIF(p.nick_name,''),p.user_name) AS receiver"
            +" FROM mes_plating_dispatch_line d JOIN mes_plating_return_line r ON r.dispatch_line_id=d.dispatch_line_id"
            +" JOIN mes_plating_inspection i ON i.return_line_id=r.return_line_id JOIN mes_plating_handoff_line l ON l.inspection_id=i.inspection_id"
            +" JOIN mes_plating_handoff h ON h.handoff_id=l.handoff_id LEFT JOIN sys_user u ON u.user_id=h.created_by"
            +" LEFT JOIN sys_user p ON p.user_id=COALESCE(l.received_by,h.next_receiver_id)"
            +" WHERE d.workorder_id=? ORDER BY h.handoff_id,l.handoff_line_id",order));
        data.put("transfers",db.queryForList("SELECT x.target_stage_id AS stageId,x.target_attempt_no AS attemptNo,x.kind,"
            +"x.status,"+WorkshopTime.local("x.requested_at")+" AS atTime,x.quantity,COALESCE(NULLIF(u.nick_name,''),u.user_name) AS actor,"
            +"COALESCE(NULLIF(p.nick_name,''),p.user_name) AS reviewer,"+WorkshopTime.local("x.reviewed_at")+" AS reviewedAt,x.reason AS remark"
            +" FROM mes_stage_exception_case x LEFT JOIN sys_user u ON u.user_id=x.requested_by LEFT JOIN sys_user p ON p.user_id=x.reviewed_by"
            +" WHERE x.workorder_id=? ORDER BY x.case_id",order));
        data.put("colors",db.queryForList("SELECT j.stage_id AS stageId,a.worker_name AS worker,a.actor_name AS actor,"
            +WorkshopTime.local("a.created_at")+" AS atTime,a.quantity,a.voided FROM mes_coloring_job j JOIN mes_coloring_assignment a ON a.job_id=j.job_id"
            +" WHERE j.workorder_id=? ORDER BY a.assignment_id",order));
        data.put("printing",db.queryForList("SELECT e.person_name AS worker,e.operator_name AS actor,"+WorkshopTime.local("e.occurred_at")+" AS atTime,"
            +"e.production_type AS printType,e.quantity_delta AS quantity,e.new_status AS status,e.batch AS batchKey"
            +" FROM mes_print_event e WHERE e.workorder_id=? ORDER BY e.event_id",order));
        data.put("packaging",db.queryForList("SELECT b.stage_id AS stageId,b.attempt_no AS attemptNo,"
            +"CASE WHEN b.source_batch_id IS NULL THEN b.batch_no ELSE src.batch_no END AS batchKey,"
            +"b.actual_quantity AS quantity,"+WorkshopTime.local("b.reviewed_at")+" AS atTime,b.photo_pass AND b.quantity_pass AS approved,"
            +"b.release_kind AS releaseKind,COALESCE(NULLIF(u.nick_name,''),u.user_name) AS actor"
            +" FROM mes_packaging_qc_batch b LEFT JOIN mes_packaging_qc_batch src ON src.batch_id=b.source_batch_id"
            +" AND src.workorder_id=b.workorder_id AND src.stage_id=b.stage_id AND src.attempt_no=b.attempt_no"
            +" LEFT JOIN sys_user u ON u.user_id=b.reviewed_by WHERE b.workorder_id=? ORDER BY b.batch_id",order));
        data.put("shipped",db.queryForList("SELECT sh.stage_id AS stageId,sh.attempt_no AS attemptNo,DATE_ADD(sh.closed_at,INTERVAL 8 HOUR) AS atTime,"
            +"proof.shipped_quantity AS recordedQuantity, GREATEST(0,w.quantity_produced-proof.shipped_quantity) AS spareQuantity,"
            +WorkshopOverview.SHIPPED+" AS quantity,COALESCE(NULLIF(u.nick_name,''),u.user_name) AS actor"
            +" FROM mes_shipping_dispatch sh JOIN pro_workorder w ON w.workorder_id=sh.workorder_id"
            +" LEFT JOIN mes_shipping_proof proof ON proof.workorder_id=sh.workorder_id"
            +" LEFT JOIN sys_user u ON u.user_id=sh.closed_by WHERE sh.workorder_id=?",order));
    }
}
