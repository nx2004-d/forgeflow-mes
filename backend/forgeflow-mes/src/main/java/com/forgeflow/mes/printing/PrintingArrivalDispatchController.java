package com.forgeflow.mes.printing;

import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.badge.service.BadgeFlowActionService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.forgeflow.mes.printing.PrintingData.error;
import static com.forgeflow.mes.printing.PrintingData.id;
import static com.forgeflow.mes.printing.PrintingData.sha256;
import static com.forgeflow.mes.printing.PrintingTaskService.*;

@RestController
@RequestMapping("/mes/printing/dispatch-queue")
public class PrintingArrivalDispatchController {
    public static final String NO_SAMPLE_ASSIGNMENT = "NOT EXISTS (SELECT 1" + ASSIGNMENT_FROM
        + " WHERE a.workorder_id=s.workorder_id AND t.production_type='SAMPLE' AND t.task_status<>'SKIPPED'" + SAMPLE_ROUND + ")";
    private static final String SCOPE = QUEUE_FROM + " AND " + SAMPLE_STAGE;
    private static final String FIELDS = "SELECT s.stage_id AS stageId,s.attempt_no AS attemptNo,s.stage_status AS stageStatus,"
        + " s.workshop_code_snapshot AS stageCode,w.workorder_code AS orderNo,"
        + " s.workshop_id AS workshopId,f.flow_id AS flowId,w.workorder_id AS workorderId,w.serial_no AS serialNo,"
        + " COALESCE(w.design_no,'') AS designNo" + PartialPrintingMerge.BATCH_FIELDS;
    private static final String SAMPLE_FIELDS = fieldsWithPeople(SAMPLE_ASSIGNMENTS);
    private static final String MOVEMENT_FIELDS = fieldsWithPeople(ASSIGNMENT_FROM
        + " JOIN mes_print_person p ON p.person_id=a.person_id WHERE a.workorder_id=s.workorder_id"
        + " AND t.task_status<>'SKIPPED'");

    private static String fieldsWithPeople(String assignments) {
        return FIELDS
            + ",(SELECT GROUP_CONCAT(DISTINCT p.person_name ORDER BY p.person_id SEPARATOR '、')"
            + assignments + ") AS personName"
            + ",(SELECT GROUP_CONCAT(DISTINCT CAST(p.person_id AS CHAR) ORDER BY p.person_id)"
            + assignments + ") AS personIds";
    }

    private static String movementTotal(String code) {
        return "(SELECT COALESCE(SUM(mv.quantity),0) FROM badge_order_stage step"
            + " JOIN mes_print_production_movement mv ON mv.stage_id=step.stage_id AND mv.attempt_no=step.attempt_no"
            + " WHERE step.flow_id=f.flow_id AND step.workorder_id=w.workorder_id AND step.seq_no>0"
            + " AND step.seq_no<=s.seq_no AND step.workshop_code_snapshot='" + code + "')";
    }

    private final JdbcTemplate jdbc;
    private final PrintingTaskService tasks;
    private final BadgeFlowActionService flowActions;

    public PrintingArrivalDispatchController(JdbcTemplate jdbc, PrintingTaskService tasks, BadgeFlowActionService flowActions) {
        this.jdbc = jdbc;
        this.tasks = tasks;
        this.flowActions = flowActions;
    }

    @GetMapping
    @PreAuthorize("@ss.hasPermi('mes:printing:manage')")
    @Transactional(readOnly = true)
    public AjaxResult queue() {
        long user = SecurityUtils.getUserId();
        String access = SecurityUtils.isAdmin(user) ? "" : " AND " + DEPARTMENT;
        List<Map<String, Object>> orders = jdbc.queryForList(FIELDS + SCOPE + access + " AND " + NO_SAMPLE_ASSIGNMENT
            + " ORDER BY s.handed_off_at DESC,s.stage_id DESC", SecurityUtils.isAdmin(user) ? new Object[0] : new Object[]{user});
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("rows", orders);
        result.put("people", jdbc.queryForList("SELECT person_id AS id,person_name AS name FROM mes_print_person"
            + " WHERE active=1 ORDER BY person_name,person_id"));
        return AjaxResult.success(result);
    }

    @PostMapping
    @PreAuthorize("@ss.hasPermi('mes:printing:manage')")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AjaxResult assign(@RequestBody Dispatch request) {
        if (request == null || request.workorderId == null || request.stageId == null || request.attemptNo == null
                || request.personId == null || request.personId < 1) {
            throw error(400, "请选择待派订单和印刷人员");
        }
        List<Long> flows = jdbc.queryForList("SELECT flow_id FROM badge_order_flow WHERE workorder_id=? FOR UPDATE",
            Long.class, request.workorderId);
        if (flows.isEmpty()) throw error(404, "印刷订单不存在");
        jdbc.queryForList("SELECT workorder_id FROM pro_workorder WHERE workorder_id=? FOR UPDATE", Long.class, request.workorderId);
        long user = SecurityUtils.getUserId();
        String sql = FIELDS + SCOPE + " AND w.workorder_id=? AND s.stage_id=? AND s.attempt_no=?";
        Object[] params = SecurityUtils.isAdmin(user)
            ? new Object[]{request.workorderId, request.stageId, request.attemptNo}
            : new Object[]{request.workorderId, request.stageId, request.attemptNo, user};
        List<Map<String, Object>> orders = jdbc.queryForList(sql + (params.length == 4 ? " AND " + DEPARTMENT : ""), params);
        if (orders.isEmpty()) throw error(409, "订单已离开此工序或当前账号无权派送");
        Map<String, Object> order = orders.get(0);

        String key = sha256("arrival-printing:" + request.stageId + ":" + request.attemptNo);
        List<Map<String, Object>> existing = jdbc.queryForList(
            "SELECT assignment_id AS assignmentId,person_id AS personId FROM mes_print_assignment WHERE record_key=?", key);
        if (!existing.isEmpty()) {
            if (id(existing.get(0), "personId") != request.personId) throw error(409, "已派送给其他人员，请刷新");
            return AjaxResult.success(existing.get(0));
        }
        if (!Boolean.TRUE.equals(jdbc.queryForObject("SELECT " + NO_SAMPLE_ASSIGNMENT
                + " FROM badge_order_stage s WHERE s.stage_id=?", Boolean.class, request.stageId))) {
            throw error(409, "该订单已有样品派送任务，请刷新");
        }
        if (jdbc.queryForList("SELECT person_id FROM mes_print_person WHERE person_id=? AND active=1 FOR UPDATE",
                Long.class, request.personId).isEmpty()) throw error(409, "派送人员已停用，请刷新");

        jdbc.update("INSERT INTO mes_print_assignment(record_key,workorder_id,design_no,person_id,source_date)"
            + " VALUES(?,?,?,?,CURRENT_DATE())", key, request.workorderId, order.get("designNo"), request.personId);
        long assignment = jdbc.queryForObject("SELECT assignment_id FROM mes_print_assignment WHERE record_key=?", Long.class, key);
        jdbc.update("INSERT INTO mes_print_task(assignment_id,color_raw,color_display,color_key,production_type,task_status)"
            + " VALUES(?,'','','','SAMPLE','READY')", assignment);
        Long taskId = jdbc.queryForObject("SELECT task_id FROM mes_print_task WHERE assignment_id=? AND production_type='SAMPLE'",
            Long.class, assignment);
        tasks.event(tasks.task(taskId), "IMPORT", null, "READY", 0, null, null, "印刷样品到站后派送");
        tasks.refreshOrder(request.workorderId);
        String operation = "printing-assigned:" + request.stageId + ":" + request.attemptNo + ":" + assignment;
        jdbc.update("INSERT INTO badge_order_flow_event(flow_id,workorder_id,stage_id,event_type,attempt_no,from_status,to_status,"
            + " actor_user_id,actor_workshop_id,remark,operation_id,source,created_at)"
            + " VALUES(?,?,?,'PRINTING_TASK_ASSIGNED',?,?,?,?,?,?,?,'AUTHENTICATED_API',NOW())",
            order.get("flowId"), request.workorderId, request.stageId, request.attemptNo,
            order.get("stageStatus"), order.get("stageStatus"), user, order.get("workshopId"),
            Long.toString(assignment), operation);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("assignmentId", assignment);
        result.put("personId", request.personId);
        return AjaxResult.success(result);
    }

    @GetMapping("/my-orders")
    @PreAuthorize("@ss.hasAnyPermi('mes:printing:work,mes:printing:manage')")
    @Transactional(readOnly = true)
    public AjaxResult myOrders() {
        List<Object> args = new ArrayList<>();
        String access = queueAccess(args);
        String sort = " ORDER BY s.handed_off_at DESC,s.stage_id DESC";
        List<Map<String, Object>> orders = jdbc.queryForList(SAMPLE_FIELDS + "," + SHARED_SAMPLE + " AS sampleAssigned,"
            + NO_SAMPLE_ASSIGNMENT + " AS needsDispatch" + SCOPE + access + sort, args.toArray());
        orders.addAll(jdbc.queryForList(MOVEMENT_FIELDS
            + "," + movementTotal("FORGEFLOW-N016") + " AS sentQuantity"
            + "," + movementTotal("FORGEFLOW-N017") + " AS returnedQuantity"
            + QUEUE_FROM + " AND " + MOVEMENT_STAGE + access + sort, args.toArray()));
        return AjaxResult.success(orders);
    }

    @PostMapping("/receive")
    @PreAuthorize("@ss.hasAnyPermi('mes:printing:work,mes:printing:manage')")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AjaxResult receive(@RequestBody Dispatch request) {
        if (request == null || request.workorderId == null || request.stageId == null || request.attemptNo == null)
            throw error(400, "请选择待收料的订单");
        if (jdbc.queryForList("SELECT flow_id FROM badge_order_flow WHERE workorder_id=? FOR UPDATE", Long.class,
                request.workorderId).isEmpty()) throw error(404, "印刷订单不存在");
        if (jdbc.queryForList(FIELDS + SCOPE + " AND w.workorder_id=? AND s.stage_id=? AND s.attempt_no=? AND " + SHARED_SAMPLE,
                request.workorderId, request.stageId, request.attemptNo).isEmpty())
            throw error(409, "订单尚未派送或已离开当前工序");
        flowActions.receiveAssignedPrintedSample(request.workorderId, request.stageId);
        return AjaxResult.success();
    }

    public static class Dispatch {
        public Long workorderId;
        public Long stageId;
        public Integer attemptNo;
        public Long personId;
    }
}
