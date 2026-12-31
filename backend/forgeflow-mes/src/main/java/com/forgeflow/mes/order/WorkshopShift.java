package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.badge.service.BadgeOrderFlowService;
import com.forgeflow.mes.order.quality.QualityHandoff;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

import static com.forgeflow.mes.order.OrderFields.*;

/** Shift responsibility is separate from the original receipt and never grants a permission. */
@Service
public class WorkshopShift {
    private final JdbcTemplate db;
    private final OrderAccess access;
    static final String LATEST =
        " LEFT JOIN mes_workshop_handover shift_log ON shift_log.id=(SELECT MAX(log.id) FROM mes_workshop_handover log"
        + " WHERE log.stage_id=s.stage_id AND log.attempt_no=s.attempt_no AND log.handoff_id IS NULL)";
    static final String CURRENT_OWNER = "COALESCE(shift_log.to_user,s.received_by)";
    static final String UNSIGNED =
        " FROM mes_plating_handoff h JOIN badge_order_stage s ON s.stage_id=h.next_stage_id"
        + " JOIN badge_order_flow f ON f.flow_id=s.flow_id AND f.workorder_id=s.workorder_id"
        + " JOIN pro_workorder w ON w.workorder_id=s.workorder_id"
        + " JOIN md_workshop dept ON dept.workshop_id=s.workshop_id AND dept.enable_flag='Y'"
        + " JOIN sys_user sender ON sender.user_id=h.created_by"
        + " JOIN sys_user owner ON owner.user_id=h.next_receiver_id"
        + " WHERE h.next_receiver_id IS NOT NULL AND f.flow_status='ACTIVE' AND w.status<>'CANCELED'"
        + " AND s.stage_status NOT IN ('ROUTE_HOLD','DONE','CANCELED','SKIPPED')"
        + " AND EXISTS (SELECT 1 FROM mes_plating_handoff_line x JOIN mes_plating_inspection i ON i.inspection_id=x.inspection_id"
        + " JOIN mes_plating_return_line rl ON rl.return_line_id=i.return_line_id"
        + " JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=rl.dispatch_line_id"
        + " JOIN badge_order_stage src ON src.stage_id=l.stage_id AND src.attempt_no=l.stage_attempt_no"
        + " WHERE x.handoff_id=h.handoff_id AND x.received_at IS NULL AND l.workorder_id=w.workorder_id"
        + " AND src.stage_status='IN_PROGRESS' AND NOT EXISTS(SELECT 1 FROM mes_coat_route co WHERE co.source_stage_id=l.stage_id AND co.arrival_only=0))";

    public WorkshopShift(JdbcTemplate db,OrderAccess access) {
        this.db=db;
        this.access=access;
    }
    static ServiceException conflict(String message) { return new ServiceException(message,409); }

    @Transactional(readOnly=true)
    public Map<String,Object> candidates(String type,long id) {
        access.permission("mes:route:manage");
        Map<String,Object> task=task(type,id,false);
        task.put("candidates",eligible(task));
        return task;
    }

    private Map<String,Object> task(String type,long id,boolean lock) {
        String sql;
        if("RECEIPT".equals(type)) {
            sql="SELECT w.workorder_id AS orderId,s.stage_id AS stageId,s.workshop_id AS workshopId,"
                +"s.attempt_no AS attemptNo,s.workshop_code_snapshot AS code,f.template_version AS templateVersion,h.created_by AS sender,"
                +"h.handoff_id AS receiptId,h.next_receiver_id AS ownerId,"
                +"COALESCE((SELECT MAX(id) FROM mes_workshop_handover WHERE handoff_id=h.handoff_id),0) AS revision"
                +UNSIGNED+" AND h.handoff_id=?";
        } else if("STAGE".equals(type)) {
            sql="SELECT w.workorder_id AS orderId,s.stage_id AS stageId,s.workshop_id AS workshopId,"
                +"(SELECT material_group FROM mes_stamping_order so WHERE so.workorder_id=w.workorder_id) AS materialGroup,"
                +"s.attempt_no AS attemptNo,s.workshop_code_snapshot AS code,"+CURRENT_OWNER+" AS ownerId,"
                +"COALESCE(shift_log.id,0) AS revision FROM badge_order_stage s JOIN badge_order_flow f ON f.flow_id=s.flow_id"
                +" JOIN pro_workorder w ON w.workorder_id=f.workorder_id AND w.workorder_id=s.workorder_id"
                +" JOIN md_workshop m ON m.workshop_id=s.workshop_id AND m.enable_flag='Y'"+LATEST
                +" WHERE s.stage_id=? AND f.current_stage_id=s.stage_id AND f.flow_status='ACTIVE'"
                +" AND s.stage_status='IN_PROGRESS' AND w.status<>'CANCELED' AND s.received_by IS NOT NULL";
        } else throw bad("请核对交接类型");
        List<Map<String,Object>> rows=db.queryForList(sql+(lock?" FOR UPDATE":""),id);
        if(rows.size()!=1)throw conflict("此项已签收、已结束或不属于当前轮次，请刷新任务");
        Map<String,Object> row=rows.get(0);
        if("RECEIPT".equals(type)) {
            List<Map<String,Object>> lines=db.queryForList("SELECT handoff_line_id AS lineId,quantity FROM mes_plating_handoff_line"
                +" WHERE handoff_id=? AND received_at IS NULL ORDER BY handoff_line_id"+(lock?" FOR UPDATE":""),id);
            if(lines.isEmpty())throw conflict("这笔交接已签收，请刷新核实");
            row.put("remaining",lines.stream().mapToLong(x->((Number)x.get("quantity")).longValue()).sum());
            row.put("lineHash",hash(lines));
        }
        return row;
    }

    private List<Map<String,Object>> eligible(Map<String,Object> task) {
        if(task.get("receiptId")!=null) {
            // Only unsigned lines follow the new receiver. Never make the sender their own receiver.
            List<Map<String,Object>> people=new ArrayList<>(PlatingService.shiftReceivers(db,task));
            people.removeIf(p->same(p.get("userId"),task.get("sender"))||same(p.get("userId"),task.get("ownerId")));
            return people;
        }
        // A stage handover changes the duty contact, not the assigned print worker or coloring piecework.
        Map<String,Object> context=new HashMap<>();
        context.put("sourceCode",task.get("code"));
        context.put("sourceDept",task.get("workshopId"));
        context.put("inspector",task.get("ownerId"));
        context.put("requireDepartment",true);
        context.put("materialGroup",task.get("materialGroup"));
        List<Map<String,Object>> eligible=QualityHandoff.candidates(db,context,null);
        for(Map<String,Object> p:eligible)p.put("nickName",p.remove("name"));
        return eligible;
    }
    private static boolean same(Object a,Object b) {
        return a instanceof Number && b instanceof Number && ((Number)a).longValue()==((Number)b).longValue();
    }

    @Transactional
    public void assign(String type,long id,Map<String,Object> body) {
        access.permission("mes:route:manage");
        keys(body,"operationId","attemptNo","ownerId","revision","toUser","reason","lineHash");
        String operation=BadgeOrderFlowService.normalizeOperation(Objects.toString(body.get("operationId"),null));
        long actor=SecurityUtils.getUserId(),receiver=version(body.get("toUser"));
        String reason=body.get("reason") instanceof String?body.get("reason").toString().trim():"";
        if(reason.isEmpty()||reason.length()>300)throw bad("请填写 1 到 300 字的交接原因");
        String fingerprint=hash(Arrays.asList(type,id,actor,hash(body)));
        if(!"STAGE".equals(type)&&!"RECEIPT".equals(type))throw bad("请核对交接类型");
        // Serialize with the original receipt / stage before checking the current owner and revision.
        String lock="RECEIPT".equals(type)
            ?"SELECT handoff_id FROM mes_plating_handoff WHERE handoff_id=? FOR UPDATE"
            :"SELECT stage_id FROM badge_order_stage WHERE stage_id=? FOR UPDATE";
        db.queryForList(lock,id);
        if(replayed(operation,fingerprint))return;
        Map<String,Object> task=task(type,id,true);
        for(String field:Arrays.asList("ownerId","attemptNo","revision")) {
            if(!same(task.get(field),version(body.get(field))))throw conflict("交接人或工序轮次已变化，请刷新核实");
        }
        if(!Objects.equals(task.get("lineHash"),body.get("lineHash")))throw conflict("待签收批次或件数已变化，请刷新核实");
        if(eligible(task).stream().noneMatch(p->same(p.get("userId"),receiver)))
            throw conflict("接手人须为同一岗位有效人员，且不能是原负责人或交出人");
        if("RECEIPT".equals(type) && db.update("UPDATE mes_plating_handoff SET next_receiver_id=? WHERE handoff_id=?"
            +" AND next_receiver_id=? AND EXISTS (SELECT 1 FROM mes_plating_handoff_line x"
            +" WHERE x.handoff_id=? AND x.received_at IS NULL)",receiver,id,task.get("ownerId"),id)!=1)
            throw conflict("这笔交接已改变，请刷新核实");
        db.update("INSERT INTO mes_workshop_handover(operation_id,request_hash,workorder_id,stage_id,attempt_no,handoff_id,"
            +"from_user,to_user,authorized_by,reason) VALUES(?,?,?,?,?,?,?,?,?,?)",operation,fingerprint,task.get("orderId"),
            task.get("stageId"),task.get("attemptNo"),task.get("receiptId"),task.get("ownerId"),receiver,actor,reason);
    }
    private boolean replayed(String op,String hash) {
        List<String> prior=db.queryForList("SELECT request_hash FROM mes_workshop_handover WHERE operation_id=? FOR UPDATE",String.class,op);
        if(prior.isEmpty())return false;
        if(!hash.equals(prior.get(0)))throw conflict("交接编号已使用，请重新核对");
        return true;
    }
}
