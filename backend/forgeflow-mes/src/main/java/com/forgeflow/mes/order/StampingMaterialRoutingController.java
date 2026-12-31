package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/mes/stamping/material-routing")
@PreAuthorize("@ss.hasPermi('badge:progress:report:any')")
public class StampingMaterialRoutingController {
    private static final String SCOPE = "SELECT w.workorder_id AS workorderId,w.serial_no AS serialNo,w.design_no AS designNo,"
        + " w.material_description AS material,w.quantity AS plannedQuantity,f.flow_id AS flowId,"
        + " s.stage_id AS stageId,s.attempt_no AS attemptNo,s.stage_status AS stageStatus,s.workshop_id AS workshopId"
        + " FROM badge_order_flow f JOIN pro_workorder w ON w.workorder_id=f.workorder_id"
        + " JOIN badge_order_stage s ON s.stage_id=f.current_stage_id AND s.flow_id=f.flow_id"
        + " JOIN md_workshop d ON d.workshop_id=s.workshop_id AND d.enable_flag='Y'"
        + " JOIN badge_order_stage p ON p.flow_id=f.flow_id AND p.seq_no=s.seq_no-1"
        + " AND p.workshop_code_snapshot='FORGEFLOW-N002' AND p.stage_status='DONE'"
        + " JOIN badge_order_stage n ON n.flow_id=f.flow_id AND n.seq_no=s.seq_no+1 AND n.workshop_code_snapshot='FORGEFLOW-N008'"
        + " WHERE f.flow_status='ACTIVE' AND w.status<>'CANCELED' AND COALESCE(w.parent_id,0)=0"
        + " AND s.workshop_code_snapshot='FORGEFLOW-N005' AND s.stage_status IN ('WAIT_RECEIVE','IN_PROGRESS')"
        + " AND " + ExecutionGuard.LEGACY_FLOW;
    private static final List<String> GROUPS = Arrays.asList("IRON", "ALLOY", "OTHER");
    private final JdbcTemplate jdbc;

    public StampingMaterialRoutingController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping
    @Transactional(readOnly = true)
    public AjaxResult queue() {
        return AjaxResult.success(jdbc.queryForList(SCOPE + " AND NOT EXISTS (SELECT 1 FROM mes_stamping_order a"
            + " WHERE a.workorder_id=w.workorder_id) ORDER BY s.handed_off_at DESC,s.stage_id DESC"));
    }

    @PostMapping
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AjaxResult route(@RequestBody Routing input) {
        if (input == null || input.workorderId == null || input.stageId == null || input.attemptNo == null
                || input.quantity == null || input.quantity < 1 || !GROUPS.contains(input.materialGroup))
            throw new ServiceException("请核对材料组和本单计划冲压件数", 400);
        if (jdbc.queryForList("SELECT flow_id FROM badge_order_flow WHERE workorder_id=? FOR UPDATE", Long.class,
                input.workorderId).isEmpty()) throw new ServiceException("工单不存在", 404);
        List<Map<String, Object>> rows = jdbc.queryForList(SCOPE + " AND w.workorder_id=? AND s.stage_id=? AND s.attempt_no=?",
            input.workorderId,input.stageId,input.attemptNo);
        if (rows.isEmpty()) throw new ServiceException("订单已离开当前冲压待办，请刷新", 409);
        List<Map<String, Object>> assigned = jdbc.queryForList("SELECT material_group,iron_quantity FROM mes_stamping_order"
            + " WHERE workorder_id=? FOR UPDATE", input.workorderId);
        if (!assigned.isEmpty()) {
            Map<String, Object> value = assigned.get(0);
            if (input.materialGroup.equals(value.get("material_group")) && input.quantity == ((Number)value.get("iron_quantity")).intValue())
                return AjaxResult.success();
            throw new ServiceException("该订单已完成归组，请刷新后核对", 409);
        }
        Map<String, Object> order = rows.get(0);
        Number plan = (Number)order.get("plannedQuantity");
        if (plan == null || plan.doubleValue() < input.quantity)
            throw new ServiceException("计划冲压件数不能超过订单数量", 400);
        jdbc.update("INSERT INTO mes_stamping_order(workorder_id,iron_quantity,material_group) VALUES(?,?,?)",
            input.workorderId,input.quantity,input.materialGroup);
        jdbc.update("INSERT INTO badge_order_flow_event(flow_id,workorder_id,stage_id,event_type,attempt_no,from_status,to_status,"
            + " actor_user_id,actor_workshop_id,remark,operation_id,source,created_at)"
            + " VALUES(?,?,?,'STAMPING_MATERIAL_ROUTED',?,?,?,?,?,?,?,'AUTHENTICATED_API',NOW())",
            order.get("flowId"),input.workorderId,input.stageId,input.attemptNo,order.get("stageStatus"),order.get("stageStatus"),
            SecurityUtils.getUserId(),order.get("workshopId"),"冲压归组 "+input.materialGroup+"，计划 "+input.quantity+" 件",
            "stamping-group:"+input.stageId+":"+input.attemptNo);
        return AjaxResult.success();
    }

    public static class Routing {
        public Long workorderId;
        public Long stageId;
        public Integer attemptNo;
        public Integer quantity;
        public String materialGroup;
    }
}
