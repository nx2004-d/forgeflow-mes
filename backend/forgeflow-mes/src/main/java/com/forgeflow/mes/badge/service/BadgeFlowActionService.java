package com.forgeflow.mes.badge.service;

import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.order.quality.QualityGate;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.badge.domain.BadgeFlowActionRequest;
import com.forgeflow.mes.badge.domain.BadgeFlowOrder;
import com.forgeflow.mes.badge.domain.BadgeFlowOrder.Stage;
import com.forgeflow.mes.order.CoatingService;
import com.forgeflow.mes.order.ReviewArtwork;
import com.forgeflow.mes.order.StageExceptionService;
import com.forgeflow.mes.printing.PartialPrintingMerge;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** All new-flow mutations serialize on the flow row; events and receipts share that transaction. */
@Service
public class BadgeFlowActionService {
    private static final String PRINTED_SAMPLE_COMPLETION = "印刷样品报工已完成，自动进入去印刷";
    private static final String MOULD_SLOT_REPORT = "MOULD_SLOT_REPORT";
    public enum Action {
        RECEIVE_START("badge:flow:receive"), COMPLETE("badge:flow:complete"),
        REQUEST_REWORK("badge:flow:rework:request"), RESOLVE_REWORK("badge:flow:rework:approve"),
        CLOSE("badge:flow:close"), CANCEL("badge:flow:override");
        final String permission;
        Action(String permission) { this.permission=permission; }
        boolean departmentAction() { return this==RECEIVE_START || this==COMPLETE || this==REQUEST_REWORK; }
    }
    private final JdbcTemplate jdbc;
    private final BadgeOrderFlowService orders;
    private final TransactionTemplate tx;
    private final boolean enabled;
    private final CoatingService coating;
    @Autowired(required = false)
    private StageExceptionService stageExceptions;
    @Autowired
    public BadgeFlowActionService(JdbcTemplate jdbc, BadgeOrderFlowService orders,
            PlatformTransactionManager manager, Environment environment, CoatingService coating) {
        this(jdbc, orders, manager, environment.getProperty("forgeflow.flow.enabled", Boolean.class, false), coating);
    }

    public BadgeFlowActionService(JdbcTemplate jdbc, BadgeOrderFlowService orders,
            PlatformTransactionManager manager, boolean enabled) {
        this(jdbc, orders, manager, enabled, null);
    }

    private BadgeFlowActionService(JdbcTemplate jdbc, BadgeOrderFlowService orders,
            PlatformTransactionManager manager, boolean enabled, CoatingService coating) {
        this.jdbc=jdbc; this.orders=orders; this.enabled=enabled; this.coating=coating;
        tx=new TransactionTemplate(manager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        tx.setTimeout(30);
    }
    public Map<String,Object> stageAction(Long stageId,Action action,BadgeFlowActionRequest request) {
        if(!action.departmentAction()) throw error("非法阶段操作",400);
        List<Long> ids=jdbc.queryForList("SELECT workorder_id FROM badge_order_stage WHERE stage_id=? AND seq_no>0 " +
            "AND workshop_name_snapshot NOT IN ('待接单','圆模比对','圆模对比')",Long.class,stageId);
        if(ids.isEmpty()) throw error("阶段不存在",404);
        return execute(ids.get(0),stageId,action,request);
    }
    public Map<String,Object> orderAction(Long id,Action action,BadgeFlowActionRequest request) {
        if(action.departmentAction()) throw error("必须指定阶段",400);
        return execute(id,null,action,request);
    }

    /** A dedicated batch transaction; normal sequential entry points remain unchanged. */
    public <T> T batchTransaction(Long id,java.util.function.Function<BatchContext,T> work) {
        return batchTransaction(id, false, work);
    }

    public <T> T shippingTransaction(Long id, java.util.function.Function<BatchContext,T> work) {
        return batchTransaction(id, true, work);
    }

    private <T> T batchTransaction(Long id, boolean lockOrder, java.util.function.Function<BatchContext,T> work) {
        if(!enabled) throw error("新订单流转功能尚未启用",409);
        LoginUser actor=SecurityUtils.getLoginUser();
        return tx.execute(status -> {
            lock(id);
            // Shipping uses artwork and finance data guarded by this lock. Acquire it before the first consistent read.
            if (lockOrder) jdbc.queryForObject("SELECT workorder_id FROM pro_workorder WHERE workorder_id=? FOR UPDATE",
                Long.class, id);
            if (lockOrder) com.forgeflow.mes.order.ExecutionGuard.requireBulk(jdbc,id);
            return work.apply(new BatchContext(orders.detail(id), actor));
        });
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public boolean completePrintedSampleInTransaction(Long orderId,String operationId) {
        if(!enabled) return false;
        lock(orderId);
        boolean pilot=isPilot(orderId);
        LoginUser actor=SecurityUtils.getLoginUser();
        if(!has(actor,"mes:printing:work") && !has(actor,"mes:printing:manage"))
            throw error("缺少印刷报工权限",403);
        BadgeFlowOrder order=orders.detail(orderId);
        Stage current=order.getCurrentStage();
        Stage sample=printingSampleStage(order);
        if(sample==null || !"IN_PROGRESS".equals(sample.getStageStatus())) return false;
        if(!pilot && sample.getAttemptNo()!=1 && !hasPrintedDispatch(orderId,sample)) return false;
        Stage next=order.getStages().stream().filter(stage->stage.getSeqNo()>sample.getSeqNo())
            .filter(stage->!"SKIPPED".equals(stage.getStageStatus())).findFirst().orElse(null);
        if(next==null || !"FORGEFLOW-N016".equals(next.getWorkshopCodeSnapshot())) return false;
        boolean alreadyReceived=!Objects.equals(sample.getStageId(),current.getStageId());
        assertTrialMayComplete(order,sample);
        validate(order,sample,Action.COMPLETE,alreadyReceived?current:null);
        String operation=childOperation(operationId,"printed-sample:"+orderId);
        String remark=PRINTED_SAMPLE_COMPLETION;
        jdbc.update("UPDATE badge_order_stage SET stage_status='DONE',completed_at=NOW(),completed_by=?,"
            + "updated_at=NOW() WHERE stage_id=?",actor.getUserId(),sample.getStageId());
        event(order,sample,"STAGE_COMPLETED","IN_PROGRESS","DONE",operation,actor,remark);
        if(!alreadyReceived) handoff(order,next,childOperation(operation,"next"),actor,remark,pilot);
        jdbc.update("UPDATE badge_order_flow SET current_stage_id=?,version=version+1,updated_at=NOW() WHERE flow_id=?",
            next.getStageId(),order.getFlowId());
        return true;
    }

    public Long printingSampleStageId(Long orderId) {
        if(jdbc.queryForList("SELECT flow_id FROM badge_order_flow WHERE workorder_id=?",Long.class,orderId).isEmpty()) return null;
        Stage sample=printingSampleStage(orders.detail(orderId));
        return sample==null?null:sample.getStageId();
    }

    private Stage printingSampleStage(BadgeFlowOrder order) {
        Stage current=order.getCurrentStage();
        if(!"ACTIVE".equals(order.getFlowStatus()) || current==null) return null;
        if("FORGEFLOW-N015".equals(current.getWorkshopCodeSnapshot())) return current;
        if(stageExceptions==null || !"IN_PROGRESS".equals(current.getStageStatus())) return null;
        if("FORGEFLOW-N011".equals(current.getWorkshopCodeSnapshot())) return printingSampleDuringColoring(order,current);
        if(!"FORGEFLOW-N016".equals(current.getWorkshopCodeSnapshot())) return null;
        return order.getStages().stream().filter(stage->stage.getSeqNo()==current.getSeqNo()-1
                && "FORGEFLOW-N015".equals(stage.getWorkshopCodeSnapshot()) && "IN_PROGRESS".equals(stage.getStageStatus())
                && stageExceptions.allowsLocalWork(order.getWorkorderId(),current.getStageId(),current.getAttemptNo(),
                    stage.getStageId(),stage.getAttemptNo())).findFirst().orElse(null);
    }

    private Stage printingSampleDuringColoring(BadgeFlowOrder order,Stage coloring) {
        int sequence=coloring.getSeqNo();
        Stage source=order.getStages().stream().filter(stage->stage.getSeqNo()==sequence+2
            && "FORGEFLOW-N014".equals(stage.getWorkshopCodeSnapshot())).findFirst().orElse(null);
        if(source==null || order.getStages().stream().noneMatch(stage->stage.getSeqNo()==sequence+1
                && "FORGEFLOW-N013".equals(stage.getWorkshopCodeSnapshot()))) return null;
        return order.getStages().stream().filter(stage->stage.getSeqNo()==sequence+3
            && "FORGEFLOW-N015".equals(stage.getWorkshopCodeSnapshot()) && "IN_PROGRESS".equals(stage.getStageStatus())
            && Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM mes_stage_exception_case"
                + " WHERE workorder_id=? AND source_stage_id=? AND source_attempt_no=? AND target_stage_id=?"
                + " AND target_attempt_no=? AND kind='EXCEPTION' AND status='PENDING')",Boolean.class,order.getWorkorderId(),
                source.getStageId(),source.getAttemptNo(),stage.getStageId(),stage.getAttemptNo()))).findFirst().orElse(null);
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public void receiveAssignedPrintedSample(Long orderId,Long stageId) {
        if(!enabled) throw error("新订单流转功能尚未启用",409);
        lock(orderId);
        BadgeFlowOrder order=orders.detail(orderId);
        Stage stage=printingSampleStage(order);
        if(stage==null || !Objects.equals(stage.getStageId(),stageId))
            throw error("此订单不在当前印刷接收队列",409);
        LoginUser actor=SecurityUtils.getLoginUser();
        if(!has(actor,"mes:printing:work") && !has(actor,"mes:printing:manage"))
            throw error("缺少印刷收料权限",403);
        if("IN_PROGRESS".equals(stage.getStageStatus())) return;
        validate(order,stage,Action.RECEIVE_START);
        jdbc.update("UPDATE badge_order_stage SET stage_status='IN_PROGRESS',received_at=NOW(),received_by=?,updated_at=NOW()"
            + " WHERE stage_id=?",actor.getUserId(),stageId);
        event(order,stage,"RECEIVED_STARTED","WAIT_RECEIVE","IN_PROGRESS",
            "printing-receive:"+stageId+":"+stage.getAttemptNo(),actor,"印刷人员确认收料");
        recordTrialReceipt(order,stage,"printing-receive:"+stageId+":"+stage.getAttemptNo(),actor);
        jdbc.update("UPDATE badge_order_flow SET version=version+1,updated_at=NOW() WHERE flow_id=?",order.getFlowId());
    }

    private boolean hasPrintedDispatch(Long orderId,Stage stage) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM badge_order_flow_event"
            + " WHERE workorder_id=? AND event_type='PRINTING_TASK_ASSIGNED' AND stage_id=? AND attempt_no=?)",
            Boolean.class,orderId,stage.getStageId(),stage.getAttemptNo()));
    }

    public final class BatchContext {
        private final BadgeFlowOrder order;
        private final LoginUser actor;
        private BatchContext(BadgeFlowOrder order,LoginUser actor){this.order=order;this.actor=actor;}
        private void requireLegacyColoring() {
            if ("explicit-v1".equals(order.getTemplateVersion()))
                throw error("本单请在上色批次待办按实收数量报工，再由专检人员逐批检验",409);
        }
        /** Completes the coloring stage and records the next-stage transition in this locked transaction. */
        public Map<String,Object> completeColoring(Long stageId,String operationId,int quantity) {
            requireLegacyColoring();
            if("multi-v1".equals(order.getTemplateVersion())) throw error("请在上色作业中提交分步报工和样品",409);
            String operation=BadgeOrderFlowService.normalizeOperation(operationId);
            Stage stage=find(order,stageId);
            requireColoringOperator(actor);
            if(!isColoring(stage)) throw error("订单当前工序不是上色",409);
            assertTrialMayComplete(order,stage);
            validate(order,stage,Action.COMPLETE);
            if(quantity<1) throw error("至少需要一件合格品才能推进上色工序",400);
            ensureUnused(operation);
            Stage next=order.getStages().stream().filter(s->s.getSeqNo()>stage.getSeqNo()).findFirst().orElse(null);
            jdbc.update("UPDATE badge_order_stage SET stage_status='DONE',completed_at=NOW(),completed_by=?,updated_at=NOW() WHERE stage_id=?",actor.getUserId(),stageId);
            event(order,stage,"STAGE_COMPLETED","IN_PROGRESS","DONE",operation,actor,"上色报工完成，累计合格 "+quantity+" 件");
            Long nextId=next==null?null:next.getStageId();
            String flow=next==null?"WAIT_CLOSE":"ACTIVE";
            if(next==null) event(order,null,completionEvent(order),"ACTIVE",flow,operation+":wait",actor,"上色报工完成");
            else {
                jdbc.update("UPDATE badge_order_stage SET stage_status='WAIT_RECEIVE',handed_off_at=NOW(),updated_at=NOW() WHERE stage_id=?",nextId);
                event(order,next,"HANDOFF_READY",next.getStageStatus(),"WAIT_RECEIVE",operation+":next",actor,"上色报工完成，累计合格 "+quantity+" 件");
            }
            long version=order.getVersion()+1;
            jdbc.update("UPDATE badge_order_flow SET flow_status=?,current_stage_id=?,version=?,updated_at=NOW() WHERE workorder_id=?",flow,nextId,version,order.getWorkorderId());
            String requestHash=hash("COLORING_REPORT_DONE",stageId,version-1,quantity,nextId);
            jdbc.update("INSERT INTO badge_order_flow_operation(workorder_id,operation_id,actor_user_id,action_name,scope_stage_id,request_hash,result_version,result_flow_status,result_current_stage_id,created_at) VALUES (?,?,?,?,?,?,?,?,?,NOW())",order.getWorkorderId(),operation,actor.getUserId(),"COLORING_REPORT_DONE",stageId,requestHash,version,flow,nextId);
            return receipt(order.getWorkorderId(),operation,version,flow,nextId);
        }

        public void requireActiveColoring(Long stageId) {
            requireLegacyColoring();
            requireColoringOperator(actor);
            Stage stage=find(order,stageId);
            if(!isColoring(stage)) throw error("订单当前工序不是上色",409);
            validate(order,stage,Action.COMPLETE);
        }

        public void receiveColoring(Long stageId,String operationId) {
            requireLegacyColoring();
            if("multi-v1".equals(order.getTemplateVersion())) throw error("请在上色作业中核对本轮实收",409);
            String operation=BadgeOrderFlowService.normalizeOperation(operationId);Stage stage=find(order,stageId);
            requireColoringOperator(actor);
            if(stage==null||!isColoring(stage))throw error("订单当前工序不是上色",409);
            validate(order,stage,Action.RECEIVE_START);ensureUnused(operation);
            jdbc.update("UPDATE badge_order_stage SET stage_status='IN_PROGRESS',received_at=NOW(),received_by=?,updated_at=NOW() WHERE stage_id=?",actor.getUserId(),stageId);
            event(order,stage,"RECEIVED_STARTED","WAIT_RECEIVE","IN_PROGRESS",operation,actor,"上色收料确认");
            recordTrialReceipt(order,stage,operation,actor);
            long version=order.getVersion()+1;
            jdbc.update("UPDATE badge_order_flow SET version=?,updated_at=NOW() WHERE workorder_id=?",version,order.getWorkorderId());
            String requestHash=hash("COLORING_RECEIVE",stageId,order.getVersion());
            jdbc.update("INSERT INTO badge_order_flow_operation(workorder_id,operation_id,actor_user_id,action_name,scope_stage_id,request_hash,result_version,result_flow_status,result_current_stage_id,created_at) VALUES (?,?,?,?,?,?,?,'ACTIVE',?,NOW())",order.getWorkorderId(),operation,actor.getUserId(),"COLORING_RECEIVE",stageId,requestHash,version,stageId);
        }

        public BadgeFlowOrder order(){return order;}
        public Long actorId(){return actor.getUserId();}

        public void finishShipping(Long stageId, String operationId, String summary, String hash) {
            Stage stage = find(order, stageId);
            if (stage == null || !"FORGEFLOW-N021".equals(stage.getWorkshopCodeSnapshot()))
                throw error("出货工序不存在", 404);
            authorizeDepartment(actor, "mes:shipping:work", stage);
            boolean waiting = "WAIT_RECEIVE".equals(stage.getStageStatus());
            if (stageExceptions!=null) stageExceptions.assertSpecializedReleaseAllowed(order.getWorkorderId(),stageId,stage.getAttemptNo());
            validate(order, stage, waiting ? Action.RECEIVE_START : Action.COMPLETE);
            boolean packaged = order.getStages().stream().anyMatch(previous ->
                previous.getSeqNo() == stage.getSeqNo() - 1
                    && "FORGEFLOW-N020".equals(previous.getWorkshopCodeSnapshot())
                    && "DONE".equals(previous.getStageStatus()));
            boolean unfinished = order.getStages().stream().anyMatch(other ->
                other.getSeqNo() > stage.getSeqNo()
                    || (other.getSeqNo() < stage.getSeqNo() && !resolvedStage(other)));
            if (!packaged || unfinished) throw error("包装品检和前序工序完成后才能发货", 409);

            String operation = BadgeOrderFlowService.normalizeOperation(operationId);
            ensureUnused(operation);
            Long workorderId = order.getWorkorderId();
            if (!Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM mes_shipping_dispatch d "+
                    "JOIN mes_shipping_proof p USING(workorder_id) WHERE d.workorder_id=? AND d.stage_id=? "+
                    "AND d.operation_id=? AND d.closed_by=? AND p.request_hash=?)",Boolean.class,
                    workorderId,stageId,operation,actor.getUserId(),hash))) throw error("请先完成发货核验",409);
            if (waiting) {
                jdbc.update("UPDATE badge_order_stage SET received_at=NOW(),received_by=? WHERE stage_id=?",
                    actor.getUserId(), stageId);
                event(order, stage, "RECEIVED_STARTED", "WAIT_RECEIVE", "IN_PROGRESS", operation + ":receive",
                    actor, "接收出货");
                recordTrialReceipt(order,stage,operation,actor);
            }
            jdbc.update("UPDATE badge_order_stage SET stage_status='DONE',completed_at=NOW(),"
                + "completed_by=?,updated_at=NOW() WHERE stage_id=?", actor.getUserId(), stageId);
            event(order, stage, "STAGE_COMPLETED", "IN_PROGRESS", "DONE", operation + ":ship", actor, summary);
            finishWorkorder(order, actor);
            jdbc.update("UPDATE badge_order_flow SET flow_status='SHIPPED',current_stage_id=NULL,"
                + "version=version+1,updated_at=NOW() WHERE workorder_id=?", workorderId);
            event(order, null, "ORDER_SHIPPED", "ACTIVE", "SHIPPED", operation, actor, summary);
            jdbc.update("INSERT INTO badge_order_flow_operation(workorder_id,operation_id,actor_user_id,action_name,"+
                "scope_stage_id,request_hash,result_version,result_flow_status,created_at) VALUES(?,?,?,'SHIP',?,?,?,'SHIPPED',NOW())",
                workorderId,operation,actor.getUserId(),stageId,hash,order.getVersion()+1);
        }

        public void recordPackagingReview(Long stageId, String operation, boolean passed, boolean finished,
                                           String summary) {
            Stage stage = find(order, stageId);
            if (stage == null || !"FORGEFLOW-N020".equals(stage.getWorkshopCodeSnapshot()))
                throw error("包装品检工序不存在", 404);
            authorizeDepartment(actor, "mes:packaging-qc:work", stage);
            boolean waiting = "WAIT_RECEIVE".equals(stage.getStageStatus());
            Stage current = order.getCurrentStage();
            boolean late = stageExceptions!=null && current!=null && "FORGEFLOW-N021".equals(current.getWorkshopCodeSnapshot())
                && current.getSeqNo()==stage.getSeqNo()+1 && "IN_PROGRESS".equals(current.getStageStatus())
                && "IN_PROGRESS".equals(stage.getStageStatus()) && stageExceptions.allowsLocalWork(order.getWorkorderId(),
                    current.getStageId(),current.getAttemptNo(),stage.getStageId(),stage.getAttemptNo());
            if (finished) assertTrialMayComplete(order,stage);
            validate(order, stage, waiting ? Action.RECEIVE_START : Action.COMPLETE, late ? current : null);
            if (waiting) {
                jdbc.update("UPDATE badge_order_stage SET stage_status='IN_PROGRESS',received_at=NOW(),received_by=?,"
                    + "updated_at=NOW() WHERE stage_id=?", actor.getUserId(), stageId);
                event(order, stage, "RECEIVED_STARTED", "WAIT_RECEIVE", "IN_PROGRESS", operation + ":receive",
                    actor, "开始包装质检");
            }
            event(order, stage, passed ? "PACKAGING_BATCH_APPROVED" : "PACKAGING_BATCH_REJECTED",
                "IN_PROGRESS", "IN_PROGRESS", operation, actor, summary);
            if (passed) syncPackagedQuantity(order, stage, actor, false);

            if (!finished) {
                jdbc.update("UPDATE badge_order_flow SET version=version+1,updated_at=NOW() WHERE flow_id=?",
                    order.getFlowId());
                return;
            }

            recordTrialReceipt(order,stage,operation,actor);
            jdbc.update("UPDATE badge_order_stage SET stage_status='DONE',completed_at=NOW(),completed_by=?,"
                + "updated_at=NOW() WHERE stage_id=?", actor.getUserId(), stageId);
            event(order, stage, "STAGE_COMPLETED", "IN_PROGRESS", "DONE", operation + ":complete", actor,
                "包装数量已全部质检通过");
            if (late) {
                jdbc.update("UPDATE badge_order_flow SET version=version+1,updated_at=NOW() WHERE flow_id=?",order.getFlowId());
                return;
            }
            Stage next = order.getStages().stream().filter(item -> item.getSeqNo() > stage.getSeqNo())
                .findFirst().orElse(null);
            String flow = next == null ? "WAIT_CLOSE" : "ACTIVE";
            Long nextId = next == null ? null : next.getStageId();
            if (next == null) {
                event(order, null, completionEvent(order), "ACTIVE", flow, operation + ":wait", actor, "包装质检完成");
            } else {
                jdbc.update("UPDATE badge_order_stage SET stage_status='WAIT_RECEIVE',handed_off_at=NOW(),"
                    + "updated_at=NOW() WHERE stage_id=?", nextId);
                event(order, next, "HANDOFF_READY", next.getStageStatus(), "WAIT_RECEIVE", operation + ":next", actor,
                    "包装质检完成");
            }
            jdbc.update("UPDATE badge_order_flow SET flow_status=?,current_stage_id=?,version=version+1,"
                + "updated_at=NOW() WHERE flow_id=?", flow, nextId, order.getFlowId());
        }

        public Map<String,Object> completeCaptured(Long stageId,int attempt,long expectedVersion,
                String operationId,boolean blackWhite,String remark) {
            return completeCaptured(stageId, attempt, expectedVersion, operationId, blackWhite, false, remark);
        }

        /** Restricted intake always targets the current mould stage and its verified attempt. */
        public Map<String,Object> completeMouldPhoto(Long stageId, int attempt, String operationId, String remark) {
            return completeCaptured(stageId, attempt, order.getVersion(), operationId, false, true, remark);
        }

        public Map<String,Object> replayMouldSlotReport(Long stageId, int attempt, long expectedVersion,
                boolean allowSkip, String operation) {
            List<Map<String,Object>> prior = jdbc.queryForList(
                "SELECT o.actor_user_id,o.action_name,o.request_hash,o.result_version,o.result_flow_status, "
                + "o.result_current_stage_id,n.workshop_name_snapshot AS next_stage_name FROM badge_order_flow_operation o "
                + "LEFT JOIN badge_order_stage n ON n.stage_id=o.result_current_stage_id "
                + "WHERE o.workorder_id=? AND o.operation_id=?",order.getWorkorderId(),operation);
            if (prior.isEmpty()) return null;
            Map<String,Object> row = prior.get(0);
            if (((Number)row.get("actor_user_id")).longValue() != actor.getUserId())
                throw error("这次报工属于其他账号",403);
            if (!MOULD_SLOT_REPORT.equals(row.get("action_name"))
                || !hash(MOULD_SLOT_REPORT,stageId,attempt,expectedVersion,allowSkip).equals(row.get("request_hash")))
                throw error("操作编号已用于其他请求",409);
            Stage stage = find(order,stageId);
            if (stage == null || !"FORGEFLOW-N002".equals(stage.getWorkshopCodeSnapshot())) throw error("刻模工序不存在",404);
            authorizeDepartment(actor,"mes:mould:intake",stage);
            Map<String,Object> result = receipt(order.getWorkorderId(),operation,
                ((Number)row.get("result_version")).longValue(),(String)row.get("result_flow_status"),
                (Number)row.get("result_current_stage_id"));
            result.put("stageId",stageId);
            result.put("attemptNo",attempt);
            result.put("nextStageName",row.get("next_stage_name"));
            result.put("progressApplied",true);
            result.put("replayed",true);
            return result;
        }

        public Map<String,Object> completeMouldSlots(Stage mould, long expectedVersion, boolean allowSkip, String operation) {
            if (!Objects.equals(order.getVersion(),expectedVersion))
                throw error("订单进度已变化，请重新核对后确认报工",409);
            ensureUnused(operation);
            if (!Objects.equals(order.getCurrentStageId(),mould.getStageId())) {
                if (!allowSkip) throw error("订单尚未到达刻模，请先确认跳过未完成的前序工序",409);
                jumpToMould(mould,expectedVersion,childOperation(operation,"jump"));
            }
            String requestHash = hash(MOULD_SLOT_REPORT,mould.getStageId(),mould.getAttemptNo(),expectedVersion,allowSkip);
            return completeCaptured(mould.getStageId(),mould.getAttemptNo(),order.getVersion(),operation,
                false,true,"刻模照片报工",MOULD_SLOT_REPORT,requestHash);
        }

        public void authorizeMouldPhoto() {
            Stage stage = order.getCurrentStage();
            if (stage == null || !"FORGEFLOW-N002".equals(stage.getWorkshopCodeSnapshot())) {
                throw error("订单当前尚未轮到刻模，或刻模已完工", 409);
            }
            authorizeDepartment(actor, "mes:mould:intake", stage);
            validate(order, stage, "WAIT_RECEIVE".equals(stage.getStageStatus()) ? Action.RECEIVE_START : Action.COMPLETE);
        }

        public Stage mouldStage() {
            Stage current = order.getCurrentStage();
            if (current != null && "FORGEFLOW-N002".equals(current.getWorkshopCodeSnapshot())) {
                authorizeDepartment(actor, "mes:mould:intake", current);
                return current;
            }
            List<Stage> stages = new ArrayList<>();
            for (Stage stage : order.getStages()) {
                if ("FORGEFLOW-N002".equals(stage.getWorkshopCodeSnapshot())) stages.add(stage);
            }
            if (stages.size() != 1) throw error("订单没有唯一的刻模工序，请核对生产流程", 409);
            Stage stage = stages.get(0);
            authorizeDepartment(actor, "mes:mould:intake", stage);
            return stage;
        }

        public List<String> stagesBeforeMould(Stage mould) {
            if("multi-v1".equals(order.getTemplateVersion())) throw error("此订单按工艺路线生产，请等待前序完成后再刻模",409);
            Stage current = order.getCurrentStage();
            if (!"ACTIVE".equals(order.getFlowStatus()) || current == null || current.getSeqNo() >= mould.getSeqNo()
                || !"BLOCKED".equals(mould.getStageStatus())
                || !Arrays.asList("WAIT_RECEIVE","IN_PROGRESS").contains(current.getStageStatus())) {
                throw error("当前流程状态不允许跳转到刻模",409);
            }
            List<String> names = new ArrayList<>();
            for (Stage stage : order.getStages()) {
                if (stage.getSeqNo() < mould.getSeqNo() && !resolvedStage(stage)) {
                    if (!Arrays.asList("WAIT_RECEIVE","IN_PROGRESS","BLOCKED").contains(stage.getStageStatus()))
                        throw error("前序工序状态异常，不能跳转",409);
                    names.add(stage.getWorkshopNameSnapshot());
                } else if (stage.getSeqNo() > mould.getSeqNo() && !"BLOCKED".equals(stage.getStageStatus())) {
                    throw error("后续工序状态异常，不能跳转",409);
                }
            }
            return names;
        }

        public void jumpToMould(Stage mould, long version, String operation) {
            String action = "JUMP_TO_MOULD";
            String requestHash = hash(action,mould.getStageId(),version,mould.getAttemptNo(),"");
            List<Map<String,Object>> prior = jdbc.queryForList(
                "SELECT actor_user_id,action_name,request_hash FROM badge_order_flow_operation WHERE workorder_id=? AND operation_id=?",
                order.getWorkorderId(),operation);
            if (!prior.isEmpty()) {
                Map<String,Object> saved = prior.get(0);
                if (!Objects.equals(((Number)saved.get("actor_user_id")).longValue(),actor.getUserId())
                    || !action.equals(saved.get("action_name")) || !requestHash.equals(saved.get("request_hash")))
                    throw error("操作编号已用于其他请求",409);
                return;
            }
            ensureUnused(operation);
            if (!Objects.equals(order.getVersion(),version)) throw error("订单进度已变化，请重新核对后确认跳转",409);
            assertTrialMayComplete(order,order.getCurrentStage());
            String business=jdbc.queryForObject("SELECT status FROM pro_workorder WHERE workorder_id=?",String.class,order.getWorkorderId());
            if ("FINISHED".equals(business) || "CANCELED".equals(business)) throw error("生产订单已经完成或取消",409);
            stagesBeforeMould(mould);
            String remark = "刻模报工入口确认跳过未完成的前序工序";
            for (Stage stage : order.getStages()) {
                if (stage.getSeqNo() >= mould.getSeqNo() || resolvedStage(stage)) continue;
                jdbc.update("UPDATE badge_order_stage SET stage_status='SKIPPED',updated_at=NOW() WHERE stage_id=?",stage.getStageId());
                event(order,stage,"STAGE_SKIPPED",stage.getStageStatus(),"SKIPPED",childOperation(operation,"skip-"+stage.getStageId()),actor,remark);
                stage.setStageStatus("SKIPPED");
            }
            jdbc.update("UPDATE badge_order_stage SET stage_status='WAIT_RECEIVE',handed_off_at=NOW(),updated_at=NOW() WHERE stage_id=?",mould.getStageId());
            event(order,mould,"HANDOFF_READY","BLOCKED","WAIT_RECEIVE",childOperation(operation,"handoff"),actor,remark);
            jdbc.update("UPDATE badge_order_flow SET current_stage_id=?,version=?,updated_at=NOW() WHERE workorder_id=?",
                mould.getStageId(),version+1,order.getWorkorderId());
            jdbc.update("INSERT INTO badge_order_flow_operation(workorder_id,operation_id,actor_user_id,action_name,scope_stage_id,request_hash,result_version,result_flow_status,result_current_stage_id,created_at) VALUES (?,?,?,?,?,?,?,'ACTIVE',?,NOW())",
                order.getWorkorderId(),operation,actor.getUserId(),action,mould.getStageId(),requestHash,version+1,mould.getStageId());
            mould.setStageStatus("WAIT_RECEIVE");
            order.setCurrentStageId(mould.getStageId());
            order.setCurrentStage(mould);
            order.setVersion(version+1);
        }

        private Map<String,Object> completeCaptured(Long stageId,int attempt,long expectedVersion,
                String operationId,boolean blackWhite,boolean mouldIntake,String remark) {
            String action = mouldIntake ? "MOULD_PHOTO_REPORT" : "BATCH_COMPLETE";
            return completeCaptured(stageId,attempt,expectedVersion,operationId,blackWhite,mouldIntake,remark,
                action,hash(action,stageId,expectedVersion,attempt,remark));
        }

        private Map<String,Object> completeCaptured(Long stageId,int attempt,long expectedVersion,
                String operationId,boolean blackWhite,boolean mouldIntake,String remark,String receiptAction,String requestHash) {
            if ("explicit-v1".equals(order.getTemplateVersion()))
                throw error("请核对当前版本，由本单指定人员办理核稿或模具报工，不能使用旧的批量入口",409);
            String operation=BadgeOrderFlowService.normalizeOperation(operationId);
            ensureUnused(operation);
            Stage stage=captured(stageId,attempt,expectedVersion);
            String code=blackWhite?"FORGEFLOW-N001":"FORGEFLOW-N002";
            if(!code.equals(stage.getWorkshopCodeSnapshot()) || blackWhite&&stage.getSeqNo()!=1)
                throw error("当前工序不是本入口允许处理的黑白稿或模具照片",409);
            if (mouldIntake) authorizeMouldPhoto();
            else authorize(actor,Action.COMPLETE,stage);
            long version=expectedVersion;
            if("WAIT_RECEIVE".equals(stage.getStageStatus())) {
                if(!blackWhite && !mouldIntake)throw error("模具照片工序必须先接收并进入生产中",409);
                if (!mouldIntake) authorize(actor,Action.RECEIVE_START,stage);
                validate(order,stage,Action.RECEIVE_START);
                String receive=childOperation(operation,"receive");ensureUnused(receive);
                jdbc.update("UPDATE badge_order_stage SET stage_status='IN_PROGRESS',received_at=NOW(),received_by=?,updated_at=NOW() WHERE stage_id=?",actor.getUserId(),stageId);
                event(order,stage,"RECEIVED_STARTED","WAIT_RECEIVE","IN_PROGRESS",receive,actor,remark);
                recordTrialReceipt(order,stage,receive,actor);
                version++;
                normalReceipt(receive,Action.RECEIVE_START,stageId,expectedVersion,version,"ACTIVE",stageId,remark);
                stage.setStageStatus("IN_PROGRESS");
            }
            assertTrialMayComplete(order,stage);
            validate(order,stage,Action.COMPLETE);
            String complete=childOperation(operation,"complete");ensureUnused(complete);
            QualityGate.check(jdbc,stageId);
            jdbc.update("UPDATE badge_order_stage SET stage_status='DONE',completed_at=NOW(),completed_by=?,updated_at=NOW() WHERE stage_id=?",actor.getUserId(),stageId);
            event(order,stage,"STAGE_COMPLETED","IN_PROGRESS","DONE",complete,actor,remark);
            Stage next=order.getStages().stream().filter(s->s.getSeqNo()>stage.getSeqNo()).findFirst().orElse(null);
            String flow=next==null?"WAIT_CLOSE":"ACTIVE";Long current=next==null?null:next.getStageId();
            boolean autoEntered=false;
            if(next==null)event(order,null,completionEvent(order),"ACTIVE",flow,complete+":wait",actor,remark);
            else autoEntered=handoff(order,next,complete+":next",actor,remark,isPilot(order.getWorkorderId()));
            long finalVersion=version+1;
            jdbc.update("UPDATE badge_order_flow SET flow_status=?,current_stage_id=?,version=?,updated_at=NOW() WHERE workorder_id=?",flow,current,finalVersion,order.getWorkorderId());
            normalReceipt(complete,Action.COMPLETE,stageId,version,finalVersion,flow,current,remark);
            jdbc.update("INSERT INTO badge_order_flow_operation(workorder_id,operation_id,actor_user_id,action_name,scope_stage_id,request_hash,result_version,result_flow_status,result_current_stage_id,created_at) VALUES (?,?,?,?,?,?,?,?,?,NOW())",
                order.getWorkorderId(),operation,actor.getUserId(),receiptAction,stageId,requestHash,finalVersion,flow,current);
            Map<String,Object> result=receipt(order.getWorkorderId(),operation,finalVersion,flow,current);
            result.put("stageId",stageId);result.put("attemptNo",attempt);result.put("progressApplied",true);
            result.putAll(jdbc.queryForMap("SELECT DATE_FORMAT(received_at,'%Y-%m-%d %H:%i:%s') AS receivedAt,DATE_FORMAT(completed_at,'%Y-%m-%d %H:%i:%s') AS completedAt FROM badge_order_stage WHERE stage_id=?",stageId));
            if(next!=null){result.put("nextStageId",next.getStageId());result.put("nextStageName",next.getWorkshopNameSnapshot());result.put("nextAttemptNo",next.getAttemptNo());}
            if(autoEntered)result.put("nextAutomaticallyEntered",true);
            return result;
        }

        public Map<String,Object> receiveAdjacent(Long completedStageId,Long nextStageId,int attempt,
                long expectedVersion,String operationId,String remark) {
            String operation=BadgeOrderFlowService.normalizeOperation(operationId);
            Stage next=captured(nextStageId,attempt,expectedVersion),previous=find(order,completedStageId);
            if(previous==null||!"DONE".equals(previous.getStageStatus())||next.getSeqNo()!=previous.getSeqNo()+1)
                throw error("只能接收刚完成工序快照中的紧邻下一工序，不得跳过节点",409);
            authorize(actor,Action.RECEIVE_START,next);
            if(isPilot(order.getWorkorderId()) && automaticallyEntered(order,next)) {
                ensureUnused(operation);
                normalReceipt(operation,Action.RECEIVE_START,nextStageId,expectedVersion,expectedVersion,"ACTIVE",nextStageId,remark);
                Map<String,Object> result=automaticReceipt(order,operation);
                result.put("stageId",nextStageId);
                result.put("attemptNo",attempt);
                result.put("stageStatus","IN_PROGRESS");
                return result;
            }
            validate(order,next,Action.RECEIVE_START);ensureUnused(operation);
            jdbc.update("UPDATE badge_order_stage SET stage_status='IN_PROGRESS',received_at=NOW(),received_by=?,updated_at=NOW() WHERE stage_id=?",actor.getUserId(),nextStageId);
            event(order,next,"RECEIVED_STARTED","WAIT_RECEIVE","IN_PROGRESS",operation,actor,remark);
            recordTrialReceipt(order,next,operation,actor);
            long version=expectedVersion+1;
            jdbc.update("UPDATE badge_order_flow SET version=?,updated_at=NOW() WHERE workorder_id=?",version,order.getWorkorderId());
            normalReceipt(operation,Action.RECEIVE_START,nextStageId,expectedVersion,version,"ACTIVE",nextStageId,remark);
            Map<String,Object> result=receipt(order.getWorkorderId(),operation,version,"ACTIVE",nextStageId);
            result.put("stageId",nextStageId);result.put("attemptNo",attempt);result.put("stageStatus","IN_PROGRESS");result.put("progressApplied",true);
            result.put("receivedAt",jdbc.queryForObject("SELECT DATE_FORMAT(received_at,'%Y-%m-%d %H:%i:%s') FROM badge_order_stage WHERE stage_id=?",String.class,nextStageId));
            return result;
        }

        private Stage captured(Long stageId,int attempt,long expectedVersion) {
            if(!Objects.equals(order.getVersion(),expectedVersion))throw error("版本已变化，请重新核对后确认",409);
            if(!"ACTIVE".equals(order.getFlowStatus()))throw error("订单已暂停、取消或完成，不能自动报工",409);
            String business=jdbc.queryForObject("SELECT status FROM pro_workorder WHERE workorder_id=?",String.class,order.getWorkorderId());
            if("FINISHED".equals(business)||"CANCELED".equals(business))throw error("生产订单已经完成或取消",409);
            Stage stage=find(order,stageId);
            if(stage==null||!Objects.equals(stageId,order.getCurrentStageId())||stage.getAttemptNo()!=attempt)
                throw error("工序或返工轮次已变化，请重新核对",409);
            return stage;
        }
        private void ensureUnused(String operation) {
            if(operation.equals(order.getCreateOperationId())||jdbc.queryForObject("SELECT COUNT(*) FROM badge_order_flow_operation WHERE workorder_id=? AND operation_id=?",Integer.class,order.getWorkorderId(),operation)>0)
                throw error("操作编号已用于其他工序动作",409);
        }
        private void normalReceipt(String operation,Action action,Long stageId,long expected,long version,String flow,Long current,String remark) {
            jdbc.update("INSERT INTO badge_order_flow_operation(workorder_id,operation_id,actor_user_id,action_name,scope_stage_id,request_hash,result_version,result_flow_status,result_current_stage_id,created_at) VALUES (?,?,?,?,?,?,?,?,?,NOW())",
                order.getWorkorderId(),operation,actor.getUserId(),action.name(),stageId,hash(action.name(),stageId,expected,null,remark),version,flow,current);
        }
    }

    private static String childOperation(String operation,String action) {
        return UUID.nameUUIDFromBytes((operation+":"+action).getBytes(StandardCharsets.UTF_8)).toString();
    }
    private Map<String,Object> execute(Long id,Long stageId,Action action,BadgeFlowActionRequest r) {
        if(!enabled) throw error("新订单流转功能尚未启用",409);
        if(r==null || r.getExpectedVersion()==null || r.getExpectedVersion()<0) throw error("expectedVersion 必须为非负整数",400);
        String op=BadgeOrderFlowService.normalizeOperation(r.getOperationId());
        String remark=r.getRemark()==null?"":r.getRemark().trim();
        if(remark.length()>1000) throw error("备注超长",400);
        if((action==Action.REQUEST_REWORK || action==Action.RESOLVE_REWORK || action==Action.CANCEL) && remark.isEmpty())
            throw error("必须填写原因",400);
        if(action==Action.RESOLVE_REWORK && r.getTargetStageId()==null) throw error("必须指定返工目标阶段",400);
        if(action!=Action.RESOLVE_REWORK && r.getTargetStageId()!=null) throw error("此操作不接受返工目标",400);
        LoginUser user=SecurityUtils.getLoginUser();
        return tx.execute(status -> {
            lock(id);
            BadgeFlowOrder order=orders.detail(id);
            if(op.equals(order.getCreateOperationId())) throw error("operationId 已用于创建该订单",409);
            Stage stage=find(order,stageId);
            authorize(user,action,stage);
            boolean pilot=(action==Action.COMPLETE || action==Action.RECEIVE_START) && isPilot(id);
            boolean printingMovement=action==Action.COMPLETE && isPrintingMovement(stage);
            String hash=printingMovement && r.getHandoffQuantity()!=null
                ? hash(action.name(),stageId,r.getExpectedVersion(),r.getHandoffQuantity(),remark)
                : hash(action.name(),stageId,r.getExpectedVersion(),r.getTargetStageId(),remark);
            if(r.getReviewVersion()!=null) hash=hash(hash,r.getReviewVersion());
            List<Map<String,Object>> receipts=jdbc.queryForList(
                "SELECT * FROM badge_order_flow_operation WHERE workorder_id=? AND operation_id=?",id,op);
            if(!receipts.isEmpty()) {
                Map<String,Object> old=receipts.get(0);
                if(((Number)old.get("actor_user_id")).longValue()!=user.getUserId()
                    || !hash.equals(old.get("request_hash"))) throw error("operationId 已用于其他操作或请求内容",409);
                long savedVersion=((Number)old.get("result_version")).longValue();
                Map<String,Object> saved=receipt(id,op,savedVersion,(String)old.get("result_flow_status"),
                    (Number)old.get("result_current_stage_id"));
                if(pilot && action==Action.RECEIVE_START && savedVersion==r.getExpectedVersion())
                    markAutomaticReceipt(saved);
                return saved;
            }
            if(!Objects.equals(order.getVersion(),r.getExpectedVersion())) throw error("版本冲突，请刷新后使用新的 operationId",409);
            if ("explicit-v1".equals(order.getTemplateVersion()))
                throw error("请进入本单当前岗位工作台，按有效图稿、阶段和批次操作",409);
            authorizeMouldHandoffEntry(order,stage,action);
            if(action==Action.COMPLETE) authorizeCompletionEntry(order,stage,pilot);
            if(action==Action.COMPLETE) assertCompletionReceipt(order,stage,printingMovement);
            // Legacy clients send a manually counted quantity. Reviewed returns also bind the original movements and artwork.
            if(r.getReviewVersion()!=null && (!printingMovement || !"FORGEFLOW-N017".equals(stage.getWorkshopCodeSnapshot())
                || !r.getReviewVersion().equals(printingReview(order,stage).get("version"))))
                throw error("印刷派单、图稿、工序或本批应收已变化，请刷新后重新清点核对。",409);
            if(pilot && action==Action.RECEIVE_START && automaticallyEntered(order,stage)) {
                jdbc.update("INSERT INTO badge_order_flow_operation(workorder_id,operation_id,actor_user_id,action_name,"
                    + "scope_stage_id,request_hash,result_version,result_flow_status,result_current_stage_id,created_at)"
                    + " VALUES (?,?,?,?,?,?,?,'ACTIVE',?,NOW())",id,op,user.getUserId(),action.name(),stageId,
                    hash,order.getVersion(),stageId);
                return automaticReceipt(order,op);
            }
            validate(order,stage,action);
            String flow=order.getFlowStatus();
            Long current=order.getCurrentStageId();
            if(action==Action.RECEIVE_START) {
                jdbc.update("UPDATE badge_order_stage SET stage_status='IN_PROGRESS',received_at=NOW(),received_by=?,updated_at=NOW() WHERE stage_id=?",
                    user.getUserId(),stageId);
                event(order,stage,"RECEIVED_STARTED",stage.getStageStatus(),"IN_PROGRESS",op,user,remark);
                recordTrialReceipt(order,stage,op,user);
            } else if(action==Action.COMPLETE) {
                if(!printingMovement) QualityGate.check(jdbc,stageId);
                if(!printingMovement || recordPrintingMovement(order,stage,r.getHandoffQuantity(),op,user)) {
                    jdbc.update("UPDATE badge_order_stage SET stage_status='DONE',completed_at=NOW(),completed_by=?,updated_at=NOW() WHERE stage_id=?",
                        user.getUserId(),stageId);
                    event(order,stage,"STAGE_COMPLETED","IN_PROGRESS","DONE",op,user,remark);
                    Stage next=order.getStages().stream().filter(s->s.getSeqNo()>stage.getSeqNo()).findFirst().orElse(null);
                    if("FORGEFLOW-N017".equals(stage.getWorkshopCodeSnapshot()) && PartialPrintingMerge.child(jdbc,id)) {
                        PartialPrintingMerge.complete(jdbc,id,op,user);
                        flow="CLOSED"; current=null;
                        event(order,null,"PARTIAL_BATCH_RETURNED","ACTIVE",flow,op+":batch",user,"本批印刷回厂完成，等待或完成主订单汇总");
                    } else if(next==null) { flow="WAIT_CLOSE"; current=null;
                        event(order,null,completionEvent(order),"ACTIVE",flow,op+":wait",user,remark);
                    } else {
                        current=next.getStageId();
                        handoff(order,next,op+":next",user,remark,pilot);
                    }
                }
            } else if(action==Action.REQUEST_REWORK) {
                jdbc.update("UPDATE badge_order_stage SET stage_status='REWORK_HOLD',updated_at=NOW() WHERE stage_id=?",stageId);
                flow="ON_HOLD";
                event(order,stage,"REWORK_REQUESTED","IN_PROGRESS","REWORK_HOLD",op,user,remark);
            } else if(action==Action.RESOLVE_REWORK) {
                Stage target=find(order,r.getTargetStageId()), held=find(order,current);
                if(target==null || held==null || target.getSeqNo()>held.getSeqNo()) throw error("返工目标必须为本订单当前或更早部门",409);
                for(Stage reset:order.getStages()) {
                    if(reset.getSeqNo()<target.getSeqNo()) continue;
                    String state=Objects.equals(reset.getStageId(),target.getStageId())?"WAIT_RECEIVE":"BLOCKED";
                    if ("FORGEFLOW-N020".equals(reset.getWorkshopCodeSnapshot()))
                        syncPackagedQuantity(order, reset, user, true);
                    jdbc.update("UPDATE badge_order_stage SET stage_status=?,attempt_no=attempt_no+1,handed_off_at=IF(?='WAIT_RECEIVE',NOW(),NULL),"+
                        "received_at=NULL,completed_at=NULL,received_by=NULL,completed_by=NULL,updated_at=NOW() WHERE stage_id=?",
                        state,state,reset.getStageId());
                    // The prior attempt remains in earlier events; this event records the new attempt.
                    reset.setAttemptNo(reset.getAttemptNo()+1);
                    event(order,reset,"REWORK_RESET",reset.getStageStatus(),state,op+":"+reset.getSeqNo(),user,remark);
                }
                current=target.getStageId(); flow="ACTIVE";
                event(order,null,"REWORK_APPROVED","ON_HOLD","ACTIVE",op,user,remark);
            } else if(action==Action.CANCEL) {
                flow="CANCELED"; current=null;
                jdbc.update("UPDATE pro_workorder SET status='CANCELED',update_by=?,update_time=NOW() WHERE workorder_id=?",user.getUsername(),id);
                // Keep completed history; remaining snapshots no longer appear in employee queues.
                for(Stage s:order.getStages()) if(!"DONE".equals(s.getStageStatus())) {
                    jdbc.update("UPDATE badge_order_stage SET stage_status='CANCELED',updated_at=NOW() WHERE stage_id=?",s.getStageId());
                    event(order,s,"STAGE_CANCELED",s.getStageStatus(),"CANCELED",op+":"+s.getSeqNo(),user,remark);
                }
                event(order,null,"ORDER_CANCELED",order.getFlowStatus(),flow,op,user,remark);
            }
            long version=order.getVersion()+1;
            jdbc.update("UPDATE badge_order_flow SET flow_status=?,current_stage_id=?,version=?,updated_at=NOW(),"+
                "closed_at=IF(? IN ('CLOSED','CANCELED'),NOW(),closed_at) WHERE workorder_id=?",flow,current,version,flow,id);
            jdbc.update("INSERT INTO badge_order_flow_operation(workorder_id,operation_id,actor_user_id,action_name,scope_stage_id,"+
                "request_hash,result_version,result_flow_status,result_current_stage_id,created_at) VALUES (?,?,?,?,?,?,?,?,?,NOW())",
                id,op,user.getUserId(),action.name(),stageId,hash,version,flow,current);
            return receipt(id,op,version,flow,current);
        });
    }

    // Count approved pieces once per packaging attempt. A shipping discrepancy does not change production.
    private void syncPackagedQuantity(BadgeFlowOrder order, Stage stage, LoginUser actor, boolean reset) {
        Long produced = jdbc.queryForObject(
            "SELECT SUM(actual_quantity) FROM mes_packaging_qc_batch WHERE workorder_id=?"
                + " AND stage_id=? AND attempt_no=? AND photo_pass=1 AND quantity_pass=1",
            Long.class, order.getWorkorderId(), stage.getStageId(), stage.getAttemptNo());
        // Preserve quantities maintained by other workflows when there is no packaging evidence.
        if (produced == null) return;
        jdbc.update("UPDATE pro_workorder SET quantity_produced=?,update_by=?,update_time=NOW() WHERE workorder_id=?",
            reset ? 0L : produced, actor.getUsername(), order.getWorkorderId());
    }

    private void finishWorkorder(BadgeFlowOrder order, LoginUser actor) {
        // Orders already waiting for shipment at rollout have not run the new packaging sync.
        order.getStages().stream()
            .filter(s -> "FORGEFLOW-N020".equals(s.getWorkshopCodeSnapshot()) && "DONE".equals(s.getStageStatus()))
            .max(Comparator.comparingInt(Stage::getSeqNo))
            .ifPresent(s -> syncPackagedQuantity(order, s, actor, false));
        jdbc.update("UPDATE pro_workorder SET status='FINISHED',update_by=?,update_time=NOW() WHERE workorder_id=?",
            actor.getUsername(), order.getWorkorderId());
    }

    public Map<String,Object> resolve(String orderNo) {
        List<Long> ids=jdbc.queryForList("SELECT f.workorder_id FROM badge_order_flow f JOIN pro_workorder w ON w.workorder_id=f.workorder_id "+
            "WHERE w.workorder_code=?",Long.class,orderNo==null?"":orderNo.trim());
        if(ids.isEmpty()) throw error("新流程订单不存在",404);
        return view(ids.get(0));
    }
    public Map<String,Object> view(Long id) {
        LoginUser user=SecurityUtils.getLoginUser();
        return tx.execute(status -> {
            lock(id);
            BadgeFlowOrder order=orders.detail(id);
            if(!has(user,"mes:pro:workorder:query") && !has(user,"badge:progress:board") &&
                !has(user,"badge:progress:report:any") && !has(user,"badge:flow:rework:approve") &&
                !has(user,"badge:flow:close") && !has(user,"badge:flow:override") && !orders.assigned(id,user.getUserId()))
                throw error("无权查看该订单",403);
            List<String> allowed=new ArrayList<>();
            boolean pilot=isPilot(id);
            Stage current=order.getCurrentStage();
            boolean printingMovement=isPrintingMovement(current);
            String blocked=null;
            if(enabled) for(Action action:Action.values()) {
                Stage stage=action.departmentAction()?order.getCurrentStage():null;
                try {
                    authorize(user,action,stage);
                    if ("explicit-v1".equals(order.getTemplateVersion()))
                        throw error("请在本单当前岗位工作台按有效图稿和批次操作",409);
                    authorizeMouldHandoffEntry(order,stage,action);
                    if (action==Action.COMPLETE) {
                        authorizeCompletionEntry(order,stage,pilot);
                        assertCompletionReceipt(order,stage,printingMovement);
                        if(printingMovement) printingAvailable(order,stage);
                    }
                    validate(order,stage,action); allowed.add(action.name());
                }
                catch(ServiceException denied) {
                    if(printingMovement && (action==Action.RECEIVE_START && "WAIT_RECEIVE".equals(current.getStageStatus())
                            || action==Action.COMPLETE && "IN_PROGRESS".equals(current.getStageStatus()))) {
                        blocked=Integer.valueOf(403).equals(denied.getCode())
                            ? "请让印刷负责人核对你的工序权限和部门分配，或由本工序人员办理。"
                            : denied.getMessage();
                    }
                }
            }
            Map<String,Object> result=new LinkedHashMap<>();
            result.put("order",order); result.put("allowedActions",allowed); result.put("expectedVersion",order.getVersion());
            if(current!=null) {
                result.put("qualityConfirmation",!printingMovement && allowed.contains("COMPLETE")
                    && "multi-v1".equals(order.getTemplateVersion()) && QualityGate.enabled(jdbc,current.getStageId()));
                result.put("printingMovementRequired",printingMovement);
                if(printingMovement && PartialPrintingMerge.child(jdbc,id)) result.put("partialBatchPrinting",true);
                if(printingMovement) {
                    if(!enabled) blocked="工单流转尚未开启，请联系管理员开启后刷新。";
                    else if(!"ACTIVE".equals(order.getFlowStatus())) blocked="工单已暂停或结束，请找主管核对工单进度。";
                    if("FORGEFLOW-N017".equals(current.getWorkshopCodeSnapshot())) {
                        Stage sent=printingDispatchStage(order,current);
                        long sentQuantity=sent==null?0:movementTotal(sent);
                        long returned=movementTotal(current);
                        result.put("printingMovementSent",sentQuantity);
                        result.put("printingMovementReturned",returned);
                        if(allowed.contains("COMPLETE") && sentQuantity>0 && sentQuantity>=returned)
                            result.put("printingReview",printingReview(order,current));
                        if(sentQuantity>0 && sentQuantity>=returned)
                            result.put("printingMovementRemaining",sentQuantity-returned);
                    } else {
                        result.put("printingMovementLimit",printingCapacity(id));
                    }
                } else if("FORGEFLOW-N015".equals(current.getWorkshopCodeSnapshot()) && "IN_PROGRESS".equals(current.getStageStatus())) {
                    try { assertTrialMayComplete(order,current); }
                    catch(ServiceException denied) { blocked=denied.getMessage(); }
                }
                if(blocked!=null) result.put("printingBlockReason",blocked);
                result.put("sampleReportRequired","FORGEFLOW-N015".equals(current.getWorkshopCodeSnapshot())
                    && (pilot || "multi-v1".equals(order.getTemplateVersion()) || hasPrintedDispatch(id,current)));
            }
            return result;
        });
    }
    private void validate(BadgeFlowOrder order,Stage stage,Action action) {
        validate(order,stage,action,null);
    }

    private void validate(BadgeFlowOrder order,Stage stage,Action action,Stage provisionalNext) {
        String flow=order.getFlowStatus();
        if(action==Action.CANCEL && (PartialPrintingMerge.knownChild(jdbc,order.getWorkorderId()) || PartialPrintingMerge.parked(jdbc,order.getWorkorderId())))
            throw error("部分返工批次不能单独取消，请先核对主订单和实物数量",409);
        if(action==Action.CANCEL && "ON_HOLD".equals(flow) && order.getCurrentStage()!=null &&
            "ROUTE_HOLD".equals(order.getCurrentStage().getStageStatus()) && "multi-v1".equals(order.getTemplateVersion()))
            throw error("路线变更待审批或退回，请先处理后再取消订单",409);
        if("multi-v1".equals(order.getTemplateVersion())) {
            if(action==Action.REQUEST_REWORK || action==Action.RESOLVE_REWORK)
                throw error("请在工艺路线中申请或审批返工，由现场人员确认退回",409);
            if(stage!=null && (action==Action.RECEIVE_START || action==Action.COMPLETE)) {
                String code=stage.getWorkshopCodeSnapshot();
                if(action==Action.RECEIVE_START && "FORGEFLOW-N011".equals(code))
                    throw error("请在上色作业中核对本轮实收",409);
                if(Arrays.asList("FORGEFLOW-N025","FORGEFLOW-N026","FORGEFLOW-EXTRA").contains(code))
                    throw error("请在工艺路线中登记本工序的品检或交接结果",403);
                if("FORGEFLOW-N005".equals(code) || "FORGEFLOW-N008".equals(code) || "FORGEFLOW-N009".equals(code))
                    throw error("请在对应工作台按批次品检和交接",403);
            }
        }
        if (coating != null && (action == Action.CLOSE || action == Action.RECEIVE_START || action == Action.COMPLETE)
                && order.getStages().stream().anyMatch(s -> "FORGEFLOW-N011".equals(s.getWorkshopCodeSnapshot()))) {
            Boolean held = jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM mes_plating_dispatch_line d "
                    + "JOIN mes_plating_return_line l ON l.dispatch_line_id=d.dispatch_line_id "
                    + "JOIN mes_coat_receipt r ON r.return_line_id=l.return_line_id "
                    + "WHERE d.workorder_id=? AND r.status='QA_HOLD')", Boolean.class, order.getWorkorderId());
            if (Boolean.TRUE.equals(held)) throw error("已加工实物等待质检复核，整单流转已暂停",409);
        }
        if(action.departmentAction()) {
            if(!"ACTIVE".equals(flow) || stage==null || (provisionalNext==null && !Objects.equals(stage.getStageId(),order.getCurrentStageId())))
                throw error("尚未轮到该部门或流程已暂停/结束",409);
            String expected=action==Action.RECEIVE_START?"WAIT_RECEIVE":"IN_PROGRESS";
            if(!expected.equals(stage.getStageStatus())) throw error("阶段状态不允许此操作",409);
            if((action==Action.COMPLETE || action==Action.RECEIVE_START) && isPrintingMovement(stage)) {
                if("FORGEFLOW-N016".equals(stage.getWorkshopCodeSnapshot()) && order.getStages().stream().noneMatch(s ->
                        s.getSeqNo()>stage.getSeqNo() && "FORGEFLOW-N017".equals(s.getWorkshopCodeSnapshot())
                            && !"SKIPPED".equals(s.getStageStatus())))
                    throw error("送出后没有印刷回工序，请主管核对工单路线，补齐印刷回后刷新。",409);
                if("FORGEFLOW-N017".equals(stage.getWorkshopCodeSnapshot()) && printingDispatchStage(order,stage)==null)
                    throw error("本单缺少去印刷工序，请主管核对工单路线和送出凭证。",409);
            }
            if (stageExceptions!=null && action==Action.RECEIVE_START)
                stageExceptions.assertFirstReceiptAllowed(order.getWorkorderId(),stage.getStageId());
            if (coating != null && (action == Action.RECEIVE_START || action == Action.COMPLETE)) {
                String code = stage.getWorkshopCodeSnapshot();
                if ("FORGEFLOW-N011".equals(code) || (action == Action.COMPLETE
                        && ("FORGEFLOW-N008".equals(code) || "FORGEFLOW-N009".equals(code)))) {
                    coating.assertWholeStageMayProceed(order.getWorkorderId(), stage.getStageId());
                }
            }
            for(Stage s:order.getStages()) {
                // Historical imports may explicitly record the black-and-white stage as
                // unknown. This is not a completion and must remain visible as such,
                // but it must not prevent later production from being recorded.
                if(s.getSeqNo()<stage.getSeqNo() && !resolvedStage(s)
                        && !(stageExceptions!=null && stageExceptions.allowsLocalWork(order.getWorkorderId(),
                        stage.getStageId(),stage.getAttemptNo(),s.getStageId(),s.getAttemptNo())))
                    throw error(s.getWorkshopNameSnapshot()+"尚未完成，请该工序经手人核对报工和交接后刷新。",409);
                if(s.getSeqNo()>stage.getSeqNo() && !"BLOCKED".equals(s.getStageStatus())
                    && (provisionalNext==null || !Objects.equals(provisionalNext.getStageId(),s.getStageId())))
                    throw error(s.getWorkshopNameSnapshot()+"状态异常，请主管核对工单进度和交接记录。",409);
            }
        } else if(action==Action.RESOLVE_REWORK) {
            if(!"ON_HOLD".equals(flow) || order.getCurrentStage()==null ||
                !"REWORK_HOLD".equals(order.getCurrentStage().getStageStatus())) throw error("没有待审批的返工申请",409);
        } else if(action==Action.CLOSE) {
            throw error("请先由发货岗足数发货，再由本单业务员核实客户收货及质量后关单",409);
        } else if(!Arrays.asList("ACTIVE","ON_HOLD","WAIT_CLOSE").contains(flow)) throw error("已结束的订单不能取消",409);
    }
    private boolean isUnknownHistoricalArtwork(Stage stage) {
        return Integer.valueOf(1).equals(stage.getSeqNo())
            && "FORGEFLOW-N001".equals(stage.getWorkshopCodeSnapshot())
            && "HISTORICAL_UNKNOWN".equals(stage.getStageStatus());
    }
    private boolean resolvedStage(Stage stage) {
        return "DONE".equals(stage.getStageStatus()) || "SKIPPED".equals(stage.getStageStatus()) || isUnknownHistoricalArtwork(stage);
    }
    private String completionEvent(BadgeFlowOrder order) {
        return order.getStages().stream().anyMatch(s -> "SKIPPED".equals(s.getStageStatus()) || isUnknownHistoricalArtwork(s))
            ? "KNOWN_STAGES_COMPLETED" : "ALL_STAGES_COMPLETED";
    }
    private void authorize(LoginUser user,Action action,Stage stage) {
        if(action.departmentAction()) {
            if(isPrintingMovement(stage) && (action==Action.RECEIVE_START || action==Action.COMPLETE))
                authorizePrintingMovement(user,action,stage);
            else authorizeDepartment(user, action.permission, stage);
            if ("FORGEFLOW-N021".equals(stage.getWorkshopCodeSnapshot()))
                throw error("请在出货工作台办理出货", 403);
            if (action == Action.COMPLETE && "FORGEFLOW-N020".equals(stage.getWorkshopCodeSnapshot()))
                throw error("此订单由包装质检工作台按批放行", 403);
        } else if (!has(user,action.permission)) {
            throw error("缺少操作权限: "+action.permission,403);
        }
    }
    public static boolean canOperateColoring(LoginUser user) {
        if (user == null || user.getUser() == null) return false;
        if (SecurityUtils.isAdmin(user.getUserId())) return true;
        return !"admin".equalsIgnoreCase(user.getUsername()) && hasColoringOperatorRole(user)
            && user.getPermissions() != null && (user.getPermissions().contains("*:*:*")
                || user.getPermissions().contains("mes:coloring:work"));
    }
    public static boolean canQueryColoring(LoginUser user) {
        return canOperateColoring(user);
    }
    private static boolean hasColoringOperatorRole(LoginUser user) {
        return user.getUser().getRoles() != null && user.getUser().getRoles().stream()
            .anyMatch(role -> "coloring_operator".equals(role.getRoleKey()));
    }
    private void requireColoringOperator(LoginUser user) {
        if(!canOperateColoring(user)) throw error("仅上色作业账号可操作",403);
    }
    private void authorizeDepartment(LoginUser user, String permission, Stage stage) {
        if (!has(user,permission)) throw error("缺少操作权限: "+permission,403);
        if(stage==null) throw error("阶段不存在",404);
        if(jdbc.queryForObject("SELECT COUNT(*) FROM md_workshop WHERE workshop_id=? AND enable_flag='Y'",Integer.class,stage.getWorkshopId())!=1)
            throw error("生产部门已停用",403);
        if(!has(user,"badge:progress:report:any") && jdbc.queryForObject(
            "SELECT COUNT(*) FROM badge_user_department WHERE user_id=? AND workshop_id=?",Integer.class,user.getUserId(),stage.getWorkshopId())==0)
            throw error("无权操作该生产部门，请核对账号的部门分配",403);
    }
    private boolean has(LoginUser user,String permission) {
        return user!=null && user.getUser()!=null && (user.getUser().isAdmin() ||
            user.getPermissions()!=null && (user.getPermissions().contains("*:*:*") || user.getPermissions().contains(permission)));
    }
    private void lock(Long id) {
        if(jdbc.queryForList("SELECT flow_id FROM badge_order_flow WHERE workorder_id=? FOR UPDATE",Long.class,id).isEmpty())
            throw error("新流程订单不存在",404);
    }
    private boolean isColoring(Stage stage) {
        return stage!=null && ("上色".equals(stage.getWorkshopNameSnapshot()) ||
            stage.getWorkshopNameSnapshot()!=null && stage.getWorkshopNameSnapshot().contains("上色") ||
            stage.getWorkshopCodeSnapshot()!=null && stage.getWorkshopCodeSnapshot().toUpperCase(Locale.ROOT).contains("COLOR"));
    }
    private Stage find(BadgeFlowOrder order,Long id) {
        return order.getStages().stream().filter(s->Objects.equals(s.getStageId(),id)).findFirst().orElse(null);
    }
    private boolean isPilot(Long workorderId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM mes_stamping_order WHERE workorder_id=?)",
            Boolean.class,workorderId));
    }
    private void authorizeCompletionEntry(BadgeFlowOrder order,Stage stage,boolean pilot) {
        if(stage!=null && "multi-v1".equals(order.getTemplateVersion())) {
            if(Arrays.asList("FORGEFLOW-N011","FORGEFLOW-N013","FORGEFLOW-N014").contains(stage.getWorkshopCodeSnapshot()))
                throw error("请在上色作业完成本轮报工并提交样品品检",403);
            if("FORGEFLOW-N015".equals(stage.getWorkshopCodeSnapshot())) throw error("请在印刷报工中登记样品完成",403);
        }
        if(pilot) authorizePilotCompletion(stage);
        if (stage != null && "FORGEFLOW-N020".equals(stage.getWorkshopCodeSnapshot())
            && order.getStages().stream().anyMatch(next -> next.getSeqNo() == stage.getSeqNo() + 1
                && "FORGEFLOW-N021".equals(next.getWorkshopCodeSnapshot())))
            throw error("请在包装品检工作台分批检验并移交出货", 403);
        if(stage!=null && "FORGEFLOW-N015".equals(stage.getWorkshopCodeSnapshot()) && hasPrintedDispatch(order.getWorkorderId(),stage))
            throw error("请在印刷报工中登记样品完成",403);
    }
    private void authorizeMouldHandoffEntry(BadgeFlowOrder order,Stage stage,Action action) {
        if(stage!=null && "multi-v1".equals(order.getTemplateVersion()) && action==Action.RECEIVE_START &&
                Arrays.asList("FORGEFLOW-N011","FORGEFLOW-N013","FORGEFLOW-N014").contains(stage.getWorkshopCodeSnapshot()))
            throw error("请在上色作业中核对实收和报工",403);
        if(stage==null || !"FORGEFLOW-N005".equals(stage.getWorkshopCodeSnapshot())
            || (action!=Action.RECEIVE_START && action!=Action.COMPLETE)) return;
        boolean mouldDone=order.getStages().stream().anyMatch(item->item.getSeqNo()==stage.getSeqNo()-1
            && "FORGEFLOW-N002".equals(item.getWorkshopCodeSnapshot()) && "DONE".equals(item.getStageStatus()));
        boolean nextPlating=order.getStages().stream().anyMatch(item->item.getSeqNo()==stage.getSeqNo()+1
            && "FORGEFLOW-N008".equals(item.getWorkshopCodeSnapshot()));
        if(mouldDone && nextPlating)
            throw error("刻模交接订单请在冲压工作台确认实收模具并登记件数品检",403);
    }
    private void authorizePilotCompletion(Stage stage) {
        String code=stage.getWorkshopCodeSnapshot();
        if("FORGEFLOW-N005".equals(code)) throw error("此订单由冲压工作台按批品检放行",403);
        if("FORGEFLOW-N008".equals(code) || "FORGEFLOW-N009".equals(code))
            throw error("此订单由电镀工作台按实际交接办理",403);
        if("FORGEFLOW-N015".equals(code)) throw error("请在印刷报工中登记样品完成",403);
    }
    private boolean handoff(BadgeFlowOrder order,Stage next,String operation,LoginUser actor,String remark,boolean pilot) {
        String code=next.getWorkshopCodeSnapshot();
        // The receiving workbench records physical mould and coloring receipts.
        boolean automatic=pilot && !"FORGEFLOW-N011".equals(code) && !"FORGEFLOW-N013".equals(code)
            && !"FORGEFLOW-N014".equals(code) && !"FORGEFLOW-N005".equals(code) && !"FORGEFLOW-N020".equals(code)
            && !"FORGEFLOW-N021".equals(code) && !"FORGEFLOW-N025".equals(code) && !"FORGEFLOW-N026".equals(code)
            && !"FORGEFLOW-EXTRA".equals(code);
        String status=automatic?"IN_PROGRESS":"WAIT_RECEIVE";
        String expectedStatus=automatic?" AND stage_status='BLOCKED'":"";
        if(jdbc.update("UPDATE badge_order_stage SET stage_status=?,handed_off_at=NOW(),updated_at=NOW()"
            + " WHERE stage_id=?"+expectedStatus,status,next.getStageId())!=1 && automatic)
            throw error("下一工序状态已变化，无法自动进入",409);
        event(order,next,"HANDOFF_READY",next.getStageStatus(),status,operation,actor,remark);
        return automatic;
    }
    private boolean automaticallyEntered(BadgeFlowOrder order,Stage stage) {
        return "ACTIVE".equals(order.getFlowStatus()) && Objects.equals(order.getCurrentStageId(),stage.getStageId())
            && "IN_PROGRESS".equals(stage.getStageStatus())
            && Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM badge_order_flow_event"
                + " WHERE workorder_id=? AND stage_id=? AND attempt_no=? AND event_type='HANDOFF_READY'"
                + " AND to_status='IN_PROGRESS')",Boolean.class,order.getWorkorderId(),stage.getStageId(),stage.getAttemptNo()));
    }
    private void assertTrialMayComplete(BadgeFlowOrder order,Stage stage) {
        if (stageExceptions!=null && stage!=null) stageExceptions.assertCompletionAllowed(
                order.getWorkorderId(),stage.getStageId(),stage.getAttemptNo());
    }
    private void assertCompletionReceipt(BadgeFlowOrder order,Stage stage,boolean printingMovement) {
        if(printingMovement && "FORGEFLOW-N017".equals(stage.getWorkshopCodeSnapshot())) {
            if(stageExceptions!=null) stageExceptions.assertSpecializedReleaseAllowed(
                order.getWorkorderId(),stage.getStageId(),stage.getAttemptNo());
        } else assertTrialMayComplete(order,stage);
    }
    private void recordTrialReceipt(BadgeFlowOrder order,Stage stage,String operation,LoginUser actor) {
        if (stageExceptions!=null) stageExceptions.recordNormalReceipt(order.getWorkorderId(),stage.getStageId(),operation,actor);
    }
    private Map<String,Object> automaticReceipt(BadgeFlowOrder order,String operation) {
        Map<String,Object> result=receipt(order.getWorkorderId(),operation,order.getVersion(),"ACTIVE",order.getCurrentStageId());
        markAutomaticReceipt(result);
        return result;
    }
    private void markAutomaticReceipt(Map<String,Object> result) {
        result.put("automaticallyEntered",true);
        result.put("progressApplied",false);
    }
    private boolean isPrintingMovement(Stage stage) {
        if(stage==null) return false;
        String code=stage.getWorkshopCodeSnapshot();
        return "FORGEFLOW-N016".equals(code) || "FORGEFLOW-N017".equals(code);
    }
    private long movementTotal(Stage stage) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(quantity),0) FROM mes_print_production_movement"
            + " WHERE stage_id=? AND attempt_no=?",Long.class,stage.getStageId(),stage.getAttemptNo());
    }

    private void authorizePrintingMovement(LoginUser actor,Action action,Stage stage) {
        String permission=has(actor,"mes:printing:manage")?"mes:printing:manage"
            :has(actor,"mes:printing:work")?"mes:printing:work":action.permission;
        authorizeDepartment(actor,permission,stage);
    }

    private Stage printingDispatchStage(BadgeFlowOrder order,Stage stage) {
        return order.getStages().stream().filter(s->s.getSeqNo()<stage.getSeqNo()
                && "FORGEFLOW-N016".equals(s.getWorkshopCodeSnapshot())
                && !"SKIPPED".equals(s.getStageStatus())).findFirst().orElse(null);
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public void approvePrintingReturn(long orderId,long sourceId,int sourceAttempt,long targetId,int targetAttempt,
                                      long caseId,long quantity,Long sourceQuantity) {
        lock(orderId);
        BadgeFlowOrder order=orders.detail(orderId);
        Stage source=find(order,sourceId), target=find(order,targetId);
        if(source==null || target==null || !"ACTIVE".equals(order.getFlowStatus())
                || !Objects.equals(order.getCurrentStageId(),targetId)
                || !"FORGEFLOW-N016".equals(source.getWorkshopCodeSnapshot()) || !"FORGEFLOW-N017".equals(target.getWorkshopCodeSnapshot())
                || source.getAttemptNo()!=sourceAttempt || target.getAttemptNo()!=targetAttempt
                || target.getSeqNo()!=source.getSeqNo()+1 || !"IN_PROGRESS".equals(target.getStageStatus()))
            throw error("印刷送出或回厂工序已变化，请重新核对",409);
        if(quantity<1 || quantity>Integer.MAX_VALUE) throw error("回厂件数无效",400);
        LoginUser actor=SecurityUtils.getLoginUser();
        authorizePrintingMovement(actor,Action.COMPLETE,source);
        String operation=childOperation("print-return-exception",Long.toString(caseId));
        Long prior=jdbc.query("SELECT quantity FROM mes_print_production_movement WHERE stage_id=? AND attempt_no=? AND operation_id=?",
            result->result.next()?result.getLong(1):null,targetId,targetAttempt,operation);
        if(prior!=null) {
            if(prior!=quantity) throw error("该补报已登记不同的回厂件数，请先核对",409);
            return;
        }
        boolean finishSource="IN_PROGRESS".equals(source.getStageStatus());
        if(!finishSource && !"DONE".equals(source.getStageStatus())) throw error("去印刷工序状态已变化",409);
        if(finishSource) {
            assertTrialMayComplete(order,source);
            validate(order,source,Action.COMPLETE,target);
        }
        long sent=movementTotal(source);
        if(sent==0) {
            if(sourceQuantity==null || sourceQuantity<quantity || sourceQuantity>Integer.MAX_VALUE)
                throw error("请填写实际送出件数，且不得少于本批实回件数",400);
            long capacity=printingCapacity(orderId);
            if(sourceQuantity>capacity) throw error("实际送出件数超过已登记的开单数量",409);
            if(PartialPrintingMerge.child(jdbc,orderId) && sourceQuantity!=capacity)
                throw error("部分返工批次补报送出件数须与本批全部数量一致",409);
            insertPrintingMovement(order,source,sourceQuantity,childOperation(operation,"dispatch"),actor,
                "PRINT_BULK_DISPATCHED","补报印刷实际送出 "+sourceQuantity+" 件");
            sent=sourceQuantity;
        } else if(sourceQuantity!=null && sourceQuantity!=sent) {
            throw error("去印刷已有实际送出记录，请按原记录核对",409);
        }
        if(quantity>sent-movementTotal(target)) throw error("回厂数量超过尚未回厂数量",409);
        if(finishSource) {
            jdbc.update("UPDATE badge_order_stage SET stage_status='DONE',completed_at=NOW(),completed_by=?,updated_at=NOW()"
                + " WHERE stage_id=?",actor.getUserId(),sourceId);
            event(order,source,"STAGE_COMPLETED","IN_PROGRESS","DONE",childOperation(operation,"dispatch-done"),actor,
                "补报印刷实际送出并核对回厂");
        }
        insertPrintingMovement(order,target,quantity,operation,actor,"PRINT_BULK_RETURNED","补报印刷实际回厂 "+quantity+" 件");
    }

    private Map<String,Object> printingReview(BadgeFlowOrder order, Stage stage) {
        Long id=order.getWorkorderId();
        Stage sent=printingDispatchStage(order,stage);
        if(sent==null) throw error("请先核对本轮去印刷记录",409);
        List<Map<String,Object>> art=ReviewArtwork.originals(jdbc,id);
        List<Map<String,Object>> moves=jdbc.queryForList("SELECT stage_id,attempt_no,operation_id,quantity "+
            "FROM mes_print_production_movement WHERE workorder_id=? AND ((stage_id=? AND attempt_no=?) "+
            "OR (stage_id=? AND attempt_no=?)) ORDER BY stage_id,operation_id",
            id,sent.getStageId(),sent.getAttemptNo(),stage.getStageId(),stage.getAttemptNo());
        // Historical assignments lack an attempt number. Only identify an unambiguous first-pass bulk assignment.
        List<Map<String,Object>> assignments=jdbc.queryForList(
            "SELECT a.assignment_id assignmentId,a.person_id personId,a.batch,a.print_position positionName,t.color_display color "+
            "FROM mes_print_assignment a JOIN mes_print_task t USING(assignment_id) "+
            "WHERE a.workorder_id=? AND t.production_type='BULK' ORDER BY a.assignment_id,t.task_id",id);
        Map<String,Object> data=new LinkedHashMap<>();
        data.put("version",hash(id,order.getVersion(),stage.getStageId(),stage.getAttemptNo(),art,moves,assignments));
        if(sent.getAttemptNo()==1 && stage.getAttemptNo()==1 && !assignments.isEmpty()
                && assignments.stream().map(a->a.get("assignmentId")).distinct().count()==1) {
            data.put("assignmentId",assignments.get(0).get("assignmentId"));
            data.put("assignmentBatch",assignments.get(0).get("batch"));
            data.put("positionName",assignments.get(0).get("positionName"));
            Set<Object> colors=new LinkedHashSet<>();
            for(Map<String,Object> row:assignments) if(row.get("color")!=null) colors.add(row.get("color"));
            data.put("colors",colors);
        }
        data.put("dispatchStage",sent.getStageId());
        data.put("dispatchAttempt",sent.getAttemptNo());
        if(!art.isEmpty()) {
            Map<String,Object> source=art.get(0);
            for(String field:Arrays.asList("serialNo","batchCode","craft","instructions","designNo"))
                data.put(field,source.get(field));
            if(art.size()==1 && source.get("artworkId")!=null) {
                data.put("artworkId",source.get("artworkId"));
                data.put("artworkOrderId",source.get("artworkOrderId"));
            } else data.put("multipleOriginals",art.size()>1);
        }
        return data;
    }

    private long printingCapacity(long id) {
        return jdbc.queryForObject("SELECT IF(quantity_specified=1,quantity,0) FROM pro_workorder WHERE workorder_id=?",
            Long.class,id);
    }

    private long printingAvailable(BadgeFlowOrder order,Stage stage) {
        if("FORGEFLOW-N016".equals(stage.getWorkshopCodeSnapshot())) {
            long capacity=printingCapacity(order.getWorkorderId());
            if(capacity<=0) throw error("开单件数未填写，请开单员补齐件数后刷新，再登记送出。",409);
            return capacity;
        }
        Stage sentStage=printingDispatchStage(order,stage);
        if(sentStage==null) throw error("本单缺少去印刷工序，请主管核对工单路线和送出凭证。",409);
        long sent=movementTotal(sentStage), returned=movementTotal(stage);
        if(sent==0) throw error("本轮没有送出记录。实物已回厂时，请按凭证登记异常收货，再请去印刷经手人补报实际送出件数。",409);
        if(returned>sent) throw error("回厂记录比送出多 "+(returned-sent)+" 件，请印刷负责人核对本轮交接记录。",409);
        return sent-returned;
    }

    private boolean recordPrintingMovement(BadgeFlowOrder order,Stage stage,Integer quantity,String operation,LoginUser actor) {
        boolean sending="FORGEFLOW-N016".equals(stage.getWorkshopCodeSnapshot());
        long available=printingAvailable(order,stage);
        if(!sending && available==0 && (quantity==null || quantity==0)) return true;
        if(quantity==null || quantity<1) throw error("请填写实际送出或回厂的件数",400);
        if(quantity>available) throw error((sending?"开单数量":"待回厂数量")+"为 "+available+" 件，本次多填了 "
            +(quantity-available)+" 件，请清点后重新填写。",409);
        if(sending && PartialPrintingMerge.child(jdbc,order.getWorkorderId()) && quantity!=available)
            throw error("部分返工批次必须按本批全部 "+available+" 件登记印刷送出，避免出现未移交的剩余件数",409);
        boolean finished=sending || quantity==available;
        String remark=sending?"印刷实际送出 "+quantity+" 件":"印刷实际回厂 "+quantity+" 件";
        if(!finished) remark+="，仍有 "+(available-quantity)+" 件未回厂";
        insertPrintingMovement(order,stage,quantity,operation,actor,sending?"PRINT_BULK_DISPATCHED":"PRINT_BULK_RETURNED",remark);
        if(!sending && stageExceptions!=null)
            stageExceptions.recordNormalReceipt(order.getWorkorderId(),stage.getStageId(),operation,actor,quantity.longValue());
        return finished;
    }

    private void insertPrintingMovement(BadgeFlowOrder order,Stage stage,long quantity,String operation,LoginUser actor,
                                        String type,String remark) {
        // A retry may carry a new operation ID. The prior movement total changes only after commit.
        if ("multi-v1".equals(order.getTemplateVersion())) {
            String batch = "FORGEFLOW-N016".equals(stage.getWorkshopCodeSnapshot()) ? "SEND" : "RETURN-" + movementTotal(stage);
            QualityGate.check(jdbc,stage.getStageId(),batch,Math.toIntExact(quantity));
        }
        jdbc.update("INSERT INTO mes_print_production_movement(stage_id,attempt_no,operation_id,workorder_id,quantity,actor_id)"
            + " VALUES (?,?,?,?,?,?)",stage.getStageId(),stage.getAttemptNo(),operation,order.getWorkorderId(),quantity,actor.getUserId());
        event(order,stage,type,stage.getStageStatus(),stage.getStageStatus(),childOperation(operation,"physical-printing"),actor,remark);
    }
    protected void event(BadgeFlowOrder order,Stage stage,String type,String from,String to,String op,LoginUser user,String remark) {
        jdbc.update("INSERT INTO badge_order_flow_event(flow_id,workorder_id,stage_id,event_type,attempt_no,from_status,to_status,"+
            "actor_user_id,actor_workshop_id,remark,operation_id,source,created_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,'AUTHENTICATED_API',NOW())",
            order.getFlowId(),order.getWorkorderId(),stage==null?null:stage.getStageId(),type,stage==null?null:stage.getAttemptNo(),
            from,to,user.getUserId(),stage==null?null:stage.getWorkshopId(),remark,op);
    }
    private Map<String,Object> receipt(Long id,String op,long version,String flow,Number current) {
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("workorderId",id); result.put("operationId",op); result.put("version",version);
        result.put("flowStatus",flow); result.put("currentStageId",current==null?null:current.longValue());
        return result;
    }
    private String hash(Object... fields) {
        try {
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            for(Object field:fields) {
                String s=field==null?"<null>":field.toString();
                digest.update((s.length()+":"+s).getBytes(StandardCharsets.UTF_8));
            }
            StringBuilder out=new StringBuilder();
            for(byte b:digest.digest()) out.append(String.format("%02x",b & 255));
            return out.toString();
        } catch(java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    private ServiceException error(String message,int code) { return new ServiceException(message,code); }
}
