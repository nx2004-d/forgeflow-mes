package com.forgeflow.mes.order;

import com.forgeflow.mes.badge.service.BadgeOrderFlowService;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.LocalDateTime;
import java.time.format.*;
import java.util.*;
import static com.forgeflow.mes.order.ExecutionRegistry.*;
import static com.forgeflow.mes.order.OrderFields.*;
import static com.forgeflow.mes.order.RouteLotRules.denied;

/** All changes run in the transaction opened by WorkshopAlertService. */
final class WorkshopAlertChanges {
    private final JdbcTemplate db;
    private final RouteLotRules access;
    private final long user=actor();
    private final String action,op,reason,digest;
    private final Map<String,Object> input;
    private final Long order;
    private final long expected;
    private static final DateTimeFormatter MINUTE=DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm").withResolverStyle(ResolverStyle.STRICT);

    WorkshopAlertChanges(JdbcTemplate db,Long order,String action,Map<String,Object> input) {
        this.db=db;
        access=new RouteLotRules(db);
        if(!access.chief && !"DEADLINE".equals(action)) throw denied();
        this.order=order;
        this.action=action;
        this.input=input;
        op=BadgeOrderFlowService.normalizeOperation(Objects.toString(input.get("operationId"),null));
        expected=version(input.get("expectedVersion"));
        Object text=input.get("reason");
        if(!(text instanceof String)) throw bad("请说明本次处理原因");
        reason=text.toString().trim();
        if(reason.isEmpty() || reason.length()>300 || reason.codePoints().anyMatch(Character::isISOControl))
            throw bad("请填写 1 至 300 字的处理原因");
        digest=hash(Arrays.asList(user,order,action,new TreeMap<>(input)));
    }

    private Map<String,Object> receipt(long version) {
        return map("operationId",op,"version",version,"action",action);
    }

    private Map<String,Object> replay() {
        List<Map<String,Object>> rows=db.queryForList("SELECT request_hash,result_version,code FROM mes_workshop_alert_operation WHERE operation_id=?",op);
        if(rows.isEmpty()) return null;
        Map<String,Object> r=rows.get(0);
        if(!digest.equals(r.get("request_hash"))) throw conflict("此操作号已用于其他内容，请核对原回执");
        if(!access.manage((String)r.get("code"))) throw denied();
        return receipt(number(r.get("result_version")));
    }

    private Map<String,Object> record(String code,Object stage,Object attempt,Map<String,Object> before) {
        db.update("INSERT INTO mes_workshop_alert_operation(operation_id,actor,workorder_id,stage_id,attempt_no,code,action,"+
            "request_hash,prior_json,request_json,reason,result_version) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
            op,user,order,stage,attempt,code,action,digest,json(before),json(input),reason,expected+1);
        return receipt(expected+1);
    }

    Map<String,Object> policy() {
        keys(input,"code","operationId","expectedVersion","operatorMinutes","departmentMinutes","chiefMinutes","reason");
        String code=Objects.toString(input.get("code"),"");
        if(!WorkshopAlertFacts.CODES.contains(code)) throw bad("请核实生产工序");
        long first=version(input.get("operatorMinutes")),second=version(input.get("departmentMinutes")),last=version(input.get("chiefMinutes"));
        if(first<1 || second<=first || last<=second || last>Integer.MAX_VALUE) throw bad("请依次填写递增的累计正整数分钟数");
        // Lock the department even when the policy does not exist yet.
        if(db.queryForList("SELECT workshop_id FROM md_workshop WHERE workshop_code=? AND enable_flag='Y' FOR UPDATE",Long.class,code).isEmpty())
            throw conflict("本工序未启用，请核实生产部门");
        Map<String,Object> old=replay();
        if(old!=null) return old;
        List<Map<String,Object>> policies=db.queryForList("SELECT version,operator_minutes operatorMinutes,department_minutes departmentMinutes,"+
            "chief_minutes chiefMinutes FROM mes_workshop_policy WHERE code=? FOR UPDATE",code);
        Map<String,Object> before=policies.isEmpty()?map("version",0):policies.get(0);
        if(number(before.get("version"))!=expected) throw conflict("工序时限已调整，请刷新后重试");
        db.update("INSERT INTO mes_workshop_policy(code,version,operator_minutes,department_minutes,chief_minutes) VALUES (?,?,?,?,?) "+
            "ON DUPLICATE KEY UPDATE version=?,operator_minutes=?,department_minutes=?,chief_minutes=?",
            code,expected+1,first,second,last,expected+1,first,second,last);
        return record(code,null,null,before);
    }

    Map<String,Object> alter() {
        boolean adjust="DEADLINE".equals(action),resume="RESUME".equals(action);
        if(adjust) keys(input,"operationId","expectedVersion","stageId","attemptNo","dueAt","reason");
        else {
            if(!resume && !"PAUSE".equals(action)) throw bad("请核实操作");
            keys(input,"operationId","expectedVersion","reason");
        }
        List<Map<String,Object>> flows=db.queryForList("SELECT f.version,f.flow_id,f.flow_status,f.current_stage_id,e.phase,e.state,w.status "+
            "FROM badge_order_flow f JOIN mes_order_execution e USING(workorder_id) JOIN pro_workorder w USING(workorder_id) "+
            "WHERE f.workorder_id=? AND f.template_version='explicit-v1' FOR UPDATE",order);
        if(flows.isEmpty()) throw denied();
        Map<String,Object> previous=replay();
        if(previous!=null) return previous;
        Map<String,Object> flow=flows.get(0);
        Object stage=adjust?version(input.get("stageId")):flow.get("current_stage_id");
        List<Map<String,Object>> steps=db.queryForList("SELECT s.workshop_code_snapshot code,s.attempt_no,s.stage_status FROM badge_order_stage s "+
            "JOIN md_workshop m ON m.workshop_id=s.workshop_id AND m.enable_flag='Y' WHERE s.workorder_id=? AND s.flow_id=? "+
            "AND s.stage_id=? AND s.seq_no>0 FOR UPDATE",order,flow.get("flow_id"),stage);
        if(steps.isEmpty()) throw conflict("请核对本单仍在执行的生产工序");
        Map<String,Object> step=steps.get(0);
        String code=(String)step.get("code");
        if(!access.manage(code)) throw denied();
        if(number(flow.get("version"))!=expected) throw conflict("工单已更新，请刷新并核实当前工序");
        String from=(String)flow.get("flow_status"),to=from;
        long attempt=number(step.get("attempt_no"));
        boolean provisional=adjust && db.queryForObject("SELECT EXISTS(SELECT 1 FROM mes_route_lot original "+
            "JOIN mes_route_lot received ON received.parent_id=original.lot_id AND received.workorder_id=original.workorder_id "+
            "AND received.phase=original.phase AND received.state='PROVISIONAL' AND received.quantity>0 "+
            "JOIN badge_order_stage dest ON dest.stage_id=received.stage_id AND dest.attempt_no=received.attempt_no AND dest.seq_no>0 "+
            "AND dest.stage_status IN ('WAIT_RECEIVE','IN_PROGRESS') "+
            "WHERE original.workorder_id=? AND original.stage_id=? AND original.attempt_no=? AND original.phase=?)",
            Boolean.class,order,stage,attempt,flow.get("phase"));
        boolean held=db.queryForObject("SELECT COUNT(*) FROM mes_workshop_pause WHERE workorder_id=? AND ended_at IS NULL",Long.class,order)>0;
        if(!"ACTIVE".equals(flow.get("state")) || "CANCELED".equals(flow.get("status")) ||
            !WorkshopAlertFacts.production(code) || !(provisional && "DONE".equals(step.get("stage_status")) ||
                Arrays.asList("WAIT_RECEIVE","IN_PROGRESS").contains(step.get("stage_status"))) ||
            !(held?"ON_HOLD":"ACTIVE").equals(from) ||
            db.queryForObject("SELECT COUNT(*) FROM mes_execution_change WHERE workorder_id=? AND status='PENDING'",Long.class,order)>0)
            throw conflict("本单不在可操作的生产阶段，请先核对样品、变更和暂停状态");
        Map<String,Object> before=map("flowStatus",from,"version",expected);
        if(adjust) {
            if(attempt!=version(input.get("attemptNo")) || (!provisional && !Objects.equals(flow.get("current_stage_id"),stage) &&
                db.queryForObject("SELECT COUNT(*) FROM mes_route_lot WHERE workorder_id=? AND stage_id=? AND attempt_no=? AND "+
                    "phase=? AND quantity>0 AND state NOT IN ('PACKED','LOSS')",Long.class,order,stage,attempt,flow.get("phase"))==0))
                throw conflict("该工序或轮次已失效，请刷新后核实");
            deadline(stage,attempt,before);
        } else if(resume) {
            if(!held || db.update("UPDATE mes_workshop_pause SET ended_at=NOW(),ended_by=? WHERE workorder_id=? AND ended_at IS NULL",user,order)!=1)
                throw conflict("只能恢复由生产主管登记的整单暂停");
            to="ACTIVE";
        } else {
            if(held) throw conflict("本单已暂停，请勿重复提交");
            db.update("INSERT INTO mes_workshop_pause(workorder_id,started_by) VALUES(?,?)",order,user);
            to="ON_HOLD";
        }
        if(db.update("UPDATE badge_order_flow SET flow_status=?,version=version+1,updated_at=NOW() WHERE workorder_id=? AND version=?",
            to,order,expected)!=1) throw conflict("工单已更新，请核实后再提交");
        db.update("INSERT INTO badge_order_flow_event(flow_id,workorder_id,stage_id,attempt_no,event_type,from_status,to_status,"+
            "actor_user_id,remark,operation_id,source,created_at) VALUES(?,?,?,?,?,?,?,?,?,?,'AUTHENTICATED_API',NOW())",
            flow.get("flow_id"),order,stage,attempt,"WORKSHOP_"+action,from,to,user,reason,op);
        return record(code,stage,attempt,before);
    }

    private void deadline(Object stage,long attempt,Map<String,Object> before) {
        if(!input.containsKey("dueAt")) throw bad("请填写预计完成时间或明确恢复默认值");
        List<String> prior=db.queryForList("SELECT DATE_FORMAT(due_at,'%Y-%m-%d %H:%i') FROM mes_workshop_deadline "+
            "WHERE workorder_id=? AND stage_id=? AND attempt_no=?",String.class,order,stage,attempt);
        before.put("dueAt",prior.isEmpty()?null:prior.get(0));
        if(input.get("dueAt")==null) {
            db.update("DELETE FROM mes_workshop_deadline WHERE workorder_id=? AND stage_id=? AND attempt_no=?",order,stage,attempt);
            return;
        }
        String due=input.get("dueAt").toString();
        try {
            if(LocalDateTime.parse(due,MINUTE).getYear()<1000 || due.length()!=16) throw bad("请核对预计完成时间");
        } catch(DateTimeParseException e) {throw bad("请按年-月-日 时:分填写有效预计完成时间");}
        db.update("INSERT INTO mes_workshop_deadline(workorder_id,stage_id,attempt_no,due_at,updated_at) VALUES(?,?,?,?,NOW()) "+
            "ON DUPLICATE KEY UPDATE due_at=?,updated_at=NOW()",order,stage,attempt,due,due);
    }
}
