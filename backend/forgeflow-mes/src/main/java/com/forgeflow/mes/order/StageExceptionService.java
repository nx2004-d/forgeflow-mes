package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.order.quality.QualityGate;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.badge.service.BadgeOrderFlowService;
import com.forgeflow.mes.badge.service.BadgeFlowActionService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@Service
public class StageExceptionService {
    private static final String FORMAL_CONFIG = "forgeflow.flow.stageHandoffs.enabled";
    private static final String MOULD_RECEIPT = "STAMPING_MOULD";
    private static final String PLATING_LINE = "PLATING_HANDOFF_LINE";
    private static final String PLATING_INPUT = "PLATING_INPUT";
    private static final String RECEIVE = "badge:flow:receive";
    private static final String COMPLETE = "badge:flow:complete";
    private static final String APPROVE_FIRST = "badge:flow:rework:approve";
    private static final String STAGES =
        "SELECT s.stage_id AS stageId,s.seq_no AS seqNo,s.attempt_no AS attemptNo,"
        + "s.stage_status AS stageStatus,s.workshop_id AS workshopId,s.workshop_code_snapshot AS workshopCode,"
        + "s.workshop_name_snapshot AS workshopName FROM badge_order_stage s WHERE s.workorder_id=? ORDER BY s.seq_no";
    private static final String CASES =
        "SELECT c.case_id AS caseId,c.kind,c.source_stage_id AS sourceStageId,c.source_attempt_no AS sourceAttemptNo,"
        + "c.target_stage_id AS targetStageId,c.target_attempt_no AS targetAttemptNo,"
        + "c.original_quantity AS originalQuantity,c.quantity,c.original_reference AS originalReference,c.reference,"
        + "c.status,c.reason,c.requested_by AS requestedBy," + utcTime("c.requested_at") + " AS requestedAt,"
        + "c.reviewed_by AS approvedBy," + utcTime("c.reviewed_at") + " AS approvedAt,c.review_reason AS reviewReason"
        + ",CASE WHEN n.native_type='STAMPING_MOULD' THEN 'SET' ELSE 'PIECE' END AS unit,"
        + "n.native_type AS nativeType,n.native_id AS nativeId,t.workshop_code_snapshot AS targetWorkshopCode"
        + " FROM mes_stage_exception_case c LEFT JOIN mes_stage_exception_native_receipt n ON n.case_id=c.case_id"
        + " JOIN badge_order_stage t ON t.stage_id=c.target_stage_id AND t.workorder_id=c.workorder_id"
        + " WHERE c.workorder_id=?";
    private static final String CORRECTIONS =
        "SELECT correction_id AS correctionId,case_id AS deliveryId,target_workorder_id AS targetWorkorderId,"
        + "old_quantity AS oldQuantity,new_quantity AS newQuantity,old_reference AS oldReference,new_reference AS newReference,"
        + "status,reason,requested_by AS requestedBy," + utcTime("requested_at") + " AS requestedAt,"
        + utcTime("closed_at") + " AS closedAt,"
        + "upstream_confirmed_by AS upstreamConfirmedBy,downstream_confirmed_by AS downstreamConfirmedBy"
        + " FROM mes_stage_delivery_correction WHERE workorder_id=?";
    private static final Set<String> SPECIAL_MATERIAL_STAGES = new HashSet<>(Arrays.asList(
        "FORGEFLOW-N005","FORGEFLOW-N008","FORGEFLOW-N009","FORGEFLOW-N011","FORGEFLOW-N013","FORGEFLOW-N014","FORGEFLOW-N015",
        "FORGEFLOW-N016","FORGEFLOW-N017","FORGEFLOW-N020","FORGEFLOW-N021","FORGEFLOW-N023"));

    private final JdbcTemplate jdbc;
    @Autowired
    private ObjectProvider<StampingInspectionService> stamping;
    @Autowired
    private ObjectProvider<PlatingService> plating;
    @Autowired
    private ObjectProvider<BadgeFlowActionService> flowActions;

    public StageExceptionService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // Handoff DATETIMEs use NOW()/CURRENT_TIMESTAMP in the MySQL session zone.
    // Resolve that zone before JDBC can return a wall time without an offset.
    private static String utcTime(String column) {
        return "DATE_FORMAT(TIMESTAMPADD(SECOND,UNIX_TIMESTAMP(" + column
                + "),'1970-01-01 00:00:00'),'%Y-%m-%dT%H:%i:%sZ')";
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String,Object> context(long orderId) {
        return render(load(orderId, SecurityUtils.getLoginUser()));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String,Object> workbenchOrders(String workbench,String search) {
        String text=search==null?"":search.trim();
        if (!text.matches("[1-9][0-9]{0,18}")) throw error("请输入完整流水号",400);
        long serial;
        try {
            serial=Long.parseLong(text);
        } catch (NumberFormatException invalid) {
            throw error("请输入有效流水号",400);
        }
        LoginUser actor=SecurityUtils.getLoginUser();
        List<String> codes;
        boolean ownsWorkbench;
        if ("COLORING".equals(workbench)) {
            codes=Arrays.asList("FORGEFLOW-N011","FORGEFLOW-N013","FORGEFLOW-N014");
            ownsWorkbench=BadgeFlowActionService.canOperateColoring(actor);
        } else if ("PRINTING".equals(workbench)) {
            codes=Arrays.asList("FORGEFLOW-N015","FORGEFLOW-N016","FORGEFLOW-N017");
            ownsWorkbench=has(actor,"mes:printing:work") || has(actor,"mes:printing:manage");
        } else if ("PACKAGING".equals(workbench)) {
            codes=Collections.singletonList("FORGEFLOW-N020");
            ownsWorkbench=has(actor,"mes:packaging-qc:work");
        } else if ("SHIPPING".equals(workbench)) {
            codes=Collections.singletonList("FORGEFLOW-N021");
            ownsWorkbench=has(actor,"mes:shipping:work");
        }
        else throw error("工作台类型无效",400);
        boolean unrestricted=has(actor,"badge:progress:report:any");
        if (!unrestricted && !ownsWorkbench) throw error("当前账号未获该工作台权限",403);
        List<Long> ids=jdbc.queryForList("SELECT w.workorder_id FROM pro_workorder w JOIN badge_order_flow f ON f.workorder_id=w.workorder_id"
                + " WHERE w.serial_no=? AND COALESCE(w.parent_id,0)=0 AND f.flow_status='ACTIVE'",Long.class,serial);
        List<Map<String,Object>> rows=new ArrayList<>();
        for (Long id:ids) {
            Scene scene=load(id,actor,false);
            if (!scene.enabled || !scene.active()) continue;
            boolean visible=scene.stages.stream().anyMatch(stage -> codes.contains(stage.get("workshopCode"))
                    && scene.inRoute(stage) && (unrestricted || scene.assigned(stage)));
            if (!visible) continue;
            rows.add(map("workorderId",id,"serialNo",scene.flow.get("serialNo"),"orderNo",scene.flow.get("orderNo")));
        }
        return map("rows",rows,"total",rows.size());
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String,Object> platingOrders(String stageKey,String search,int page,int requestedSize) {
        return platingOrders(stageKey,search,page,requestedSize,null,null);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String,Object> platingOrders(String stageKey,String search,int page,int requestedSize,String dateFrom,String dateTo) {
        LoginUser actor=SecurityUtils.getLoginUser();
        boolean all=actor.getUser().isAdmin() || has(actor,"badge:progress:report:any");
        if (!all && !has(actor,"mes:plating:work") && !has(actor,"mes:plating:manage")
                && !has(actor,RECEIVE) && !has(actor,COMPLETE))
            throw error("没有查看电镀交接的权限",403);
        if (!"BEFORE".equals(stageKey) && !"AFTER".equals(stageKey)) throw error("电镀环节无效",400);
        String code="BEFORE".equals(stageKey)?"FORGEFLOW-N008":"FORGEFLOW-N009";
        String term=Objects.toString(text(search,80,false,"搜索内容"),"").replace("!","!!").replace("%","!%").replace("_","!_");
        int size=Math.max(1,Math.min(30,requestedSize));
        long offset=(Math.max(1L,page)-1L)*size;
        List<Object> args=new ArrayList<>(Arrays.asList(code,formalEnabled()));
        String sql=" FROM badge_order_stage s JOIN badge_order_flow f ON f.flow_id=s.flow_id"
                +" JOIN pro_workorder w ON w.workorder_id=f.workorder_id"
                +" JOIN md_workshop d ON d.workshop_id=s.workshop_id AND d.enable_flag='Y'"
                +" LEFT JOIN mes_stage_exception_trial e ON e.workorder_id=w.workorder_id"
                +" JOIN badge_order_stage c ON c.stage_id=f.current_stage_id"
            +" WHERE s.workshop_code_snapshot=? AND (? OR e.workorder_id IS NOT NULL) AND "+ExecutionGuard.LEGACY_FLOW
                +" AND f.flow_status='ACTIVE' AND w.status NOT IN ('CANCELED','FINISHED') AND s.stage_status<>'SKIPPED'"
                +" AND (s.stage_id=c.stage_id OR EXISTS(SELECT 1 FROM mes_stage_exception_case x WHERE x.workorder_id=w.workorder_id"
                +" AND ((x.target_stage_id=s.stage_id AND x.target_attempt_no=s.attempt_no)"
                +" OR (x.source_stage_id=s.stage_id AND x.source_attempt_no=s.attempt_no AND x.status='PENDING')))"
                +" OR (s.seq_no>c.seq_no AND NOT EXISTS(SELECT 1 FROM badge_order_stage mid WHERE mid.flow_id=s.flow_id"
                +" AND mid.seq_no>c.seq_no AND mid.seq_no<s.seq_no AND mid.stage_status<>'SKIPPED')))";
        if (!all) {
            sql+=" AND EXISTS(SELECT 1 FROM badge_user_department a WHERE a.workshop_id=s.workshop_id AND a.user_id=?)";
            args.add(actor.getUserId());
        }
        if (!term.isEmpty()) {
            sql+=" AND (CAST(w.serial_no AS CHAR) LIKE ? ESCAPE '!' OR w.workorder_code LIKE ? ESCAPE '!'"
                    +" OR w.design_no LIKE ? ESCAPE '!')";
            for(int i=0;i<3;i++) args.add("%"+term+"%");
        }
        sql+=BusinessDateRange.parse(dateFrom,dateTo).stageArrivals("s",args);
        long total=count("SELECT COUNT(*)"+sql,args.toArray());
        args.add(size);args.add(offset);
        List<Long> ids=jdbc.queryForList("SELECT s.workorder_id"+sql
                +" ORDER BY (s.stage_id=c.stage_id) DESC,w.workorder_id DESC LIMIT ? OFFSET ?",Long.class,args.toArray());
        List<Map<String,Object>> rows=new ArrayList<>();
        for(Long id:ids) {
            Scene scene=load(id,actor);
            Map<String,Object> context=render(scene);
            Set<Long> phaseIds=new HashSet<>();
            for (Map<String,Object> stage:scene.stages) if (code.equals(stage.get("workshopCode")))
                phaseIds.add(number(stage,"stageId"));
            @SuppressWarnings("unchecked")
            List<Map<String,Object>> deliveries=(List<Map<String,Object>>)context.get("signedDeliveries");
            boolean hasSignedDeliveries=deliveries.stream().anyMatch(receipt ->
                    phaseIds.contains(number(receipt,"sourceStageId")) || phaseIds.contains(number(receipt,"targetStageId")));
            rows.add(map("workorderId",id,"serialNo",scene.flow.get("serialNo"),"orderNo",scene.flow.get("orderNo"),
                    "enabled",scene.enabled,"stages",scene.stages,"hasSignedDeliveries",hasSignedDeliveries,
                    "correctionPendingCount",context.get("correctionPendingCount")));
        }
        return map("rows",rows,"total",total);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, timeout = 30)
    public Map<String,Object> action(long orderId, String action, Input in) {
        if (in == null) throw error("请填写工序操作",400);
        LoginUser user = SecurityUtils.getLoginUser();
        String operation = BadgeOrderFlowService.normalizeOperation(in.operationId);
        if (!load(orderId,user).enabled) throw error("此工单尚未开通试用",404);
        long related = relatedOrder(orderId, action, in);
        assertPartialHandoffAllowed(orderId,related);
        lockOrders(orderId,related);
        assertPartialHandoffAllowed(orderId,related);
        Scene scene = load(orderId,user);
        if (!scene.enabled) throw error("此工单尚未开通工序交接",404);
        enroll(orderId);
        String reason = text(in.reason,500,false,"说明");
        List<Object> request = new ArrayList<>(Arrays.asList(action,in.stageId,in.attemptNo,in.requestId,in.receiptId,in.deliveryId,
                in.correctionId,in.accepted,in.quantity,in.reference,in.targetWorkorderId,in.targetSerialNo,in.side,reason));
        if (in.sourceQuantity!=null) request.add(in.sourceQuantity);
        String hash = OrderFields.hash(request);
        List<Map<String,Object>> existing = jdbc.queryForList(
            "SELECT actor_id,request_hash FROM mes_stage_exception_operation WHERE workorder_id=? AND operation_id=?",
            orderId,operation);
        if (!existing.isEmpty()) {
            Map<String,Object> previous = existing.get(0);
            if (number(previous,"actor_id")!=user.getUserId() || !hash.equals(previous.get("request_hash")))
                throw error("操作编号已绑定其他用户或内容",409);
            return render(scene);
        }
        scene.requireActive();
        long record;
        switch (action) {
            case "request-first-stage": record=requestFirst(scene,in,reason); break;
            case "approve-first-stage": record=reviewFirst(scene,in,reason,operation); break;
            case "exception-receive": record=exceptionReceive(scene,in,reason,operation); break;
            case "approve-exception": record=reviewException(scene,in,reason,operation); break;
            case "request-correction": record=requestCorrection(scene,in,related,reason); break;
            case "confirm-correction": record=confirmCorrection(scene,in,reason,operation); break;
            default: throw error("未知工序操作",404);
        }
        jdbc.update("INSERT INTO mes_stage_exception_operation(workorder_id,operation_id,action,record_id,actor_id,"
                + "actor_name,request_hash,reason) VALUES (?,?,?,?,?,?,?,?)",
                orderId,operation,action,record,user.getUserId(),user.getUsername(),hash,reason);
        return render(load(orderId,user));
    }

    private long requestFirst(Scene scene,Input in,String reason) {
        Map<String,Object> first=scene.first();
        verifyStage(first,in);
        if (!scene.can(RECEIVE,first)) throw error("仅首道工序的收料人员可申请",403);
        if (!scene.current(first) || !(status(first,"WAIT_RECEIVE") || status(first,"IN_PROGRESS")))
            throw error("实际首道工序当前不可申请开工",409);
        if (currentCases(scene,first,"FIRST").stream().anyMatch(c -> status(c,"PENDING") || status(c,"APPROVED")))
            throw error("本轮已有待审批或已批准的首道补报申请",409);
        return insertCase(scene, "FIRST", null, first, 0, "", "PENDING", required(reason,"申请原因"));
    }

    private long reviewFirst(Scene scene,Input in,String reason,String operation) {
        Map<String,Object> entry=findCase(scene,in.requestId,"FIRST");
        Map<String,Object> target=scene.stage(number(entry,"targetStageId"));
        checkPending(entry,target);
        if (!scene.can(APPROVE_FIRST,target) || scene.actor()==number(entry,"requestedBy"))
            throw error("需由有审批权限的另一人确认首道开工",403);
        if (!Objects.equals(scene.first(),target) || !scene.current(target)
                || !(status(target,"WAIT_RECEIVE") || status(target,"IN_PROGRESS")))
            throw error("首道工序已变化，请刷新核对",409);
        boolean accepted=approved(in);
        reviewCase(entry,scene.actor(),accepted,reason);
        if (accepted && status(target,"WAIT_RECEIVE")) {
            receiveStage(scene,target,number(entry,"requestedBy"));
            touch(scene,number(target,"stageId"));
            event(scene,target,"TRIAL_FIRST_STAGE_STARTED","WAIT_RECEIVE","IN_PROGRESS",scene.actor(),operation,reason);
        } else if (accepted) {
            event(scene,target,"TRIAL_FIRST_STAGE_APPROVED","IN_PROGRESS","IN_PROGRESS",scene.actor(),operation,reason);
        }
        return number(entry,"caseId");
    }

    private long exceptionReceive(Scene scene,Input in,String reason,String operation) {
        Map<String,Object> target=scene.stage(requiredId(in.stageId));
        verifyStage(target,in);
        Map<String,Object> previous=scene.previous(target);
        if (previous==null) throw error("实际首道工序请申请首道开工",409);
        if (!scene.can(RECEIVE,target)) throw error("仅本工序的收料人员可登记异常实收",403);
        boolean waiting=scene.current(target) && (status(target,"WAIT_RECEIVE") || status(target,"IN_PROGRESS"))
                && (status(previous,"DONE") || status(previous,"IN_PROGRESS"));
        boolean adjacent=scene.current(previous) && status(previous,"IN_PROGRESS") && status(target,"BLOCKED");
        boolean withColoringJob=canReceiveWithColoringJob(scene,target);
        if (!waiting && !adjacent && !withColoringJob) throw error("只能登记实际相邻且当前可接收的工序",409);
        if (withColoringJob && isPrintingSample(target)) {
            int first=integer(scene.current(),"seqNo");
            int next=integer(target,"seqNo");
            for (Map<String,Object> stage:scene.stages) {
                if (integer(stage,"seqNo")>=first && integer(stage,"seqNo")<next)
                    assertSpecializedReleaseAllowed(scene.id,number(stage,"stageId"),integer(stage,"attemptNo"));
            }
        } else if (adjacent || withColoringJob) {
            assertSpecializedReleaseAllowed(scene.id,number(previous,"stageId"),integer(previous,"attemptNo"));
        }
        assertSupportedBoundary(scene, previous, target);
        long quantity=quantity(in.quantity);
        String reference=text(in.reference,120,true,"批次或实物凭证");
        List<Map<String,Object>> existing=currentCases(scene,target,null);
        if (existing.stream().anyMatch(c -> !status(c,"REJECTED") && !status(c,"VOIDED") && reference.equals(c.get("reference"))))
            throw error("当前轮次已登记相同批次或凭证",409);
        long available=remainingReceiptQuantity(scene,target,existing);
        if (quantity>available)
            throw error("本轮还可登记 "+available+" 件，本批多填了 "+(quantity-available)+" 件。请核对已登记批次和实收件数",409);
        long id=insertCase(scene,"EXCEPTION",previous,target,quantity,reference,"PENDING",required(reason,"异常原因"));
        if (!status(target,"IN_PROGRESS")) {
            receiveStage(scene,target,scene.actor());
        }
        if (withColoringJob) touch(scene,number(scene.current(),"stageId"));
        else if (!scene.current(target)) touch(scene,number(target,"stageId"));
        event(scene,target,"TRIAL_EXCEPTION_RECEIVED",string(target,"stageStatus"),"IN_PROGRESS",
                scene.actor(),operation,"异常实收 "+quantity+" 件 · "+reference+" · "+reason);
        return id;
    }

    private long reviewException(Scene scene,Input in,String reason,String operation) {
        Map<String,Object> entry=findCase(scene,in.receiptId,"EXCEPTION");
        Map<String,Object> target=scene.stage(number(entry,"targetStageId"));
        Map<String,Object> previous=scene.stage(number(entry,"sourceStageId"));
        checkPending(entry,target);
        if (!scene.can(COMPLETE,previous) || scene.actor()==number(entry,"requestedBy"))
            throw error("需由上一道工序的另一名授权人员确认",403);
        requireLiveBoundary(scene,entry,previous,target);
        boolean accepted=approved(in);
        if (accepted && printingReturnBoundary(previous,target) && printingMovement(previous)==0) {
            // Compute under the flow lock, before this batch changes from pending to approved.
            long minimum=printingReturnTotal(target,currentCases(scene,target,"EXCEPTION"));
            if (in.sourceQuantity==null || in.sourceQuantity<minimum)
                throw error("已回厂和待确认共 "+minimum+" 件，请按凭证核对本轮送出总件数。记录有误请先驳回错报批次并通知收货人核实",400);
        }
        reviewCase(entry,scene.actor(),accepted,reason);
        boolean coloringSubstage=isColoringSubstage(target);
        if (accepted && coloringSubstage) {
            Long job=activeColoringJob(scene,target);
            if (job==null || count("SELECT COUNT(*) FROM mes_coloring_progress WHERE job_id=? AND workshop_code=?"
                    + " AND completed=1 AND completed_at IS NOT NULL",job,previous.get("workshopCode"))!=1)
                throw error("请在上色工作台补齐上一道真实作业记录后再审批",409);
        } else if (accepted && printingReturnBoundary(previous,target)) {
            flowActions.getObject().approvePrintingReturn(scene.id,number(previous,"stageId"),integer(previous,"attemptNo"),
                    number(target,"stageId"),integer(target,"attemptNo"),number(entry,"caseId"),number(entry,"quantity"),in.sourceQuantity);
        } else if (accepted && !status(previous,"DONE")) {
            if (!status(previous,"IN_PROGRESS")) throw error("上道工序状态已变化，请核对实物",409);
            if (specializedMaterialStage(scene.id,previous))
                throw error("请先在上游工作台完成本批的生产和品检记录，再确认补报",409);
            if ("FORGEFLOW-N002".equals(previous.get("workshopCode")) && "FORGEFLOW-N005".equals(target.get("workshopCode"))
                    && count("SELECT COUNT(*) FROM mes_stamping_order WHERE workorder_id=?",scene.id)>0
                    && count("SELECT (EXISTS(SELECT 1 FROM badge_order_stage_photo WHERE workorder_id=? AND stage_id=? AND attempt_no=?)"
                        +" OR EXISTS(SELECT 1 FROM badge_stage_evidence WHERE workorder_id=? AND stage_id=? AND attempt_no=?))",
                        scene.id,previous.get("stageId"),previous.get("attemptNo"),
                        scene.id,previous.get("stageId"),previous.get("attemptNo"))==0)
                throw error("请先补齐上一道的模具实物照片",409);
            QualityGate.check(jdbc,number(previous,"stageId"));
            jdbc.update("UPDATE badge_order_stage SET stage_status='DONE',completed_at=NOW(),completed_by=?,updated_at=NOW()"
                    + " WHERE stage_id=?",scene.actor(),previous.get("stageId"));
            event(scene,previous,"STAGE_COMPLETED","IN_PROGRESS","DONE",scene.actor(),operation,
                    "上游已确认异常实收 · "+entry.get("reference"));
        }
        touch(scene,number(coloringSubstage?scene.current():target,"stageId"));
        return number(entry,"caseId");
    }

    private long requestCorrection(Scene scene,Input in,long owner,String reason) {
        Map<String,Object> delivery=signed(scene,in.deliveryId);
        Map<String,Object> source=scene.stage(number(delivery,"sourceStageId"));
        Map<String,Object> target=scene.stage(number(delivery,"targetStageId"));
        if (!scene.can(COMPLETE,source) && !scene.can(RECEIVE,target)) throw error("只有交接双方可发起更正",403);
        requireLiveBoundary(scene,delivery,source,target);
        if (legacyPrintingStart(delivery)) throw error("这是历史开工记录，请核对实际回厂批次",409);
        if (pendingCorrection(number(delivery,"caseId"))) throw error("此签收记录已有待确认更正",409);
        long quantity=in.quantity==null?number(delivery,"quantity"):quantity(in.quantity);
        String reference=in.reference==null?string(delivery,"reference"):text(in.reference,120,true,"更正凭证");
        if (delivery.get("nativeType")!=null && owner!=scene.id)
            throw error("此签收已关联专用工作台记录，请先由主管核对原工单与目标工单的业务记录",409);
        if (owner==scene.id) {
            if (quantity==number(delivery,"quantity") && reference.equals(delivery.get("reference")))
                throw error("请修改交接数量或批次凭证",400);
            checkCapacity(scene,target,delivery,quantity,reference);
            validateNativeCorrectionRequest(scene,source,delivery,quantity);
        } else {
            checkTransfer(scene,delivery,target,owner,quantity);
        }
        jdbc.update("INSERT INTO mes_stage_delivery_correction(case_id,workorder_id,target_workorder_id,old_quantity,new_quantity,"
                +"old_reference,new_reference,status,reason,requested_by) VALUES (?,?,?,?,?,?,?,'PENDING',?,?)",
                delivery.get("caseId"),scene.id,owner,delivery.get("quantity"),quantity,delivery.get("reference"),
                reference,required(reason,"更正原因"),scene.actor());
        return lastId();
    }

    private long confirmCorrection(Scene scene,Input in,String reason,String operation) {
        long id=requiredId(in.correctionId);
        Map<String,Object> correction=one(jdbc.queryForList(CORRECTIONS+" AND correction_id=?",scene.id,id),"更正记录不存在");
        if (!status(correction,"PENDING")) throw error("此更正已处理",409);
        Map<String,Object> delivery=signed(scene,number(correction,"deliveryId"));
        Map<String,Object> source=scene.stage(number(delivery,"sourceStageId"));
        Map<String,Object> target=scene.stage(number(delivery,"targetStageId"));
        requireLiveBoundary(scene,delivery,source,target);
        if (!Objects.equals(delivery.get("quantity"),correction.get("oldQuantity"))
                || !Objects.equals(delivery.get("reference"),correction.get("oldReference")))
            throw error("原签收内容已变化，请重新发起更正",409);
        String side=correctionSide(scene,correction,source,target,in.side);
        boolean accepted=approved(in);
        if (!accepted) {
            jdbc.update("UPDATE mes_stage_delivery_correction SET status='REJECTED',closed_at=NOW() WHERE correction_id=?",id);
            return id;
        }
        String column="UPSTREAM".equals(side)?"upstream_confirmed_by":"downstream_confirmed_by";
        jdbc.update("UPDATE mes_stage_delivery_correction SET "+column+"=? WHERE correction_id=?",scene.actor(),id);
        if (correction.get("UPSTREAM".equals(side)?"downstreamConfirmedBy":"upstreamConfirmedBy")==null) return id;
        long quantity=number(correction,"newQuantity"),owner=number(correction,"targetWorkorderId");
        String reference=string(correction,"newReference");
        jdbc.update("UPDATE mes_stage_delivery_correction SET status='APPLIED',closed_at=NOW() WHERE correction_id=?",id);
        if (owner==scene.id) {
            checkCapacity(scene,target,delivery,quantity,reference);
            applyNativeCorrection(delivery,quantity,reference);
            jdbc.update("UPDATE mes_stage_exception_case SET quantity=?,reference=? WHERE case_id=?",quantity,reference,delivery.get("caseId"));
        } else {
            transfer(scene,delivery,target,owner,quantity,reference,operation);
        }
        return id;
    }

    private String correctionSide(Scene scene,Map<String,Object> correction,Map<String,Object> source,
                                  Map<String,Object> target,String side) {
        boolean upstream=mayConfirm(scene,correction,source,"UPSTREAM");
        boolean downstream=mayConfirm(scene,correction,target,"DOWNSTREAM");
        if (!upstream && !downstream) throw error("更正须由上一道与下一道的不同人员确认",403);
        if (side==null || side.trim().isEmpty()) {
            if (upstream && downstream) throw error("请选择本次确认的工序一方",400);
            return upstream?"UPSTREAM":"DOWNSTREAM";
        }
        if (upstream && "UPSTREAM".equals(side) || downstream && "DOWNSTREAM".equals(side)) return side;
        throw error("当前账号不能代表此方确认",403);
    }

    private boolean mayConfirm(Scene scene,Map<String,Object> correction,Map<String,Object> stage,String side) {
        boolean upstream="UPSTREAM".equals(side);
        String own=upstream?"upstreamConfirmedBy":"downstreamConfirmedBy";
        String other=upstream?"downstreamConfirmedBy":"upstreamConfirmedBy";
        return scene.can(upstream?COMPLETE:RECEIVE,stage) && correction.get(own)==null
                && !Objects.equals(nullableNumber(correction.get(other)),scene.actor());
    }

    private void checkCapacity(Scene scene,Map<String,Object> target,Map<String,Object> delivery,long quantity,String reference) {
        List<Map<String,Object>> other=new ArrayList<>();
        for(Map<String,Object> record:currentCases(scene,target,null)) {
            if (number(record,"caseId")!=number(delivery,"caseId") && Objects.equals(record.get("unit"),delivery.get("unit"))
                    && !status(record,"VOIDED") && !status(record,"REJECTED")) {
                if (reference.equals(record.get("reference"))) throw error("更正后的批次凭证已用于本轮其他签收",409);
                other.add(record);
            }
        }
        if (!"SET".equals(delivery.get("unit")) && quantity>pieceCapacity(scene,target)-activeQuantity(other))
            throw error("更正后的实收累计超过工序可用数量",409);
        if ("FORGEFLOW-N020".equals(target.get("workshopCode")) && quantity + activeQuantity(other) < count(
                "SELECT COALESCE(SUM(actual_quantity),0) FROM mes_packaging_qc_batch WHERE stage_id=? AND attempt_no=?"
                + " AND photo_pass=1 AND quantity_pass=1",target.get("stageId"),target.get("attemptNo")))
            throw error("更正后的实收数量不能少于已通过的包装质检数量",409);
        if ("FORGEFLOW-N017".equals(target.get("workshopCode")) && quantity!=number(delivery,"quantity")
                && ("EXCEPTION".equals(delivery.get("kind")) || "印刷实际回厂".equals(delivery.get("reason"))))
            throw error("此实收已关联印刷回厂数量，请印刷负责人核对原回厂记录",409);
        if ("FORGEFLOW-N014".equals(target.get("workshopCode"))) {
            Long job=activeColoringJob(scene,target);
            if (job!=null && quantity+activeQuantity(other)<count("SELECT COALESCE(SUM(passed_qty+rejected_qty-rework_qty),0)"
                    + " FROM mes_coloring_inspection WHERE job_id=?",job))
                throw error("更正后的实收数量不能少于已完成的上色质检件数",409);
        }
    }

    private Scene checkTransfer(Scene original,Map<String,Object> delivery,Map<String,Object> sourceTarget,long destination,
                                long quantity) {
        Scene replacement=load(destination,original.user);
        replacement.requireActive();
        Map<String,Object> to=replacement.current();
        Map<String,Object> from=to==null?null:replacement.previous(to);
        Map<String,Object> source=original.stage(number(delivery,"sourceStageId"));
        if (!replacement.enabled || to==null || from==null || !status(to,"WAIT_RECEIVE") || !status(from,"DONE")
                || specializedMaterialStage(original.id,sourceTarget) || specializedMaterialStage(replacement.id,to)
                || !Objects.equals(sourceTarget.get("workshopId"),to.get("workshopId"))
                || !Objects.equals(source.get("workshopId"),from.get("workshopId"))
                || quantity>replacement.quantity || !currentCases(replacement,to,null).isEmpty()
                || currentCases(original,sourceTarget,null).stream().filter(c -> status(c,"APPROVED")||status(c,"PENDING")).count()!=1
                || count("SELECT COUNT(*) FROM badge_order_flow_event WHERE workorder_id=? AND stage_id=? AND attempt_no=?"
                        +" AND event_type NOT IN ('RECEIVED_STARTED','HANDOFF_READY','TRIAL_EXCEPTION_RECEIVED')",
                        original.id,sourceTarget.get("stageId"),sourceTarget.get("attemptNo"))>0) {
            throw error("错单更正仅支持相同交接双方、目标待接收且原工序未产生后续业务的试用订单",409);
        }
        return replacement;
    }

    private boolean specializedMaterialStage(long orderId,Map<String,Object> stage) {
        Object code=stage.get("workshopCode");
        return "FORGEFLOW-N005".equals(code)
                ? count("SELECT COUNT(*) FROM mes_stamping_order WHERE workorder_id=?",orderId)>0
                : SPECIAL_MATERIAL_STAGES.contains(code);
    }

    private void transfer(Scene scene,Map<String,Object> delivery,Map<String,Object> target,long destination,
                          long quantity,String reference,String operation) {
        Scene replacement=checkTransfer(scene,delivery,target,destination,quantity);
        enroll(destination);
        Map<String,Object> next=replacement.current(),prior=replacement.previous(next);
        jdbc.update("UPDATE mes_stage_exception_case SET status='VOIDED' WHERE case_id=?",delivery.get("caseId"));
        jdbc.update("UPDATE badge_order_stage SET stage_status='WAIT_RECEIVE',received_at=NULL,received_by=NULL,updated_at=NOW()"
                +" WHERE stage_id=?",target.get("stageId"));
        long replacementCase=insertCase(replacement,"DELIVERY",prior,next,quantity,reference,"APPROVED","由已确认的错单更正转入");
        jdbc.update("UPDATE mes_stage_exception_case SET reviewed_by=?,reviewed_at=NOW() WHERE case_id=?",scene.actor(),replacementCase);
        receiveStage(replacement,next,scene.actor());
        touch(scene,number(target,"stageId"));
        touch(replacement,number(next,"stageId"));
        event(scene,target,"TRIAL_DELIVERY_TRANSFER_OUT","IN_PROGRESS","WAIT_RECEIVE",scene.actor(),operation,
                "已双边确认实收应归属工单 "+destination+" · "+reference);
        event(replacement,next,"TRIAL_DELIVERY_TRANSFER_IN","WAIT_RECEIVE","IN_PROGRESS",scene.actor(),operation,
                "由工单 "+scene.id+" 的双边错单更正转入 · "+reference);
    }

    public void assertFirstReceiptAllowed(long id,long stageId) {
        if (!enabled(id)) return;
        if(count("SELECT COUNT(*) FROM mes_stage_exception_case c JOIN badge_order_stage s ON s.stage_id=c.target_stage_id"
                +" AND s.attempt_no=c.target_attempt_no WHERE c.workorder_id=? AND c.target_stage_id=?"
                +" AND c.kind='FIRST' AND c.status='PENDING'",id,stageId)>0)
            throw error("首道补报申请待另一名授权人员审批",409);
    }

    public void assertCompletionAllowed(long id,long stageId,int attempt) {
        assertSpecializedReleaseAllowed(id,stageId,attempt);
        if (!enabled(id)) return;
        Long signed=receiptQuantity(id,stageId,attempt,false);
        if (signed==null) return;
        long planned=count("SELECT CAST(quantity AS SIGNED) FROM pro_workorder WHERE workorder_id=?",id);
        if (signed!=planned) {
            String totals="已确认实收 "+signed+" 件，订单 "+planned+" 件，";
            if (signed<planned)
                throw error(totals+"还差 "+(planned-signed)+" 件。请核对交接记录，收齐后在「异常收货」补登，并请上一道审批",409);
            throw error(totals+"多 "+(signed-planned)+" 件。请与上一道核对，在「已签收交接记录」申请更正",409);
        }
    }

    public void assertSpecializedReleaseAllowed(long id,long stageId,int attempt) {
        if (!enabled(id)) return;
        if (count("SELECT COUNT(*) FROM mes_stage_exception_case WHERE workorder_id=? AND target_stage_id=?"
                +" AND target_attempt_no=? AND kind='FIRST' AND status='PENDING'",id,stageId,attempt)>0)
            throw error("首道补报申请待审批，当前工序不得交出",409);
        if (count("SELECT COUNT(*) FROM mes_stage_delivery_correction x JOIN mes_stage_exception_case c"
                +" ON c.case_id=x.case_id WHERE c.workorder_id=? AND ((c.target_stage_id=? AND c.target_attempt_no=?)"
                +" OR (c.source_stage_id=? AND c.source_attempt_no=?)) AND x.status='PENDING'",
                id,stageId,attempt,stageId,attempt)>0)
            throw error("待双方确认更正，请先核对签收记录后再交出",409);
        long pending=count("SELECT COALESCE(SUM(quantity),0) FROM mes_stage_exception_case WHERE workorder_id=?"
                +" AND target_stage_id=? AND target_attempt_no=? AND kind='EXCEPTION' AND status='PENDING'",id,stageId,attempt);
        if (pending>0)
            throw error("异常实收还有 "+pending+" 件待确认。请上一道人员在「补报审批」核对通过后再交出",409);
        long rejected=count("SELECT COALESCE(SUM(c.quantity),0) FROM mes_stage_exception_case c WHERE c.workorder_id=? AND c.target_stage_id=?"
                +" AND c.target_attempt_no=? AND c.kind='EXCEPTION' AND c.status='REJECTED'"
                +" AND NOT EXISTS(SELECT 1 FROM mes_stage_exception_case replacement WHERE replacement.workorder_id=c.workorder_id"
                +" AND replacement.target_stage_id=c.target_stage_id AND replacement.target_attempt_no=c.target_attempt_no"
                +" AND replacement.kind='EXCEPTION' AND replacement.original_reference=c.original_reference"
                +" AND replacement.case_id>c.case_id AND replacement.status IN ('APPROVED','REJECTED'))",id,stageId,attempt);
        if (rejected>0)
            throw error("异常实收有 "+rejected+" 件被驳回。请在「异常收货」查看原因，核对后用原批次或凭证重新登记",409);
    }

    public long provisionalQuantity(long id,long stageId,int attempt,String reference) {
        if (reference==null || reference.isEmpty() || !enabled(id)) return 0L;
        return count("SELECT COALESCE(SUM(c.quantity),0) FROM mes_stage_exception_case c"
                +" LEFT JOIN mes_stage_exception_native_receipt n ON n.case_id=c.case_id"
                +" WHERE c.workorder_id=? AND c.target_stage_id=? AND c.target_attempt_no=? AND c.reference=?"
                +" AND c.kind='EXCEPTION' AND c.status IN ('PENDING','APPROVED') AND n.case_id IS NULL",
                id,stageId,attempt,reference);
    }

    public boolean pendingDownstreamReceipt(long id,long sourceStageId,int attempt) {
        if (!enabled(id)) return false;
        return count("SELECT COUNT(*) FROM mes_stage_exception_case c JOIN badge_order_stage s"
                +" ON s.stage_id=c.target_stage_id AND s.attempt_no=c.target_attempt_no"
                +" WHERE c.workorder_id=? AND c.source_stage_id=? AND c.source_attempt_no=?"
                +" AND c.kind='EXCEPTION' AND c.status IN ('PENDING','APPROVED') AND s.stage_status='IN_PROGRESS'",
                id,sourceStageId,attempt)>0;
    }

    public void recordSpecializedReceipt(long id,long sourceId,long targetId,long quantity,String reference,
                                         String nativeType,long nativeId,long actorId) {
        if (!enabled(id) || quantity<0 || quantity==0 && !PLATING_LINE.equals(nativeType)) return;
        if (!MOULD_RECEIPT.equals(nativeType) && !PLATING_LINE.equals(nativeType) && !PLATING_INPUT.equals(nativeType))
            throw error("无法识别该签收记录类型",400);
        lockOrders(id,id);
        if (count("SELECT COUNT(*) FROM mes_stage_exception_native_receipt WHERE native_type=? AND native_id=?",
                nativeType,nativeId)>0) return;
        Scene scene=load(id,SecurityUtils.getLoginUser(),false);
        Map<String,Object> target=scene.stage(targetId),source=scene.stage(sourceId);
        if (!matchesBoundary(scene,source,target,nativeType)) return;
        enroll(id);
        String code=text(reference,120,true,"批次或实物凭证");
        long entry;
        List<Map<String,Object>> existing=currentCases(scene,target,null);
        Set<String> aliases=new HashSet<>();
        aliases.add(code);
        if (PLATING_LINE.equals(nativeType)) {
            aliases.add("H-"+nativeId);
            for (Map<String,Object> lot:jdbc.queryForList("SELECT r.return_line_id AS lotId,d.source_batch AS sourceBatch"
                    + " FROM mes_plating_handoff_line h LEFT JOIN mes_plating_inspection i ON i.inspection_id=h.inspection_id"
                    + " JOIN mes_plating_return_line r ON r.return_line_id=COALESCE(h.coat_return_line_id,i.return_line_id)"
                    + " JOIN mes_plating_dispatch_line d ON d.dispatch_line_id=r.dispatch_line_id WHERE h.handoff_line_id=?",nativeId)) {
                aliases.add("R-"+lot.get("lotId"));
                if (lot.get("sourceBatch")!=null) aliases.add(lot.get("sourceBatch").toString());
            }
        }
        List<Map<String,Object>> matches=MOULD_RECEIPT.equals(nativeType)?Collections.emptyList():existing.stream()
                .filter(c -> "EXCEPTION".equals(c.get("kind")) && (status(c,"PENDING")||status(c,"APPROVED"))
                        && aliases.contains(c.get("reference"))).collect(java.util.stream.Collectors.toList());
        if (matches.size()>1) throw error("原签收对应多个异常批次，请按实际包件凭证核对",409);
        Map<String,Object> match=matches.isEmpty()?null:matches.get(0);
        if (match!=null) {
            if (number(match,"quantity")!=quantity || match.get("nativeId")!=null)
                throw error("专用工作台签收与异常实收的凭证或件数不符，请先核对",409);
            entry=number(match,"caseId");
        } else {
            if (!MOULD_RECEIPT.equals(nativeType) && existing.stream().anyMatch(c -> "EXCEPTION".equals(c.get("kind"))
                    && (status(c,"PENDING")||status(c,"APPROVED")) && c.get("nativeId")==null)
                    && quantity>pieceCapacity(scene,target)-activeQuantity(existing))
                throw error("请填写异常收货登记时的批次或凭证，以免重复计算同一批实收",409);
            jdbc.update("INSERT INTO mes_stage_exception_case(workorder_id,kind,source_stage_id,source_attempt_no,target_stage_id,"
                    +"target_attempt_no,original_quantity,quantity,original_reference,reference,status,reason,requested_by,reviewed_at)"
                    +" VALUES (?,'DELIVERY',?,?,?,?,?,?,?,?,'APPROVED','专用工作台签收',?,NOW())",
                    id,sourceId,source.get("attemptNo"),targetId,target.get("attemptNo"),quantity,quantity,code,code,actorId);
            entry=lastId();
        }
        jdbc.update("INSERT INTO mes_stage_exception_native_receipt(native_type,native_id,case_id) VALUES (?,?,?)",
                nativeType,nativeId,entry);
    }

    private void validateNativeCorrectionRequest(Scene scene,Map<String,Object> source,Map<String,Object> delivery,long quantity) {
        Object type=delivery.get("nativeType");
        if (type==null || quantity==number(delivery,"quantity")) return;
        long nativeId=number(delivery,"nativeId");
        if (MOULD_RECEIPT.equals(type) && count(
                "SELECT COUNT(*) FROM mes_stamping_mould_receipt r JOIN mes_stamping_batch b"
                +" ON b.stage_id=r.stage_id AND b.attempt_no=r.attempt_no WHERE r.receipt_id=?"
                +" AND b.photo_pass=1 AND b.quantity_pass=1 AND b.next_stage_id IS NOT NULL",nativeId)>0)
            throw error("本批模具已用于放行，请从原冲压记录核对差额",409);
        if (PLATING_INPUT.equals(type)) throw error("此批已登记电镀外发，请通过外发单核对数量",409);
        if (PLATING_LINE.equals(type)) {
            if (!scene.current(source) || count("SELECT COUNT(*) FROM mes_coat_allocation WHERE handoff_line_id=?",nativeId)>0)
                throw error("本批电镀签收已用于后续流转或涂层台账，请从原工作台核对差额",409);
            Long sent=jdbc.queryForObject("SELECT quantity FROM mes_plating_handoff_line WHERE handoff_line_id=?",Long.class,nativeId);
            if (quantity>sent) throw error("更正后的实收数量不能超过原交出数量",409);
        }
    }

    private void applyNativeCorrection(Map<String,Object> delivery,long quantity,String reference) {
        Object nativeType=delivery.get("nativeType");
        if (nativeType==null) return;
        long id=number(delivery,"nativeId"),old=number(delivery,"quantity");
        if (MOULD_RECEIPT.equals(nativeType)) {
            if (old!=quantity) stamping.getObject().correctSpecializedMouldReceipt(id,old,quantity);
        } else if (PLATING_LINE.equals(nativeType)) {
            if (old!=quantity) plating.getObject().correctSpecializedHandoffReceipt(id,old,quantity);
        } else if (PLATING_INPUT.equals(nativeType)) {
            if (old!=quantity) throw error("此批已登记电镀外发，请通过外发单核对数量",409);
            if (!Objects.equals(reference,delivery.get("reference"))) plating.getObject()
                    .correctSpecializedInputReference(id,string(delivery,"reference"),reference);
        }
    }

    private static boolean routeInspection(Scene scene,Map<String,Object> stage) {
        return "multi-v1".equals(scene.flow.get("templateVersion"))
                && Arrays.asList("FORGEFLOW-N025","FORGEFLOW-N026","FORGEFLOW-EXTRA").contains(stage.get("workshopCode"));
    }

    private boolean supportsException(Scene scene,Map<String,Object> target) {
        if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM mes_order_execution WHERE workorder_id=?)",
                Boolean.class,scene.id))) return false;
        if (routeInspection(scene,target)) return false;
        if (!scene.formal || !specializedMaterialStage(scene.id,target)) return true;
        return Arrays.asList("FORGEFLOW-N005","FORGEFLOW-N008","FORGEFLOW-N009","FORGEFLOW-N011","FORGEFLOW-N013","FORGEFLOW-N014","FORGEFLOW-N015","FORGEFLOW-N016",
                "FORGEFLOW-N017","FORGEFLOW-N020","FORGEFLOW-N021").contains(target.get("workshopCode"));
    }

    private boolean supportsBoundary(Scene scene,Map<String,Object> source,Map<String,Object> target) {
        if (!supportsException(scene,target) || (routeInspection(scene,source) && !status(source,"DONE"))) return false;
        String sourceCode=string(source,"workshopCode"),targetCode=string(target,"workshopCode");
        if (isColoringSubstage(target)) return canReceiveWithColoringJob(scene,target);
        if (isPrintingSample(target) && "FORGEFLOW-N014".equals(sourceCode) && canReceiveWithColoringJob(scene,target)) return true;
        if ("FORGEFLOW-N021".equals(targetCode)) return packagingPrecedes(source,target);
        if ("FORGEFLOW-N020".equals(targetCode))
            return status(source,"DONE") || !specializedMaterialStage(scene.id,source);
        if ("FORGEFLOW-N011".equals(targetCode) && Arrays.asList("FORGEFLOW-N008","FORGEFLOW-N009").contains(sourceCode)) {
            return count("SELECT COUNT(*) FROM mes_plating_route_confirmation WHERE stage_id=? AND next_stage_id=?",
                    source.get("stageId"),target.get("stageId"))>0;
        }
        return !scene.formal || status(source,"DONE") || !specializedMaterialStage(scene.id,source)
                || ("FORGEFLOW-N005".equals(sourceCode) && "FORGEFLOW-N008".equals(targetCode))
                || ("FORGEFLOW-N015".equals(sourceCode) && "FORGEFLOW-N016".equals(targetCode))
                || printingReturnBoundary(source,target);
    }

    private static boolean packagingPrecedes(Map<String,Object> source,Map<String,Object> target) {
        return "FORGEFLOW-N020".equals(source.get("workshopCode")) && integer(source,"seqNo")>0
                && integer(target,"seqNo")==integer(source,"seqNo")+1;
    }

    private static boolean isColoringSubstage(Map<String,Object> stage) {
        return Arrays.asList("FORGEFLOW-N013","FORGEFLOW-N014").contains(stage.get("workshopCode"));
    }

    private static boolean isPrintingSample(Map<String,Object> stage) {
        return "FORGEFLOW-N015".equals(stage.get("workshopCode"));
    }

    private boolean canReceiveWithColoringJob(Scene scene,Map<String,Object> stage) {
        return (status(stage,"BLOCKED") || status(stage,"IN_PROGRESS")) && activeColoringJob(scene,stage)!=null;
    }

    private Long activeColoringJob(Scene scene,Map<String,Object> stage) {
        Map<String,Object> current=scene.current();
        if ((!isColoringSubstage(stage) && !isPrintingSample(stage)) || current==null || !"FORGEFLOW-N011".equals(current.get("workshopCode"))
                || !status(current,"IN_PROGRESS")) return null;
        int seq=integer(current,"seqNo");
        int distance=isPrintingSample(stage)?3:"FORGEFLOW-N013".equals(stage.get("workshopCode"))?1:2;
        boolean linked=integer(stage,"seqNo")==seq+distance
                && scene.stages.stream().anyMatch(s -> integer(s,"seqNo")==seq+1 && "FORGEFLOW-N013".equals(s.get("workshopCode")) && scene.inRoute(s))
                && scene.stages.stream().anyMatch(s -> integer(s,"seqNo")==seq+2 && "FORGEFLOW-N014".equals(s.get("workshopCode")) && scene.inRoute(s));
        if (!linked) return null;
        List<Long> jobs=jdbc.queryForList("SELECT j.job_id FROM mes_coloring_job j JOIN badge_order_stage s ON s.stage_id=j.stage_id"
                + " WHERE j.workorder_id=? AND j.stage_id=? AND j.status NOT IN ('WAIT_RECEIVE','DONE') AND j.received_qty>0"
                + " AND (j.source_type<>'STAGE_HANDOFF' OR j.source_record_id=CONCAT(s.stage_id,':',s.attempt_no))",
                Long.class,scene.id,current.get("stageId"));
        return jobs.size()==1?jobs.get(0):null;
    }

    private static boolean printingReturnBoundary(Map<String,Object> source,Map<String,Object> target) {
        return "FORGEFLOW-N016".equals(source.get("workshopCode")) && "FORGEFLOW-N017".equals(target.get("workshopCode"));
    }

    private void assertSupportedBoundary(Scene scene,Map<String,Object> source,Map<String,Object> target) {
        if (!supportsException(scene,target))
            throw error("请在本工序的收货工作台登记该批实收",409);
        if ("FORGEFLOW-N020".equals(target.get("workshopCode")) && "FORGEFLOW-N017".equals(source.get("workshopCode"))
                && !status(source,"DONE"))
            throw error("印刷回还未完成，请印刷人员在「印刷订单」核对回厂件数并完成交接，再办理包装收货",409);
        if (!supportsBoundary(scene,source,target))
            throw error("上一道仍有专用工作台记录待处理，请先在原工作台核对本批交接",409);
    }

    /** Actual pieces for local work. Pending receipts cannot be used to complete the stage. */
    public Long exceptionReceiptQuantity(long orderId,long stageId,int attempt) {
        if (!enabled(orderId)) return null;
        return receiptQuantity(orderId,stageId,attempt,true);
    }

    private Long receiptQuantity(long orderId,long stageId,int attempt,boolean includePending) {
        List<Map<String,Object>> cases=jdbc.queryForList(CASES+" AND c.target_stage_id=? AND c.target_attempt_no=?"
                +" AND c.kind IN ('DELIVERY','EXCEPTION')",orderId,stageId,attempt);
        return pieceTotal(cases,includePending);
    }

    private long printingMovement(Map<String,Object> stage) {
        return count("SELECT COALESCE(SUM(quantity),0) FROM mes_print_production_movement WHERE stage_id=? AND attempt_no=?",
                stage.get("stageId"),stage.get("attemptNo"));
    }

    private long printingReturnTotal(Map<String,Object> stage,List<Map<String,Object>> cases) {
        return printingMovement(stage)+cases.stream().filter(row -> status(row,"PENDING") && "EXCEPTION".equals(row.get("kind"))
                && number(row,"targetStageId")==number(stage,"stageId") && integer(row,"targetAttemptNo")==integer(stage,"attemptNo"))
                .mapToLong(row -> number(row,"quantity")).sum();
    }

    private long remainingReceiptQuantity(Scene scene,Map<String,Object> stage,List<Map<String,Object>> existing) {
        long used="FORGEFLOW-N017".equals(stage.get("workshopCode"))?printingReturnTotal(stage,existing):activeQuantity(existing);
        return Math.max(0,pieceCapacity(scene,stage)-used);
    }

    private long pieceCapacity(Scene scene,Map<String,Object> stage) {
        String code=string(stage,"workshopCode");
        if ("FORGEFLOW-N017".equals(code)) {
            Map<String,Object> source=scene.previous(stage);
            if (source!=null && printingReturnBoundary(source,stage)) {
                long sent=printingMovement(source);
                if (sent>0) return sent;
            }
        }
        if (isColoringSubstage(stage) || isPrintingSample(stage)) {
            Long job=activeColoringJob(scene,stage);
            if (job!=null) return Math.min(scene.quantity,count("SELECT received_qty FROM mes_coloring_job WHERE job_id=?",job));
        }
        if ("FORGEFLOW-N005".equals(code) || "FORGEFLOW-N008".equals(code)) {
            Long pieceQuantity=jdbc.queryForObject("SELECT MAX(iron_quantity) FROM mes_stamping_order WHERE workorder_id=?",
                    Long.class,scene.id);
            if (pieceQuantity!=null && pieceQuantity>0) return pieceQuantity;
        }
        return scene.quantity;
    }

    public boolean allowsLocalWork(long id,long stageId,int attempt,long previousId,int previousAttempt) {
        return count("SELECT COUNT(*) FROM mes_stage_exception_case WHERE workorder_id=? AND kind='EXCEPTION'"
                +" AND target_stage_id=? AND target_attempt_no=? AND source_stage_id=? AND source_attempt_no=?"
                +" AND status IN ('PENDING','APPROVED','REJECTED')",id,stageId,attempt,previousId,previousAttempt)>0;
    }

    public void recordNormalReceipt(long id,long stageId,String operation,LoginUser actor) {
        recordNormalReceipt(id,stageId,operation,actor,null);
    }

    public void recordNormalReceipt(long id,long stageId,String operation,LoginUser actor,Long returned) {
        if (!enabled(id)) return;
        Scene scene=load(id,actor,false);
        enroll(id);
        Map<String,Object> target=scene.stage(stageId),source=scene.previous(target);
        if (scene.quantity<1 || source==null || !status(source,"DONE")) return;
        // Starting the return stage is not evidence that the whole dispatch has arrived.
        boolean printingReturn=printingReturnBoundary(source,target);
        if (printingReturn!=(returned!=null)) return;
        if (!printingReturn && !currentCases(scene,target,null).isEmpty()) return;
        long entry=insertCase(scene,"DELIVERY",source,target,printingReturn?returned:scene.quantity,
                (printingReturn?"印刷回厂-":"正常签收-")+operation,"APPROVED",printingReturn?"印刷实际回厂":"正常工序签收");
        jdbc.update("UPDATE mes_stage_exception_case SET reviewed_by=(SELECT completed_by FROM badge_order_stage WHERE stage_id=?),"
                +"reviewed_at=NOW() WHERE case_id=?",source.get("stageId"),entry);
    }

    private Map<String,Object> render(Scene scene) {
        boolean allowExceptionActions = scene.enabled && !partialHandoffLocked(scene.id,scene.id);
        List<Map<String,Object>> cases=scene.enabled?jdbc.queryForList(CASES+" ORDER BY c.case_id",scene.id):Collections.emptyList();
        List<Map<String,Object>> corrections=scene.enabled?jdbc.queryForList(CORRECTIONS+" ORDER BY correction_id",scene.id):Collections.emptyList();
        List<Map<String,Object>> exceptionReceipts=new ArrayList<>(),signedDeliveries=new ArrayList<>();
        List<Map<String,Object>> printingStarts=new ArrayList<>();
        Map<String,Object> firstRequest=null;
        for (Map<String,Object> entry:cases) {
            long stageId=number(entry,"targetStageId");
            Map<String,Object> stage=scene.stage(stageId);
            boolean current=scene.active() && (scene.current(stage) || isColoringSubstage(stage) && canReceiveWithColoringJob(scene,stage))
                    && integer(entry,"targetAttemptNo")==integer(stage,"attemptNo");
            String kind=string(entry,"kind");
            if ("FIRST".equals(kind)) {
                entry.put("requestId",entry.get("caseId"));
                entry.put("stageId",stageId);
                entry.put("canApprove",allowExceptionActions && current && status(entry,"PENDING") && scene.can(APPROVE_FIRST,stage)
                        && scene.actor()!=number(entry,"requestedBy"));
                firstRequest=entry;
                continue;
            }
            Map<String,Object> source=scene.stage(number(entry,"sourceStageId"));
            if ("EXCEPTION".equals(kind)) {
                entry.put("receiptId",entry.get("caseId"));
                entry.put("stageId",stageId);
                entry.put("canApprove",allowExceptionActions && current && status(entry,"PENDING") && scene.can(COMPLETE,source)
                        && scene.actor()!=number(entry,"requestedBy"));
                if (current && printingReturnBoundary(source,stage) && status(entry,"PENDING")) {
                    boolean missing=printingMovement(source)==0;
                    entry.put("requiresPrintingSourceQuantity",missing);
                    if (missing) entry.put("minimumSourceQuantity",printingReturnTotal(stage,cases));
                }
                exceptionReceipts.add(entry);
            }
            if (status(entry,"APPROVED") || status(entry,"VOIDED")) {
                Map<String,Object> delivery=new LinkedHashMap<>(entry);
                delivery.put("deliveryId",entry.get("caseId"));
                delivery.put("stageId",stageId);
                delivery.put("signedAt",entry.get("approvedAt")==null?entry.get("requestedAt"):entry.get("approvedAt"));
                if (legacyPrintingStart(entry)) {
                    printingStarts.add(delivery);
                    continue;
                }
                delivery.put("canRequestCorrection",allowExceptionActions && liveBoundary(scene,entry,source,stage) && status(entry,"APPROVED")
                        && (scene.can(COMPLETE,source)||scene.can(RECEIVE,stage)) && !pendingCorrection(number(entry,"caseId")));
                signedDeliveries.add(delivery);
            }
        }
        for(Map<String,Object> correction:corrections) {
            Map<String,Object> delivery=cases.stream().filter(c -> number(c,"caseId")==number(correction,"deliveryId"))
                    .findFirst().orElseThrow(() -> error("原签收记录不存在",409));
            Map<String,Object> from=scene.stage(number(delivery,"sourceStageId"));
            Map<String,Object> to=scene.stage(number(delivery,"targetStageId"));
            boolean live=allowExceptionActions && liveBoundary(scene,delivery,from,to) && status(correction,"PENDING");
            boolean upstream=live && mayConfirm(scene,correction,from,"UPSTREAM");
            boolean downstream=live && mayConfirm(scene,correction,to,"DOWNSTREAM");
            correction.put("canConfirm",upstream||downstream);
            correction.put("canConfirmUpstream",upstream);
            correction.put("canConfirmDownstream",downstream);
            correction.put("stageId",to.get("stageId"));
            correction.put("unit",delivery.get("unit"));
            correction.put("quantity",correction.get("newQuantity"));
            correction.put("upstreamConfirmed",correction.get("upstreamConfirmedBy")!=null);
            correction.put("downstreamConfirmed",correction.get("downstreamConfirmedBy")!=null);
        }
        Map<String,Object> first=scene.first();
        List<Map<String,Object>> route=new ArrayList<>();
        for(Map<String,Object> stage:scene.stages) {
            if (integer(stage,"seqNo")<=0) continue;
            route.add(stage);
            long stageId=number(stage,"stageId");
            long pending=exceptionReceipts.stream().filter(c -> number(c,"targetStageId")==stageId &&
                    integer(c,"targetAttemptNo")==integer(stage,"attemptNo") && status(c,"PENDING")).count();
            boolean firstPending=firstRequest!=null && number(firstRequest,"targetStageId")==stageId
                    && integer(firstRequest,"targetAttemptNo")==integer(stage,"attemptNo") && status(firstRequest,"PENDING");
            boolean firstApproved=firstRequest!=null && number(firstRequest,"targetStageId")==stageId
                    && integer(firstRequest,"targetAttemptNo")==integer(stage,"attemptNo") && status(firstRequest,"APPROVED");
            long upstreamPending=exceptionReceipts.stream().filter(c -> number(c,"sourceStageId")==stageId &&
                    integer(c,"sourceAttemptNo")==integer(stage,"attemptNo") && status(c,"PENDING")).count();
            Map<String,Object> previous=scene.previous(stage);
            stage.put("canRequestFirstStage",allowExceptionActions && scene.active() && stage==first && scene.current(stage)
                    && (status(stage,"WAIT_RECEIVE") || status(stage,"IN_PROGRESS"))
                    && scene.can(RECEIVE,stage) && !firstPending && !firstApproved);
            stage.put("canExceptionReceive",allowExceptionActions && scene.active() && previous!=null && scene.can(RECEIVE,stage)
                    && supportsBoundary(scene,previous,stage) && remainingReceiptQuantity(scene,stage,currentCases(scene,stage,null))>0
                    && (canReceiveWithColoringJob(scene,stage)
                        || scene.current(previous) && status(previous,"IN_PROGRESS") && status(stage,"BLOCKED")
                        || scene.current(stage) && (status(stage,"WAIT_RECEIVE") || status(stage,"IN_PROGRESS"))
                            && (status(previous,"DONE") || status(previous,"IN_PROGRESS"))));
            stage.put("isFirstStage",stage==first);
            stage.put("canViewExceptionReceive",allowExceptionActions && scene.inRoute(stage) && stage!=first && scene.maySee(stage) && supportsException(scene,stage));
            stage.put("canViewMakeup",allowExceptionActions && scene.inRoute(stage) && scene.maySee(stage));
            stage.put("makeupPendingCount",upstreamPending+(firstPending?1:0));
            stage.put("exceptionPendingCount",pending);
        }
        return map("orderId",scene.id,"enabled",scene.enabled,"flowVersion",scene.flow.get("flowVersion"),
                "orderQuantity",scene.quantity,"currentStageId",scene.flow.get("currentStageId"),"stages",route,
                "firstStageRequest",firstRequest,"exceptionReceipts",exceptionReceipts,"signedDeliveries",signedDeliveries,
                "historicalPrintingStarts",printingStarts,
                "corrections",corrections,"correctionPendingCount",corrections.stream()
                        .filter(c -> Boolean.TRUE.equals(c.get("canConfirm"))).count(),
                "audit",scene.enabled?jdbc.queryForList("SELECT action,record_id AS recordId,"
                        +"actor_id AS actorId,actor_name AS actorName,reason," + utcTime("created_at") + " AS createdAt"
                        +" FROM mes_stage_exception_operation WHERE workorder_id=? ORDER BY audit_id DESC",scene.id):Collections.emptyList());
    }

    private Scene load(long id,LoginUser user) {
        return load(id,user,true);
    }

    private Scene load(long id,LoginUser user,boolean enforceRead) {
        Map<String,Object> details=one(jdbc.queryForList("SELECT f.flow_id AS flowId,f.flow_status AS flowStatus,f.template_version AS templateVersion,"
                +"f.current_stage_id AS currentStageId,f.version AS flowVersion,w.quantity,w.status AS orderStatus,"
                +"(t.workorder_id IS NOT NULL) AS enrolled,w.workorder_code AS orderNo,w.serial_no AS serialNo,"
                +"(SELECT a.material_group FROM mes_stamping_order a WHERE a.workorder_id=w.workorder_id) AS stampingMaterial"
                +" FROM badge_order_flow f JOIN pro_workorder w"
                +" ON w.workorder_id=f.workorder_id LEFT JOIN mes_stage_exception_trial t ON t.workorder_id=w.workorder_id"
                +" WHERE w.workorder_id=?",id),"订单流转不存在");
        List<Map<String,Object>> stages=jdbc.queryForList(STAGES,id);
        Set<Long> departments=new HashSet<>(jdbc.queryForList("SELECT u.workshop_id FROM badge_user_department u"
                +" JOIN md_workshop w ON w.workshop_id=u.workshop_id AND w.enable_flag='Y' WHERE u.user_id=?",
                Long.class,user.getUserId()));
        Scene scene=new Scene(id,details,stages,departments,user,formalEnabled());
        if (enforceRead && !scene.orderReader() && stages.stream().noneMatch(scene::maySee))
            throw error("没有查看该工单的部门权限",403);
        return scene;
    }

    private boolean enabled(long id) {
        return count("SELECT COUNT(*) FROM badge_order_flow f LEFT JOIN mes_stage_exception_trial trial USING(workorder_id) "+
            "WHERE f.workorder_id=? AND "+ExecutionGuard.LEGACY_FLOW+" AND (? OR trial.workorder_id IS NOT NULL)",id,formalEnabled())>0;
    }

    private boolean formalEnabled() {
        return count("SELECT COUNT(*) FROM sys_config WHERE config_key=? AND config_value='true'",FORMAL_CONFIG)>0;
    }

    private void enroll(long id) {
        jdbc.update("INSERT IGNORE INTO mes_stage_exception_trial(workorder_id) VALUES (?)",id);
    }

    private long relatedOrder(long id,String action,Input in) {
        if ("request-correction".equals(action)) {
            if (in.targetSerialNo!=null) {
                List<Long> target=jdbc.queryForList("SELECT w.workorder_id FROM pro_workorder w JOIN badge_order_flow f"
                        +" ON f.workorder_id=w.workorder_id LEFT JOIN mes_stage_exception_trial p ON p.workorder_id=w.workorder_id"
                        +" WHERE w.serial_no=? AND (? OR p.workorder_id IS NOT NULL)",
                        Long.class,requiredId(in.targetSerialNo),formalEnabled());
                if (target.size()!=1 || in.targetWorkorderId!=null && !in.targetWorkorderId.equals(target.get(0)))
                    throw error("找不到可核对的目标试用工单",404);
                return target.get(0);
            }
            if (in.targetWorkorderId!=null) return requiredId(in.targetWorkorderId);
        }
        if ("confirm-correction".equals(action) && in.correctionId!=null) {
            List<Long> ids=jdbc.queryForList("SELECT target_workorder_id FROM mes_stage_delivery_correction"
                    +" WHERE correction_id=? AND workorder_id=?",Long.class,in.correctionId,id);
            if (!ids.isEmpty()) return ids.get(0);
        }
        return id;
    }

    private boolean partialHandoffLocked(long id,long related) {
        return count("SELECT COUNT(*) FROM mes_partial_rework_batch WHERE workorder_id IN (?,?)"
                +" AND (parent_order_id IS NOT NULL OR state='SPLIT')",id,related)>0;
    }

    private void assertPartialHandoffAllowed(long id,long related) {
        if (partialHandoffLocked(id,related))
            throw error("部分返工请按对应批次正常交接，暂不支持异常收货补报或跨单更正",409);
    }

    private void lockOrders(long id,long related) {
        List<Long> found=jdbc.queryForList("SELECT workorder_id FROM badge_order_flow"
                +" WHERE workorder_id IN (?,?) ORDER BY workorder_id FOR UPDATE",Long.class,id,related);
        if (found.size()!=(id==related?1:2)) throw error("所选工单不存在有效流程",404);
    }

    private List<Map<String,Object>> currentCases(Scene scene,Map<String,Object> stage,String kind) {
        if (kind==null) return jdbc.queryForList(CASES+" AND c.target_stage_id=? AND c.target_attempt_no=?"
                +" AND c.kind<>'FIRST' ORDER BY c.case_id",scene.id,stage.get("stageId"),stage.get("attemptNo"));
        return jdbc.queryForList(CASES+" AND c.target_stage_id=? AND c.target_attempt_no=? AND c.kind=?",
                scene.id,stage.get("stageId"),stage.get("attemptNo"),kind);
    }

    private Map<String,Object> findCase(Scene scene,Long id,String kind) {
        return one(jdbc.queryForList(CASES+" AND c.case_id=? AND c.kind=?",scene.id,requiredId(id),kind),"工序申请不存在");
    }

    private Map<String,Object> signed(Scene scene,Long id) {
        return one(jdbc.queryForList(CASES+" AND c.case_id=? AND c.status='APPROVED' AND c.kind IN ('EXCEPTION','DELIVERY')",
                scene.id,requiredId(id)),"没有可更正的已签收记录");
    }

    private boolean pendingCorrection(long caseId) {
        return count("SELECT COUNT(*) FROM mes_stage_delivery_correction WHERE case_id=? AND status='PENDING'",caseId)>0;
    }

    private long insertCase(Scene scene,String kind,Map<String,Object> source,Map<String,Object> stage,long quantity,
                            String ref,String status,String reason) {
        jdbc.update("INSERT INTO mes_stage_exception_case(workorder_id,kind,source_stage_id,source_attempt_no,target_stage_id,"
                +"target_attempt_no,original_quantity,quantity,original_reference,reference,status,reason,requested_by)"
                +" VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",scene.id,kind,source==null?null:source.get("stageId"),
                source==null?null:source.get("attemptNo"),stage.get("stageId"),stage.get("attemptNo"),quantity,quantity,ref,ref,status,reason,scene.actor());
        return lastId();
    }

    private void reviewCase(Map<String,Object> entry,long user,boolean accepted,String reason) {
        jdbc.update("UPDATE mes_stage_exception_case SET status=?,reviewed_by=?,reviewed_at=NOW(),review_reason=?"
                +" WHERE case_id=?",accepted?"APPROVED":"REJECTED",user,reason,entry.get("caseId"));
    }

    private void receiveStage(Scene scene,Map<String,Object> stage,long receiver) {
        // Returning an inspected lot through exceptional receipt must not bypass its designated receiver.
        if("FORGEFLOW-N011".equals(stage.get("workshopCode")))
            com.forgeflow.mes.order.routing.ColoringReturn.requireReceiver(jdbc,number(stage,"stageId"),integer(stage,"attemptNo"),receiver);
        jdbc.update("UPDATE badge_order_stage SET stage_status='IN_PROGRESS',handed_off_at=COALESCE(handed_off_at,NOW()),"
                +"received_at=NOW(),received_by=?,updated_at=NOW() WHERE stage_id=? AND workorder_id=?",
                receiver,stage.get("stageId"),scene.id);
    }

    private void touch(Scene scene,long current) {
        jdbc.update("UPDATE badge_order_flow SET current_stage_id=?,version=version+1,updated_at=NOW() WHERE workorder_id=?",current,scene.id);
    }

    private void event(Scene scene,Map<String,Object> stage,String type,String from,String to,long actor,String operation,String reason) {
        jdbc.update("INSERT INTO badge_order_flow_event(flow_id,workorder_id,stage_id,event_type,attempt_no,from_status,to_status,"
                +"actor_user_id,actor_workshop_id,remark,operation_id,source,created_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,'AUTHENTICATED_API',NOW())",
                scene.flow.get("flowId"),scene.id,stage.get("stageId"),type,stage.get("attemptNo"),from,to,actor,stage.get("workshopId"),reason,operation);
    }

    private void requireLiveBoundary(Scene scene,Map<String,Object> entry,Map<String,Object> source,Map<String,Object> target) {
        if (!liveBoundary(scene,entry,source,target)) throw error("工单路线、轮次或实际工序已变化，请核对原记录",409);
    }

    private boolean liveBoundary(Scene scene,Map<String,Object> entry,Map<String,Object> source,Map<String,Object> target) {
        if (!scene.active() || !matchesBoundary(scene,source,target,entry.get("nativeType"))
                || integer(entry,"targetAttemptNo")!=integer(target,"attemptNo")
                || integer(entry,"sourceAttemptNo")!=integer(source,"attemptNo")) return false;
        if (scene.current(target) && (status(target,"IN_PROGRESS") || status(target,"WAIT_RECEIVE") && PLATING_LINE.equals(entry.get("nativeType"))))
            return true;
        if (status(target,"IN_PROGRESS") && isColoringSubstage(target) && canReceiveWithColoringJob(scene,target)) return true;
        return PLATING_LINE.equals(entry.get("nativeType")) && scene.current(source)
                && (status(target,"BLOCKED") || status(target,"WAIT_RECEIVE") || status(target,"IN_PROGRESS"));
    }

    private boolean matchesBoundary(Scene scene,Map<String,Object> source,Map<String,Object> target,Object nativeType) {
        return Objects.equals(source,scene.previous(target)) || PLATING_LINE.equals(nativeType)
                && count("SELECT COUNT(*) FROM mes_plating_route_confirmation WHERE stage_id=? AND next_stage_id=?",
                        source.get("stageId"),target.get("stageId"))>0;
    }

    private static void checkPending(Map<String,Object> entry,Map<String,Object> target) {
        if (!status(entry,"PENDING") || integer(entry,"targetAttemptNo")!=integer(target,"attemptNo"))
            throw error("该申请已处理或不再属于当前轮次",409);
    }

    private static void verifyStage(Map<String,Object> stage,Input in) {
        if (stage==null || in.stageId==null || number(stage,"stageId")!=in.stageId
                || in.attemptNo!=null && integer(stage,"attemptNo")!=in.attemptNo) throw error("工序或轮次已变化，请刷新",409);
    }

    private static boolean legacyPrintingStart(Map<String,Object> entry) {
        return "FORGEFLOW-N017".equals(entry.get("targetWorkshopCode")) && "DELIVERY".equals(entry.get("kind"))
                && "正常工序签收".equals(entry.get("reason"));
    }

    private static long activeQuantity(List<Map<String,Object>> cases) {
        Long total=pieceTotal(cases,true);
        return total==null?0:total;
    }

    static Long pieceTotal(List<Map<String,Object>> cases,boolean includePending) {
        Long total=null;
        for(Map<String,Object> row:cases) {
            if("SET".equals(row.get("unit")) || legacyPrintingStart(row)) continue;
            if(includePending && total==null && status(row,"REJECTED") && "EXCEPTION".equals(row.get("kind"))) total=0L;
            if(!status(row,"APPROVED") && !(includePending && status(row,"PENDING"))) continue;
            total=(total==null?0:total)+number(row,"quantity");
        }
        return total;
    }

    private long count(String sql,Object... values) { return jdbc.queryForObject(sql,Long.class,values); }
    private long lastId() { return count("SELECT LAST_INSERT_ID()"); }
    private static boolean has(LoginUser actor,String permission) {
        return actor.getUser().isAdmin() || actor.getPermissions()!=null
                && (actor.getPermissions().contains(permission) || actor.getPermissions().contains("*:*:*"));
    }
    private static boolean status(Map<String,Object> value,String expected) {
        return expected.equals(value.getOrDefault("status",value.get("stageStatus")));
    }
    private static boolean approved(Input in) {
        if (in.accepted==null) throw error("请选择确认或拒绝",400);
        return in.accepted;
    }
    private static long quantity(Long value) {
        if (value==null || value<=0) throw error("请填写正整数实收数量",400);
        return value;
    }
    private static long requiredId(Long value) {
        if (value==null || value<=0) throw error("请选择有效记录",400);
        return value;
    }
    private static String text(String value,int max,boolean required,String label) {
        String result=value==null?"":value.trim();
        if (result.length()>max || result.chars().anyMatch(Character::isISOControl) || required && result.isEmpty())
            throw error("请填写有效"+label+"，最多 "+max+" 字",400);
        return result;
    }
    private static String required(String value,String label) { return text(value,500,true,label); }
    private static String string(Map<String,Object> source,String key) { return (String)source.get(key); }
    private static int integer(Map<String,Object> source,String key) { return ((Number)source.get(key)).intValue(); }
    private static long number(Map<String,Object> source,String key) { return ((Number)source.get(key)).longValue(); }
    private static Long nullableNumber(Object value) { return value==null?null:((Number)value).longValue(); }
    private static Map<String,Object> one(List<Map<String,Object>> rows,String missing) {
        if (rows.size()!=1) throw error(missing,404);
        return rows.get(0);
    }
    private static Map<String,Object> map(Object... pairs) {
        Map<String,Object> result=new LinkedHashMap<>();
        for(int i=0;i<pairs.length;i+=2) result.put((String)pairs[i],pairs[i+1]);
        return result;
    }
    private static ServiceException error(String message,int status) { return new ServiceException(message,status); }

    private static class Scene {
        final long id,quantity;
        final boolean enabled,formal;
        final Map<String,Object> flow;
        final List<Map<String,Object>> stages;
        final Set<Long> departments;
        final LoginUser user;
        Scene(long id,Map<String,Object> flow,List<Map<String,Object>> stages,Set<Long> departments,LoginUser user,boolean formal) {
            this.id=id;this.flow=flow;this.stages=stages;this.departments=departments;this.user=user;this.formal=formal;
            Object flag=flow.get("enrolled");
            enabled=!"explicit-v1".equals(flow.get("templateVersion")) &&
                (formal||Boolean.TRUE.equals(flag)||flag instanceof Number&&((Number)flag).longValue()==1);
            quantity=new BigDecimal(flow.get("quantity").toString()).longValue();
        }
        long actor() { return user.getUserId(); }
        boolean orderReader() {
            return has(user,"badge:progress:board") || has(user,"mes:pro:workorder:list") || has(user,"mes:pro:workorder:query");
        }
        boolean assigned(Map<String,Object> stage) {
            if (!departments.contains(number(stage,"workshopId"))) return false;
            return !"FORGEFLOW-N005".equals(stage.get("workshopCode")) || !StampingInspectionService.stampingRoleAccount(user)
                    || Objects.equals(flow.get("stampingMaterial"),StampingInspectionService.materialGroup(user));
        }
        boolean maySee(Map<String,Object> stage) { return orderReader() || assigned(stage); }
        boolean can(String permission,Map<String,Object> stage) {
            if (user.getUser().isAdmin()) return true;
            if (!assigned(stage)) return false;
            if (has(user,permission)) return true;
            String code=string(stage,"workshopCode");
            if ((RECEIVE.equals(permission) || COMPLETE.equals(permission)) && ("FORGEFLOW-N011".equals(code) || isColoringSubstage(stage)))
                return BadgeFlowActionService.canOperateColoring(user);
            if ((RECEIVE.equals(permission) || COMPLETE.equals(permission)) && Arrays.asList("FORGEFLOW-N015","FORGEFLOW-N016","FORGEFLOW-N017").contains(code))
                return has(user,"mes:printing:work") || has(user,"mes:printing:manage");
            if (RECEIVE.equals(permission)) {
                if ("FORGEFLOW-N002".equals(code)) return has(user,"mes:mould:intake");
                if ("FORGEFLOW-N005".equals(code)) return has(user,"mes:stamping:work")
                        && StampingInspectionService.stampingRoleAccount(user)
                        && Objects.equals(flow.get("stampingMaterial"),StampingInspectionService.materialGroup(user));
                if ("FORGEFLOW-N008".equals(code) || "FORGEFLOW-N009".equals(code))
                    return has(user,"mes:plating:work") || has(user,"mes:plating:manage");
                if ("FORGEFLOW-N020".equals(code)) return has(user,"mes:packaging-qc:work");
                if ("FORGEFLOW-N021".equals(code)) return has(user,"mes:shipping:work");
            }
            if (COMPLETE.equals(permission) && "FORGEFLOW-N020".equals(code)) return has(user,"mes:packaging-qc:work");
            if (COMPLETE.equals(permission) || APPROVE_FIRST.equals(permission)) {
                if ("FORGEFLOW-N002".equals(code)) return has(user,"mes:mould:intake:review");
                if ("FORGEFLOW-N008".equals(code) || "FORGEFLOW-N009".equals(code)) return has(user,"mes:plating:manage");
            }
            return false;
        }
        boolean active() { return "ACTIVE".equals(flow.get("flowStatus")) && !"CANCELED".equals(flow.get("orderStatus"))
                && !"FINISHED".equals(flow.get("orderStatus")); }
        void requireActive() {
            if (!active()) throw error("工单流转已暂停、关闭或取消",409);
            if (quantity<1 || new BigDecimal(flow.get("quantity").toString()).compareTo(BigDecimal.valueOf(quantity))!=0)
                throw error("工单需有明确的正整数件数",409);
        }
        boolean current(Map<String,Object> stage) {
            return stage!=null && Objects.equals(nullableNumber(flow.get("currentStageId")),number(stage,"stageId"));
        }
        Map<String,Object> stage(long stageId) {
            return stages.stream().filter(s -> number(s,"stageId")==stageId).findFirst()
                    .orElseThrow(() -> error("该工序不属于此工单",404));
        }
        Map<String,Object> current() { Long id=nullableNumber(flow.get("currentStageId"));return id==null?null:stage(id); }
        Map<String,Object> first() { return stages.stream().filter(this::inRoute).findFirst().orElse(null); }
        Map<String,Object> previous(Map<String,Object> target) {
            if (!inRoute(target)) return null;
            Map<String,Object> previous=null;
            for(Map<String,Object> stage:stages) {
                if (integer(stage,"seqNo")>=integer(target,"seqNo")) return previous;
                if (inRoute(stage)) previous=stage;
            }
            return previous;
        }
        boolean inRoute(Map<String,Object> stage) {
            return integer(stage,"seqNo")>0 && !status(stage,"SKIPPED")
                    && !Arrays.asList("待接单","圆模比对","圆模对比").contains(stage.get("workshopName"));
        }
    }

    public static class Input {
        public String operationId, reference, reason, side;
        public Long stageId, requestId, receiptId, deliveryId, correctionId, quantity, sourceQuantity, targetWorkorderId, targetSerialNo;
        public Integer attemptNo;
        public Boolean accepted;
    }
}
