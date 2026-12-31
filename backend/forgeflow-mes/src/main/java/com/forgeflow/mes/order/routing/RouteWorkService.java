package com.forgeflow.mes.order.routing;

import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.order.quality.QualityGate;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.badge.mapper.BadgeOrderFlowMapper;
import com.forgeflow.mes.order.BusinessDateRange;
import com.forgeflow.mes.order.OrderAccess;
import com.forgeflow.mes.order.StageExceptionService;
import com.forgeflow.mes.order.StampingInspectionService;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import static com.forgeflow.mes.order.OrderFields.*;
import static com.forgeflow.mes.order.routing.RoutePlanService.*;

@Service
public class RouteWorkService {
    private static final String INSPECT="mes:route:inspect";
    private static final String HEADER="SELECT f.flow_id AS flowId,f.workorder_id AS workorderId,f.version,"+
        "f.current_stage_id AS currentStageId,f.flow_status AS flowStatus,w.status AS orderStatus,w.workorder_code AS orderNo,w.serial_no AS serialNo,"+
        "w.product_name AS productName,(COALESCE(TRIM(w.plating_requirements),'')='') AS platingMissing,IF(w.quantity_specified=1,w.quantity,NULL) AS quantity,r.craft,r.material,"+
        "r.needs_print AS requiresPrint,r.reuse_mould AS reuseMould,r.mould_serial AS mouldSerial,r.return_stage_id AS returnStageId,"+
        "s.stage_status AS state,s.workshop_id AS workshopId,s.attempt_no AS attemptNo,s.workshop_code_snapshot AS code,"+
        "s.workshop_name_snapshot AS name,s.seq_no AS seqNo,q.id AS requestId,r.template_id AS templateId "+
        "FROM mes_order_route r JOIN badge_order_flow f USING(workorder_id) JOIN pro_workorder w USING(workorder_id) "+
        "LEFT JOIN badge_order_stage s ON s.stage_id=f.current_stage_id AND s.flow_id=f.flow_id "+
        "LEFT JOIN mes_route_request q ON q.pending_key=f.workorder_id ";
    private static final String BOUND="EXISTS(SELECT 1 FROM badge_user_department d JOIN md_workshop m USING(workshop_id) "+
        "WHERE d.workshop_id=s.workshop_id AND m.enable_flag='Y' AND d.user_id=?)";
    private static final String STAGES="SELECT s.stage_id AS stageId,s.workshop_code_snapshot AS code,s.workshop_name_snapshot AS name,"+
        "m.workshop_name AS department,m.enable_flag AS departmentEnabled,s.stage_status AS status,s.attempt_no AS attemptNo,s.seq_no AS seqNo "+
        "FROM badge_order_stage s LEFT JOIN md_workshop m USING(workshop_id) WHERE s.workorder_id=? AND s.seq_no>0 ORDER BY s.seq_no";
    private final JdbcTemplate jdbc;
    private final BadgeOrderFlowMapper mapper;
    private final RoutePlanService plans;
    private final OrderAccess access;
    private final StageExceptionService exceptions;

    public RouteWorkService(JdbcTemplate jdbc,BadgeOrderFlowMapper mapper,RoutePlanService plans,OrderAccess access,StageExceptionService exceptions) {
        this.jdbc=jdbc;
        this.mapper=mapper;
        this.plans=plans;
        this.access=access;
        this.exceptions=exceptions;
    }

    private boolean planner() { return access.has(MANAGE)||access.has(CREATE); }
    private String stampingGroup() {
        if(access.has(ANY)||!StampingInspectionService.stampingRoleAccount(SecurityUtils.getLoginUser())) return null;
        return Objects.toString(StampingInspectionService.materialGroup(SecurityUtils.getLoginUser()),"");
    }
    private boolean groupAllowed(Map<String,Object> row) {
        if(!"FORGEFLOW-N005".equals(row.get("code"))) return true;
        String group=stampingGroup();
        return group==null || group.equals("铁".equals(row.get("material"))?"IRON":"OTHER");
    }
    private boolean worker(Map<String,Object> row,boolean request) {
        if(!groupAllowed(row)) return false;
        String code=(String)row.get("code");
        if(code==null || !Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM md_workshop m WHERE "+
                "m.workshop_id=? AND m.enable_flag='Y' AND (? OR EXISTS(SELECT 1 FROM badge_user_department d "+
                "WHERE d.user_id=? AND d.workshop_id=m.workshop_id)))",Boolean.class,row.get("workshopId"),
                access.has(ANY),SecurityUtils.getUserId()))) return false;
        if(request && access.has("badge:flow:rework:request")) return true;
        if(ALLOY.equals(code)||SAMPLE.equals(code)||EXTRA.equals(code))
            return access.has(INSPECT)||access.has("badge:flow:complete");
        if(access.has("badge:flow:rework:request")||access.has("badge:flow:complete")||access.has(ANY)) return true;
        if("FORGEFLOW-N001".equals(code)||"FORGEFLOW-N002".equals(code)) return access.has("mes:mould:intake");
        if("FORGEFLOW-N020".equals(code)) return access.has("mes:packaging-qc:work");
        if("FORGEFLOW-N021".equals(code)) return access.has("mes:shipping:work");
        if("FORGEFLOW-N005".equals(code)) return access.has("mes:stamping:work");
        if("FORGEFLOW-N008".equals(code)||"FORGEFLOW-N009".equals(code)) return access.has("mes:plating:work");
        if(Arrays.asList("FORGEFLOW-N011","FORGEFLOW-N013","FORGEFLOW-N014").contains(code)) return access.has("mes:coloring:work");
        if(PRINT.contains(code)) return access.has("mes:printing:work");
        return false;
    }

    private static void prepare(Map<String,Object> row) {
        row.put("routed",true);
        row.put("platingMissing",yes(row.get("platingMissing")));
        Object print=row.remove("requiresPrint");
        row.put("print",print==null?null:yes(print));
        row.put("reuse",yes(row.remove("reuseMould")));
    }
    public List<Map<String,Object>> queue(String scope,String search) {
        return queue(scope,search,null,null);
    }

    public List<Map<String,Object>> queue(String scope,String search,String dateFrom,String dateTo) {
        List<Object> args=new ArrayList<>();
        String where;
        switch(scope) {
            case "pending":
                access.permission(REVIEW);
                where="(q.id IS NOT NULL OR (r.return_stage_id IS NOT NULL AND s.stage_status='ROUTE_HOLD' "
                    +"AND f.flow_status='ON_HOLD' AND "+QualityGate.outstandingForFlow(jdbc)+"))";
                break;
            case "unmatched":
                if(!planner()) throw denied();
                where="r.template_id IS NULL AND f.flow_status='ON_HOLD'"; break;
            case "mine": case "alloy": case "sample":
                where="f.flow_status IN ('ACTIVE','ON_HOLD') AND r.template_id IS NOT NULL";
                if(!access.has(ANY)) { where+=" AND "+BOUND; args.add(SecurityUtils.getUserId()); }
                String group=stampingGroup();
                if(group!=null) {
                    where+=" AND (s.workshop_code_snapshot<>'FORGEFLOW-N005' OR IF(r.material='铁','IRON','OTHER')=?)";
                    args.add(group);
                }
                if(!"mine".equals(scope)) {
                    where+=" AND s.workshop_code_snapshot=?";
                    args.add("alloy".equals(scope)?ALLOY:SAMPLE);
                }
                break;
            default: throw bad("工单范围无效");
        }
        String term=text(search,100,"搜索内容",true);
        if(!term.isEmpty()) {
            where+=" AND (LOCATE(?,w.workorder_code)>0 OR LOCATE(?,w.product_name)>0 OR LOCATE(?,CAST(w.serial_no AS CHAR))>0 "+
                "OR EXISTS(SELECT 1 FROM mes_partial_rework_batch b JOIN pro_workorder root ON root.workorder_id=b.root_order_id "+
                "WHERE b.workorder_id=w.workorder_id AND (LOCATE(?,b.batch_code)>0 OR LOCATE(?,CAST(root.serial_no AS CHAR))>0)))";
            Collections.addAll(args,term,term,term,term,term);
        }
        BusinessDateRange dates=BusinessDateRange.parse(dateFrom,dateTo);
        where += ("pending".equals(scope)||"unmatched".equals(scope))
            ? dates.dates("w.order_date",args) : dates.stageArrivals("s",args);
        List<Map<String,Object>> rows=jdbc.queryForList(HEADER+"WHERE "+com.forgeflow.mes.order.ExecutionGuard.LEGACY_FLOW+
            " AND w.status<>'CANCELED' AND f.flow_status<>'CANCELED' "+
            "AND NOT EXISTS(SELECT 1 FROM mes_partial_rework_batch b WHERE b.workorder_id=w.workorder_id AND b.state='SPLIT') AND ("+where+") ORDER BY f.updated_at DESC,f.flow_id DESC LIMIT 100",args.toArray());
        for(Map<String,Object> row:rows) {
            prepare(row);
            PartialRework.decorate(jdbc,row);
            row.put("pending",row.get("requestId")!=null);
            row.put("canConfirm",row.get("templateId")==null && planner());
            row.put("stages",Collections.singletonList(map("stageId",row.get("currentStageId"),"name",row.get("name"),"code",row.get("code"))));
        }
        return rows;
    }

    private static ServiceException denied() { return new ServiceException("请联系本工序经办人或有权限的主管操作",403); }
    private static boolean active(Map<String,Object> row) {
        return "ACTIVE".equals(row.get("flowStatus")) && !"CANCELED".equals(row.get("orderStatus")) && row.get("templateId")!=null &&
            Arrays.asList("WAIT_RECEIVE","IN_PROGRESS").contains(row.get("state")) &&
            row.get("requestId")==null && row.get("returnStageId")==null;
    }
    private static final String DEPARTMENT_REVIEW =
        "EXISTS(SELECT 1 FROM sys_user_role ur JOIN sys_role role_grant USING(role_id) "+
        "WHERE ur.user_id=u.user_id AND role_grant.role_key='route_department_review' "+
        "AND role_grant.status='0' AND role_grant.del_flag='0') "+
        "AND EXISTS(SELECT 1 FROM badge_user_department d JOIN md_workshop m USING(workshop_id) "+
        "WHERE d.user_id=u.user_id AND m.enable_flag='Y' AND d.workshop_id IN (s.workshop_id,t.workshop_id)) ";

    // A department grant never confers access to a whole order, other route changes or other workshops.
    private static final String DEPARTMENT_RETURNS =
        "SELECT f.workorder_id AS workorderId,w.serial_no AS serialNo,w.workorder_code AS orderNo,"+
        "f.version AS expectedVersion,q.id AS requestId,q.stage_id AS stageId,q.reason,q.status,"+
        "s.workshop_name_snapshot AS sourceName,t.workshop_name_snapshot AS targetName,"+
        "(q.status='PENDING' AND q.applicant<>u.user_id) AS canReview "+
        "FROM mes_route_request q JOIN badge_order_flow f ON f.workorder_id=q.workorder_id AND f.current_stage_id=q.stage_id "+
        "JOIN mes_order_route r ON r.workorder_id=f.workorder_id JOIN pro_workorder w ON w.workorder_id=f.workorder_id "+
        "JOIN badge_order_stage s ON s.flow_id=f.flow_id AND s.stage_id=q.stage_id AND s.attempt_no=q.attempt_no "+
        "JOIN badge_order_stage t ON t.flow_id=f.flow_id AND t.stage_id=q.target_stage_id AND t.seq_no BETWEEN 1 AND s.seq_no "+
        "JOIN sys_user u ON u.user_id=? AND u.status='0' AND u.del_flag='0' "+
        "WHERE f.flow_status='ON_HOLD' AND w.status<>'CANCELED' AND s.stage_status='ROUTE_HOLD' AND q.kind='REWORK' "+
        "AND ((q.status='PENDING' AND q.pending_key=f.workorder_id) OR "+
        "(q.status='APPROVED' AND r.return_stage_id=t.stage_id AND q.reviewer IS NOT NULL)) "+
        "AND "+DEPARTMENT_REVIEW;

    // Match JwtAuthenticationTokenFilter's workbench priority. Coloring can use department-rework
    // but cannot use the general route action. The filter checks bound role keys even on mixed accounts.
    private static final String ROUTE_ACCESS =
        "LEFT JOIN (SELECT ur.user_id,CASE "+
        "WHEN MAX(r.role_key IN ('stamping_operator','stamping_alloy_operator','stamping_other_operator','packaging_qc_operator','shipping_operator')) THEN 'NONE' "+
        "WHEN MAX(r.role_key='coloring_operator') THEN 'DEPARTMENT' "+
        "WHEN MAX(r.role_key IN ('printing_operator','mould_intake','plating_operator','plating_manager')) THEN 'NONE' "+
        "ELSE 'GENERAL' END AS routeAccess FROM sys_user_role ur JOIN sys_role r USING(role_id) GROUP BY ur.user_id) "+
        "scope ON scope.user_id=u.user_id ";

    /** Only for a manager's current pending request. An approval still checks the acting user's permissions. */
    public static List<String> reviewerNames(JdbcTemplate db,long order,long request) {
        return db.queryForList("SELECT COALESCE(NULLIF(TRIM(u.nick_name),''),u.user_name) AS displayName "+
            "FROM mes_route_request q JOIN badge_order_flow f ON f.workorder_id=q.workorder_id AND f.current_stage_id=q.stage_id "+
            "JOIN badge_order_stage s ON s.flow_id=f.flow_id AND s.stage_id=q.stage_id AND s.attempt_no=q.attempt_no "+
            "JOIN pro_workorder w ON w.workorder_id=f.workorder_id "+
            "LEFT JOIN badge_order_stage t ON t.flow_id=f.flow_id AND t.stage_id=q.target_stage_id AND t.seq_no BETWEEN 1 AND s.seq_no "+
            "JOIN sys_user u ON u.status='0' AND u.del_flag='0' AND u.user_id<>q.applicant "+
            ROUTE_ACCESS+
            "WHERE q.pending_key=? AND q.id=? AND f.flow_status='ON_HOLD' AND w.status<>'CANCELED' AND s.stage_status='ROUTE_HOLD' "+
            "AND (u.user_id=1 OR (scope.routeAccess='GENERAL' AND EXISTS(SELECT 1 FROM sys_user_role ur JOIN sys_role r ON r.role_id=ur.role_id "+
            "JOIN sys_role_menu rm ON rm.role_id=r.role_id JOIN sys_menu m ON m.menu_id=rm.menu_id "+
            "WHERE ur.user_id=u.user_id AND r.status='0' AND r.del_flag='0' AND m.status='0' "+
            "AND (FIND_IN_SET(BINARY ?,TRIM(m.perms)) OR FIND_IN_SET('*:*:*',TRIM(m.perms))))) "+
            "OR (scope.routeAccess IN ('GENERAL','DEPARTMENT') AND q.kind='REWORK' AND t.stage_id IS NOT NULL AND "+DEPARTMENT_REVIEW+")) "+
            "ORDER BY u.user_id",String.class,order,request,REVIEW);
    }

    public List<Map<String,Object>> departmentReturns() {
        return jdbc.queryForList(DEPARTMENT_RETURNS+"ORDER BY q.created_at DESC,q.id DESC",SecurityUtils.getUserId());
    }

    private static final String COLORING_TARGET="FORGEFLOW-N011";

    private boolean reworkManager() {
        return access.has(REVIEW) && (SecurityUtils.isAdmin(SecurityUtils.getUserId()) || !Boolean.TRUE.equals(jdbc.queryForObject(
            "SELECT EXISTS(SELECT 1 FROM sys_user_role ur JOIN sys_role r USING(role_id) WHERE ur.user_id=? AND r.role_key IN "+
            "('stamping_operator','stamping_alloy_operator','stamping_other_operator','packaging_qc_operator','shipping_operator',"+
            "'coloring_operator','printing_operator','mould_intake','plating_operator','plating_manager'))",Boolean.class,SecurityUtils.getUserId())));
    }

    /** Supervisors can follow a request after approval and physical return. */
    @Transactional(readOnly=true)
    public Map<String,Object> reworkWorkbench() {
        return reworkWorkbench(null);
    }

    @Transactional(readOnly=true)
    public Map<String,Object> reworkWorkbench(Long requestId) {
        return reworkWorkbench(requestId,"ALL","",false,1,25);
    }

    private static final String REWORK_LIST_FROM=ReworkLifecycle.FROM+
        "LEFT JOIN badge_order_stage cur ON cur.stage_id=f.current_stage_id AND cur.flow_id=f.flow_id "+
        "LEFT JOIN sys_user rec ON rec.user_id=q.receiver_id LEFT JOIN sys_user app ON app.user_id=q.applicant "+
        "LEFT JOIN sys_user rev ON rev.user_id=q.reviewer LEFT JOIN sys_user ret ON ret.user_id=q.returned_by "+
        "LEFT JOIN mes_partial_rework_batch batch ON batch.workorder_id=q.workorder_id "+
        "LEFT JOIN pro_workorder root ON root.workorder_id=batch.root_order_id "+
        "JOIN sys_user u ON u.user_id=? AND u.status='0' AND u.del_flag='0' "+
        "WHERE q.kind='REWORK' AND (? OR ("+DEPARTMENT_REVIEW+")) ";
    private static final String CAN_REVIEW_REWORK="(q.status='PENDING' AND q.applicant<>u.user_id AND s.attempt_no=q.attempt_no "+
        "AND f.current_stage_id=q.stage_id AND f.flow_status='ON_HOLD' AND cur.stage_status='ROUTE_HOLD' "+
        "AND w.status<>'CANCELED')";

    private Map<String,Object> workbenchCounts(long actor,boolean manage) {
        Map<String,Object> counts=new LinkedHashMap<>();
        for(Map<String,Object> row:jdbc.queryForList("SELECT status,COUNT(*) AS total FROM (SELECT "+ReworkLifecycle.STATUS+" AS status"+
                REWORK_LIST_FROM+") rework_status GROUP BY status",actor,manage)) counts.put(String.valueOf(row.get("status")),row.get("total"));
        long actionable=jdbc.queryForObject("SELECT COUNT(*)"+REWORK_LIST_FROM+" AND "+CAN_REVIEW_REWORK,Long.class,actor,manage);
        return map("counts",counts,"pending",actionable);
    }

    @Transactional(readOnly=true)
    public Map<String,Object> reworkWorkbenchCounts() {
        return workbenchCounts(SecurityUtils.getUserId(),reworkManager());
    }

    @Transactional(readOnly=true)
    public Map<String,Object> reworkWorkbench(Long requestId,String status,String search,boolean mine,int page,int size) {
        boolean manage=reworkManager();
        long actor=SecurityUtils.getUserId();
        if(page<1 || page>100000 || size<1 || size>100 || search.length()>100) throw bad("请核对返工查询条件");
        List<String> states;
        switch(status) {
            case "ALL": states=Collections.emptyList(); break;
            case "TRANSFER": states=Arrays.asList("WAIT_RETURN","WAIT_RECEIVE"); break;
            case "WORK": states=Arrays.asList("IN_PROGRESS","WAIT_REINSPECT"); break;
            case "HISTORY": states=Arrays.asList("DONE","REJECTED","CANCELED"); break;
            case "PENDING": case "WAIT_RETURN": case "WAIT_RECEIVE": case "IN_PROGRESS":
            case "WAIT_REINSPECT": case "DONE": case "REJECTED": case "CANCELED":
                states=Collections.singletonList(status); break;
            default: throw bad("返工状态无效");
        }
        List<Object> bindings=new ArrayList<>(Arrays.asList(actor,manage));
        StringBuilder from=new StringBuilder(REWORK_LIST_FROM);
        if(requestId!=null) {
            from.append(" AND q.id=?"); bindings.add(requestId);
        } else {
            if(!states.isEmpty()) {
                from.append(" AND (").append(ReworkLifecycle.STATUS).append(") IN (")
                    .append(String.join(",",Collections.nCopies(states.size(),"?"))).append(")");
                bindings.addAll(states);
            }
            if(mine) from.append(" AND ").append(CAN_REVIEW_REWORK);
            if(!search.trim().isEmpty()) {
                from.append(" AND (LOCATE(?,CONCAT_WS(' ',CAST(w.serial_no AS CHAR),w.workorder_code,CAST(root.serial_no AS CHAR),"+
                    "batch.batch_code,s.workshop_name_snapshot,t.workshop_name_snapshot,rec.nick_name,rec.user_name,q.reason,q.work_instruction))>0)");
                bindings.add(search.trim());
            }
        }
        long total=jdbc.queryForObject("SELECT COUNT(*)"+from,Long.class,bindings.toArray());
        bindings.add(size); bindings.add((long)(page-1)*size);
        List<Map<String,Object>> rows=jdbc.queryForList(
            "SELECT q.id AS requestId,q.workorder_id AS workorderId,w.serial_no AS serialNo,w.workorder_code AS orderNo,"+
            "w.quantity,q.stage_id AS stageId,q.target_stage_id AS targetStageId,q.reason,q.status AS requestStatus,"+
            "q.review_note AS reviewNote,q.work_instruction AS workInstruction,q.receiver_id AS receiverId,"+
            "COALESCE(NULLIF(rec.nick_name,''),rec.user_name) AS receiverName,q.applicant AS applicantId,"+
            "COALESCE(NULLIF(app.nick_name,''),app.user_name) AS applicantName,"+
            "f.version AS expectedVersion,f.current_stage_id AS currentStageId,f.flow_status AS flowStatus,"+
            "s.workshop_name_snapshot AS sourceName,s.workshop_code_snapshot AS sourceCode,"+
            "t.workshop_name_snapshot AS targetName,t.workshop_code_snapshot AS targetCode,"+
            "cur.workshop_name_snapshot AS currentStageName,cur.stage_status AS currentStageStatus,"+
            "s.attempt_no AS sourceAttempt,q.attempt_no AS requestAttempt,s.stage_status AS sourceStatus,"+
            "t.attempt_no AS targetAttempt,t.stage_status AS targetStatus,q.target_attempt_no AS returnedAttempt,"+
            "r.return_stage_id AS plannedReturnStage,q.created_at AS createdAt,q.reviewed_at AS reviewedAt,"+
            "q.returned_at AS returnedAt,q.return_quantity AS returnQuantity,q.return_note AS returnNote,"+
            "q.inspected_quantity AS inspectedQuantity,q.defect_quantity AS defectQuantity,q.rework_mode AS reworkMode,q.original_order_id AS originalOrderId,q.inspection_photo_id AS inspectionPhotoId,q.quality_check_id AS qualityCheckId,"+
            "COALESCE(NULLIF(rev.nick_name,''),rev.user_name) AS reviewedByName,"+
            "COALESCE(NULLIF(ret.nick_name,''),ret.user_name) AS returnedByName,"+
            "batch.root_order_id AS rootOrderId,root.serial_no AS rootSerialNo,batch.batch_code AS batchCode,"+
            "batch.state AS batchState,batch.parent_order_id AS parentOrderId,(batch.state='SPLIT') AS partialParked,"+
            "(s.attempt_no>q.attempt_no+1 OR EXISTS(SELECT 1 FROM mes_partial_rework_batch child WHERE child.parent_order_id=q.workorder_id)) AS superseded,"+
            "f.updated_at AS updatedAt,"+ReworkLifecycle.STATUS+" AS status "+ from+
            " ORDER BY CASE WHEN "+ReworkLifecycle.UNRESOLVED+" AND f.flow_status IN ('ACTIVE','ON_HOLD','WAIT_CLOSE') "+
            "AND w.status NOT IN ('FINISHED','CANCELED') THEN 0 ELSE 1 END,q.created_at DESC,q.id DESC LIMIT ? OFFSET ?",bindings.toArray());
        Map<Long,List<Map<String,Object>>> receiverCache=new HashMap<>();
        for(Map<String,Object> row:rows) {
            boolean pending="PENDING".equals(row.get("status")) && number(row.get("sourceAttempt"))==number(row.get("requestAttempt"))
                && Objects.equals(row.get("currentStageId"),row.get("stageId")) && "ON_HOLD".equals(row.get("flowStatus"))
                && "ROUTE_HOLD".equals(row.get("currentStageStatus"));
            row.put("superseded",yes(row.get("superseded")));
            row.put("partialEligible",false);
            row.put("canReview",pending && number(row.get("applicantId"))!=actor);
            if(pending || "WAIT_RETURN".equals(row.get("status"))) {
                List<Map<String,Object>> current=jdbc.queryForList(HEADER+"WHERE f.workorder_id=?",row.get("workorderId"));
                if(!current.isEmpty()) {
                    long order=number(row.get("workorderId"));
                    List<Map<String,Object>> orderStages=jdbc.queryForList(STAGES,order);
                    if(pending && "FORGEFLOW-N011".equals(row.get("targetCode")) && row.get("defectQuantity")!=null &&
                        number(row.get("defectQuantity"))>0 && number(row.get("defectQuantity"))<number(row.get("quantity"))) {
                        boolean eligible=PartialRework.eligible(jdbc,order,current.get(0),orderStages);
                        row.put("partialEligible",eligible);
                    }
                    if(pending && SAMPLE.equals(row.get("sourceCode")) && row.get("defectQuantity")!=null && QualityGate.enabled(jdbc,number(row.get("stageId"))) && PartialRework.inspectionPhoto(jdbc,order,current.get(0))==null)
                        row.put("inspectionIssue","启用专检时请主管核对并上传本轮上色样品品检照片，再批准返工。");
                    String issue=reworkIssue(order,current.get(0));
                    if(issue==null) issue=targetIssue(orderStages,current.get(0),number(row.get("targetStageId")));
                    if(issue==null && !pending) issue=returnReceiverIssue(row.get("receiverId"),number(row.get("targetStageId")));
                    row.put("reworkIssue",issue);
                }
            }
            row.put("canReturn",false); // Physical return remains with the current production worker.
            boolean coloring=COLORING_TARGET.equals(row.get("targetCode"));
            boolean reassign=coloring && number(row.get("applicantId"))!=actor &&
                ("WAIT_RETURN".equals(row.get("status")) || "WAIT_RECEIVE".equals(row.get("status")));
            if(coloring && "WAIT_RECEIVE".equals(row.get("status")))
                row.put("reworkIssue",returnReceiverIssue(row.get("receiverId"),number(row.get("targetStageId"))));
            row.put("receiverRequired",coloring);
            row.put("canReassign",reassign);
            row.put("candidates",(pending || reassign) && coloring
                ? receiverCache.computeIfAbsent(number(row.get("targetStageId")),this::coloringReceivers) : Collections.emptyList());
            row.put("attemptNo",row.get("returnedAttempt")!=null?row.get("returnedAttempt"):row.get("targetAttempt"));
            row.put("affectedStages",new ArrayList<Map<String,Object>>());
        }
        attachAffectedStages(rows);
        attachHandoffHistory(rows);
        Map<String,Object> result=workbenchCounts(actor,manage);
        result.putAll(map("rows",rows,"canManage",manage,"total",total,"pageNum",page,"pageSize",size));
        return result;
    }

    @SuppressWarnings("unchecked")
    private void attachAffectedStages(List<Map<String,Object>> rows) {
        if(rows.isEmpty()) return;
        Map<Long,List<Map<String,Object>>> affected=new HashMap<>();
        for(Map<String,Object> row:rows) affected.put(number(row.get("requestId")),(List<Map<String,Object>>)row.get("affectedStages"));
        String placeholders=String.join(",",Collections.nCopies(affected.size(),"?"));
        List<Map<String,Object>> stages=jdbc.queryForList("SELECT q.id AS requestId,x.stage_id AS stageId,x.workshop_name_snapshot AS name,"+
            "x.workshop_code_snapshot AS code,x.attempt_no AS attemptNo,x.stage_status AS status FROM mes_route_request q "+
            "JOIN badge_order_stage s ON s.stage_id=q.stage_id AND s.workorder_id=q.workorder_id "+
            "JOIN badge_order_stage t ON t.stage_id=q.target_stage_id AND t.workorder_id=q.workorder_id "+
            "JOIN badge_order_stage x ON x.workorder_id=q.workorder_id AND x.flow_id=s.flow_id AND x.seq_no BETWEEN t.seq_no AND s.seq_no "+
            "WHERE t.flow_id=s.flow_id AND x.seq_no>0 AND q.id IN ("+placeholders+") ORDER BY q.id,x.seq_no",affected.keySet().toArray());
        for(Map<String,Object> stage:stages) affected.get(number(stage.remove("requestId"))).add(stage);
    }

    @SuppressWarnings("unchecked")
    private void attachHandoffHistory(List<Map<String,Object>> rows) {
        if(rows.isEmpty()) return;
        Map<Long,Map<String,Object>> byId=new HashMap<>();
        for(Map<String,Object> row:rows) {
            row.put("receiverChanges",new ArrayList<Map<String,Object>>());
            byId.put(number(row.get("requestId")),row);
        }
        String placeholders=String.join(",",Collections.nCopies(byId.size(),"?"));
        for(Map<String,Object> change:jdbc.queryForList("SELECT h.request_id AS requestId,h.reason,h.changed_at AS changedAt,"+
                "COALESCE(NULLIF(b.nick_name,''),b.user_name) AS beforeName,COALESCE(NULLIF(a.nick_name,''),a.user_name) AS afterName,"+
                "COALESCE(NULLIF(u.nick_name,''),u.user_name) AS operatorName FROM mes_rework_receiver_change h "+
                "LEFT JOIN sys_user b ON b.user_id=h.before_receiver_id JOIN sys_user a ON a.user_id=h.after_receiver_id "+
                "JOIN sys_user u ON u.user_id=h.changed_by WHERE h.request_id IN ("+placeholders+") ORDER BY h.id",byId.keySet().toArray()))
            ((List<Map<String,Object>>)byId.get(number(change.remove("requestId"))).get("receiverChanges")).add(change);
        // Exact attempt events survive subsequent reset of live stage timestamps.
        for(Map<String,Object> event:jdbc.queryForList("SELECT q.id AS requestId,e.created_at AS eventAt,"+
                "COALESCE(NULLIF(u.nick_name,''),u.user_name) AS actorName,"+
                "(e.stage_id=q.target_stage_id AND e.attempt_no=q.target_attempt_no AND "+
                "(e.event_type='RECEIVED_STARTED' OR (e.from_status='WAIT_RECEIVE' AND e.to_status='IN_PROGRESS'))) AS receipt "+
                "FROM mes_route_request q JOIN badge_order_flow_event e ON e.workorder_id=q.workorder_id AND "+
                "((e.stage_id=q.target_stage_id AND e.attempt_no=q.target_attempt_no AND "+
                "(e.event_type='RECEIVED_STARTED' OR (e.from_status='WAIT_RECEIVE' AND e.to_status='IN_PROGRESS'))) OR "+
                "(e.stage_id=q.stage_id AND e.attempt_no=q.attempt_no+1 AND e.to_status='DONE')) "+
                "LEFT JOIN sys_user u ON u.user_id=e.actor_user_id WHERE q.returned_at IS NOT NULL AND q.id IN ("+placeholders+") "+
                "ORDER BY e.event_id",byId.keySet().toArray())) {
            Map<String,Object> dest=byId.get(number(event.get("requestId")));
            if(yes(event.get("receipt"))) {
                dest.putIfAbsent("receivedAt",event.get("eventAt"));
                dest.putIfAbsent("receivedByName",event.get("actorName"));
            } else dest.putIfAbsent("completedAt",event.get("eventAt"));
        }
    }

    private List<Map<String,Object>> coloringReceivers(long targetStage) {
        return jdbc.queryForList("SELECT DISTINCT u.user_id AS userId,COALESCE(NULLIF(u.nick_name,''),u.user_name) AS nickName "+
            "FROM badge_order_stage t JOIN md_workshop w ON w.workshop_id=t.workshop_id AND w.enable_flag='Y' "+
            "JOIN badge_user_department d ON d.workshop_id=t.workshop_id JOIN sys_user u USING(user_id) "+
            "WHERE t.stage_id=? AND t.workshop_code_snapshot=? AND u.status='0' AND u.del_flag='0' AND u.user_id<>1 "+
            "AND EXISTS(SELECT 1 FROM sys_user_role ur JOIN sys_role r USING(role_id) WHERE ur.user_id=u.user_id "+
            "AND r.role_key='coloring_operator' AND r.status='0' AND r.del_flag='0') "+
            "AND EXISTS(SELECT 1 FROM sys_user_role ur JOIN sys_role r USING(role_id) JOIN sys_role_menu rm USING(role_id) "+
            "JOIN sys_menu m USING(menu_id) WHERE ur.user_id=u.user_id AND r.status='0' AND r.del_flag='0' AND m.status='0' "+
            "AND m.perms='mes:coloring:work') ORDER BY nickName,userId",targetStage,COLORING_TARGET);
    }

    private String returnReceiverIssue(Object receiver,long targetStage) {
        if(receiver!=null && coloringReceivers(targetStage).stream().noneMatch(candidate->number(candidate.get("userId"))==number(receiver)))
            return "指定的上色返工接收人员已停用或失去岗位权限，请主管重新指定接收人员";
        return null;
    }

    private String approvedReceiverIssue(long id,Map<String,Object> row) {
        List<Map<String,Object>> approvals=jdbc.queryForList("SELECT receiver_id AS receiverId FROM mes_route_request WHERE workorder_id=? "+
            "AND stage_id=? AND attempt_no=? AND target_stage_id=? AND kind='REWORK' AND status='APPROVED' AND returned_at IS NULL",
            id,row.get("currentStageId"),row.get("attemptNo"),row.get("returnStageId"));
        if(approvals.size()!=1) return "本次返工审批状态已变化，请主管核对";
        return returnReceiverIssue(approvals.get(0).get("receiverId"),number(row.get("returnStageId")));
    }

    @Transactional(rollbackFor=Exception.class,isolation=Isolation.READ_COMMITTED)
    public Map<String,Object> reviewWorkbench(long id,Map<String,Object> body) {
        if(!Arrays.asList("APPROVE","REJECT","REASSIGN_RECEIVER").contains(body.get("action"))) throw denied();
        return act(id,body,!reworkManager(),true);
    }

    @Transactional(rollbackFor=Exception.class,isolation=Isolation.READ_COMMITTED)
    public Map<String,Object> reviewReturn(long id,Map<String,Object> body) {
        if(!"APPROVE".equals(body.get("action")) && !"REJECT".equals(body.get("action"))) throw denied();
        return act(id,body,true);
    }

    private Map<String,Object> pending(long id) {
        List<Map<String,Object>> rows=jdbc.queryForList("SELECT q.id,q.kind AS type,q.name,q.workshop_id AS workshopId,"+
            "q.target_stage_id AS targetStageId,q.reason,q.original_status AS originalStatus,q.applicant AS applicantId,"+
            "q.inspected_quantity AS inspectedQuantity,q.defect_quantity AS defectQuantity,q.rework_mode AS reworkMode,q.original_order_id AS originalOrderId,"+
            "q.stage_id AS stageId,q.attempt_no AS attemptNo,m.workshop_name AS department,COALESCE(u.nick_name,u.user_name) AS applicant "+
            "FROM mes_route_request q LEFT JOIN md_workshop m ON m.workshop_id=q.workshop_id LEFT JOIN sys_user u ON u.user_id=q.applicant "+
            "WHERE q.pending_key=?",id);
        return rows.isEmpty()?null:rows.get(0);
    }

    @Transactional(readOnly=true)
    public Map<String,Object> partialSummary(long id) {
        access.read(id);
        return PartialRework.summary(jdbc,id);
    }
    private boolean canReview(Map<String,Object> request) {
        return request!=null && access.has(REVIEW) && number(request.get("applicantId"))!=SecurityUtils.getUserId();
    }
    // A blocked approval can be revoked before physical return to permit a new verified request.
    private Map<String,Object> blockedApproval(long id,Map<String,Object> row) {
        if(row.get("returnStageId")==null || row.get("requestId")!=null || !"ROUTE_HOLD".equals(row.get("state"))
            || !"ON_HOLD".equals(row.get("flowStatus")) || "CANCELED".equals(row.get("orderStatus")))return null;
        String issue=QualityGate.returnIssue(jdbc,id);
        if(issue==null) issue=targetIssue(jdbc.queryForList(STAGES,id),row,number(row.get("returnStageId")));
        if(issue==null) issue=approvedReceiverIssue(id,row);
        if(issue==null) return null;
        List<Map<String,Object>> approved=jdbc.queryForList("SELECT id,applicant AS applicantId,original_status AS originalStatus "
            +"FROM mes_route_request WHERE workorder_id=? AND stage_id=? AND attempt_no=? AND target_stage_id=? "
            +"AND kind='REWORK' AND status='APPROVED' AND rework_mode<>'PARTIAL' AND returned_at IS NULL AND original_status IN ('WAIT_RECEIVE','IN_PROGRESS') AND reviewer IS NOT NULL",
            id,row.get("currentStageId"),row.get("attemptNo"),row.get("returnStageId"));
        return approved.size()==1?approved.get(0):null;
    }
    @Transactional(readOnly=true)
    public Map<String,Object> detail(long id) {
        List<Map<String,Object>> rows=jdbc.queryForList(HEADER+"WHERE f.workorder_id=? AND "+
            com.forgeflow.mes.order.ExecutionGuard.LEGACY_FLOW,id);
        if(rows.isEmpty()) { access.read(id); return map("routed",false); }
        Map<String,Object> row=rows.get(0);
        boolean unplanned=row.get("templateId")==null;
        Map<String,Object> approval=access.has(REVIEW)?blockedApproval(id,row):null;
        boolean reviewable=(row.get("requestId")!=null||approval!=null)&&access.has(REVIEW);
        if(!groupAllowed(row) && !access.has("mes:pro:workorder:query") && !access.has("mes:pro:workorder:list")
                && !reviewable) throw denied();
        if(!(unplanned && planner()) && !reviewable && !access.has(ANY)) access.read(id);
        prepare(row);
        List<Map<String,Object>> stages=jdbc.queryForList(STAGES,id);
        Map<String,Object> request=pending(id);
        boolean assigned=worker(row,false);
        boolean editable=active(row) && (assigned||worker(row,true));
        row.put("stages",stages);
        PartialRework.decorate(jdbc,row);
        row.put("partialEligible",editable && PartialRework.eligible(jdbc,id,row,stages));
        boolean child=PartialRework.child(jdbc,id);
        row.put("partialChild",child);
        row.put("canWork",assigned && !"CANCELED".equals(row.get("orderStatus")) && (editable||row.get("returnStageId")!=null));
        row.put("alloyQuality",ALLOY.equals(row.get("code")) && QualityGate.enabled(jdbc,number(row.get("currentStageId"))));
        row.put("sampleCountRequired",SAMPLE.equals(row.get("code")));
        row.put("fullInspection",SAMPLE.equals(row.get("code")));
        if(row.get("returnStageId")!=null) row.put("returnQuantity",row.get("quantity"));
        row.put("canRequest",editable);
        if(editable||row.get("returnStageId")!=null||request!=null&&"REWORK".equals(request.get("type"))) {
            String issue=reworkIssue(id,row);
            Object returnStage=row.get("returnStageId")!=null?row.get("returnStageId"):request!=null&&"REWORK".equals(request.get("type"))?request.get("targetStageId"):null;
            if(issue==null && returnStage!=null) issue=targetIssue(stages,row,number(returnStage));
            if(issue==null && row.get("returnStageId")!=null) issue=approvedReceiverIssue(id,row);
            row.put("reworkIssue",issue);
        }
        row.put("canAdd",editable && !child && mayChange(row,stages));
        row.put("canAddPrint",yes(row.get("canAdd")) && mayPrint(row,stages));
        row.put("canSkip",yes(row.get("canAdd")) && skipCount(row,stages)>0);
        row.put("canConfirm",unplanned && planner() && "ON_HOLD".equals(row.get("flowStatus")));
        row.put("pending",request);
        row.put("canReview",canReview(request)&&"ON_HOLD".equals(row.get("flowStatus"))&&"ROUTE_HOLD".equals(row.get("state"))&&
            !"CANCELED".equals(row.get("orderStatus")));
        if(row.get("returnStageId")!=null) {
            List<Map<String,Object>> approvedReturn=jdbc.queryForList("SELECT q.work_instruction AS returnWorkInstruction,"+
                "COALESCE(NULLIF(u.nick_name,''),u.user_name) AS returnReceiverName FROM mes_route_request q "+
                "LEFT JOIN sys_user u ON u.user_id=q.receiver_id WHERE q.workorder_id=? AND q.stage_id=? AND q.attempt_no=? "+
                "AND q.kind='REWORK' AND q.status='APPROVED' AND q.returned_at IS NULL ORDER BY q.id DESC LIMIT 1",
                id,row.get("currentStageId"),row.get("attemptNo"));
            if(!approvedReturn.isEmpty()) row.putAll(approvedReturn.get(0));
        }
        if(canReview(approval))row.put("revocableReturnId",approval.get("id"));
        List<Map<String,Object>> receipts=jdbc.queryForList("SELECT sent,got,passed,samples,remark FROM mes_route_receipt WHERE stage_id=? AND attempt_no=?",
            row.get("currentStageId"),row.get("attemptNo"));
        row.put("receipt",receipts.isEmpty()?null:receipts.get(0));
        row.put("logs",jdbc.queryForList("SELECT o.created_at AS time,CONCAT(COALESCE(u.nick_name,u.user_name,'系统'),' · ',o.summary) AS text "+
            "FROM mes_route_operation o LEFT JOIN sys_user u ON u.user_id=o.actor WHERE o.workorder_id=? ORDER BY o.created_at DESC,o.operation_id DESC LIMIT 100",id));
        return row;
    }

    // N009 is the plating receipt, completed together with N008 by the physical handoff.
    private static int boundary(Map<String,Object> row) {
        return (int)number(row.get("seqNo"))+("FORGEFLOW-N008".equals(row.get("code"))?1:0);
    }
    private boolean mayChange(Map<String,Object> row,List<Map<String,Object>> stages) {
        int pos=boundary(row);
        if(pos>=stages.size() || !"BLOCKED".equals(stages.get(pos).get("status"))) return false;
        if(!"FORGEFLOW-N008".equals(row.get("code"))) return insertable((String)row.get("code"));
        return "FORGEFLOW-N009".equals(stages.get(pos-1).get("code")) && !Boolean.TRUE.equals(jdbc.queryForObject(
            "SELECT EXISTS(SELECT 1 FROM mes_plating_dispatch_line WHERE stage_id=? AND stage_attempt_no=?)",
            Boolean.class,row.get("currentStageId"),row.get("attemptNo")));
    }
    private String reworkIssue(long id,Map<String,Object> row) {
        String local=QualityGate.returnIssue(jdbc,id);
        if(local!=null)return local;
        if(Boolean.TRUE.equals(jdbc.queryForObject(
            "SELECT EXISTS(SELECT 1 FROM mes_stage_exception_case WHERE workorder_id=? AND status='PENDING') "+
            "OR EXISTS(SELECT 1 FROM mes_stage_delivery_correction WHERE workorder_id=? AND status='PENDING')",Boolean.class,id,id)))
            return "有待确认的收货或更正，请交接双方先核对";
        if("FORGEFLOW-N021".equals(row.get("code")) || Boolean.TRUE.equals(jdbc.queryForObject(
            "SELECT EXISTS(SELECT 1 FROM mes_shipping_dispatch WHERE workorder_id=?)",Boolean.class,id)))
            return "已进入出货，请由出货主管核对实物";
        if(Boolean.TRUE.equals(jdbc.queryForObject(
            "SELECT EXISTS(SELECT 1 FROM mes_plating_handoff h JOIN badge_order_stage t ON t.stage_id=h.next_stage_id "+
            "WHERE t.workorder_id=? AND h.status IN ('PENDING_CONFIRM','PARTIAL_CONFIRM'))",Boolean.class,id)))
            return "电镀派单尚未签收完毕，请指定人员核对实物后再申请返工";
        if(Boolean.TRUE.equals(jdbc.queryForObject(
            "SELECT EXISTS(SELECT 1 FROM mes_plating_dispatch_line l JOIN badge_order_stage s "+
            "ON l.stage_id=s.stage_id AND l.stage_attempt_no=s.attempt_no JOIN mes_plating_dispatch d ON d.dispatch_id=l.dispatch_id "+
            "WHERE l.workorder_id=? AND s.stage_status<>'DONE' AND d.status<>'RETURNED')",Boolean.class,id)))
            return "本轮电镀还有未结批次，请电镀人员先核对回厂、质检、返镀和签收";
        if(Boolean.TRUE.equals(jdbc.queryForObject(
            "SELECT EXISTS(SELECT 1 FROM mes_coloring_job WHERE workorder_id=? AND status<>'DONE')",Boolean.class,id)))
            return "上色有未完工作业，请上色人员先核对实收和报工";
        if(Boolean.TRUE.equals(jdbc.queryForObject(
            "SELECT EXISTS(SELECT 1 FROM mes_print_assignment a JOIN mes_print_task t ON t.assignment_id=a.assignment_id "+
            "JOIN badge_order_stage s ON s.workorder_id=a.workorder_id AND s.seq_no>0 AND s.workshop_code_snapshot='FORGEFLOW-N015' "+
            "WHERE a.workorder_id=? AND t.task_status NOT IN ('DONE','SKIPPED') AND s.stage_status<>'BLOCKED')",Boolean.class,id)))
            return "印刷派送尚未处理完，请印刷负责人先核对本轮派单";
        return null;
    }
    private void requireReturnable(long id,Map<String,Object> row) {
        String issue=reworkIssue(id,row);
        if(issue!=null) throw conflict(issue);
    }
    private static boolean mayPrint(Map<String,Object> row,List<Map<String,Object>> stages) {
        int pos=boundary(row);
        return stages.stream().noneMatch(s->PRINT.contains(s.get("code")) ||
            (number(s.get("seqNo"))>pos && (SAMPLE.equals(s.get("code")) || "FORGEFLOW-N009".equals(s.get("code")))));
    }
    private static int skipCount(Map<String,Object> row,List<Map<String,Object>> stages) {
        int pos=boundary(row);
        if(pos>=stages.size()) return 0;
        if(EXTRA.equals(stages.get(pos).get("code"))) return 1;
        if(pos+3>stages.size()) return 0;
        for(int i=0;i<3;i++) if(!PRINT.get(i).equals(stages.get(pos+i).get("code"))) return 0;
        return 3;
    }
    private static Map<String,Object> target(List<Map<String,Object>> stages,Map<String,Object> row,long id) {
        for(Map<String,Object> stage:stages) {
            if(number(stage.get("stageId"))!=id) continue;
            if(number(stage.get("seqNo"))<=number(row.get("seqNo")) && !"SKIPPED".equals(stage.get("status")) &&
                !Arrays.asList("FORGEFLOW-N009","FORGEFLOW-N013","FORGEFLOW-N014","FORGEFLOW-N016","FORGEFLOW-N017","FORGEFLOW-N021").contains(stage.get("code"))) {
                for(Map<String,Object> affected:stages) {
                    if(number(affected.get("seqNo"))>=number(stage.get("seqNo")) && number(affected.get("seqNo"))<=number(row.get("seqNo")) &&
                            !"Y".equals(affected.get("departmentEnabled"))) throw conflict(affected.get("name")+"工序已停用，请主管恢复后再返工");
                }
                return stage;
            }
        }
        throw bad("请选择本工单当前或之前的工序组首道");
    }
    private static String targetIssue(List<Map<String,Object>> stages,Map<String,Object> row,long id) {
        try { target(stages,row,id); return null; }
        catch(ServiceException error) { return error.getMessage(); }
    }
    private static void allowed(Map<String,Object> body,String... fields) {
        List<String> names=new ArrayList<>(Arrays.asList("operationId","expectedVersion","stageId","action"));
        Collections.addAll(names,fields);
        keys(body,names.toArray(new String[0]));
    }
    private static void checkState(Map<String,Object> row,List<Map<String,Object>> stages) {
        long seq=number(row.get("seqNo"));
        for(int i=0;i<stages.size();i++) {
            Map<String,Object> stage=stages.get(i);
            Object state=stage.get("status");
            if(number(stage.get("seqNo"))!=i+1 || (i+1<seq && !"DONE".equals(state)) || (i+1>seq && !"BLOCKED".equals(state)))
                throw conflict("有未结交接或工序状态异常，请主管先核对工单进度");
        }
    }

    // Every mutation locks the same flow row as the existing production workbenches.
    @Transactional(rollbackFor=Exception.class,isolation=Isolation.READ_COMMITTED)
    public Map<String,Object> act(long id,Map<String,Object> body) {
        return act(id,body,false);
    }

    private Map<String,Object> act(long id,Map<String,Object> body,boolean departmentReview) {
        return act(id,body,departmentReview,false);
    }

    private Map<String,Object> act(long id,Map<String,Object> body,boolean departmentReview,boolean workbench) {
        String op=operation(body), requestHash=hash(body), action=text(body.get("action"),20,"操作",false);
        if(jdbc.queryForList("SELECT flow_id FROM badge_order_flow WHERE workorder_id=? FOR UPDATE",id).isEmpty())
            throw new ServiceException("工单不存在",404);
        com.forgeflow.mes.order.ExecutionGuard.requireLegacy(jdbc,id);
        if(plans.replayed(op,id,action,requestHash)) return map("ok",true);
        if(PartialRework.parked(jdbc,id)) throw conflict("订单已分为生产批次，请在对应批次办理");
        if(departmentReview && !"REASSIGN_RECEIVER".equals(action) && jdbc.queryForList(DEPARTMENT_RETURNS+
            " AND q.pending_key=? AND q.id=? AND q.status='PENDING' AND q.applicant<>u.user_id FOR UPDATE",
            SecurityUtils.getUserId(),id,version(body.get("requestId"))).isEmpty())
            throw new ServiceException("申请已处理或不属于本岗位，申请人不能自批，请刷新核对",403);
        List<Map<String,Object>> rows=jdbc.queryForList(HEADER+"WHERE f.workorder_id=?",id);
        if(rows.isEmpty()) throw conflict("原有订单请按原流程办理");
        Map<String,Object> row=rows.get(0);
        if("CANCELED".equals(row.get("orderStatus")) || "CANCELED".equals(row.get("flowStatus")))
            throw conflict("工单已取消，不能继续工序操作");
        if(row.get("currentStageId")==null || number(row.get("currentStageId"))!=version(body.get("stageId")) ||
                number(row.get("version"))!=version(body.get("expectedVersion")))
            throw conflict("当前工序或版本已变化，请刷新后核对");
        List<Map<String,Object>> stages=jdbc.queryForList(STAGES+" FOR UPDATE",id);
        checkState(row,stages);
        String summary;
        switch(action) {
            case "CONFIRM":
                allowed(body,"routeSpec");
                if(!planner()) throw denied();
                if(row.get("templateId")!=null || stages.size()!=1 || !"FORGEFLOW-N001".equals(row.get("code")) ||
                    !"ROUTE_HOLD".equals(row.get("state")) || !"ON_HOLD".equals(row.get("flowStatus")) || body.get("routeSpec")==null)
                    throw conflict("只允许核对尚未开始的待确认路线");
                List<Map<String,Object>> route=plans.plan(id,body.get("routeSpec"),true);
                for(int i=1;i<route.size();i++) mapper.insertStage(number(row.get("flowId")),id,i+1,route.get(i));
                jdbc.update("UPDATE badge_order_stage SET handed_off_at=NOW() WHERE stage_id=?",row.get("currentStageId"));
                state(row,"WAIT_RECEIVE","ACTIVE");
                summary="核对工艺、材料及路线，交接黑白稿";
                break;
            case "APPROVE": case "REJECT":
                allowed(body,"requestId","reason","receiverId","workInstruction","reworkMode");
                summary=decide(id,row,stages,body,"APPROVE".equals(action),departmentReview,workbench,op);
                break;
            case "REASSIGN_RECEIVER":
                if(!workbench) throw denied();
                allowed(body,"requestId","receiverId","reason");
                summary=reassignReceiver(id,body,departmentReview);
                break;
            case "REVOKE_RETURN":
                allowed(body,"requestId","reason");
                summary=revokeBlockedReturn(id,row,body);
                break;
            case "RETURN":
                allowed(body,"returnQuantity","returnNote");
                if(!worker(row,false)) throw denied();
                if(row.get("returnStageId")==null || row.get("requestId")!=null || !"ROUTE_HOLD".equals(row.get("state")) ||
                    !"ON_HOLD".equals(row.get("flowStatus"))) throw conflict("主管尚未批准本次返工");
                int returnQuantity=count(body.get("returnQuantity"));
                if(returnQuantity!=orderQuantity(row)) throw conflict("实物退回件数须与整单数量一致，请先核对实物");
                String returnNote=text(body.get("returnNote"),300,"退回备注",true);
                summary=reset(id,row,stages,op,returnQuantity,returnNote);
                break;
            case "REQUEST": case "DRAFT": case "PASS":
                if(!worker(row,"REQUEST".equals(action))) throw denied();
                if(!active(row)) throw conflict("当前工序暂停或未到达，请核对交接和审批");
                if("REQUEST".equals(action)) summary=request(id,row,stages,body);
                else summary=receipt(id,row,stages,body,"PASS".equals(action));
                break;
            default: throw bad("不支持的路线操作");
        }
        if(jdbc.update("UPDATE badge_order_flow SET version=version+1,updated_at=NOW() WHERE workorder_id=? AND version=?",
                id,row.get("version"))!=1) throw conflict("工单版本已更新，请刷新核对");
        jdbc.update("INSERT INTO badge_order_flow_event(flow_id,workorder_id,stage_id,event_type,attempt_no,from_status,to_status,"+
            "actor_user_id,remark,operation_id,source,created_at) SELECT flow_id,workorder_id,stage_id,?,attempt_no,?,stage_status,"+
            "?,?,?,'ROUTE',NOW() FROM badge_order_stage WHERE stage_id=?",
            "ROUTE_"+action,row.get("state"),SecurityUtils.getUserId(),summary,op,row.get("currentStageId"));
        plans.record(op,id,action,requestHash,summary);
        return map("ok",true);
    }
    private void state(Map<String,Object> row,Object stageStatus,String flowStatus) {
        jdbc.update("UPDATE badge_order_stage SET stage_status=?,updated_at=NOW() WHERE stage_id=?",stageStatus,row.get("currentStageId"));
        jdbc.update("UPDATE badge_order_flow SET flow_status=? WHERE flow_id=?",flowStatus,row.get("flowId"));
    }

    private static int count(Object value) {
        long result=version(value);
        if(result>Integer.MAX_VALUE) throw bad("件数超出允许范围");
        return (int)result;
    }
    private static int orderQuantity(Map<String,Object> row) {
        if(row.get("quantity")==null) throw conflict("请先核对订单数量");
        int qty;
        try { qty=new java.math.BigDecimal(row.get("quantity").toString()).intValueExact(); }
        catch(ArithmeticException e) { throw conflict("请先核对订单数量"); }
        if(qty<1) throw conflict("请先核对订单数量");
        return qty;
    }
    private String receipt(long id,Map<String,Object> row,List<Map<String,Object>> stages,Map<String,Object> body,boolean pass) {
        String code=(String)row.get("code");
        Integer sent=null,got=null,passed=null,samples=null;
        int quantity=orderQuantity(row);
        String note="";
        if(ALLOY.equals(code)) {
            allowed(body,"sent","got","passed","remark");
            sent=count(body.get("sent")); got=count(body.get("got")); passed=count(body.get("passed"));
            if(got>sent||passed>got||sent>quantity) throw bad("请核对累计外发、实收和合格件数，不能超过对应上游数量");
            if(pass && got!=quantity) throw conflict("外发、实收和合格件数均须与订单一致，差额可先暂存或申请返工");
            note="外发 "+sent+" 件，实收 "+got+" 件，合格 "+passed+" 件";
        } else if(SAMPLE.equals(code) && pass) {
            allowed(body,"samples","remark");
            if(body.get("samples")==null) throw bad("请填写本次实际检查件数");
            samples=count(body.get("samples"));
            if(samples!=quantity) throw bad("上色细检须检查本次全部产品 "+quantity+" 件，全部合格后才可交接");
            note="上色细检合格 "+samples+" 件";
        } else if(EXTRA.equals(code) && pass) {
            allowed(body,"passed");
            passed=count(body.get("passed"));
            if(passed!=quantity) throw conflict("实交件数须与订单一致，请先核对差额");
            note="交接 "+passed+" 件";
        } else throw conflict("请使用对应工序工作台办理");
        String remark=text(body.get("remark"),300,"品检备注",true);
        long actor=SecurityUtils.getUserId();
        if(pass) {
            long stageId=number(row.get("currentStageId"));
            exceptions.assertCompletionAllowed(id,stageId,(int)number(row.get("attemptNo")));
            if(SAMPLE.equals(code)) {
                QualityGate.samplePassed(jdbc,stageId,samples);
            } else if(ALLOY.equals(code)) {
                if(passed!=quantity) {
                    if(!QualityGate.enabled(jdbc,stageId)) throw conflict("合格件数须与订单一致，差额可先暂存或申请返工");
                    QualityGate.reportAlloyDefect(jdbc,stageId,quantity,quantity-passed);
                }
                QualityGate.checkExisting(jdbc,stageId,"ALLOY",quantity,false);
            } else QualityGate.check(jdbc,stageId);
        }
        jdbc.update("INSERT INTO mes_route_receipt(stage_id,attempt_no,sent,got,passed,samples,remark,status,operator_id) "+
            "VALUES(?,?,?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE sent=VALUES(sent),got=VALUES(got),passed=VALUES(passed),"+
            "samples=VALUES(samples),remark=VALUES(remark),status=VALUES(status),operator_id=VALUES(operator_id),recorded_at=NOW()",
            row.get("currentStageId"),row.get("attemptNo"),sent,got,passed,samples,remark,pass?"PASS":"DRAFT",actor);
        if(pass) {
            int next=(int)number(row.get("seqNo"));
            if(next>=stages.size()) throw conflict("缺少下一道工序，请联系主管");
            Object nextId=stages.get(next).get("stageId");
            if(jdbc.update("UPDATE badge_order_stage s JOIN md_workshop m ON m.workshop_id=s.workshop_id "+
                    "SET s.stage_status='WAIT_RECEIVE',s.handed_off_at=NOW(),s.updated_at=NOW() "+
                    "WHERE s.stage_id=? AND s.stage_status='BLOCKED' AND m.enable_flag='Y'",nextId)!=1)
                throw conflict("下一道工序不可用，请主管核对接收部门");
            jdbc.update("UPDATE badge_order_stage SET stage_status='DONE',received_at=COALESCE(received_at,NOW()),"+
                "received_by=COALESCE(received_by,?),completed_at=NOW(),completed_by=?,updated_at=NOW() WHERE stage_id=?",
                actor,actor,row.get("currentStageId"));
            jdbc.update("UPDATE badge_order_flow SET current_stage_id=? WHERE workorder_id=?",nextId,id);
            mapper.event(number(row.get("flowId")),id,number(nextId),"HANDOFF_READY","WAIT_RECEIVE",operation(body)+":next",actor);
        }
        return row.get("name")+(pass?"通过，":"暂存，")+note+(remark.isEmpty()?"":"，"+remark);
    }

    private void changeAllowed(long id,Map<String,Object> row,List<Map<String,Object>> stages,boolean skip) {
        if(!mayChange(row,stages)) throw conflict("工序组内及包装品检后不能增减工序");
        int count=skip?skipCount(row,stages):0;
        if(skip && count==0) throw conflict("只可跳过紧接的附加工序或整组印刷");
        if(count==3 && Boolean.TRUE.equals(jdbc.queryForObject(
            "SELECT EXISTS(SELECT 1 FROM mes_print_assignment WHERE workorder_id=?)",Boolean.class,id)))
            throw conflict("存在印刷派送记录，请主管先核实派送与交接");
        if(Boolean.TRUE.equals(jdbc.queryForObject(
            "SELECT EXISTS(SELECT 1 FROM mes_plating_handoff h JOIN badge_order_stage t ON t.stage_id=h.next_stage_id "+
            "WHERE t.workorder_id=? AND t.seq_no>? AND h.status IN ('PENDING_CONFIRM','PARTIAL_CONFIRM'))",Boolean.class,id,row.get("seqNo"))))
            throw conflict("下游已有待签收的电镀派单，请先核实实物交接");
    }

    private String request(long id,Map<String,Object> row,List<Map<String,Object>> stages,Map<String,Object> body) {
        String type=text(body.get("type"),12,"申请类型",false), reason=text(body.get("reason"),300,"申请原因",false);
        String name;
        Long department=null,goal=null;
        Integer inspected=null,defects=null;
        String mode="WHOLE";
        boolean child=PartialRework.child(jdbc,id);
        if(child && !"REWORK".equals(type)) throw conflict("分批订单须保持原生产路线");
        switch(type) {
            case "ADD":
                allowed(body,"type","reason","name","workshopId");
                changeAllowed(id,row,stages,false);
                name=text(body.get("name"),40,"工序名称",false);
                if("印刷".equals(name)) {
                    if(!mayPrint(row,stages)||body.get("workshopId")!=null) throw bad("印刷须在电镀、上色样品品检后整组增加");
                } else {
                    department=version(body.get("workshopId"));
                    extra(plans.departments(true),name,department);
                }
                break;
            case "SKIP":
                allowed(body,"type","reason");
                changeAllowed(id,row,stages,true);
                name=skipCount(row,stages)==3?"印刷":(String)stages.get(boundary(row)).get("name");
                break;
            case "REWORK":
                if(SAMPLE.equals(row.get("code"))) {
                    allowed(body,"type","reason","targetStageId","inspectedQuantity","defectQuantity","reworkMode");
                    mode=body.get("reworkMode")==null?"WHOLE":text(body.get("reworkMode"),12,"返工方式",false);
                    if(!Arrays.asList("WHOLE","PARTIAL").contains(mode)) throw bad("返工方式无效");
                    inspected=count(body.get("inspectedQuantity"));
                    defects=count(body.get("defectQuantity"));
                    if(inspected!=orderQuantity(row) || defects<1 || defects>inspected)
                        throw bad("上色细检须检查本次全部产品，并填写 1 至实检件数之间的不合格数量");
                } else allowed(body,"type","reason","targetStageId");
                requireReturnable(id,row);
                goal=version(body.get("targetStageId"));
                Map<String,Object> target=target(stages,row,goal);
                name=(String)target.get("name");
                if(child && (!SAMPLE.equals(row.get("code")) || !COLORING_TARGET.equals(target.get("code"))))
                    throw conflict("部分返工试运行批次仅支持细检退回上色");
                if("PARTIAL".equals(mode) && (!COLORING_TARGET.equals(target.get("code")) || defects==null || defects>=orderQuantity(row) ||
                    !PartialRework.eligible(jdbc,id,row,stages))) throw conflict("仅支持有合格产品的上色细检退回上色部分返工");
                break;
            default: throw bad("申请类型无效");
        }
        jdbc.update("INSERT INTO mes_route_request(workorder_id,stage_id,attempt_no,original_status,kind,name,workshop_id,"+
            "target_stage_id,reason,applicant,inspected_quantity,defect_quantity,rework_mode) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)",id,row.get("currentStageId"),row.get("attemptNo"),
            row.get("state"),type,name,department,goal,reason,SecurityUtils.getUserId(),inspected,defects,mode);
        if(defects!=null)QualityGate.sampleDefect(jdbc,number(row.get("currentStageId")),inspected,defects,goal,
            hash(body),PartialRework.inspectionPhoto(jdbc,id,row));
        state(row,"ROUTE_HOLD","ON_HOLD");
        return "申请"+("ADD".equals(type)?"增加":"SKIP".equals(type)?"跳过":"返工至")+name+"，"+reason;
    }

    private String reassignReceiver(long id,Map<String,Object> body,boolean departmentReview) {
        long requestId=version(body.get("requestId")), actor=SecurityUtils.getUserId(), receiver=version(body.get("receiverId"));
        String reason=text(body.get("reason"),300,"重新指定原因",false);
        List<Map<String,Object>> requests=jdbc.queryForList("SELECT q.receiver_id AS receiverId,t.stage_id AS targetStageId,"+
            ReworkLifecycle.STATUS+" AS status "+ReworkLifecycle.FROM+
            "JOIN sys_user u ON u.user_id=? AND u.status='0' AND u.del_flag='0' "+
            "WHERE q.id=? AND q.workorder_id=? AND q.kind='REWORK' AND q.status='APPROVED' AND q.applicant<>u.user_id "+
            "AND t.workshop_code_snapshot=? AND (? OR ("+DEPARTMENT_REVIEW+")) FOR UPDATE",actor,requestId,id,COLORING_TARGET,!departmentReview);
        if(requests.size()!=1) throw denied();
        Map<String,Object> request=requests.get(0);
        if(!Arrays.asList("WAIT_RETURN","WAIT_RECEIVE").contains(request.get("status"))) throw conflict("返工已签收或已结束，不能重新指定收料人员");
        long target=number(request.get("targetStageId"));
        if(coloringReceivers(target).stream().noneMatch(candidate->number(candidate.get("userId"))==receiver))
            throw bad("请选择已授权的上色接收人员");
        Object before=request.get("receiverId");
        if(before!=null && number(before)==receiver) throw bad("请选择不同的返工接收人员");
        if(jdbc.update("UPDATE mes_route_request SET receiver_id=? WHERE id=? AND status='APPROVED'",receiver,requestId)!=1)
            throw conflict("返工审批已变化，请刷新核对");
        jdbc.update("INSERT INTO mes_rework_receiver_change(request_id,before_receiver_id,after_receiver_id,reason,changed_by) VALUES(?,?,?,?,?)",
            requestId,before,receiver,reason,actor);
        return "重新指定返工接收人员："+Objects.toString(before,"未指定")+" → "+receiver+"，"+reason;
    }

    private String revokeBlockedReturn(long id,Map<String,Object> row,Map<String,Object> body) {
        access.permission(REVIEW);
        Map<String,Object> approved=blockedApproval(id,row);
        if(approved==null||number(approved.get("id"))!=version(body.get("requestId")))
            throw conflict("未找到本轮受阻且尚未退回的整单返工，请刷新后核对");
        if(!canReview(approved))throw new ServiceException("须由申请人以外的审批主管核实实物并撤回",403);
        String reason=text(body.get("reason"),300,"撤回原因",false);
        if(jdbc.update("UPDATE mes_route_request SET status='REVOKED' WHERE id=? AND workorder_id=? AND status='APPROVED'",
                approved.get("id"),id)!=1 || jdbc.update("UPDATE mes_order_route SET return_stage_id=NULL "
                +"WHERE workorder_id=? AND return_stage_id=?",id,row.get("returnStageId"))!=1)
            throw conflict("整单退回状态已变化，请刷新后核对");
        QualityGate.revokeSampleRework(jdbc,number(approved.get("id")));
        state(row,approved.get("originalStatus"),"ACTIVE");
        return "撤回整单退回申请 "+approved.get("id")+"，恢复原工序处理异常。"+reason;
    }

    private String decide(long id,Map<String,Object> row,List<Map<String,Object>> stages,Map<String,Object> body,boolean approve,boolean departmentReview,boolean workbench,String operation) {
        Map<String,Object> req=pending(id);
        if(req==null || number(req.get("id"))!=version(body.get("requestId")) ||
            !Objects.equals(req.get("stageId"),row.get("currentStageId")) || !Objects.equals(req.get("attemptNo"),row.get("attemptNo")) ||
            !"ROUTE_HOLD".equals(row.get("state")) || !"ON_HOLD".equals(row.get("flowStatus"))) throw conflict("该申请已处理或当前轮次已变化");
        if(!departmentReview && !canReview(req)) throw new ServiceException("必须由另一名有审批权限的主管处理",403);
        if(workbench && !"REWORK".equals(req.get("type"))) throw denied();
        String reason=text(body.get("reason"),300,"审批意见",false);
        Long receiver=null;
        String instruction=text(body.get("workInstruction"),300,"返工要求",true);
        String mode=Objects.toString(req.get("reworkMode"),"WHOLE");
        Integer splitQuantity=null;
        if(body.get("reworkMode")!=null) {
            if(!approve || !"REWORK".equals(req.get("type"))) throw bad("仅批准返工时可选择返工方式");
            mode=text(body.get("reworkMode"),12,"返工方式",false);
            if(!Arrays.asList("WHOLE","PARTIAL").contains(mode)) throw bad("返工方式无效");
        }
        if(approve && "REWORK".equals(req.get("type"))) {
            requireReturnable(id,row);
            Map<String,Object> goal=target(stages,row,number(req.get("targetStageId")));
            if(COLORING_TARGET.equals(goal.get("code"))) {
                if(body.get("receiverId")!=null) {
                    long selected=version(body.get("receiverId"));
                    if(coloringReceivers(number(req.get("targetStageId"))).stream().noneMatch(candidate->number(candidate.get("userId"))==selected))
                        throw bad("请选择已授权的上色接收人员");
                    receiver=selected;
                } else throw bad("请在异常处理工作台指定上色返工接收人员");
                if(instruction.isEmpty()) throw bad("请填写返工要求");
            } else if(body.get("receiverId")!=null) throw bad("该工序暂不支持指定返工签收人员");
            if("PARTIAL".equals(mode)) {
                if(!COLORING_TARGET.equals(goal.get("code")) || req.get("defectQuantity")==null || !PartialRework.eligible(jdbc,id,row,stages))
                    throw conflict("该申请不支持部分返工");
                splitQuantity=Math.toIntExact(number(req.get("defectQuantity")));
                if(splitQuantity<1 || splitQuantity>=orderQuantity(row)) throw bad("部分返工件数必须少于本批全部件数");
            }
            // Preserve the inspector's result and evidence before releasing or resetting any production stages.
            if(SAMPLE.equals(row.get("code")) && req.get("defectQuantity")!=null) {
                int inspected=Math.toIntExact(number(req.get("inspectedQuantity")));
                if(inspected!=orderQuantity(row))throw conflict("本轮实检件数已变化，请重新核对");
                QualityGate.sampleRework(jdbc,number(row.get("currentStageId")),inspected,Math.toIntExact(number(req.get("defectQuantity"))),
                    number(req.get("targetStageId")),number(req.get("id")),number(req.get("applicantId")),PartialRework.inspectionPhoto(jdbc,id,row),
                    Objects.toString(req.get("reason"),""));
            }
            if(splitQuantity==null)jdbc.update("UPDATE mes_order_route SET return_stage_id=? WHERE workorder_id=?",req.get("targetStageId"),id);
        } else {
            if(body.get("receiverId")!=null || !instruction.isEmpty()) throw bad("仅批准返工时可填写接收人员及要求");
            if(approve) {
                boolean skip="SKIP".equals(req.get("type"));
                changeAllowed(id,row,stages,skip);
                if("FORGEFLOW-N008".equals(row.get("code")))
                    jdbc.update("DELETE FROM mes_plating_route_confirmation WHERE stage_id=?",row.get("currentStageId"));
                if(skip) retire(id,row,stages);
                else insert(id,row,stages,req);
            }
            state(row,req.get("originalStatus"),"ACTIVE");
        }
        if(jdbc.update("UPDATE mes_route_request SET status=?,reviewer=?,review_note=?,receiver_id=?,work_instruction=?,rework_mode=?,reviewed_at=NOW() WHERE id=? AND status='PENDING'",
            approve?"APPROVED":"REJECTED",SecurityUtils.getUserId(),reason,receiver,instruction.isEmpty()?null:instruction,mode,req.get("id"))!=1) throw conflict("申请已被处理");
        if(!approve&&req.get("defectQuantity")!=null)QualityGate.rejectSample(jdbc,number(req.get("id")));
        if(splitQuantity!=null) return PartialRework.split(jdbc,id,row,stages,number(req.get("id")),splitQuantity,operation);
        return (approve?"批准":"驳回")+req.get("name")+"申请，"+reason;
    }

    private void insert(long id,Map<String,Object> row,List<Map<String,Object>> stages,Map<String,Object> req) {
        List<Map<String,Object>> all=plans.departments(true), add=new ArrayList<>();
        long seq=boundary(row);
        if("印刷".equals(req.get("name"))) {
            if(!mayPrint(row,stages)) throw conflict("印刷工序位置已变化");
            for(String code:PRINT) add.add(station(all,code));
            jdbc.update("UPDATE mes_order_route SET needs_print=1 WHERE workorder_id=?",id);
        } else add.add(extra(all,req.get("name"),number(req.get("workshopId"))));
        jdbc.update("UPDATE badge_order_stage SET seq_no=seq_no+? WHERE workorder_id=? AND seq_no>? ORDER BY seq_no DESC",add.size(),id,seq);
        for(Map<String,Object> item:add) mapper.insertStage(number(row.get("flowId")),id,(int)++seq,item);
    }
    // Keep the original identities and any historical evidence, outside the live, positive sequence.
    private void retire(long id,Map<String,Object> row,List<Map<String,Object>> stages) {
        int count=skipCount(row,stages), seq=boundary(row);
        int retired=jdbc.queryForObject("SELECT LEAST(0,MIN(seq_no)) FROM badge_order_stage WHERE workorder_id=?",Integer.class,id);
        for(int i=0;i<count;i++) {
            if(jdbc.update("UPDATE badge_order_stage SET seq_no=?,stage_status='SKIPPED',updated_at=NOW() "+
                "WHERE stage_id=? AND stage_status='BLOCKED'",--retired,stages.get(seq+i).get("stageId"))!=1) throw conflict("工序已开始，不能跳过");
        }
        jdbc.update("UPDATE badge_order_stage SET seq_no=seq_no-? WHERE workorder_id=? AND seq_no>? ORDER BY seq_no",count,id,seq);
        if(count==3) jdbc.update("UPDATE mes_order_route SET needs_print=0 WHERE workorder_id=?",id);
    }

    private String reset(long id,Map<String,Object> row,List<Map<String,Object>> stages,String op,int quantity,String note) {
        long targetId=number(row.get("returnStageId"));
        Map<String,Object> first=target(stages,row,targetId);
        long seq=number(first.get("seqNo"));
        requireReturnable(id,row);
        String receiverIssue=approvedReceiverIssue(id,row);
        if(receiverIssue!=null) throw conflict(receiverIssue);
        jdbc.update("UPDATE pro_workorder w SET w.quantity_produced=0,w.update_by=?,w.update_time=NOW() WHERE w.workorder_id=? "+
            "AND EXISTS(SELECT 1 FROM mes_packaging_qc_batch b JOIN badge_order_stage s ON s.stage_id=b.stage_id "+
            "AND s.attempt_no=b.attempt_no WHERE b.workorder_id=w.workorder_id AND s.seq_no>=? AND b.photo_pass=1 AND b.quantity_pass=1)",
            SecurityUtils.getUsername(),id,seq);
        for(Map<String,Object> s:stages) {
            long position=number(s.get("seqNo"));
            if(position<seq || position>number(row.get("seqNo"))) continue;
            String state=position==seq?"WAIT_RECEIVE":"BLOCKED";
            jdbc.update("UPDATE badge_order_stage SET stage_status=?,attempt_no=attempt_no+1,handed_off_at=IF(?='WAIT_RECEIVE',NOW(),NULL),"+
                "received_at=NULL,completed_at=NULL,received_by=NULL,completed_by=NULL,updated_at=NOW() WHERE stage_id=?",state,state,s.get("stageId"));
            jdbc.update("INSERT INTO badge_order_flow_event(flow_id,workorder_id,stage_id,event_type,attempt_no,from_status,to_status,"+
                "actor_user_id,operation_id,source,created_at) VALUES(?,?,?,'REWORK_RESET',?,?,?,?,?,'ROUTE',NOW())",row.get("flowId"),id,
                s.get("stageId"),number(s.get("attemptNo"))+1,s.get("status"),state,SecurityUtils.getUserId(),op+":"+position);
        }
        jdbc.update("UPDATE mes_order_route SET return_stage_id=NULL WHERE workorder_id=?",id);
        if(jdbc.update("UPDATE mes_route_request SET target_attempt_no=?,returned_at=NOW(),returned_by=?,return_quantity=?,return_note=? "+
            "WHERE workorder_id=? AND stage_id=? AND attempt_no=? AND target_stage_id=? AND kind='REWORK' AND status='APPROVED' AND returned_at IS NULL",
            number(first.get("attemptNo"))+1,SecurityUtils.getUserId(),quantity,note,id,row.get("currentStageId"),row.get("attemptNo"),targetId)!=1)
            throw conflict("返工审批状态已变化，请刷新核对");
        jdbc.update("UPDATE badge_order_flow SET flow_status='ACTIVE',current_stage_id=? WHERE workorder_id=?",targetId,id);
        return "确认整单退回"+first.get("name")+" "+quantity+" 件，原轮次记录保留";
    }
}
