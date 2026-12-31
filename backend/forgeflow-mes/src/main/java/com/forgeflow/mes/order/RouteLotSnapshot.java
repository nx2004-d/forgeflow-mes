package com.forgeflow.mes.order;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import static com.forgeflow.mes.order.ExecutionRegistry.*;
import static com.forgeflow.mes.order.RouteLotRules.*;

/** Read the same current route for a locked command, detail, exact lookup or bounded inbox page. */
final class RouteLotSnapshot {
    private static final String HEADER="SELECT e.workorder_id workorderId,CAST(w.serial_no AS CHAR) serialNo,w.workorder_code orderNo,w.design_no designNo,"+
        "COALESCE((SELECT first_seq FROM mes_sample_resume r WHERE r.workorder_id=e.workorder_id),1) firstProduction,"+
        "w.quantity,DATE_FORMAT(w.request_date,'%Y-%m-%d') requestDate,e.phase,e.sample_round sampleRound,e.revision,e.mould_user_id mouldUserId,"+
        "e.spec_json,e.artwork_id artworkId,e.state,f.current_stage_id currentStage,f.flow_status flowStatus,f.version,"+
        "IF(e.phase='SAMPLE',e.sample_quantity,w.quantity) requiredQty,"+
        "(SELECT MIN(first_seq) FROM mes_execution_change WHERE workorder_id=e.workorder_id AND status='PENDING') cut ";
    private static final String FROM="FROM mes_order_execution e JOIN pro_workorder w USING(workorder_id) JOIN badge_order_flow f USING(workorder_id) "+
        "JOIN pro_workorder_artwork a ON a.artwork_id=e.artwork_id AND a.workorder_id=e.workorder_id AND a.status='READY' "+
        "WHERE f.template_version='explicit-v1' AND ";
    static final String SHEET="w.production_instructions notes,w.plating_requirements platingColor,"+
        "w.accessory_requirements accessoryRequirements,w.packaging_requirements packagingRequirements ";
    static final String PLANNED="SELECT COALESCE(SUM(m.quantity),0) FROM mes_route_movement m JOIN badge_order_stage s "+
        "ON s.stage_id=m.stage_id AND s.attempt_no=m.attempt_no AND s.seq_no>0 WHERE m.action IN ('CLAIM','SEND') ";
    final Map<String,Object> order,spec;
    Map<String,Object> sheet;
    final List<Map<String,Object>> steps=new ArrayList<>(),lots=new ArrayList<>(),issues=new ArrayList<>();
    final Set<Long> released=new HashSet<>();
    final boolean preloaded;
    Long planned,owner;

    private RouteLotSnapshot(Map<String,Object> order,boolean preloaded) {
        this.order=order;
        spec=OrderFields.object(parse(order.remove("spec_json"),Map.class));
        order.put("material",spec.get("material"));
        this.preloaded=preloaded;
        if(preloaded) planned=0L;
    }

    static RouteLotSnapshot one(JdbcTemplate db,RouteLotRules access,long id,boolean lock) {
        if(lock && db.queryForList("SELECT flow_id FROM badge_order_flow WHERE workorder_id=? FOR UPDATE",id).isEmpty()) throw denied();
        RouteLotSnapshot row=read(db,access,db.queryForList(HEADER+FROM+"e.workorder_id=? "+(lock?"FOR UPDATE":""),id),false).get(id);
        if(row==null) throw denied();
        return row;
    }

    static List<RouteLotOrder> exact(JdbcTemplate db,RouteLotRules access,Set<String> codes,String query,boolean scan) {
        List<Object> args=new ArrayList<>();
        args.add(scan?query:Long.valueOf(query));
        args.addAll(codes);
        String where=scan?"w.workorder_code=? ":"w.serial_no=? ";
        List<Map<String,Object>> rows=db.queryForList(HEADER+","+SHEET+",("+PLANNED+
            "AND m.workorder_id=e.workorder_id AND m.phase=e.phase) planned "+FROM+where+access.routeFilter(codes)+
            "ORDER BY f.updated_at DESC,e.workorder_id DESC",args.toArray());
        List<RouteLotOrder> result=new ArrayList<>();
        for(RouteLotSnapshot row:read(db,access,rows,false).values()) {
            // Keep instruction fields out of the order map. Only instructions() may expose them by role.
            row.sheet=new HashMap<>();
            for(String key:Arrays.asList("notes","platingColor","accessoryRequirements","packagingRequirements"))
                row.sheet.put(key,row.order.remove(key));
            row.planned=number(row.order.remove("planned"));
            result.add(new RouteLotOrder(db,access,number(row.order.get("workorderId")),row));
        }
        return result;
    }

    static List<RouteLotOrder> batch(JdbcTemplate db,RouteLotRules access,List<Long> ids) {
        List<RouteLotOrder> result=new ArrayList<>();
        if(ids.isEmpty()) return result;
        String marks=String.join(",",Collections.nCopies(ids.size(),"?"));
        Map<Long,RouteLotSnapshot> rows=read(db,access,db.queryForList(HEADER+FROM+"e.workorder_id IN ("+marks+")",ids.toArray()),true);
        for(long id:ids) {
            RouteLotSnapshot row=rows.get(id);
            if(row!=null) result.add(new RouteLotOrder(db,access,id,row));
        }
        return result;
    }

    private static Map<Long,RouteLotSnapshot> read(JdbcTemplate db,RouteLotRules access,List<Map<String,Object>> rows,boolean preload) {
        Map<Long,RouteLotSnapshot> data=new LinkedHashMap<>();
        for(Map<String,Object> row:rows) data.put(number(row.get("workorderId")),new RouteLotSnapshot(row,preload));
        if(data.isEmpty()) return data;
        String marks=String.join(",",Collections.nCopies(data.size(),"?"));
        Object[] args=data.keySet().toArray();
        List<Map<String,Object>> steps=db.queryForList("SELECT s.stage_id stageId,s.attempt_no attemptNo,s.seq_no seq,s.workshop_code_snapshot code,"+
            "s.workshop_name_snapshot name,s.stage_status status,w.enable_flag enabled,s.workorder_id routeOrderId FROM badge_order_stage s JOIN md_workshop w "+
            "ON s.workshop_id=w.workshop_id WHERE s.workorder_id IN ("+marks+") AND s.seq_no>0 ORDER BY s.workorder_id,s.seq_no",args);
        for(Map<String,Object> row:steps) {
            RouteLotSnapshot order=data.get(number(row.remove("routeOrderId")));
            if(order!=null) order.steps.add(row);
        }
        // Candidate departments alone do not establish material, role or mould assignment.
        if(!access.chief && data.values().removeIf(o->o.steps.stream().noneMatch(s->access.scoped(RouteLotOrder.code(s),o.order)))) {
            if(data.isEmpty()) return data;
            marks=String.join(",",Collections.nCopies(data.size(),"?"));
            args=data.keySet().toArray();
        }
        List<Map<String,Object>> lots=db.queryForList("SELECT l.lot_id lotId,l.workorder_id routeOrderId,l.parent_id parentId,l.stage_id stageId,l.attempt_no attemptNo,"+
            "s.workshop_code_snapshot code,s.workshop_name_snapshot name,l.state,l.quantity,l.initial_qty initialQty,l.actor,"+
            "l.owner_id ownerId,u.nick_name ownerName,registrar.nick_name actorName,l.supplier,l.round_no roundNo,l.check_id checkId,l.paused_at pausedAt,"+
            "l.paused_by pausedBy,l.created_at createdAt,p.state sourceState,p.stage_id sourceId,"+
            "CASE WHEN l.state='WAIT_CHECK' AND p.state='PROVISIONAL' AND s.workshop_code_snapshot='FORGEFLOW-N005' "+
            "THEN IF(origin.state='WORKING' AND origin.stage_id=l.stage_id AND origin.phase=l.phase "+
            "AND origin.sample_round=l.sample_round AND p.sample_round=l.sample_round,origin.owner_id,NULL) "+
            "ELSE p.owner_id END sourceOwner,"+
            "IF(l.paused_at IS NULL,NULL,(SELECT JSON_UNQUOTE(JSON_EXTRACT(m.request_json,'$.reason')) FROM mes_route_movement m "+
            "WHERE m.workorder_id=l.workorder_id AND m.lot_id=l.lot_id AND m.action='PAUSE' ORDER BY m.id DESC LIMIT 1)) pauseReason,"+
            "p.initial_qty sourceQty,ps.workshop_code_snapshot sourceCode,ph.photo_id photoId,"+
            "IF(l.state IN ('WORKING','DIFFERENCE') AND p.state='HANDOVER' AND p.stage_id=l.stage_id AND p.attempt_no=l.attempt_no "+
            "AND (p.parent_id IS NULL OR origin.state='MAKEUP'),1,0) directReceipt "+
            "FROM mes_route_lot l JOIN mes_order_execution e ON e.workorder_id=l.workorder_id AND e.phase=l.phase "+
            "JOIN badge_order_stage s ON s.stage_id=l.stage_id AND s.seq_no>0 AND s.attempt_no=l.attempt_no "+
            "LEFT JOIN mes_route_lot p ON p.lot_id=l.parent_id AND p.workorder_id=l.workorder_id AND p.phase=l.phase "+
            "LEFT JOIN mes_route_lot origin ON origin.lot_id=p.parent_id AND origin.workorder_id=p.workorder_id "+
            "LEFT JOIN badge_order_stage ps ON ps.stage_id=p.stage_id "+
            "LEFT JOIN sys_user registrar ON registrar.user_id=l.actor LEFT JOIN sys_user u ON u.user_id=l.owner_id LEFT JOIN mes_quality_check c ON c.id=l.check_id "+
            "LEFT JOIN mes_route_photo ph ON ph.used_by=c.operation_id "+
            "WHERE l.workorder_id IN ("+marks+") AND l.quantity>0 ORDER BY l.workorder_id,l.lot_id",args);
        markStampRepairs(db,lots);
        for(Map<String,Object> row:lots) {
            RouteLotSnapshot order=data.get(number(row.remove("routeOrderId")));
            if(order!=null) order.lots.add(row);
        }
        if(!lots.isEmpty()) {
            List<Map<String,Object>> issues=db.queryForList("SELECT issue_id issueId,workorder_id routeOrderId,lot_id lotId,kind,status,quantity,reason,actor,created_at createdAt "+
                "FROM mes_route_issue WHERE workorder_id IN ("+marks+") AND status='OPEN' ORDER BY issue_id",args);
            for(Map<String,Object> row:issues) {
                RouteLotSnapshot order=data.get(number(row.remove("routeOrderId")));
                if(order!=null) order.issues.add(row);
            }
        }
        if(preload) preload(db,data,marks,args);
        return data;
    }

    // 返修可以换人，也可由几批合并退回。上色也有 WORKING，只有原制胚领取批或补产起点才结束追溯。
    private static void markStampRepairs(JdbcTemplate db,List<Map<String,Object>> lots) {
        Map<Long,Map<String,Object>> repairs=new HashMap<>();
        for(Map<String,Object> lot:lots) if(STAMP.equals(lot.get("code")) && "WAIT_CHECK".equals(lot.get("state"))
                && "REPAIRING".equals(lot.get("sourceState"))) repairs.put(number(lot.get("lotId")),lot);
        if(repairs.isEmpty()) return;
        List<Object> args=new ArrayList<>(repairs.keySet());
        String marks=String.join(",",Collections.nCopies(args.size(),"?"));
        args.add(actor());
        args.add(actor());
        for(Long id:db.queryForList("WITH RECURSIVE ancestry(waiting_id,lot_id) AS ("+
                "SELECT lot_id,lot_id FROM mes_route_lot WHERE lot_id IN ("+marks+") UNION DISTINCT "+
                "SELECT a.waiting_id,p.lot_id FROM ancestry a JOIN mes_route_lot c ON c.lot_id=a.lot_id "+
                "JOIN badge_order_stage cs ON cs.stage_id=c.stage_id AND cs.workorder_id=c.workorder_id "+
                "LEFT JOIN mes_route_merge m ON m.lot_id=c.lot_id AND c.parent_id IS NULL "+
                "JOIN mes_route_lot p ON p.lot_id=COALESCE(c.parent_id,m.source_id) AND p.workorder_id=c.workorder_id "+
                "AND p.phase=c.phase AND p.sample_round=c.sample_round WHERE c.state<>'MAKEUP' "+
                "AND NOT (c.state='WORKING' AND cs.workshop_code_snapshot='FORGEFLOW-N005')) "+
                "SELECT DISTINCT a.waiting_id FROM ancestry a JOIN mes_route_lot l ON l.lot_id=a.lot_id "+
                "JOIN badge_order_stage s ON s.stage_id=l.stage_id AND s.workorder_id=l.workorder_id AND s.workshop_code_snapshot='FORGEFLOW-N005' "+
                "LEFT JOIN mes_route_lot p ON p.lot_id=l.parent_id AND p.workorder_id=l.workorder_id AND p.phase=l.phase "+
                "AND p.sample_round=l.sample_round AND p.stage_id=l.stage_id WHERE (l.state='WORKING' AND l.owner_id=?) "+
                "OR (l.state='WAIT_CHECK' AND p.state='REPAIRING' AND l.actor=?)",Long.class,args.toArray()))
            repairs.get(id).put("ownStampRepair",true);
    }

    private static void preload(JdbcTemplate db,Map<Long,RouteLotSnapshot> data,String marks,Object[] args) {
        for(Map<String,Object> row:db.queryForList("SELECT t.workorder_id,t.planned,"+
            "CAST(JSON_UNQUOTE(JSON_EXTRACT(a.request_json,'$.ownerId')) AS SIGNED) ownerId FROM ("+
            "SELECT m.workorder_id,SUM(IF(m.action IN ('CLAIM','SEND'),m.quantity,0)) planned,"+
            "MAX(IF(m.action='ASSIGN' AND s.workshop_code_snapshot='FORGEFLOW-N011',m.id,NULL)) lastAssignment "+
            "FROM mes_route_movement m JOIN badge_order_stage s ON s.stage_id=m.stage_id AND s.attempt_no=m.attempt_no AND s.seq_no>0 "+
            "JOIN mes_order_execution e ON e.workorder_id=m.workorder_id AND e.phase=m.phase "+
            "WHERE m.workorder_id IN ("+marks+") AND m.action IN ('CLAIM','SEND','ASSIGN') GROUP BY m.workorder_id"+
            ") t LEFT JOIN mes_route_movement a ON a.id=t.lastAssignment",args)) {
            RouteLotSnapshot order=data.get(number(row.get("workorder_id")));
            if(order==null) continue;
            order.planned=number(row.get("planned"));
            if(row.get("ownerId")!=null) order.owner=number(row.get("ownerId"));
        }
        if(data.values().stream().noneMatch(x->"SAMPLE".equals(x.order.get("phase")))) return;
        for(Map<String,Object> row:db.queryForList("SELECT c.workorder_id,c.stage_id FROM mes_sample_checkpoint c "+
            "JOIN mes_order_execution e ON c.workorder_id=e.workorder_id AND c.sample_round=e.sample_round AND c.artwork_id=e.artwork_id "+
            "JOIN badge_order_stage s ON s.stage_id=c.stage_id AND s.attempt_no=c.attempt_no "+
            "WHERE c.workorder_id IN ("+marks+") AND c.status='RELEASED' AND c.released_by IS NOT NULL",args)) {
            RouteLotSnapshot order=data.get(number(row.get("workorder_id")));
            if(order!=null) order.released.add(number(row.get("stage_id")));
        }
    }
}
