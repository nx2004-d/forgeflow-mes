package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.order.PlatingService.DispatchInput;
import com.forgeflow.mes.order.PlatingService.DispatchLineInput;
import com.forgeflow.mes.order.quality.QualityGate;
import com.forgeflow.common.utils.SecurityUtils;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.stream.Collectors;

import static com.forgeflow.mes.order.PlatingMobileQueries.*;

@Service
@ConditionalOnProperty(name = "forgeflow.plating.mobile-enabled", havingValue = "true")
public class PlatingMobileService {
    private static final List<String> PRIORITY = Arrays.asList("INSPECTION","REINSPECTION","HANDOFF","RETURN",
        "RECEIVE","SEND","REPLATE","REPLATE_RETURN","HOLD");
    private final JdbcTemplate jdbc;
    private final OrderArtworkService artwork;
    private final StageExceptionService exceptions;

    public PlatingMobileService(JdbcTemplate jdbc, OrderArtworkService artwork, StageExceptionService exceptions) {
        this.jdbc = jdbc;
        this.artwork = artwork;
        this.exceptions = exceptions;
    }

    static boolean manage() {
        LoginUser actor = SecurityUtils.getLoginUser();
        Set<String> perms = actor.getPermissions();
        return actor.getUser().isAdmin() || perms != null && (perms.contains("*:*:*") || perms.contains("mes:plating:manage"));
    }

    public static boolean supervisor() {
        LoginUser actor = SecurityUtils.getLoginUser();
        return actor.getUser().isAdmin() || manage() && actor.getUser().getRoles()!=null
            && actor.getUser().getRoles().stream().anyMatch(r -> "plating_manager".equals(r.getRoleKey()));
    }

    private static ServiceException conflict(String message) { return new ServiceException(message,409); }

    public static class Intake {
        public String operationId, sourceBatch, decision, reason;
        public Long workorderId, stageId, stageVersion, quantity;
        public Integer attemptNo;
    }

    /** One scanned source. Never let the dispatch point at a different stage or batch. */
    public static class QuickDispatch {
        public String operationId, sourceBatch, stageKey, supplierName, sentAt, platingColor, batchKind;
        public Long workorderId, stageId, stageVersion;
        public Integer attemptNo;
        @com.fasterxml.jackson.databind.annotation.JsonDeserialize(using = CoatingService.WholeNumber.class)
        public Long quantity, sentQuantity;

        Intake intake() {
            if (quantity == null || sentQuantity == null || sentQuantity < 1 || sentQuantity > quantity)
                throw new ServiceException("本次外发件数须为正整数，且不能超过整批实收件数", 400);
            if (supplierName == null || supplierName.trim().isEmpty() || supplierName.trim().length() > 120)
                throw new ServiceException("请选择电镀厂或填写厂名，最多 120 字", 400);
            // createDispatch validates the order color and supplies its default for an omitted color.
            Intake receipt = new Intake();
            receipt.operationId = operationId;
            receipt.workorderId = workorderId;
            receipt.stageId = stageId;
            receipt.stageVersion = stageVersion;
            receipt.attemptNo = attemptNo;
            receipt.sourceBatch = sourceBatch;
            receipt.quantity = quantity;
            receipt.decision = "ACCEPT";
            return receipt;
        }

        DispatchInput dispatch(long receivedVersion) {
            DispatchLineInput line = new DispatchLineInput();
            line.workorderId = workorderId;
            line.stageId = stageId;
            line.stageVersion = receivedVersion;
            line.attemptNo = attemptNo;
            line.sourceBatch = sourceBatch;
            line.quantity = sentQuantity;
            line.platingColor = platingColor;
            line.batchKind = batchKind;
            DispatchInput request = new DispatchInput();
            request.operationId = operationId;
            request.stageKey = stageKey;
            request.supplierName = supplierName;
            request.sentAt = sentAt;
            request.lines = Collections.singletonList(line);
            return request;
        }
    }

    void authorizeIntake(Intake in) {
        PlatingService.requireWorkbenchAccess("SEND");
        if (in==null || in.workorderId==null || in.stageId==null || in.stageVersion==null || in.attemptNo==null
                || in.quantity==null || in.quantity<1 || in.sourceBatch==null || in.sourceBatch.trim().isEmpty()
                || in.sourceBatch.length()>120 || !Arrays.asList("ACCEPT","HOLD","RELEASE").contains(in.decision))
            throw new ServiceException("请核对订单、批次和本次实收数量",400);
        if ("RELEASE".equals(in.decision) && !supervisor()) throw new ServiceException("暂扣批次仅限电镀主管放行",403);
        String reason = Objects.toString(in.reason,"").trim();
        if (reason.length()>500 || !"ACCEPT".equals(in.decision) && reason.isEmpty())
            throw new ServiceException("请填写暂扣或放行原因，最多 500 字",400);
        authorizeOrder(in.workorderId,in.stageId);
    }

    // Both this endpoint and createDispatch run under PlatingRequestService's idempotency transaction.
    Map<String,Object> intake(Intake in) {
        List<Map<String,Object>> current = jdbc.queryForList("SELECT f.flow_id AS flowId,s.workshop_id AS workshopId,"
            + " s.stage_status AS stageStatus FROM badge_order_flow f JOIN badge_order_stage s ON s.flow_id=f.flow_id"
            + " WHERE f.workorder_id=? AND s.stage_id=? AND s.attempt_no=? AND f.version=? AND "+ExecutionGuard.LEGACY_FLOW+" FOR UPDATE",
            in.workorderId,in.stageId,in.attemptNo,in.stageVersion);
        if (current.size()!=1) throw conflict("订单状态已改变，请重新核对");
        Map<String,Object> task = input(jdbc,in.workorderId,in.stageId,in.sourceBatch);
        String lane = "RELEASE".equals(in.decision) ? "HOLD" : "RECEIVE";
        if (!lane.equals(task.get("lane")) || in.quantity!=num(task,"quantity"))
            throw conflict("该批次状态或数量已改变，请刷新后按整批核对");
        exceptions.assertFirstReceiptAllowed(in.workorderId,in.stageId);
        if (!"HOLD".equals(in.decision)) {
            QualityGate.check(jdbc,in.stageId,in.sourceBatch,Math.toIntExact(in.quantity));
        }
        Long actor = SecurityUtils.getUserId();
        String reason = Objects.toString(in.reason,"").trim();
        jdbc.update("INSERT INTO mes_plating_intake(workorder_id,stage_id,attempt_no,source_batch,quantity,decision,reason,actor_id,operation_id)"
            + " VALUES(?,?,?,?,?,?,?,?,?)",in.workorderId,in.stageId,in.attemptNo,in.sourceBatch,in.quantity,in.decision,reason,actor,in.operationId);
        Map<String,Object> stage = current.get(0);
        String next = "HOLD".equals(in.decision) ? "HOLD" : "SEND";
        if ("SEND".equals(next))
            jdbc.update("UPDATE badge_order_stage SET stage_status='IN_PROGRESS', received_by=COALESCE(received_by,?),"
                + " received_at=COALESCE(received_at,NOW()), updated_at=NOW() WHERE stage_id=?",actor,in.stageId);
        if (jdbc.update("UPDATE badge_order_flow SET version=version+1,updated_at=NOW() WHERE flow_id=? AND version=?",
                stage.get("flowId"),in.stageVersion)!=1) throw conflict("订单已发生变化，请重新核对");
        String title = "HOLD".equals(in.decision) ? "电镀整批暂扣" : "RELEASE".equals(in.decision) ? "电镀主管核实放行" : "电镀实物核对合格";
        jdbc.update("INSERT INTO badge_order_flow_event(flow_id,workorder_id,stage_id,event_type,attempt_no,from_status,to_status,"
            + " actor_user_id,actor_workshop_id,remark,operation_id,source,created_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,'AUTHENTICATED_API',NOW())",
            stage.get("flowId"),in.workorderId,in.stageId,"PLATING_"+in.decision,in.attemptNo,stage.get("stageStatus"),
            "SEND".equals(next) ? "IN_PROGRESS" : stage.get("stageStatus"),actor,stage.get("workshopId"),
            title+" · "+in.sourceBatch+" · "+in.quantity+" 件",in.operationId);
        return map("workorderId",in.workorderId,"sourceBatch",in.sourceBatch,"decision",in.decision,
            "quantity",in.quantity,"lane",next,"stageVersion",in.stageVersion+1);
    }

    private static Map<String,Object> input(JdbcTemplate jdbc,long orderId,long stageId,String sourceBatch) {
        return inputs(jdbc,orderId).stream().filter(t->num(t,"stageId")==stageId && Objects.equals(sourceBatch,t.get("sourceBatch")))
            .findFirst().orElseThrow(()->conflict("此来源批次已变化或已发完，请刷新电镀待办，重新选择实物对应的批次"));
    }

    /** Invoked inside the existing dispatch transaction with the order and current attempt locked. */
    static void validateDispatch(JdbcTemplate jdbc, PlatingService.DispatchLineInput line,
                                 String supplier,String color, Map<String,Object> eligible) {
        Map<String,Object> task = input(jdbc,line.workorderId,line.stageId,line.sourceBatch);
        if (!"SEND".equals(task.get("lane"))) throw conflict("请先完成实物核对或等待主管放行");
        if (!Objects.equals(color,Objects.toString(eligible.get("platingRequirements"),"").trim()))
            throw conflict("外发颜色必须与订单一致");
        if (task.get("supplierName")!=null && !supplier.equals(task.get("supplierName")))
            throw conflict("同一订单只能交给首次登记的电镀厂");
        if (line.quantity>num(task,"quantity") || line.quantity>num(task,"acceptedQuantity"))
            throw conflict("送出数量超过该批次剩余可外发数量");
        if (num(task,"provisional")>0 && line.quantity!=num(task,"quantity"))
            throw conflict("异常收货须按登记的实收数量核对");
    }

    private void authorizeOrder(long id,Long stageId) {
        PlatingService.requireWorkbenchAccess("SEND");
        List<Object> args = new ArrayList<>();
        args.add(id);
        String sql = "SELECT COUNT(*) FROM badge_order_stage s JOIN badge_order_flow f ON f.flow_id=s.flow_id"
            + " WHERE f.workorder_id=? AND "+ExecutionGuard.LEGACY_FLOW+" AND s.workshop_code_snapshot IN ('FORGEFLOW-N008','FORGEFLOW-N009')"
            + " AND (s.stage_status IN ('WAIT_RECEIVE','IN_PROGRESS','DONE') OR EXISTS"
            + " (SELECT 1 FROM mes_plating_dispatch_line x WHERE x.stage_id=s.stage_id))";
        if (stageId!=null) { sql+=" AND s.stage_id=?"; args.add(stageId); }
        if (jdbc.queryForObject(sql + scope(args),Long.class,args.toArray())==0)
            throw new ServiceException("订单不在当前电镀权限范围",403);
    }

    public List<Map<String,Object>> artworkList(long id) {
        authorizeOrder(id,null);
        return PlatingReview.artworkList(jdbc,artwork,id);
    }

    public OrderArtworkService.Content artwork(long id, long artworkId, boolean full) {
        authorizeOrder(id,null);
        return PlatingReview.artwork(jdbc,artwork,id,artworkId,full);
    }

    public OrderArtworkService.Content artwork(long id, boolean full) {
        authorizeOrder(id,null);
        return PlatingReview.artwork(jdbc,artwork,id,null,full);
    }

    private List<Map<String,Object>> ordered(Long id) {
        List<Map<String,Object>> tasks = inputs(jdbc,id);
        tasks.addAll(lots(jdbc,id));
        tasks.sort(Comparator.<Map<String,Object>>comparingInt(row->PRIORITY.indexOf(row.get("lane")))
            .thenComparingLong(row->-num(row,"workorderId")).thenComparingLong(row->row.get("batchNo")==null?0:num(row,"batchNo"))
            .thenComparing(row->row.get("key").toString()));
        return tasks;
    }

    @Transactional(readOnly = true)
    public Map<String,Object> tasks(String search,String lane,int number,int size) {
        PlatingService.requireWorkbenchAccess("SEND");
        if (!"ALL".equals(lane) && !PRIORITY.contains(lane)) throw new ServiceException("未知待办类别",400);
        final String term=search.trim().toLowerCase(Locale.ROOT);
        if (term.length()>128) throw new ServiceException("搜索内容过长",400);
        List<Map<String,Object>> allRows = ordered(null);
        long pending=allRows.stream().filter(row->Boolean.TRUE.equals(row.get("canRelease"))).count()+pendingApprovals();
        List<Map<String,Object>> tasks = allRows.stream().filter(row -> term.isEmpty()
            || Arrays.asList("serialNo","orderNo","designNo","sourceBatch","dispatchNo","supplierName").stream()
                .anyMatch(k -> Objects.toString(row.get(k),"").toLowerCase(Locale.ROOT).contains(term))
            || ("R-"+row.get("returnLineId")).equalsIgnoreCase(term))
            .collect(Collectors.toList());
        int all=tasks.size();
        tasks.removeIf(row -> !"ALL".equals(lane) && !lane.equals(row.get("lane")));
        int pageSize=Math.min(100,Math.max(1,size)), page=Math.min(100000,Math.max(1,number));
        int start=Math.min(tasks.size(),(page-1)*pageSize);
        return map("rows",tasks.subList(start,Math.min(tasks.size(),start+pageSize)),
            "total",tasks.size(),"allTotal",all,"pendingCount",pending,"pageNum",page,"pageSize",pageSize);
    }

    // Reuse the handoff engine's permission and attempt checks for the small set of open cases.
    @SuppressWarnings("unchecked")
    private long pendingApprovals() {
        List<Object> args=new ArrayList<>();
        String where="";
        if (!SecurityUtils.getLoginUser().getUser().isAdmin()) {
            args.add(SecurityUtils.getUserId());
            where=" AND EXISTS(SELECT 1 FROM badge_user_department m WHERE m.user_id=? AND m.workshop_id=s.workshop_id)";
        }
        List<Map<String,Object>> open=jdbc.queryForList("SELECT DISTINCT c.workorder_id AS id,s.stage_id AS stageId,"
            + " c.case_id AS caseId,c.source_stage_id AS fromId,c.target_stage_id AS toId FROM mes_stage_exception_case c"
            + " JOIN badge_order_stage s ON s.stage_id IN (c.source_stage_id,c.target_stage_id)"
            + " WHERE s.workshop_code_snapshot IN ('FORGEFLOW-N008','FORGEFLOW-N009') AND (c.status='PENDING' OR EXISTS"
            + " (SELECT 1 FROM mes_stage_delivery_correction x WHERE x.case_id=c.case_id AND x.status='PENDING'))"+where,args.toArray());
        Map<Long,Map<String,Object>> contexts=new HashMap<>();
        Set<String> pending=new HashSet<>();
        for (Map<String,Object> item:open) {
            long stage=num(item,"stageId"), entry=num(item,"caseId");
            Map<String,Object> context=contexts.computeIfAbsent(num(item,"id"),exceptions::context);
            Map<String,Object> first=(Map<String,Object>)context.get("firstStageRequest");
            if (first!=null && num(first,"caseId")==entry && Boolean.TRUE.equals(first.get("canApprove")))
                pending.add("case"+entry);
            for (Map<String,Object> receipt:(List<Map<String,Object>>)context.get("exceptionReceipts"))
                if (num(receipt,"caseId")==entry && num(receipt,"sourceStageId")==stage && Boolean.TRUE.equals(receipt.get("canApprove")))
                    pending.add("case"+entry);
            for (Map<String,Object> correction:(List<Map<String,Object>>)context.get("corrections"))
                if (num(correction,"deliveryId")==entry && Boolean.TRUE.equals(correction.get(
                    Objects.equals(item.get("stageId"),item.get("fromId")) ? "canConfirmUpstream" : "canConfirmDownstream")))
                    pending.add("correction"+correction.get("correctionId"));
        }
        return pending.size();
    }

    @Transactional(readOnly = true)
    public Map<String,Object> detail(long id) {
        authorizeOrder(id,null);
        List<Map<String,Object>> tasks=ordered(id);
        return map("rows",tasks,"batches",PlatingMobileHistory.batches(jdbc,id,tasks),
            "records",PlatingMobileHistory.records(jdbc,id));
    }

    static Map<String,Object> map(Object... values) {
        Map<String,Object> result=new LinkedHashMap<>();
        for (int i=0;i<values.length;i+=2) result.put((String)values[i],values[i+1]);
        return result;
    }
}
