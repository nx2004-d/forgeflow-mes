package com.forgeflow.mes.order;

import org.springframework.jdbc.core.JdbcTemplate;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import static com.forgeflow.mes.order.ExecutionRegistry.*;
import static com.forgeflow.mes.order.RouteLotRules.*;
import static com.forgeflow.mes.order.WorkshopAlertTime.*;

/** One current projection for both the background scanner and the read-only workbench. */
final class WorkshopAlertFacts {
    static final String REVIEW="FORGEFLOW-N001",MOULD="FORGEFLOW-N002",SHIP="FORGEFLOW-N021",TO_PLATE="FORGEFLOW-N008",TO_PRINT="FORGEFLOW-N016";
    static final List<String> CODES=Arrays.asList(REVIEW,MOULD,STAMP,ALLOY,TO_PLATE,PLATE,COLOR,COLOR_QC,TO_PRINT,PRINT,PACK,SHIP);
    static boolean production(String code) {return CODES.contains(code) && !REVIEW.equals(code) && !SHIP.equals(code);}
    private final JdbcTemplate db;
    private final LocalDateTime now;
    private final Map<Long,List<LocalDateTime[]>> orderPauses=new HashMap<>(),lotPauses=new HashMap<>();
    private final Map<String,Map<String,Object>> rows=new LinkedHashMap<>();

    WorkshopAlertFacts(JdbcTemplate db,LocalDateTime now) {this.db=db;this.now=now;}

    private static final String LIVE=
        "SELECT e.workorder_id workorderId,CAST(w.serial_no AS CHAR) serialNo,DATE_FORMAT(w.request_date,'%Y-%m-%d') requestDate,"+
        "f.version,f.flow_status flowStatus,f.current_stage_id currentStage,e.state executionState,e.phase,"+
        "e.opened_by openedBy,sa.sales_user_id salesUserId,s.workshop_id workshopId,s.received_by receivedBy,"+
        "e.mould_user_id mouldUserId,JSON_UNQUOTE(JSON_EXTRACT(e.spec_json,'$.material')) material,"+
        "IF(e.phase='SAMPLE',e.sample_quantity,w.quantity) requiredQty,s.stage_id stageId,s.attempt_no attemptNo,"+
        "s.seq_no seq,s.stage_status stageStatus,s.workshop_code_snapshot code,s.workshop_name_snapshot name,"+
        at("COALESCE(s.received_at,s.handed_off_at,s.updated_at)")+" stageStart,"+
        "l.lot_id lotId,l.state,l.owner_id ownerId,l.quantity,l.paused_seconds pausedSeconds,"+
        at("l.created_at")+" lotStart,"+at("l.paused_at")+" pausedAt,wp.id pauseId,"+
        "src.owner_id sourceOwner,ss.stage_id sourceStage,ss.attempt_no sourceAttempt,ss.workshop_code_snapshot sourceCode,ss.workshop_name_snapshot sourceName,"+
        "a.id assignment,CAST(JSON_UNQUOTE(JSON_EXTRACT(a.request_json,'$.ownerId')) AS UNSIGNED) colorOwner,"+
        "i.issue_id issueId,i.kind issueKind,i.quantity issueQty,i.actor issueActor,"+at("i.created_at")+" issueStart,"+
        "ch.change_id changeId,ch.requested_by requester,ch.first_seq cut,"+at("ch.requested_at")+" changeStart,"+
        "cp.id checkpoint,cp.status sampleState,cp.sample_quantity sampleQty,"+at("COALESCE(cp.decided_at,cp.created_at)")+" sampleStart,"+
        "cs.id caseId,cs.judged_by judgedBy,"+at("COALESCE(cs.judged_at,cs.created_at)")+" caseStart,"+
        "DATE_FORMAT(DATE_ADD(ship.closed_at,INTERVAL 8 HOUR),'%Y-%m-%d %H:%i:%s') shippedAt,"+
        "p.operator_minutes baseM,p.department_minutes deptM,p.chief_minutes chiefM,"+
        "DATE_FORMAT(d.due_at,'%Y-%m-%d %H:%i:%s') dueAt,"+at("d.updated_at")+" adjustedAt "+
        "FROM mes_order_execution e JOIN badge_order_flow f ON f.workorder_id=e.workorder_id "+
        "JOIN pro_workorder w ON w.workorder_id=e.workorder_id "+
        "JOIN badge_order_stage s ON s.flow_id=f.flow_id AND s.workorder_id=e.workorder_id AND s.seq_no>0 "+
        "JOIN md_workshop m ON m.workshop_id=s.workshop_id AND m.enable_flag='Y' ";

    // A scan can reach a stage through any of these four paths. UNION keeps lot quantities counted once.
    private static final String CANDIDATE_STAGES=
        "JOIN (SELECT current_stage_id stage_id FROM badge_order_flow WHERE template_version='explicit-v1' "+
        "AND flow_status IN ('ACTIVE','ON_HOLD') AND current_stage_id IS NOT NULL "+
        "UNION SELECT stage_id FROM mes_route_lot WHERE quantity>0 AND state NOT IN ('PACKED','ISOLATED') "+
        "UNION SELECT st.stage_id FROM mes_execution_change c JOIN badge_order_stage st "+
        "ON st.workorder_id=c.workorder_id AND st.seq_no=c.first_seq WHERE c.status='PENDING' "+
        "UNION SELECT stage_id FROM mes_shipping_dispatch) candidates ON candidates.stage_id=s.stage_id ";

    private static final String DETAILS=
        "LEFT JOIN mes_order_sales sa ON sa.workorder_id=e.workorder_id "+
        "LEFT JOIN mes_workshop_pause wp ON wp.active_order=e.workorder_id "+
        "LEFT JOIN mes_sample_resume r ON r.workorder_id=e.workorder_id "+
        "LEFT JOIN mes_execution_change ch ON ch.workorder_id=e.workorder_id AND ch.status='PENDING' "+
        "LEFT JOIN mes_sample_checkpoint cp ON cp.workorder_id=e.workorder_id AND cp.stage_id=s.stage_id AND cp.attempt_no=s.attempt_no "+
        "AND cp.sample_round=e.sample_round AND cp.artwork_id=e.artwork_id AND cp.status IN ('PENDING','CONFIRMED') "+
        "LEFT JOIN mes_shipping_dispatch ship ON ship.workorder_id=e.workorder_id AND ship.stage_id=s.stage_id "+
        "LEFT JOIN mes_shipping_proof proof ON proof.workorder_id=ship.workorder_id "+
        "LEFT JOIN mes_customer_confirmation cc ON cc.workorder_id=ship.workorder_id "+
        "LEFT JOIN mes_after_sales_case cs ON cs.workorder_id=ship.workorder_id AND cs.resolved_at IS NULL "+
        "LEFT JOIN mes_route_lot l ON l.workorder_id=e.workorder_id AND l.stage_id=s.stage_id AND l.attempt_no=s.attempt_no "+
        "AND l.phase=e.phase AND l.quantity>0 AND l.state NOT IN ('PACKED','ISOLATED') "+
        "LEFT JOIN mes_route_lot src ON src.lot_id=l.parent_id AND src.workorder_id=e.workorder_id AND src.phase=l.phase "+
        "LEFT JOIN badge_order_stage ss ON ss.stage_id=src.stage_id AND ss.workorder_id=e.workorder_id AND ss.seq_no>0 AND ss.attempt_no=src.attempt_no "+
        "AND ss.stage_status NOT IN ('SKIPPED','CANCELED') AND EXISTS(SELECT 1 FROM md_workshop enabled "+
        "WHERE enabled.workshop_id=ss.workshop_id AND enabled.enable_flag='Y') "+
        "LEFT JOIN mes_workshop_policy p ON p.code=IF(l.state='PROVISIONAL',ss.workshop_code_snapshot,s.workshop_code_snapshot) "+
        "LEFT JOIN mes_workshop_deadline d ON d.workorder_id=e.workorder_id AND d.stage_id=IF(l.state='PROVISIONAL',ss.stage_id,s.stage_id) "+
        "AND d.attempt_no=IF(l.state='PROVISIONAL',ss.attempt_no,s.attempt_no) "+
        "LEFT JOIN mes_route_issue i ON i.issue_id=(SELECT MAX(ii.issue_id) FROM mes_route_issue ii "+
        "WHERE ii.workorder_id=l.workorder_id AND ii.status='OPEN' AND ii.lot_id=l.lot_id) "+
        "LEFT JOIN mes_route_movement a ON s.workshop_code_snapshot='FORGEFLOW-N011' AND a.id=(SELECT MAX(aa.id) "+
        "FROM mes_route_movement aa WHERE aa.workorder_id=e.workorder_id AND aa.stage_id=s.stage_id "+
        "AND aa.attempt_no=s.attempt_no AND aa.phase=e.phase AND aa.action='ASSIGN') "+
        "WHERE f.template_version='explicit-v1' AND w.status<>'CANCELED' AND s.stage_status NOT IN ('SKIPPED','CANCELED') AND ("+
        "(f.flow_status IN ('ACTIVE','ON_HOLD') AND e.state IN ('ACTIVE','CHANGE_PENDING') AND "+
        "(e.phase<>'SAMPLE' OR s.seq_no>=COALESCE(r.first_seq,1) OR ch.first_seq=s.seq_no) AND ("+
        "(s.stage_status IN ('WAIT_RECEIVE','IN_PROGRESS','SAMPLE_HOLD') AND (s.stage_id=f.current_stage_id OR l.lot_id IS NOT NULL)) "+
        "OR l.state='LOSS' OR (ch.change_id IS NOT NULL AND s.seq_no=ch.first_seq))) OR "+
        "(ship.workorder_id IS NOT NULL AND (f.flow_status='SHIPPED' AND cc.workorder_id IS NULL AND proof.workorder_id IS NOT NULL OR "+
        "f.flow_status IN ('SHIPPED','CLOSED') AND cs.id IS NOT NULL)))";

    List<Map<String,Object>> read(Long order,Long serial) {
        String filter=order!=null?" AND e.workorder_id=?":serial==null?"":" AND w.serial_no=?";
        Object[] args=filter.isEmpty()?new Object[0]:new Object[]{order!=null?order:serial};
        String stages=filter.isEmpty()?CANDIDATE_STAGES:"";
        List<Map<String,Object>> raw=db.queryForList(LIVE+stages+DETAILS+filter+" ORDER BY e.workorder_id,s.seq_no,l.lot_id",args);
        Map<Long,List<Map<String,Object>>> orders=new LinkedHashMap<>();
        for(Map<String,Object> r:raw) orders.computeIfAbsent(number(r.get("workorderId")),k->new ArrayList<>()).add(r);
        if(orders.isEmpty()) return Collections.emptyList();
        loadPauses(orders.keySet());
        for(List<Map<String,Object>> group:orders.values()) {
            for(Map<String,Object> item:group) describe(item);
            shortage(group);
        }
        return new ArrayList<>(rows.values());
    }

    private void loadPauses(Set<Long> ids) {
        String marks=String.join(",",Collections.nCopies(ids.size(),"?"));
        Object[] args=ids.toArray();
        db.query("SELECT workorder_id,"+at("started_at")+","+at("ended_at")+" FROM mes_workshop_pause WHERE workorder_id IN ("+marks+")",
            rs->{orderPauses.computeIfAbsent(rs.getLong(1),k->new ArrayList<>()).add(new LocalDateTime[]{parse(rs.getString(2)),parse(rs.getString(3))});},args);
        // A batch's own clock overlaps with the order clock, so a scalar sum overcounts.
        Map<Long,LocalDateTime> start=new HashMap<>();
        db.query("SELECT lot_id,action,"+at("created_at")+" FROM mes_route_movement WHERE action IN ('PAUSE','RESUME') "+
            "AND workorder_id IN ("+marks+") ORDER BY id",rs->{
            long key=rs.getLong(1);
            LocalDateTime time=parse(rs.getString(3));
            if("PAUSE".equals(rs.getString(2))) start.put(key,time);
            else if(start.containsKey(key)) lotPauses.computeIfAbsent(key,k->new ArrayList<>()).add(new LocalDateTime[]{start.remove(key),time});
        },args);
    }

    private void describe(Map<String,Object> r) {
        String code=(String)r.get("code"),state=(String)r.get("state");
        if(!CODES.contains(code)) return;
        if(r.get("shippedAt")!=null) {
            boolean pending=r.get("caseId")!=null,judge=pending && r.get("judgedBy")==null;
            add(r,pending?"AFTER_SALES":"CONFIRM","CUSTOMER",judge?"JUDGE":"SALES",judge?null:r.get("salesUserId"),
                judge?"判责主管":"业务员",pending?"caseStart":"shippedAt",
                judge?"请主管核实售后问题的责任归属":pending?"责任已核实，请业务员登记处理结果":"已发货，待业务员确认客户收货及质量情况");
            return;
        }
        if(r.get("changeId")!=null && number(r.get("seq"))>=number(r.get("cut"))) {
            if(number(r.get("seq"))==number(r.get("cut")))
                add(r,"CHANGE","ORDER","APPROVE",null,"审批主管","changeStart","受变更影响，待主管核对版本和在制品处置");
            return;
        }
        if(REVIEW.equals(code)) return;
        if("SAMPLE_HOLD".equals(r.get("stageStatus"))) {
            if(r.get("checkpoint")!=null) {
                boolean confirmed="CONFIRMED".equals(r.get("sampleState"));
                add(r,"CONFIRM","SAMPLE",confirmed?"OPEN":"SALES",r.get(confirmed?"openedBy":"salesUserId"),confirmed?"开单员":"业务员","sampleStart",
                    confirmed?"客户已确认样品，请开单员核对放行":"待业务员登记客户的样品意见");
            }
            return;
        }
        if("ON_HOLD".equals(r.get("flowStatus")) && r.get("pauseId")==null) return;
        if(state==null) {
            if(MOULD.equals(code) || ALLOY.equals(code))
                add(r,"PRODUCE","ORDER","MOULD",r.get("mouldUserId"),"刻模人员","stageStart",
                    MOULD.equals(code)?"请指定刻模人员核实模具及图稿":"请指定刻模人员核对合金外发");
            else if(STAMP.equals(code)) add(r,"PRODUCE","LOT","MAKER",null,"冲压人员","stageStart","待对应材料的冲压人员领取");
            else if(COLOR.equals(code)) add(r,"PRODUCE","LOT","ASSIGN",null,"上色主管","stageStart","请指定上色负责人");
            else if(SHIP.equals(code)) add(r,"HANDOVER","ORDER","SHIP",r.get("receivedBy"),"发货员","stageStart","待发货员核对出货资料");
            else add(r,"RECEIVE","LOT","QC",null,"本工序专检","stageStart","请核对待接收的实物与前序交接");
            return;
        }
        Object owner=COLOR.equals(code)?r.get("colorOwner"):r.get("ownerId");
        String receive=COLOR.equals(code)?owner==null?"ASSIGN":"MAKER":"QC";
        String label=COLOR.equals(code)?owner==null?"上色主管":"上色人员":"本工序专检";
        if(Arrays.asList("PARTIAL","CORRECT","DISPUTE").contains(r.get("issueKind"))) {
            add(r,"APPROVAL","LOT","MANAGER",null,"部门主管","issueStart","待主管核对分批申请、差额更正或责任争议");
            return;
        }
        switch(state) {
            case "WORKING":
                add(r,"WORKING","LOT","MAKER",owner,"生产人员","lotStart","正在生产，请核实本批实际报工数");break;
            case "HANDOVER":
                add(r,"RECEIVE","LOT",receive,owner,label,"lotStart","待接收并核实交出数与实收数");break;
            case "OUTSIDE":
                add(r,"OUTSIDE","LOT","QC",null,"回厂专检","lotStart","在外加工，回厂后请登记本批实收数");break;
            case "WAIT_CHECK":
                add(r,"INSPECT","LOT","QC",owner,"本工序专检","lotStart","待专检核对实检数、合格数与不良数");break;
            case "PASS":
                add(r,"HANDOVER","LOT","QC",owner,"本工序专检","lotStart",PACK.equals(code)?"待复核包装及成品照":"待核对本批放行与交接");break;
            case "PROVISIONAL":
                if(r.get("sourceStage")==null) return;
                add(r,"PROVISIONAL","LOT","MAKER",r.get("sourceOwner"),"前序生产人员","issueStart","实物已暂收，请前序补报并完成专检");break;
            case "DIFFERENCE":
                add(r,"DIFFERENCE","LOT",receive,owner,label,"issueStart","交接有差额，请双方核实补收或申请更正");break;
            case "DEFECT":
                add(r,"DEFECT","LOT","QC",owner,"本工序专检","issueStart","请核对不良件责任和处理工序");break;
            case "REPAIRING":
                add(r,"REWORK","LOT",COLOR.equals(code)||STAMP.equals(code)?"MAKER":"QC",owner,"返工人员","lotStart","请核对本轮返工实物并送复检");break;
            case "MAKEUP":
                add(r,"REWORK","LOT",ALLOY.equals(code)?"MOULD":"MAKER",ALLOY.equals(code)?r.get("mouldUserId"):null,
                    "制胚人员","lotStart","主管已核准补产，请核对补产数和原单");break;
            default: break;
        }
    }

    private void shortage(List<Map<String,Object>> group) {
        Map<String,Object> first=null;
        long passed=0;
        for(Map<String,Object> r:group) {
            if(!"BULK".equals(r.get("phase")) || r.get("changeId")!=null || r.get("shippedAt")!=null) return;
            if(!Arrays.asList("PASS","LOSS").contains(r.get("state"))) return;
            if("PASS".equals(r.get("state"))) passed+=number(r.get("quantity"));
            if(first==null || r.get("lotStart").toString().compareTo(first.get("lotStart").toString())>0) first=r;
        }
        if(first==null || first.get("requiredQty")==null) return;
        long missing=number(first.get("requiredQty"))-passed;
        if(missing<=0) return;
        Map<String,Object> r=new LinkedHashMap<>(first);
        r.put("quantity",missing);
        add(r,"SHORTAGE","LOT","MANAGER",null,"生产主管","lotStart","可用合格数不足，请核实返工、备用件或补产，禁止欠数发货");
    }

    private void add(Map<String,Object> r,String kind,String source,String role,Object owner,String label,String startField,String reason) {
        boolean lot="LOT".equals(source) && r.get("lotId")!=null;
        boolean sample="SAMPLE".equals(source),customer="CUSTOMER".equals(source),change="CHANGE".equals(kind);
        boolean provisional="PROVISIONAL".equals(kind) && r.get("sourceCode")!=null;
        Object lotId=lot?r.get("lotId"):null,issue=lot?r.get("issueId"):null;
        Object event=sample?r.get("checkpoint"):customer?r.get("caseId"):change?r.get("changeId"):r.get("assignment");
        String code=(String)r.get(provisional?"sourceCode":"code");
        Object stage=r.get(provisional?"sourceStage":"stageId"),attempt=r.get(provisional?"sourceAttempt":"attemptNo");
        String key=OrderFields.sha(Arrays.asList(r.get("workorderId"),stage,attempt,r.get("phase"),
            kind,lotId,issue,event,owner,label).toString().getBytes(StandardCharsets.UTF_8));
        if(rows.containsKey(key)) return;
        LocalDateTime start=parse(r.get(startField));
        if(start==null) start=parse(r.get("lotStart"));
        if(start==null) start=parse(r.get("stageStart"));
        long raw=seconds(start,now);
        boolean exception=Arrays.asList("DIFFERENCE","DEFECT","PROVISIONAL","APPROVAL","CHANGE","SHORTAGE","AFTER_SALES","CONFIRM").contains(kind);
        boolean paused=lot && r.get("pausedAt")!=null || r.get("pauseId")!=null;
        List<LocalDateTime[]> spans=new ArrayList<>(orderPauses.getOrDefault(r.get("workorderId"),Collections.emptyList()));
        if(lot) {
            spans.addAll(lotPauses.getOrDefault(lotId,Collections.emptyList()));
            if(r.get("pausedAt")!=null) spans.add(new LocalDateTime[]{parse(r.get("pausedAt")),null});
        }
        long stopped=pausedSeconds(start,now,spans);
        if(lot && r.get("pausedSeconds")!=null) stopped=Math.min(raw,Math.max(stopped,number(r.get("pausedSeconds"))));
        long elapsed=raw-stopped;
        LocalDateTime due=parse(r.get("dueAt"));
        if(due!=null && !exception && r.get("adjustedAt")!=null)
            due=due.plusSeconds(pausedSeconds(parse(r.get("adjustedAt")),now,spans));
        int[] limits=r.get("baseM")==null?null:new int[]{(int)number(r.get("baseM")),(int)number(r.get("deptM")),(int)number(r.get("chiefM"))};
        int level=paused && !exception?0:level(exception?raw:elapsed,now,due,limits);
        boolean held=r.get("pauseId")!=null;
        boolean editable=!sample && !change && !customer && "ACTIVE".equals(r.get("executionState")) &&
            production(code) && Arrays.asList("IN_PROGRESS","WAIT_RECEIVE").contains(r.get("stageStatus"));
        if(paused && !exception) {
            kind="PAUSE";
            reason=held?"生产主管已暂停整单，恢复后继续计时":"本批已暂停，请原经办人或主管恢复";
        }
        String requested=(String)r.get("requestDate");
        Object quantity=sample?r.get("sampleQty"):change || customer?null:"APPROVAL".equals(kind)?r.get("issueQty"):r.get("quantity");
        rows.put(key,map("key",key,"workorderId",r.get("workorderId"),"serialNo",r.get("serialNo"),"stageId",stage,
            "attemptNo",attempt,"lotId",lotId,"issueId",issue,"batchNo",lotId==null?null:"B"+lotId,
            "version",r.get("version"),"code",code,"name",r.get(provisional?"sourceName":"name"),"kind",kind,
            "status",Arrays.asList("WORKING","REWORK","OUTSIDE").contains(kind)?"PROCESSING":"WAITING","owner",label,
            "quantity",quantity,"startedAt",start.format(DATE),"endedAt",null,"elapsedSeconds",elapsed,"pausedSeconds",stopped,
            "waitSeconds",exception?raw:0,"dueAt",r.get("dueAt"),"requestDate",requested,
            "risk",risk(now.toLocalDate(),requested==null?null:LocalDate.parse(requested)),"level","","reason",reason,"source",source,
            "_role",role,"_owner",owner,"_event",event,"_requester",r.get("requester"),
            "_issueActor",r.get("issueActor"),"_workshop",r.get("workshopId"),"_material",r.get("material"),"_mould",r.get("mouldUserId"),"_level",level,
            "_editable",editable,"_held",held));
    }
}
