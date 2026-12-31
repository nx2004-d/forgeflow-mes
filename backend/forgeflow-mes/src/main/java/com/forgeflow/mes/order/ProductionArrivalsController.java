package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.entity.SysRole;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.order.coloring.v2.ColoringV2Service;
import com.forgeflow.mes.printing.PrintingArrivalDispatchController;
import com.forgeflow.mes.printing.PrintingTaskService;
import com.forgeflow.mes.printing.PartialPrintingMerge;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Comparator;
import java.util.Set;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/mes/production-arrivals")
@PreAuthorize("isAuthenticated()")
public class ProductionArrivalsController {
    private static final int PAGE_SIZE = 100;
    private static final int EVENT_REPLAY_WINDOW = 256;
    private static final String START_EVENT_CONFIG = "forgeflow.production-arrivals.start-event-id";
    private static final String PRINTING_STAGE = "s.workshop_code_snapshot='FORGEFLOW-N015'";
    private static final String PRINTING_MOVEMENT = "s.workshop_code_snapshot IN ('FORGEFLOW-N016','FORGEFLOW-N017')"
        + " AND " + PartialPrintingMerge.PRINT_ORDER;
    private static final String STAMPING_STAGE = ExecutionGuard.LEGACY_FLOW+" AND s.workshop_code_snapshot='FORGEFLOW-N005'"
        + " AND COALESCE(w.parent_id,0)=0"
        + " AND (f.template_version='multi-v1' OR EXISTS (SELECT 1 FROM badge_order_stage plating"
        + " WHERE plating.flow_id=f.flow_id AND plating.seq_no=s.seq_no+1"
        + " AND plating.workshop_code_snapshot='FORGEFLOW-N008'))";
    private static final String STAMPING_MOULD_STAGE = " FROM badge_order_stage mould"
        + " WHERE mould.flow_id=f.flow_id AND (mould.seq_no=s.seq_no-1"
        + " OR (f.template_version='multi-v1' AND mould.seq_no>0 AND mould.seq_no<s.seq_no))"
        + " AND mould.workshop_code_snapshot='FORGEFLOW-N002' AND mould.stage_status='DONE'";
    private static final String STAMPING_ROUTING = STAMPING_STAGE
        + " AND COALESCE(f.template_version,'')<>'multi-v1'"
        + " AND EXISTS (SELECT 1" + STAMPING_MOULD_STAGE + ")"
        + " AND NOT EXISTS (SELECT 1 FROM mes_stamping_order a WHERE a.workorder_id=w.workorder_id)";
    static final String PRINTING_DISPATCH = PRINTING_STAGE + " AND e.event_type<>'PRINTING_TASK_ASSIGNED'"
        + " AND " + PartialPrintingMerge.PRINT_ORDER + " AND " + PrintingArrivalDispatchController.NO_SAMPLE_ASSIGNMENT;
    private static final String PRINTING_ASSIGNMENT = PRINTING_STAGE
        + " AND EXISTS (SELECT 1 FROM mes_print_assignment a"
        + " JOIN mes_print_task t ON t.assignment_id=a.assignment_id"
        + " JOIN mes_print_person p ON p.person_id=a.person_id AND p.active=1"
        + " WHERE a.workorder_id=s.workorder_id AND t.production_type='SAMPLE'"
        + " AND t.task_status NOT IN ('DONE','SKIPPED')"
        + PrintingTaskService.SAMPLE_ROUND
        + " AND ((e.event_type='PRINTING_TASK_ASSIGNED' AND e.remark=CAST(a.assignment_id AS CHAR))"
        + " OR (e.event_type<>'PRINTING_TASK_ASSIGNED' AND NOT EXISTS (SELECT 1 FROM badge_order_flow_event assigned"
        + " WHERE assigned.operation_id=CONCAT('printing-assigned:',s.stage_id,':',s.attempt_no,':',a.assignment_id)))))";
    private static final String SELECT_ARRIVALS =
        "SELECT e.event_id AS eventId,CAST(e.workorder_id AS CHAR) AS workorderId,"
        + " CAST(w.serial_no AS CHAR) AS serialNo,CAST(s.stage_id AS CHAR) AS stageId,"
        + " s.attempt_no AS attemptNo,s.workshop_code_snapshot AS stageCode,s.workshop_name_snapshot AS stageName,"
        + " s.stage_status AS stageStatus,CASE WHEN " + PRINTING_DISPATCH + " THEN 'PRINTING_DISPATCH'"
        + " WHEN " + PRINTING_STAGE + " THEN 'PRINTING_ASSIGNED'"
        + " WHEN " + STAMPING_ROUTING + " THEN 'STAMPING_ROUTING' ELSE 'HANDOFF' END AS kind"
        + " FROM badge_order_flow_event e"
        + " JOIN badge_order_stage s ON s.stage_id=e.stage_id AND s.flow_id=e.flow_id"
        + " AND s.workorder_id=e.workorder_id AND s.attempt_no=e.attempt_no"
        + " JOIN pro_workorder w ON w.workorder_id=e.workorder_id"
        + " JOIN badge_order_flow f ON f.flow_id=e.flow_id AND f.flow_status='ACTIVE'"
        + " JOIN md_workshop m ON m.workshop_id=s.workshop_id AND m.enable_flag='Y'"
        + " WHERE e.event_id>? AND e.event_id<=? AND w.status<>'CANCELED'"
        + " AND (e.event_type='HANDOFF_READY' AND e.to_status IN ('WAIT_RECEIVE','IN_PROGRESS')"
        + " OR e.event_type='REWORK_RESET' AND e.to_status='WAIT_RECEIVE'"
        + " OR e.event_type='STAMPING_MATERIAL_ROUTED' AND s.workshop_code_snapshot='FORGEFLOW-N005'"
        + " OR e.event_type='PRINTING_TASK_ASSIGNED' AND " + PRINTING_STAGE + ")"
        + " AND s.seq_no>0 AND s.stage_status IN ('WAIT_RECEIVE','IN_PROGRESS')"
        + " AND (f.current_stage_id=s.stage_id OR s.workshop_code_snapshot='FORGEFLOW-N008'"
        + " AND EXISTS (SELECT 1 FROM mes_stamping_batch b"
        + " JOIN badge_order_stage prior ON prior.stage_id=b.stage_id AND prior.attempt_no=b.attempt_no"
        + " WHERE b.workorder_id=s.workorder_id AND b.next_stage_id=s.stage_id"
        + " AND b.photo_pass=1 AND b.quantity_pass=1"
        + " AND prior.stage_id=f.current_stage_id AND prior.seq_no=s.seq_no-1"
        + " AND prior.workshop_code_snapshot='FORGEFLOW-N005' AND prior.stage_status='IN_PROGRESS'))";
    private static final String STAMPING_ORDERS = STAMPING_STAGE
        + " AND EXISTS (SELECT 1 FROM mes_stamping_order a WHERE a.workorder_id=w.workorder_id"
        + " AND a.iron_quantity<=w.quantity%s)"
        + " AND ((f.template_version='multi-v1' AND NOT EXISTS (SELECT 1 FROM badge_order_stage m WHERE m.flow_id=f.flow_id"
        + " AND m.seq_no>0 AND m.seq_no<s.seq_no AND m.workshop_code_snapshot='FORGEFLOW-N002'))"
        + " OR EXISTS (SELECT 1" + STAMPING_MOULD_STAGE
        + " AND (EXISTS (SELECT 1 FROM badge_order_stage_photo p WHERE p.workorder_id=w.workorder_id"
        + " AND p.stage_id=mould.stage_id AND p.attempt_no=mould.attempt_no AND p.mime_type IN ('image/jpeg','image/png')"
        + StagePhotoService.VISIBLE_STAGE_PHOTO + ")"
        + " OR EXISTS (SELECT 1 FROM badge_stage_evidence p WHERE p.workorder_id=w.workorder_id"
        + " AND p.stage_id=mould.stage_id AND p.attempt_no=mould.attempt_no AND p.mime_type IN ('image/jpeg','image/png')"
        + " AND NOT EXISTS (SELECT 1 FROM badge_order_stage_photo r WHERE r.workorder_id=p.workorder_id"
        + " AND r.stage_id=p.stage_id AND r.attempt_no=p.attempt_no AND r.mould_slot IS NULL AND r.replacement=1)))))"
        + " AND NOT EXISTS (SELECT 1 FROM badge_order_flow_event routed"
        + " WHERE routed.workorder_id=w.workorder_id AND routed.stage_id=s.stage_id AND routed.attempt_no=s.attempt_no"
        + " AND routed.event_type='STAMPING_MATERIAL_ROUTED' AND routed.event_id>e.event_id)";
    private static final String PACKAGING_ORDERS = "s.workshop_code_snapshot='FORGEFLOW-N020'"
        + " AND COALESCE(w.parent_id,0)=0";
    private static final String PLATING_ORDERS = "s.workshop_code_snapshot IN ('FORGEFLOW-N008','FORGEFLOW-N009')"
        + " AND COALESCE(w.parent_id,0)=0 AND w.serial_no IS NOT NULL AND TRIM(w.plating_requirements)<>''";
    private static final String COLORING_STAGES = "s.workshop_code_snapshot IN ('FORGEFLOW-N011','FORGEFLOW-N013','FORGEFLOW-N014')"
        + " AND ((" + ColoringV2Service.PENDING_INTAKE + ")"
        + " OR EXISTS (SELECT 1 FROM mes_coloring_job job WHERE job.stage_id=s.stage_id AND job.status<>'DONE'))";
    private static final String GENERAL_STAGES = "s.workshop_code_snapshot NOT IN ('FORGEFLOW-N005','FORGEFLOW-N025','FORGEFLOW-N026','FORGEFLOW-N015','FORGEFLOW-N020')";

    private final JdbcTemplate jdbc;

    public ProductionArrivalsController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AjaxResult arrivals(@RequestParam(value = "after", required = false) Long after) {
        if (after != null && after < 0) throw new ServiceException("工序流转游标无效", 400);
        LoginUser actor = SecurityUtils.getLoginUser();
        String stampingGroup = StampingInspectionService.materialGroup(actor);
        if (StampingInspectionService.stampingRoleAccount(actor)
            && (stampingGroup == null || !has(actor, "mes:stamping:work"))) {
            throw new ServiceException("需要有效的冲压品检材料组角色和权限", 403);
        }

        long cursor = jdbc.queryForObject("SELECT COALESCE(MAX(event_id),0) FROM badge_order_flow_event", Long.class);
        Long configuredStart = jdbc.queryForObject("SELECT MAX(CAST(config_value AS UNSIGNED)) FROM sys_config"
            + " WHERE config_key=? AND config_value REGEXP '^[0-9]{1,18}$'", Long.class, START_EVENT_CONFIG);
        long start = configuredStart == null ? 0 : Math.min(configuredStart, cursor);
        long afterId = after == null ? (configuredStart == null ? cursor : start) : Math.max(start, Math.min(after, cursor));
        List<Map<String, Object>> results = new ArrayList<>();
        if (configuredStart != null && afterId > start) {
            // IDs can be allocated before commit. Re-read the bounded range to recover late commits.
            long replayAfter = Math.max(start, afterId - EVENT_REPLAY_WINDOW);
            results.addAll(readArrivals(actor, stampingGroup, replayAfter, afterId, EVENT_REPLAY_WINDOW));
        }
        if (afterId < cursor) {
            List<Map<String, Object>> next = readArrivals(actor, stampingGroup, afterId, cursor, PAGE_SIZE + 1);
            if (next.size() > PAGE_SIZE) {
                next = next.subList(0, PAGE_SIZE);
                cursor = ((Number) next.get(PAGE_SIZE - 1).get("eventId")).longValue();
            }
            results.addAll(next);
        }
        for (Map<String, Object> event : results) event.put("eventId", Objects.toString(event.get("eventId")));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("cursor", Long.toString(cursor));
        result.put("arrivals", results);
        return AjaxResult.success(result);
    }

    private List<Map<String, Object>> readArrivals(LoginUser actor, String stampingGroup,
                                                    long after, long through, int limit) {
        List<Object> parameters = new ArrayList<>();
        parameters.add(after);
        parameters.add(through);
        String scope = recipientScope(actor, stampingGroup, parameters);
        parameters.add(limit);
        List<Map<String,Object>> rows = new ArrayList<>(jdbc.queryForList(
            SELECT_ARRIVALS + scope + " ORDER BY e.event_id LIMIT ?", parameters.toArray()));
        if (RouteLotRules.canUse(actor)) {
            // LOT_RELEASE 在交出站记账。接收站、当前轮次及权限以未消耗的实物批次为准。
            long upper = rows.size() == limit ? ((Number) rows.get(limit - 1).get("eventId")).longValue() : through;
            rows.addAll(lotArrivals(actor.getUserId(), after, upper, limit));
            rows.sort(Comparator.comparingLong(row -> ((Number) row.get("eventId")).longValue()));
        }
        return rows.size() > limit ? rows.subList(0, limit) : rows;
    }

    private List<Map<String,Object>> lotArrivals(long userId, long after, long through, int limit) {
        List<Map<String,Object>> result = new ArrayList<>();
        while (after < through && result.size() < limit) {
            List<Map<String,Object>> candidates = jdbc.queryForList(
                "SELECT e.event_id eventId,CAST(e.workorder_id AS CHAR) workorderId,CAST(w.serial_no AS CHAR) serialNo,"
                + " CAST(l.lot_id AS CHAR) lotId,CAST(l.stage_id AS CHAR) stageId,l.attempt_no attemptNo,"
                + " s.workshop_code_snapshot stageCode,s.workshop_name_snapshot stageName,s.stage_status stageStatus,"
                + " 'LOT_RECEIVE' kind FROM badge_order_flow_event e"
                + " JOIN mes_route_movement m ON m.operation_id=e.operation_id AND m.workorder_id=e.workorder_id"
                + " JOIN mes_route_lot l ON l.lot_id=m.lot_id AND l.workorder_id=e.workorder_id"
                + " JOIN badge_order_stage s ON s.stage_id=l.stage_id AND s.flow_id=e.flow_id AND s.attempt_no=l.attempt_no"
                + " JOIN badge_order_flow f ON f.flow_id=e.flow_id AND f.flow_status='ACTIVE' AND f.template_version='explicit-v1'"
                + " JOIN pro_workorder w ON w.workorder_id=e.workorder_id AND w.status<>'CANCELED'"
                + " WHERE e.event_id>? AND e.event_id<=? AND e.event_type IN"
                + " ('LOT_RELEASE','LOT_SEND','LOT_ASSIGN','LOT_DISPOSE','LOT_JUDGE','LOT_RESUME')"
                + " AND l.state IN ('HANDOVER','OUTSIDE') AND l.quantity>0 AND l.paused_at IS NULL"
                + " AND EXISTS(SELECT 1 FROM badge_user_department d WHERE d.workshop_id=s.workshop_id AND d.user_id=?)"
                + " ORDER BY e.event_id LIMIT ?", after, through, userId, PAGE_SIZE);
            if (candidates.isEmpty()) break;
            Set<Long> orders = candidates.stream().map(row -> Long.valueOf(row.get("workorderId").toString()))
                .collect(Collectors.toSet());
            Map<Long,Set<Long>> allowed = RouteLotService.receivableLotIds(jdbc, orders);
            for (Map<String,Object> row : candidates) {
                Set<Long> ids = allowed.get(Long.valueOf(row.get("workorderId").toString()));
                if (ids != null && ids.contains(Long.valueOf(row.get("lotId").toString()))) result.add(row);
                after = ((Number) row.get("eventId")).longValue();
            }
            if (candidates.size() < PAGE_SIZE) break;
        }
        return result;
    }

    static String recipientScope(LoginUser actor, String stampingGroup, List<Object> parameters) {
        if (actor.getUser().isAdmin()) {
            return " AND (" + GENERAL_STAGES + " OR s.workshop_code_snapshot IN ('FORGEFLOW-N025','FORGEFLOW-N026') OR (" + String.format(STAMPING_ORDERS, "") + ")"
                + " OR (" + STAMPING_ROUTING + ") OR (" + PACKAGING_ORDERS + ") OR (" + PRINTING_DISPATCH + "))";
        }
        parameters.add(actor.getUserId());
        String department = " AND EXISTS (SELECT 1 FROM badge_user_department d"
            + " WHERE d.workshop_id=s.workshop_id AND d.user_id=?)";
        List<String> scopes = new ArrayList<>();
        if (has(actor,"mes:route:inspect")) scopes.add("s.workshop_code_snapshot IN ('FORGEFLOW-N025','FORGEFLOW-N026')");
        boolean packagingUser = role(actor, "packaging_qc_operator");
        boolean coloringUser = role(actor, "coloring_operator");
        boolean printingUser = role(actor, "printing_operator");
        boolean mouldUser = role(actor, "mould_intake");
        boolean platingUser = role(actor, "plating_operator", "plating_manager");
        boolean routeStamping = false;
        boolean sharedPrinting = false;
        if (stampingGroup != null || packagingUser) {
            if (stampingGroup != null) {
                scopes.add(String.format(STAMPING_ORDERS, " AND a.material_group=?"));
                parameters.add(stampingGroup);
            }
            if (packagingUser && has(actor, "mes:packaging-qc:work")) {
                scopes.add(PACKAGING_ORDERS);
            }
        } else if (coloringUser) {
            if (has(actor, "mes:coloring:work")) {
                scopes.add(COLORING_STAGES+" AND NOT EXISTS (SELECT 1 FROM mes_route_request q "+
                    "WHERE q.target_stage_id=s.stage_id AND q.target_attempt_no=s.attempt_no AND q.status='APPROVED' "+
                    "AND q.returned_at IS NOT NULL AND q.receiver_id IS NOT NULL AND q.receiver_id<>?)");
                parameters.add(actor.getUserId());
            }
        } else {
            boolean generalUser = !printingUser && !mouldUser && !platingUser;
            routeStamping = generalUser && has(actor, "badge:progress:report:any");
            if (generalUser && (has(actor, "badge:flow:receive") || has(actor, "badge:flow:complete"))) {
                scopes.add(GENERAL_STAGES);
            }
            if (generalUser && has(actor, "mes:packaging-qc:work")) {
                scopes.add(PACKAGING_ORDERS);
            }
            if ((generalUser || mouldUser && !printingUser) && has(actor, "mes:mould:intake")) {
                scopes.add("s.workshop_code_snapshot='FORGEFLOW-N002'");
            }
            if (has(actor, "mes:plating:work") || has(actor, "mes:plating:manage")) {
                scopes.add(PLATING_ORDERS);
            }
            if ((generalUser || printingUser) && has(actor, "mes:printing:manage")) {
                scopes.add(PRINTING_DISPATCH);
            }
            if ((generalUser || printingUser) && (has(actor, "mes:printing:work") || has(actor, "mes:printing:manage"))) {
                scopes.add(PRINTING_MOVEMENT);
            }
            sharedPrinting = printingUser && has(actor, "mes:printing:work");
            if (generalUser && has(actor, "mes:printing:work")) {
                scopes.add(PRINTING_ASSIGNMENT);
            }
        }
        String scopedDepartments = department
            + (scopes.isEmpty() ? " AND 1=0" : " AND ((" + String.join(") OR (", scopes) + "))");
        if (routeStamping) {
            return " AND ((" + STAMPING_ROUTING + ") OR (1=1" + scopedDepartments + "))";
        }
        if (sharedPrinting) {
            return " AND ((" + PRINTING_ASSIGNMENT + ") OR (1=1" + scopedDepartments + "))";
        }
        return scopedDepartments;
    }

    private static boolean has(LoginUser actor, String permission) {
        return actor.getPermissions() != null
            && (actor.getPermissions().contains(permission) || actor.getPermissions().contains("*:*:*"));
    }

    private static boolean role(LoginUser actor, String... roleKeys) {
        if (actor.getUser().getRoles() == null) return false;
        for (SysRole role : actor.getUser().getRoles()) {
            if (role == null || !"0".equals(role.getStatus()) || "2".equals(role.getDelFlag())) continue;
            for (String key : roleKeys) {
                if (key.equals(role.getRoleKey())) return true;
            }
        }
        return false;
    }
}
