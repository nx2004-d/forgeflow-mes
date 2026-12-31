package com.forgeflow.mes.order;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Fixed read projections. Never forward a controller response, note, file URL or request payload to a model. */
@Service
public class McpTools {
    static final Map<String,String> TOOLS;
    static {
        Map<String,String> tools=new LinkedHashMap<>();
        tools.put("order_progress","查询工单、核定版本、当前工序及实物批次");
        tools.put("order_blockers","查询卡单、未补报、待核差额和待处置事项");
        tools.put("order_owners","查询当前工序、批次及督办责任人");
        tools.put("outsourcing_batches","查询外协批次、回厂进度与检验数量");
        tools.put("delivery_risk","查询承诺交期、预计完工、预计出货及瓶颈");
        tools.put("quality_exceptions","查询不合格与复检处置状态");
        tools.put("daily_production","按北京时间查询授权工单当日分工序生产记录");
        TOOLS=Collections.unmodifiableMap(tools);
    }
    private static final int LIMIT=100;
    private static final String CURRENT_CHECK="(s.seq_no>0 AND s.attempt_no=q.attempt_no "+
        "AND s.stage_status NOT IN ('SKIPPED','CANCELED','DONE') AND f.flow_status IN ('ACTIVE','WAIT_CLOSE'))";
    private static final String ACTIVE_LOT=" JOIN badge_order_stage s ON s.stage_id=l.stage_id AND s.workorder_id=l.workorder_id "+
        "AND s.seq_no>0 AND s.attempt_no=l.attempt_no AND s.stage_status NOT IN ('SKIPPED','CANCELED','DONE') "+
        "JOIN mes_order_execution e ON e.workorder_id=l.workorder_id AND e.phase=l.phase AND e.sample_round=l.sample_round ";
    private final McpGrants grants;
    private final OrderAccess access;
    private final JdbcTemplate db;
    private final OperationsInsightService operations;

    public McpTools(McpGrants grants,OrderAccess access,JdbcTemplate db,OperationsInsightService operations) {
        this.grants=grants;this.access=access;this.db=db;this.operations=operations;
    }

    static long positiveId(Object raw) {
        String s=Objects.toString(raw,"");
        if(!s.matches("[1-9][0-9]{0,18}")) throw McpGrants.invalid();
        try {return Long.parseLong(s);} catch(NumberFormatException invalid) {throw McpGrants.invalid();}
    }

    static Map<String,Object> map(Object... pairs) {
        Map<String,Object> out=new LinkedHashMap<>();
        for(int i=0;i<pairs.length;i+=2) out.put((String)pairs[i],pairs[i+1]);
        return out;
    }

    static final class Trace {
        String tool="invalid";
        Long order;
        String day;
    }

    static LocalDate day(Object input) {
        String text=Objects.toString(input,"");
        if(!text.matches("[12][0-9]{3}-[0-9]{2}-[0-9]{2}")) throw McpGrants.invalid();
        try {return LocalDate.parse(text);} catch(DateTimeParseException invalid) {throw McpGrants.invalid();}
    }

    private static String at(String column) {
        return "DATE_FORMAT("+WorkshopTime.local(column)+",'%Y-%m-%d %H:%i:%s')";
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> call(McpGrants.Grant grant,String tool,Map<String,Object> arguments,Trace trace) {
        if(!TOOLS.containsKey(tool) || !grant.tools.contains(tool)) throw McpGrants.denied();
        trace.tool=tool;
        boolean summary="daily_production".equals(tool);
        String key=summary?"date":"serialNo";
        if(arguments.size()!=1 || !(arguments.get(key) instanceof String)) throw McpGrants.invalid();
        Map<String,Long> scope=grants.scope(grant);
        Map<String,Object> out=map("asOf",db.queryForObject("SELECT DATE_FORMAT("+WorkshopTime.NOW+
            ",'%Y-%m-%d %H:%i:%s')",String.class),"timezone","Asia/Shanghai","tool",tool);
        if(summary) {
            LocalDate date=day(arguments.get(key));
            trace.day=date.toString();
            out.put("scope",map("date",trace.day,"serialNos",new ArrayList<>(scope.keySet())));
            daily(out,date,grant.id);
            return out;
        }
        String serial=Long.toString(positiveId(arguments.get("serialNo")));
        Long order=scope.get(serial);
        if(order==null) throw McpGrants.denied();
        trace.order=order;
        out.put("scope",map("serialNo",serial,"orderId",String.valueOf(order)));
        switch(tool) {
            case "order_progress": progress(out,order);break;
            case "order_blockers": blockers(out,order);break;
            case "order_owners": owners(out,order);break;
            case "quality_exceptions": quality(out,order);break;
            case "delivery_risk": forecast(out,operations.forecast(order));break;
            case "outsourcing_batches": outside(out,operations.outsourcing(order));break;
            default: throw McpGrants.denied();
        }
        return out;
    }

    private static void bounded(Map<String,Object> out,String name,List<?> rows) {
        out.put(name,rows.subList(0,Math.min(LIMIT,rows.size())));
        if(rows.size()>LIMIT) out.put("truncated",true);
    }

    private void progress(Map<String,Object> out,long id) {
        out.put("order",db.queryForMap("SELECT w.status,IF(w.quantity_specified=1,w.quantity,NULL) ordered,"+
            "f.flow_id flowId,f.flow_status flowStatus,f.version flowVersion,"+at("f.updated_at")+" updatedAt,"+
            "e.phase,e.revision,e.sample_round sampleRound,e.state executionState,s.stage_id stageId,"+
            "s.workshop_code_snapshot stageCode,s.workshop_name_snapshot stageName,s.attempt_no attempt,"+
            "s.stage_status stageStatus FROM pro_workorder w LEFT JOIN badge_order_flow f ON f.workorder_id=w.workorder_id "+
            "LEFT JOIN badge_order_stage s ON s.stage_id=f.current_stage_id AND s.flow_id=f.flow_id "+
            "LEFT JOIN mes_order_execution e ON e.workorder_id=w.workorder_id WHERE w.workorder_id=?",id));
        bounded(out,"lots",db.queryForList("SELECT l.lot_id lotId,l.stage_id stageId,l.state,l.phase,l.revision,"+
            "l.round_no roundNo,l.quantity,l.paused_at IS NOT NULL paused FROM mes_route_lot l "+
            "JOIN badge_order_stage s ON s.workorder_id=l.workorder_id AND s.stage_id=l.stage_id AND s.seq_no>0 "+
            "AND s.attempt_no=l.attempt_no JOIN mes_order_execution e ON e.workorder_id=l.workorder_id AND e.phase=l.phase "+
            "AND e.sample_round=l.sample_round "+
            "WHERE l.workorder_id=? AND l.quantity>0 ORDER BY l.lot_id LIMIT 101",id));
        out.put("sourceRecords",Arrays.asList("pro_workorder","badge_order_flow","badge_order_stage","mes_order_execution","mes_route_lot"));
        out.put("basis","按批次列示剩余实物。损耗、隔离、暂收与已报工分列，不能跨工序相加。");
    }

    private void blockers(Map<String,Object> out,long id) {
        List<Map<String,Object>> rows=db.queryForList(
            "SELECT 'mes_order_execution' source,workorder_id recordId,state kind,NULL quantity FROM mes_order_execution "+
            "WHERE workorder_id=? AND state NOT IN ('ACTIVE','CANCELED','CLOSED','FINISHED') "+
            "UNION ALL SELECT 'badge_order_stage',s.stage_id,s.stage_status,NULL FROM badge_order_stage s "+
            "JOIN badge_order_flow f ON f.flow_id=s.flow_id AND f.current_stage_id=s.stage_id WHERE s.workorder_id=? "+
            "AND f.flow_status='ACTIVE' AND s.stage_status IN ('WAIT_RECEIVE','ROUTE_HOLD','REWORK_HOLD') "+
            "UNION ALL SELECT 'mes_order_kitting',id,IF(substitution_status='PENDING','MATERIAL_REVIEW','MATERIAL_SHORT'),"+
            "NULL FROM mes_order_kitting WHERE workorder_id=? AND (substitution_status='PENDING' OR confirmed_qty<required_qty) "+
            "UNION ALL SELECT 'mes_route_issue',i.issue_id,i.kind,i.quantity FROM mes_route_issue i "+
            "JOIN mes_route_lot l ON l.lot_id=i.lot_id AND l.workorder_id=i.workorder_id "+ACTIVE_LOT+
            "WHERE i.workorder_id=? AND i.status='OPEN' "+
            "UNION ALL SELECT 'mes_stage_exception_case',case_id,kind,quantity FROM mes_stage_exception_case "+
            "WHERE workorder_id=? AND status='PENDING' "+
            "UNION ALL SELECT 'mes_quality_check',q.id,IF(q.origin='PENDING','FORM_PENDING',"+
            "IF(q.status='REPAIRED','RECHECK','QUALITY_OPEN')),q.rejected FROM mes_quality_check q "+
            "JOIN badge_order_stage s ON s.stage_id=q.stage_id JOIN badge_order_flow f ON f.flow_id=s.flow_id "+
            "WHERE s.workorder_id=? AND (q.status IN ('OPEN','REPAIRED') OR q.origin='PENDING') "+
            "AND q.origin NOT IN ('REQUEST','CANCELED') AND "+CURRENT_CHECK+" "+
            "UNION ALL SELECT 'mes_route_lot',l.lot_id,IF(l.paused_at IS NULL,l.state,'PAUSED'),l.quantity "+
            "FROM mes_route_lot l "+ACTIVE_LOT+"WHERE l.workorder_id=? "+
            "AND l.quantity>0 AND (l.paused_at IS NOT NULL OR l.state IN ('OUTSIDE','HANDOVER','WAIT_CHECK')) "+
            "UNION ALL SELECT 'mes_plating_handoff_line',hl.handoff_line_id,'HANDOFF_REVIEW',hl.quantity-hl.received_quantity "+
            "FROM mes_plating_handoff_line hl JOIN mes_plating_inspection i ON i.inspection_id=hl.inspection_id "+
            "JOIN mes_plating_return_line r ON r.return_line_id=i.return_line_id JOIN mes_plating_dispatch_line d "+
            "ON d.dispatch_line_id=r.dispatch_line_id JOIN badge_order_stage s ON s.stage_id=d.stage_id "+
            "AND s.workorder_id=d.workorder_id AND s.attempt_no=d.stage_attempt_no WHERE d.workorder_id=? "+
            "AND s.seq_no>0 AND s.stage_status NOT IN ('DONE','CANCELED','SKIPPED') "+
            "AND hl.received_at IS NOT NULL AND hl.quantity>hl.received_quantity "+
            "ORDER BY source,recordId LIMIT 101",id,id,id,id,id,id,id,id);
        bounded(out,"sourceRecords",rows);
        out.put("basis","只列有记录的阻塞和待处置事项，同一批次可能涉及多条记录。无记录时不能据此判定已完工。");
    }

    private void owners(Map<String,Object> out,long id) {
        boolean reveal=access.has("system:user:query");
        bounded(out,"sourceRecords",db.queryForList("SELECT a.source,a.recordId,a.stageId,a.duty,"+
            "a.personId,IF(?,NULLIF(u.nick_name,''),NULL) displayName FROM ("+
            "SELECT 'badge_order_stage' AS source,s.stage_id recordId,s.stage_id stageId,'RECEIVER' duty,s.received_by personId "+
            "FROM badge_order_stage s JOIN badge_order_flow f ON f.current_stage_id=s.stage_id AND s.flow_id=f.flow_id "+
            "WHERE s.workorder_id=? AND f.flow_status='ACTIVE' UNION ALL "+
            "SELECT 'mes_route_lot',l.lot_id,l.stage_id,'ASSIGNEE',l.owner_id FROM mes_route_lot l "+
            "JOIN badge_order_stage s ON s.stage_id=l.stage_id AND s.attempt_no=l.attempt_no AND s.seq_no>0 "+
            "JOIN mes_order_execution e ON e.workorder_id=l.workorder_id AND e.phase=l.phase AND e.sample_round=l.sample_round AND e.state='ACTIVE' "+
            "WHERE l.workorder_id=? AND l.quantity>0 AND l.owner_id IS NOT NULL AND l.state NOT IN ('LOSS','ISOLATED','PACKED') "+
            "UNION ALL SELECT 'mes_coordination_case',c.id,c.stage_id,'SUPERVISOR',c.supervisor_id "+
            "FROM mes_coordination_case c WHERE c.workorder_id=? AND c.case_status NOT IN ('DONE','CANCELED')) a "+
            "LEFT JOIN sys_user u ON u.user_id=a.personId AND u.status='0' AND u.del_flag='0' "+
            "ORDER BY a.source,a.recordId LIMIT 101",reveal,id,id,id));
        out.put("basis","仅按签收、指派和督办记录确定。未签收或未指派的责任人待核。");
    }

    private void quality(Map<String,Object> out,long id) {
        bounded(out,"sourceRecords",db.queryForList("SELECT q.id checkId,s.stage_id stageId,s.workshop_code_snapshot stageCode,"+
            "q.attempt_no attempt,q.round_no roundNo,q.quantity inspected,q.rejected,q.status,q.disposition,"+
            "NOT "+CURRENT_CHECK+" archived,"+at("q.created_at")+" checkedAt FROM mes_quality_check q "+
            "JOIN badge_order_stage s ON s.stage_id=q.stage_id JOIN badge_order_flow f ON f.flow_id=s.flow_id "+
            "WHERE s.workorder_id=? AND q.rejected>0 AND q.origin NOT IN ('PENDING','REQUEST','CANCELED') "+
            "ORDER BY q.id DESC LIMIT 101",id));
        out.put("basis","mes_quality_check 不良记录，按轮次列示。已关闭记录不计入当前未处置数量。");
    }

    private void daily(Map<String,Object> out,LocalDate date,long grantId) {
        String join=" JOIN mes_mcp_order a ON a.workorder_id=m.workorder_id AND a.grant_id=? "+
            "JOIN pro_workorder w ON w.workorder_id=a.workorder_id AND w.serial_no=a.serial_no "+
            "WHERE m.created_at>="+WorkshopTime.MIDNIGHT+" AND m.created_at<"+WorkshopTime.MIDNIGHT;
        String start=date.toString(),end=date.plusDays(1).toString();
        List<Map<String,Object>> movements=db.queryForList(
            "SELECT CAST(a.serial_no AS CHAR) serialNo,m.phase,m.stage_id stageId,m.action,COUNT(*) records,SUM(m.quantity) quantity,"+
            "MIN(m.id) firstId,MAX(m.id) lastId FROM mes_route_movement m"+join+
            " AND m.action IN ('REPORT','SEND','RECEIVE','PROVISIONAL','BACKFILL','CHECK','REPAIR') "+
            "GROUP BY a.serial_no,m.phase,m.stage_id,m.action ORDER BY a.serial_no,m.phase,m.stage_id,m.action LIMIT 101",
            grantId,start,end);
        List<Map<String,Object>> events=db.queryForList(
            "SELECT CAST(a.serial_no AS CHAR) serialNo,m.event_type eventType,COUNT(*) records,MIN(m.event_id) firstId,"+
            "MAX(m.event_id) lastId FROM badge_order_flow_event m"+join+
            " AND m.event_type IN ('ORDER_SHIPPED','ORDER_CLOSED','COMPLETED','RECEIVED_STARTED') "+
            "GROUP BY a.serial_no,m.event_type ORDER BY a.serial_no,m.event_type LIMIT 101",grantId,start,end);
        bounded(out,"movements",movements);
        bounded(out,"events",events);
        out.put("sourceRecords",Arrays.asList("mes_route_movement","badge_order_flow_event"));
        out.put("basis","按业务动作发生日分项计算，报工、暂收、补报、复检与出货事件不可合计为产量。无记录不代表零产出。");
    }

    static Map<String,Object> project(Map<?,?> source,String fields) {
        Map<String,Object> out=new LinkedHashMap<>();
        for(String field:fields.split(" ")) {
            Object value=source.get(field);
            if(value==null || value instanceof String || value instanceof Number || value instanceof Boolean
                || value instanceof LocalDate || value instanceof java.sql.Date) out.put(field,value);
        }
        return out;
    }

    private static void selectRows(Map<String,Object> out,Map<String,Object> data,String key,String fields) {
        Object raw=data.get(key);
        if(!(raw instanceof List)) return;
        List<Map<String,Object>> rows=new ArrayList<>();
        for(Object record:(List<?>)raw) {
            if(record instanceof Map) rows.add(project((Map<?,?>)record,fields));
            if(rows.size()>LIMIT) break;
        }
        bounded(out,key,rows);
    }

    static void forecast(Map<String,Object> out,Map<String,Object> data) {
        out.putAll(project(data,"status finishDate shipDate committedDate risk"));
        out.put("sourceRecords",Arrays.asList("badge_order_stage","mes_route_lot","mes_ops_booking","mes_ops_return_plan"));
        if(data.get("reasons") instanceof List) {
            List<String> reasons=new ArrayList<>();
            for(Object reason:(List<?>)data.get("reasons")) if(reason instanceof String) reasons.add((String)reason);
            out.put("reasons",reasons);
        }
        selectRows(out,data,"stages","stageId code name attempt remaining outside waitMinutes estimatedDate reason");
        out.put("basis","取自核定路线、当前批次、设备与人员计划及外协回厂记录。预计日期不改变承诺交期。");
    }

    static void outside(Map<String,Object> out,Map<String,Object> data) {
        out.putAll(project(data,"status sourceRecords"));
        selectRows(out,data,"summary","kind phase groupId batches pending onTime dated onTimeRate inspected passed firstPassRate "+
            "reworked reworkBase reworkRate rechecked recheckPassed pendingDisposition cycleCount avgHours supplierFault transportDifference internalFault unknownFault");
        selectRows(out,data,"batches","source sourceId groupId kind phase sampleRound revision stageId attempt round sent received pending inspected passed "+
            "reworked rechecked recheckPassed pendingDisposition shortage sentAt expectedAt receivedAt");
        out.put("basis","按合金、电镀和印刷实际外协批次列示。首检与复检分开，不返回供应商或客户信息。");
    }
}
