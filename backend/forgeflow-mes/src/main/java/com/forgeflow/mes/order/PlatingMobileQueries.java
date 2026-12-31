package com.forgeflow.mes.order;

import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.common.exception.ServiceException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.*;

import static com.forgeflow.mes.order.PlatingService.*;

/** Project only actionable quantities. The exception lookup is deliberately not a source of normal tasks. */
final class PlatingMobileQueries {
    private PlatingMobileQueries() {}

    static String scope(List<Object> args) {
        if (PlatingMobileService.supervisor()) return "";
        args.add(SecurityUtils.getUserId());
        return " AND EXISTS (SELECT 1 FROM badge_user_department a JOIN md_workshop m ON m.workshop_id=a.workshop_id"
            + " WHERE a.workshop_id=s.workshop_id AND a.user_id=? AND m.enable_flag='Y')";
    }

    static final String STAGES = " FROM badge_order_stage s JOIN badge_order_flow f ON f.flow_id=s.flow_id"
        + " AND f.workorder_id=s.workorder_id JOIN pro_workorder w ON w.workorder_id=s.workorder_id"
        + " WHERE COALESCE(w.parent_id,0)=0 AND w.status NOT IN ('CANCELED','FINISHED') AND w.serial_no IS NOT NULL"
        + " AND f.flow_status='ACTIVE' AND s.workshop_code_snapshot IN ('FORGEFLOW-N008','FORGEFLOW-N009')";

    // The receipt source is an approved stamping lot, an actual exception receipt or a direct job without stamping.
    // A row on the N009 proof step alone never creates another N008 dispatch.
    static final String INPUTS = "WITH available AS (SELECT w.workorder_id AS workorderId,"
        + " CAST(w.serial_no AS CHAR) AS serialNo,w.workorder_code AS orderNo,w.design_no AS designNo,"
        + " s.stage_id AS stageId,s.attempt_no AS attemptNo,f.version AS stageVersion,w.quantity AS orderQuantity,"
        + " CASE WHEN TRIM(w.business_order_type) IN ('样品','SAMPLE') THEN 'SAMPLE'"
        + " WHEN TRIM(w.business_order_type) IN ('大货','BULK') THEN 'BULK' END AS batchKind,"
        + " TRIM(w.plating_requirements) AS platingColor,IF(s.workshop_code_snapshot='FORGEFLOW-N008','BEFORE','AFTER') AS stageKey,"
        + " (SELECT d.supplier_name FROM mes_plating_dispatch_line l JOIN mes_plating_dispatch d ON d.dispatch_id=l.dispatch_id"
        + " WHERE l.workorder_id=w.workorder_id AND l.is_remake=0 ORDER BY l.dispatch_line_id LIMIT 1) AS supplierName,"
        + " (SELECT GREATEST(COALESCE(MAX(x.outbound_seq),0),COUNT(DISTINCT x.dispatch_id))+1"
        + " FROM mes_plating_dispatch_line x WHERE x.workorder_id=w.workorder_id AND x.stage_id=s.stage_id AND x.is_remake=0) AS batchNo,"
        + " (SELECT COALESCE(SUM(l.sent_quantity),0) FROM mes_plating_dispatch_line l WHERE l.workorder_id=w.workorder_id"
        + " AND l.stage_id=s.stage_id AND l.is_remake=0 AND (COALESCE(f.template_version,'')<>'multi-v1'"
        + " OR l.stage_attempt_no=s.attempt_no)) AS sentQuantity," + STAGE_CAPACITY_SQL + " AS capacity,"
        + " (" + STAMPING_CONTROLS_CAPACITY + ") AS hasStamping"
        + STAGES + " AND TRIM(COALESCE(w.plating_requirements,''))<>''"
        + " AND s.stage_status IN ('WAIT_RECEIVE','IN_PROGRESS') AND " + PLATING_STAGE_AVAILABLE
        + " AND (s.workshop_code_snapshot='FORGEFLOW-N008' OR NOT EXISTS (SELECT 1 FROM badge_order_stage previous"
        + " WHERE previous.flow_id=s.flow_id AND previous.workshop_code_snapshot='FORGEFLOW-N008'"
        + " AND previous.stage_status<>'SKIPPED'))";

    static final String SOURCES = "), provisional AS ("
        + " SELECT a.stageId,x.reference AS ref,x.quantity AS qty,x.case_id AS sourceId FROM available a"
        + " JOIN mes_stage_exception_case x ON x.target_stage_id=a.stageId AND x.target_attempt_no=a.attemptNo"
        + " AND x.kind='EXCEPTION' AND x.status IN ('PENDING','APPROVED')"
        + " LEFT JOIN mes_stage_exception_native_receipt n ON n.case_id=x.case_id WHERE n.case_id IS NULL),"
        + " sources AS (SELECT a.stageId,b.batch_no AS ref,b.actual_quantity AS qty,b.batch_id AS sourceId,0 AS provisional,"
        + " 'STAMPING_BATCH' AS sourceKind,b.reviewed_at AS releasedAt"
        + " FROM available a JOIN mes_stamping_batch b ON b.workorder_id=a.workorderId AND b.next_stage_id=a.stageId"
        + " JOIN badge_order_stage p ON p.stage_id=b.stage_id AND p.attempt_no=b.attempt_no"
        + " WHERE a.stageKey='BEFORE' AND b.photo_pass=1 AND b.quantity_pass=1"
        + " AND NOT EXISTS(SELECT 1 FROM provisional pr WHERE pr.stageId=a.stageId)"
        + " UNION ALL SELECT stageId,CONVERT(ref USING utf8mb4) COLLATE utf8mb4_bin,qty,sourceId,1,'EXCEPTION',NULL"
        + " FROM provisional"
        + " UNION ALL SELECT a.stageId,CONVERT(CONCAT('PL-',a.stageId,'-',a.attemptNo) USING utf8mb4) COLLATE utf8mb4_bin,"
        + " a.capacity,0,0,'SYNTHETIC',NULL FROM available a WHERE (a.hasStamping=0 OR a.stageKey='AFTER')"
        + " AND NOT EXISTS(SELECT 1 FROM provisional pr WHERE pr.stageId=a.stageId)),"
        + " pending AS (SELECT a.*,b.ref AS sourceBatch,b.sourceId,b.provisional,b.sourceKind,b.qty AS batchQuantity,"
        + " b.releasedAt,"
        + " LEAST(a.capacity-a.sentQuantity,b.qty-(SELECT COALESCE(SUM(l.sent_quantity),0)"
        + " FROM mes_plating_dispatch_line l WHERE l.stage_id=a.stageId AND l.stage_attempt_no=a.attemptNo"
        + " AND l.is_remake=0 AND BINARY l.source_batch=BINARY b.ref)) AS quantity,"
        + " a.capacity-a.sentQuantity AS remainingQuantity,t.decision,t.quantity AS acceptedQuantity,t.reason AS holdReason"
        + " FROM available a JOIN sources b ON b.stageId=a.stageId LEFT JOIN mes_plating_intake t ON t.intake_id="
        + " (SELECT MAX(t2.intake_id) FROM mes_plating_intake t2 WHERE t2.stage_id=a.stageId"
        + " AND t2.attempt_no=a.attemptNo AND BINARY t2.source_batch=BINARY b.ref))"
        + " SELECT * FROM pending WHERE quantity>0 ORDER BY workorderId DESC,sourceId";

    /** Shared source rows for every caller; callers append filters to {@code where} and pass matching args. */
    static List<Map<String,Object>> rawSourceRows(JdbcTemplate jdbc, String where, Object[] args) {
        return jdbc.queryForList(INPUTS + where + SOURCES, args);
    }

    static List<Map<String,Object>> inputs(JdbcTemplate jdbc, Long orderId) {
        List<Object> args = new ArrayList<>();
        String where = scope(args);
        if (orderId != null) { where += " AND w.workorder_id=?"; args.add(orderId); }
        List<Map<String,Object>> rows = rawSourceRows(jdbc, where, args.toArray());
        boolean supervisor = PlatingMobileService.supervisor();
        for (Map<String,Object> row : rows) {
            String lane = "HOLD".equals(row.get("decision")) ? "HOLD"
                : row.get("decision") != null ? "SEND" : "RECEIVE";
            row.put("lane",lane);
            row.put("key",lane+"-"+row.get("stageId")+"-"+row.get("sourceBatch"));
            row.put("canRelease",supervisor && "HOLD".equals(lane));
        }
        return rows;
    }

    private static final String LOT = "SELECT w.workorder_id AS workorderId,CAST(w.serial_no AS CHAR) AS serialNo,"
        + " w.workorder_code AS orderNo,w.design_no AS designNo,w.quantity AS orderQuantity,s.stage_id AS stageId,"
        + " s.attempt_no AS attemptNo,f.version AS stageVersion,l.source_batch AS sourceBatch,l.batch_kind AS batchKind,"
        + " COALESCE(NULLIF(l.plating_color,''),TRIM(w.plating_requirements)) AS platingColor,d.stage_key AS stageKey,"
        + " l.dispatch_line_id AS dispatchLineId,d.dispatch_id AS dispatchId,d.dispatch_no AS dispatchNo,"
        + " (CASE WHEN l.is_remake=1 THEN NULL ELSE COALESCE(l.outbound_seq,"
        + " (SELECT COUNT(DISTINCT prev.dispatch_id) FROM mes_plating_dispatch_line prev"
        + " WHERE prev.workorder_id=l.workorder_id AND prev.stage_id=l.stage_id AND prev.is_remake=0 AND prev.dispatch_id<=l.dispatch_id)) END) AS batchNo,"
        + " l.outbound_seq AS outboundSeq,l.is_remake AS isRemake,";
    private static final String LOT_FROM = " FROM mes_plating_dispatch_line l JOIN mes_plating_dispatch d ON d.dispatch_id=l.dispatch_id"
        + " JOIN badge_order_stage s ON s.stage_id=l.stage_id AND s.attempt_no=l.stage_attempt_no"
        + " JOIN badge_order_flow f ON f.flow_id=s.flow_id AND f.workorder_id=l.workorder_id"
        + " JOIN pro_workorder w ON w.workorder_id=l.workorder_id";
    private static final String RETURN_FROM = " JOIN mes_plating_return_line rl ON rl.dispatch_line_id=l.dispatch_line_id";
    private static final String OPEN = " WHERE f.flow_status='ACTIVE' AND w.status NOT IN ('CANCELED','FINISHED')"
        + " AND s.stage_status NOT IN ('SKIPPED','DONE','ROUTE_HOLD') AND s.workshop_code_snapshot IN ('FORGEFLOW-N008','FORGEFLOW-N009')";

    static List<Map<String,Object>> lots(JdbcTemplate jdbc, Long orderId) {
        List<Object> args = new ArrayList<>();
        String where = OPEN + scope(args);
        if (orderId != null) { where += " AND l.workorder_id=?"; args.add(orderId); }
        Object[] bind = args.toArray();
        List<Map<String,Object>> tasks = new ArrayList<>();
        String review = orderId == null ? "" : PlatingReview.SOURCE;
        String normal = LOT + review + " d.supplier_name AS supplierName,l.sent_quantity AS sentQuantity,"
            + FIRST_PENDING + " AS quantity" + LOT_FROM;
        List<Map<String,Object>> returned = jdbc.queryForList(normal
            + where + " HAVING quantity>0",bind);
        for (Map<String,Object> row : returned) {
            row.put("returnedQuantity",num(row,"sentQuantity")-num(row,"quantity"));
            if (orderId != null) PlatingReview.attach(jdbc,row,"quantity","dispatchLineId");
            task(tasks,row,"RETURN",row.get("dispatchLineId"));
        }
        String replate = LOT + review + " IF(p.target_type='INTERNAL','厂内返镀',p.supplier_name) AS supplierName,"
            + " p.replate_dispatch_id AS replateDispatchId,p.source_return_line_id AS sourceReturnLineId,"
            + " rl.return_line_id AS returnLineId,rl.return_id AS returnId,p.quantity AS sentQuantity,"
            + REPLATE_PENDING + " AS quantity" + LOT_FROM + RETURN_FROM
            + " JOIN mes_plating_replate_dispatch p ON p.source_return_line_id=rl.return_line_id";
        for (Map<String,Object> row : jdbc.queryForList(replate + where + " HAVING quantity>0",bind)) {
            row.put("returnedQuantity",num(row,"sentQuantity")-num(row,"quantity"));
            if (orderId != null) PlatingReview.attach(jdbc,row,"quantity","replateDispatchId");
            task(tasks,row,"REPLATE_RETURN",row.get("replateDispatchId"));
        }
        String ready = LOT + " d.supplier_name AS supplierName,rl.return_id AS returnId,rl.return_line_id AS returnLineId,"
            + " i.inspection_id AS inspectionId,i.qualified_quantity AS qualifiedQuantity," + HANDOFF_PENDING + " AS quantity"
            + LOT_FROM + RETURN_FROM + " JOIN mes_plating_inspection i ON i.return_line_id=rl.return_line_id"
            + where + " AND s.stage_status='IN_PROGRESS' AND " + HANDOFF_PENDING + ">0";
        Map<Long,Map<String,Object>> destinations = new HashMap<>();
        for (Map<String,Object> row : jdbc.queryForList(ready,bind)) {
            long stage = num(row,"stageId");
            row.putAll(destinations.computeIfAbsent(stage,id -> destination(jdbc,id,num(row,"attemptNo"))));
            task(tasks,row,"HANDOFF",row.get("inspectionId"));
        }
        if (!PlatingMobileService.manage()) return tasks;
        String inspect = LOT + review + " d.supplier_name AS supplierName,rl.return_id AS returnId,rl.return_line_id AS returnLineId,"
            + " CAST(rl.is_replate AS UNSIGNED) AS replateFlag,rl.quantity AS returnedQuantity,"
            + " COALESCE((SELECT SUM(i.quantity) FROM mes_plating_inspection i WHERE i.return_line_id=rl.return_line_id),0) AS inspectedQuantity,"
            + " (SELECT COUNT(*) FROM mes_coat_event e JOIN mes_coat_proof_photo cp ON cp.event_id=e.event_id"
            + " WHERE e.return_line_id=rl.return_line_id AND e.event_type IN ('PLATING_PHOTO','COAT_PROOF')"
            + " AND NOT EXISTS (SELECT 1 FROM badge_order_stage_photo_removal rm WHERE rm.photo_id=cp.photo_id)) AS photoCount,"
            + INSPECTION_PENDING + " AS inspectQty," + REPLATE_TO_DISPATCH + " AS resendQty"
            + LOT_FROM + RETURN_FROM + where + " HAVING inspectQty>0 OR resendQty>0";
        for (Map<String,Object> row : jdbc.queryForList(inspect, bind)) {
            if (num(row,"inspectQty")>0) {
                row.put("quantity",row.get("inspectQty"));
                Map<String,Object> check = new LinkedHashMap<>(row);
                if (orderId != null) PlatingReview.attach(jdbc,check,"quantity","returnLineId");
                task(tasks,check,num(row,"replateFlag")==1 ? "REINSPECTION" : "INSPECTION",row.get("returnLineId"));
            }
            if (num(row,"resendQty")>0) {
                row.remove("reviewSource");
                row.put("quantity",row.get("resendQty"));
                task(tasks,row,"REPLATE",row.get("returnLineId"));
            }
        }
        return tasks;
    }

    private static Map<String,Object> destination(JdbcTemplate jdbc,long stage,long attempt) {
        Map<String,Object> result = new LinkedHashMap<>();
        try {
            Map<String,Object> next = confirmedNextStage(jdbc,stage,attempt,true);
            for (String key : Arrays.asList("nextStageId","nextStageName","nextStageCode")) result.put(key,next.get(key));
            List<Map<String,Object>> candidates = receivers(jdbc,next);
            result.put("receivers",candidates);
            if (candidates.isEmpty()) result.put("routeIssue","请主管为下一工序分配有签收权限的其他在岗人员");
        } catch (ServiceException blocked) {
            result.put("receivers",Collections.emptyList());
            result.put("routeIssue",blocked.getMessage());
        }
        return result;
    }

    private static void task(List<Map<String,Object>> tasks, Map<String,Object> row, String lane, Object id) {
        row.put("lane",lane);
        row.put("key",lane+"-"+id);
        tasks.add(row);
    }

    static long num(Map<String,Object> row, String key) {
        return ((Number)row.get(key)).longValue();
    }
}
