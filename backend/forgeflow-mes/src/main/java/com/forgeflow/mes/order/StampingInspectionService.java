package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.entity.SysRole;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.order.quality.QualityGate;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.badge.service.BadgeOrderFlowService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Service
public class StampingInspectionService {
    private static final String PERMISSION = "mes:stamping:work";
    private static final String LATE_NATIVE_RELEASE = "(f.flow_status='ACTIVE' AND f.current_stage_id=n.stage_id"
        + " AND s.stage_status='IN_PROGRESS' AND n.stage_status='IN_PROGRESS' AND EXISTS ("
        + " SELECT 1 FROM mes_stage_exception_case x WHERE x.workorder_id=w.workorder_id"
        + " AND x.kind='EXCEPTION' AND x.status='PENDING' AND x.source_stage_id=s.stage_id"
        + " AND x.source_attempt_no=s.attempt_no AND x.target_stage_id=n.stage_id AND x.target_attempt_no=n.attempt_no))";
    private static final String PROVISIONAL_INCOMING = "(p.stage_status='IN_PROGRESS' AND EXISTS (SELECT 1"
        + " FROM mes_stage_exception_case x WHERE x.workorder_id=w.workorder_id AND x.kind='EXCEPTION' AND x.status='PENDING'"
        + " AND x.source_stage_id=p.stage_id AND x.source_attempt_no=p.attempt_no"
        + " AND x.target_stage_id=s.stage_id AND x.target_attempt_no=s.attempt_no))";
    private static final String ADJACENT_EXCEPTION = "(f.flow_status='ACTIVE' AND p.stage_status='IN_PROGRESS'"
        + " AND ((f.current_stage_id=p.stage_id AND s.stage_status='BLOCKED')"
        + " OR (f.current_stage_id=s.stage_id AND s.stage_status='IN_PROGRESS' AND NOT " + PROVISIONAL_INCOMING
        + " AND EXISTS (SELECT 1 FROM mes_stage_exception_case rejected WHERE rejected.workorder_id=w.workorder_id"
        + " AND rejected.kind='EXCEPTION' AND rejected.status='REJECTED' AND rejected.source_stage_id=p.stage_id"
        + " AND rejected.source_attempt_no=p.attempt_no AND rejected.target_stage_id=s.stage_id"
        + " AND rejected.target_attempt_no=s.attempt_no))) AND (EXISTS"
        + " (SELECT 1 FROM mes_stage_exception_trial t WHERE t.workorder_id=w.workorder_id)"
        + " OR EXISTS (SELECT 1 FROM sys_config cfg WHERE cfg.config_key='forgeflow.flow.stageHandoffs.enabled'"
        + " AND cfg.config_value='true')))";
    private static final String ORDINARY_VISIBILITY = "((p.stage_status='DONE' OR " + PROVISIONAL_INCOMING + ")"
        + " AND ((f.flow_status='ACTIVE' AND f.current_stage_id=s.stage_id"
        + " AND s.stage_status IN ('WAIT_RECEIVE','IN_PROGRESS')) OR " + LATE_NATIVE_RELEASE
        + " OR (s.stage_status='DONE' AND EXISTS (SELECT 1 FROM mes_stamping_batch rb"
        + " WHERE rb.stage_id=s.stage_id AND rb.attempt_no=s.attempt_no))))";
    private static final String SCOPE = "SELECT w.workorder_id AS workorderId, w.serial_no AS serialNo,"
        + " w.design_no AS designNo, w.material_description AS material, a.material_group AS materialGroup,"
        + " a.iron_quantity AS quantity,"
        + " f.flow_id AS flowId, f.flow_status AS flowStatus, f.current_stage_id AS currentStageId,"
        + " s.stage_id AS stageId, s.workshop_id AS workshopId, s.attempt_no AS attemptNo, s.stage_status AS stageStatus,"
        + " m.stage_id AS mouldStageId, m.attempt_no AS mouldAttemptNo, p.stage_id AS previousStageId,"
        + " n.workshop_code_snapshot AS nextStageCode,"
        + " f.template_version AS routeVersion,"
        + " n.stage_id AS nextStageId, n.attempt_no AS nextAttemptNo, n.stage_status AS nextStageStatus,"
        + " n.workshop_name_snapshot AS nextStageName,"
        + LATE_NATIVE_RELEASE + " AS lateNativeRelease,"
        + PROVISIONAL_INCOMING + " AS provisionalIncoming,"
        + ADJACENT_EXCEPTION + " AS adjacentException,"
        + " mr.receipt_id AS mouldReceiptId,mr.received_sets AS mouldReceivedSets,"
        + " mr.appearance_passed AS mouldAppearancePassed,mr.reason AS mouldReceiptReason,"
        + " DATE_FORMAT(mr.received_at,'%Y-%m-%d %H:%i:%s') AS mouldReceivedAt"
        + " FROM mes_stamping_order a JOIN pro_workorder w ON w.workorder_id=a.workorder_id"
        + " JOIN badge_order_flow f ON f.workorder_id=w.workorder_id"
        + " JOIN badge_order_stage s ON s.flow_id=f.flow_id AND s.seq_no>0 AND s.workshop_code_snapshot='FORGEFLOW-N005'"
        + " JOIN md_workshop d ON d.workshop_id=s.workshop_id AND d.enable_flag='Y'"
        + " JOIN badge_order_stage p ON p.flow_id=s.flow_id AND p.seq_no=s.seq_no-1"
        + " AND (p.workshop_code_snapshot='FORGEFLOW-N002' OR f.template_version='multi-v1')"
        + " LEFT JOIN badge_order_stage m ON m.flow_id=f.flow_id"
        + " AND m.seq_no=(SELECT MAX(t.seq_no) FROM badge_order_stage t WHERE t.flow_id=s.flow_id"
        + " AND t.seq_no>0 AND t.seq_no<s.seq_no AND t.workshop_code_snapshot='FORGEFLOW-N002')"
        + " JOIN badge_order_stage n ON n.flow_id=s.flow_id AND n.seq_no=s.seq_no+1"
        + " AND (n.workshop_code_snapshot='FORGEFLOW-N008' OR f.template_version='multi-v1')"
        + " LEFT JOIN mes_stamping_mould_receipt mr ON mr.receipt_id=(SELECT history.receipt_id"
        + " FROM mes_stamping_mould_receipt history WHERE history.stage_id=s.stage_id AND history.attempt_no=s.attempt_no"
        + " ORDER BY history.receipt_id DESC LIMIT 1)"
        + " WHERE w.status<>'CANCELED' AND f.flow_status<>'CANCELED' AND COALESCE(w.parent_id,0)=0"
        + " AND a.iron_quantity>0 AND a.iron_quantity<=w.quantity AND " + ExecutionGuard.LEGACY_FLOW;

    private final JdbcTemplate jdbc;
    private final StagePhotoService photos;
    @Autowired(required = false)
    private StageExceptionService stageExceptions;

    public StampingInspectionService(JdbcTemplate jdbc, StagePhotoService photos) {
        this.jdbc = jdbc;
        this.photos = photos;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<Map<String, Object>> orders(String search) {
        return orders(search, BusinessDateRange.parse(null, null));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<Map<String, Object>> orders(String search, BusinessDateRange range) {
        LoginUser actor = actor();
        String value = search == null ? "" : search.trim();
        if (value.length() > 80) throw error("查询内容最多 80 字", 400);
        List<Object> args = new ArrayList<>();
        String sql = scope(actor, args, value.isEmpty() ? null : value);
        if (!value.isEmpty()) {
            String escaped = "%" + value.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
            sql += " AND (CAST(w.serial_no AS CHAR) LIKE ? ESCAPE '!' OR w.design_no LIKE ? ESCAPE '!')";
            args.add(escaped);
            args.add(escaped);
        }
        sql += range.stageArrivals("s", args);
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> order : jdbc.queryForList(sql + " ORDER BY w.serial_no, w.workorder_id", args.toArray())) {
            List<Map<String, Object>> upstream = mouldPhotos(order);
            if (order.get("mouldStageId") == null || !upstream.isEmpty()
                || booleanValue(order.get("adjacentException")) || booleanValue(order.get("provisionalIncoming")))
                result.add(detail(order, upstream, batches(order)));
        }
        return result;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> photo(long orderId, long photoId) {
        Map<String, Object> order = findOrder(actor(), orderId);
        if (order.get("mouldStageId") == null) throw error("本单无上道刻模照片", 404);
        return photos.mouldPhotoContent(orderId, number(order, "mouldStageId"),
            integer(order, "mouldAttemptNo"), photoId);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<Map<String, Object>> inspectionPhotos(long orderId, int attemptNo, String batchNo) {
        Map<String, Object> order = findOrder(actor(), orderId);
        requireAttempt(order, attemptNo);
        return photos.stampingInspectionPhotos(orderId, number(order, "stageId"), attemptNo, requireBatchNo(batchNo));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> inspectionPhoto(long orderId, long photoId) {
        Map<String, Object> order = findOrder(actor(), orderId);
        return photos.stampingInspectionPhotoContent(orderId, number(order, "stageId"), integer(order, "attemptNo"), photoId);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, timeout = 30)
    public Map<String, Object> uploadInspectionPhoto(long orderId, int attemptNo, String batchNo, String operationId,
                                                      MultipartFile file) {
        LoginUser actor = actor();
        String batch = requireBatchNo(batchNo);
        String operation = BadgeOrderFlowService.normalizeOperation(operationId);
        StagePhotoService.PreparedPhoto photo = StagePhotoService.prepare(file);
        lockFlow(actor, orderId);
        Map<String, Object> order = findOrder(actor, orderId);
        requireAttempt(order, attemptNo);
        long stageId = number(order, "stageId");
        String hash = OrderFields.hash(Arrays.asList("STAMPING_INSPECTION", orderId, stageId, attemptNo, batch, photo.name, photo.sha));
        Map<String,Object> prior = photos.replayStampingInspectionPhoto(operation, hash);
        if (prior != null) return prior;

        if (!canWork(order)) throw error("订单当前未处于可操作的冲压品检工序", 409);
        List<Map<String, Object>> records = batches(order);
        if (records.stream().anyMatch(record -> batch.equals(record.get("batchNo"))))
            throw error("此批次号已有审核结果，请刷新核对", 409);
        if (!mouldReceived(order, records) || remaining(order, records) == 0)
            throw error("此订单当前没有可登记品检的批次", 409);
        try {
            return photos.saveStampingInspectionPhoto(orderId, stageId, attemptNo, batch, operation, hash, photo);
        } catch (DuplicateKeyException concurrentOperation) {
            throw error("照片请求编号已使用，请保留原文件并刷新核对", 409);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, timeout = 30)
    public Map<String, Object> receiveMould(long orderId, MouldReceiptInput input) {
        LoginUser actor = actor();
        if (input == null || input.attemptNo == null || input.attemptNo < 1 || input.appearancePassed == null)
            throw error("请选择当前冲压轮次和模具外观结论", 400);
        String operation = BadgeOrderFlowService.normalizeOperation(input.operationId);
        int receivedSets = quantity(input.receivedSets, 1, "实收模具套数必须为正整数");
        String reason = input.reason == null ? "" : input.reason.trim();
        if (reason.length() > 500 || reason.indexOf(0) >= 0) throw error("请填写 500 字以内的有效原因", 400);
        if (!input.appearancePassed && reason.isEmpty()) throw error("请填写模具外观不合格原因", 400);

        lockFlow(actor, orderId);
        Map<String, Object> saved = receiptByOperation(orderId, operation);
        if (saved != null) {
            if (integer(saved, "attemptNo") != input.attemptNo || integer(saved, "receivedSets") != receivedSets
                || number(saved, "receivedBy") != actor.getUserId()
                || input.appearancePassed != booleanValue(saved.get("appearancePassed")) || !reason.equals(saved.get("reason"))) {
                throw error("此接收操作已登记，请刷新核对", 409);
            }
            List<Map<String, Object>> active = orderRows(actor, orderId);
            if (!input.appearancePassed && (active.isEmpty() || active.get(0).get("mouldStageId") != null))
                return receiptResponse(orderId, saved, "mouldReturned");
            if (active.isEmpty() || number(active.get(0), "stageId") != number(saved, "stageId")
                || integer(active.get(0), "attemptNo") != input.attemptNo) {
                return receiptResponse(orderId, saved, "mouldReceiptArchived");
            }
            Map<String, Object> current = active.get(0);
            return detail(current, mouldPhotos(current), batches(current));
        }
        Map<String, Object> order = findOrder(actor, orderId);
        long stageId = number(order, "stageId");
        int attempt = integer(order, "attemptNo");
        if (input.attemptNo != attempt) throw error("冲压工序轮次已变化，请刷新后重试", 409);
        List<Map<String, Object>> records = batches(order);
        List<Map<String, Object>> upstream = mouldPhotos(order);
        if (!canWork(order)) throw error("订单当前未处于可操作的冲压品检工序", 409);
        if (!input.appearancePassed && booleanValue(order.get("lateNativeRelease"))) {
            throw error("下一工序已有异常实收，请先核对该收货记录后再退回模具", 409);
        }
        if (mouldReceived(order, records)) throw error("本轮模具已确认接收，请刷新核对", 409);
        requireMouldPhoto(order, upstream);
        if (stageExceptions != null) {
            stageExceptions.assertFirstReceiptAllowed(orderId, stageId);
            if (!input.appearancePassed) stageExceptions.assertSpecializedReleaseAllowed(orderId, stageId, attempt);
        }

        jdbc.update("INSERT INTO mes_stamping_mould_receipt(workorder_id,stage_id,attempt_no,operation_id,"
            + " received_sets,appearance_passed,reason,received_by) VALUES (?,?,?,?,?,?,?,?)",
            orderId, stageId, attempt, operation, receivedSets, input.appearancePassed, reason, actor.getUserId());
        String fromState = (String) order.get("stageStatus");
        String toState = input.appearancePassed ? "IN_PROGRESS" : fromState;
        if (input.appearancePassed) {
            jdbc.update("UPDATE badge_order_stage SET stage_status='IN_PROGRESS',received_at=COALESCE(received_at,NOW()),"
                + " received_by=COALESCE(received_by,?),updated_at=NOW() WHERE stage_id=?", actor.getUserId(), stageId);
        }
        String summary = "实收模具 " + receivedSets + " 套，外观" + (input.appearancePassed ? "合格" : "不合格");
        if (!reason.isEmpty()) summary += "，" + reason;
        event(order, stageId, attempt, input.appearancePassed ? "MOULD_RECEIPT_CONFIRMED" : "MOULD_RECEIPT_REJECTED",
            fromState, toState, actor.getUserId(), operation + ":mould-receipt", summary);
        if (!input.appearancePassed && order.get("mouldStageId") != null) {
            returnToMould(order, actor.getUserId(), operation, summary);
            return receiptResponse(orderId, receiptByOperation(orderId, operation), "mouldReturned");
        }
        if (stageExceptions != null && input.appearancePassed && Objects.equals(order.get("mouldStageId"), order.get("previousStageId"))) {
            Map<String, Object> confirmed = receiptByOperation(orderId, operation);
            long id = number(confirmed, "receiptId");
            stageExceptions.recordSpecializedReceipt(orderId, number(order, "mouldStageId"), stageId,
                receivedSets, "M-" + id, "STAMPING_MOULD", id, actor.getUserId());
        }
        jdbc.update("UPDATE badge_order_flow SET version=version+1,updated_at=NOW() WHERE flow_id=?", number(order, "flowId"));
        return detail(findOrder(actor, orderId), upstream, records);
    }

    private void returnToMould(Map<String, Object> order, long actor, String operation, String summary) {
        long mouldStage = number(order, "mouldStageId"), stampingStage = number(order, "stageId");
        long flow = number(order, "flowId");
        if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM badge_order_stage later"
            + " JOIN badge_order_stage stamping ON stamping.stage_id=? AND stamping.flow_id=later.flow_id"
            + " WHERE later.seq_no>stamping.seq_no AND later.stage_status<>'BLOCKED')", Boolean.class, stampingStage))) {
            throw error("后道工序已有流转记录，请先核对实物交接再退回刻模", 409);
        }
        jdbc.update("UPDATE badge_order_stage SET stage_status='WAIT_RECEIVE',attempt_no=attempt_no+1,handed_off_at=NOW(),"
            + " received_at=NULL,received_by=NULL,completed_at=NULL,completed_by=NULL,updated_at=NOW() WHERE stage_id=?", mouldStage);
        if (mouldStage != number(order, "previousStageId")) {
            List<Map<String,Object>> between = jdbc.queryForList("SELECT t.stage_id AS id,t.attempt_no AS attempt"
                + " FROM badge_order_stage t JOIN badge_order_stage m ON m.stage_id=? JOIN badge_order_stage s ON s.stage_id=?"
                + " WHERE t.flow_id=? AND t.seq_no>m.seq_no AND t.seq_no<s.seq_no AND t.stage_status='DONE' FOR UPDATE",
                mouldStage, stampingStage, flow);
            for (Map<String,Object> step : between) {
                long id = number(step, "id");
                jdbc.update("UPDATE badge_order_stage SET stage_status='BLOCKED',attempt_no=attempt_no+1,handed_off_at=NULL,"
                    + " received_at=NULL,received_by=NULL,completed_at=NULL,completed_by=NULL,updated_at=NOW() WHERE stage_id=?", id);
                event(order, id, integer(step,"attempt")+1, "REWORK_RESET", "DONE", "BLOCKED",
                    actor, operation+":reset-"+id, summary);
            }
        }
        jdbc.update("UPDATE badge_order_stage SET stage_status='BLOCKED',attempt_no=attempt_no+1,handed_off_at=NULL,"
            + " received_at=NULL,received_by=NULL,completed_at=NULL,completed_by=NULL,updated_at=NOW() WHERE stage_id=?", stampingStage);
        event(order, mouldStage, integer(order, "mouldAttemptNo") + 1, "REWORK_RESET", "DONE", "WAIT_RECEIVE",
            actor, operation + ":mould-return", summary);
        event(order, stampingStage, integer(order, "attemptNo") + 1, "REWORK_RESET", (String) order.get("stageStatus"),
            "BLOCKED", actor, operation + ":stamping-reset", summary);
        jdbc.update("UPDATE badge_order_flow SET current_stage_id=?,version=version+1,updated_at=NOW() WHERE flow_id=?", mouldStage, flow);
    }

    private Map<String, Object> receiptByOperation(long orderId, String operation) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT receipt_id AS receiptId,stage_id AS stageId,attempt_no AS attemptNo,"
            + " received_sets AS receivedSets,appearance_passed AS appearancePassed,reason,received_by AS receivedBy,"
            + " DATE_FORMAT(received_at,'%Y-%m-%d %H:%i:%s') AS receivedAt"
            + " FROM mes_stamping_mould_receipt WHERE workorder_id=? AND operation_id=?", orderId, operation);
        return rows.isEmpty() ? null : rows.get(0);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void correctSpecializedMouldReceipt(long nativeId, long expectedQuantity, long quantity) {
        if (quantity < 1 || quantity > Integer.MAX_VALUE) throw error("实收模具套数超出允许范围", 400);
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT r.workorder_id AS workorderId,r.stage_id AS stageId,r.attempt_no AS attemptNo,"
            + " r.received_sets AS receivedSets,r.appearance_passed AS appearancePassed,s.attempt_no AS currentAttempt,"
            + " s.stage_status AS stageStatus,f.flow_status AS flowStatus,f.current_stage_id AS currentStageId"
            + " FROM mes_stamping_mould_receipt r JOIN badge_order_stage s ON s.stage_id=r.stage_id"
            + " JOIN badge_order_flow f ON f.flow_id=s.flow_id WHERE r.receipt_id=? FOR UPDATE", nativeId);
        if (rows.size() != 1) throw error("原模具签收记录不存在", 404);
        Map<String, Object> receipt = rows.get(0);
        long stageId = number(receipt, "stageId");
        int attempt = integer(receipt, "attemptNo");
        if (number(receipt, "receivedSets") != expectedQuantity || !booleanValue(receipt.get("appearancePassed"))
            || attempt != integer(receipt, "currentAttempt") || !"ACTIVE".equals(receipt.get("flowStatus"))
            || !"IN_PROGRESS".equals(receipt.get("stageStatus")) || !(receipt.get("currentStageId") instanceof Number)
            || number(receipt, "currentStageId") != stageId
            || Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM mes_stamping_batch"
                + " WHERE stage_id=? AND attempt_no=? AND next_stage_id IS NOT NULL)", Boolean.class, stageId, attempt))) {
            throw error("模具原签收已变化或该轮已有放行批次，不能更改原实收套数", 409);
        }
        jdbc.update("UPDATE mes_stamping_mould_receipt SET received_sets=? WHERE receipt_id=?", quantity, nativeId);
    }

    private static Map<String, Object> receiptResponse(long orderId, Map<String, Object> saved, String flag) {
        Map<String, Object> receipt = new LinkedHashMap<>();
        for (String key : new String[]{"receivedSets", "reason", "receivedAt"}) receipt.put(key, saved.get(key));
        receipt.put("appearancePassed", booleanValue(saved.get("appearancePassed")));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("workorderId", orderId);
        result.put("attemptNo", saved.get("attemptNo"));
        result.put(flag, true);
        result.put("mouldReceipt", receipt);
        return result;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, timeout = 30)
    public Map<String, Object> review(long orderId, ReviewInput input) {
        LoginUser actor = actor();
        if (input == null || input.attemptNo == null || input.attemptNo < 1
            || input.photoPass == null || input.quantityPass == null) {
            throw error("请完整填写照片、数量和当前工序轮次", 400);
        }
        String batchNo = requireBatchNo(input.batchNo);
        String reason = input.reason == null ? "" : input.reason.trim();
        if (reason.length() > 500 || reason.indexOf(0) >= 0) throw error("请填写 500 字以内的有效原因", 400);
        int expected = quantity(input.expected, 1, "应检数量必须为正整数");
        int actual = quantity(input.actual, 0, "实际数量必须为非负整数");
        if (input.quantityPass != (expected == actual)) throw error("数量结论与应检数、实际清点数不一致", 400);
        int shortage = Math.max(expected - actual, 0);
        if (!input.photoPass && reason.isEmpty()) throw error("请填写照片不合规的部位和原因", 400);
        if (!input.quantityPass && reason.isEmpty()) {
            reason = shortage > 0 ? "缺 " + shortage + " 件" : "多 " + (actual - expected) + " 件";
        }
        boolean approved = input.photoPass && input.quantityPass;

        lockFlow(actor, orderId);
        Map<String, Object> order = findOrder(actor, orderId);
        int attempt = integer(order, "attemptNo");
        requireAttempt(order, input.attemptNo);

        List<Map<String, Object>> records = batches(order);
        for (Map<String, Object> record : records) {
            if (!batchNo.equals(record.get("batchNo"))) continue;
            if (expected == integer(record, "expected") && actual == integer(record, "actual")
                && Objects.equals(input.photoPass, record.get("photoPass"))
                && Objects.equals(input.quantityPass, record.get("quantityPass"))
                && reason.equals(record.get("reason"))) {
                return detail(order, mouldPhotos(order), records);
            }
            throw error("此批次号已有审核结果，请刷新核对", 409);
        }
        if (!canWork(order)) throw error("订单当前未处于可操作的冲压品检工序", 409);
        if (!mouldReceived(order, records)) throw error("先确认模具实收套数及外观合格，再登记件数品检", 409);
        if (expected > remaining(order, records)) throw error("累计应检数量不能超过本订单的登记数量", 409);
        List<Map<String, Object>> upstream = mouldPhotos(order);
        requireMouldPhoto(order, upstream);

        long stageId = number(order, "stageId");
        QualityGate.requirePending(jdbc,stageId,batchNo,input.resumeCheckId);
        if (actual == 0) QualityGate.requireNoPending(jdbc,stageId,batchNo);
        if (!photos.hasReadableStampingInspectionPhoto(orderId, stageId, attempt, batchNo)) {
            throw error("请先拍照并上传本批次的冲压品检现场照片", 409);
        }
        long nextStageId = number(order, "nextStageId");
        String nextStageStatus = (String) order.get("nextStageStatus");
        if (approved && !("BLOCKED".equals(nextStageStatus) || "WAIT_RECEIVE".equals(nextStageStatus)
            || "IN_PROGRESS".equals(nextStageStatus))) {
            throw error("下一工序当前无法接收，请核对生产流转", 409);
        }
        if (approved && stageExceptions != null) {
            stageExceptions.assertSpecializedReleaseAllowed(orderId, stageId, attempt);
        }

        if (approved && actual == remaining(order, records)) QualityGate.requireClear(jdbc,stageId);
        if (actual > 0) {
            Map<String,Object> source = new LinkedHashMap<>();
            source.put("expected",expected);
            source.put("quantityPass",input.quantityPass);
            source.put("reason",reason);
            QualityGate.checkExisting(jdbc, stageId, batchNo, input.photoPass ? actual : 0,
                input.photoPass ? 0 : actual, true, source);
        }
        jdbc.update("INSERT INTO mes_stamping_batch(workorder_id,stage_id,attempt_no,batch_no,expected_quantity,"
            + " actual_quantity,photo_pass,quantity_pass,reason,shortage_quantity,reviewed_by,next_stage_id)"
            + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?)", orderId, stageId, attempt, batchNo, expected, actual,
            input.photoPass, input.quantityPass, reason, shortage, actor.getUserId(), approved ? nextStageId : null);

        String operation = UUID.randomUUID().toString();
        if ("WAIT_RECEIVE".equals(order.get("stageStatus"))) {
            jdbc.update("UPDATE badge_order_stage SET stage_status='IN_PROGRESS',received_at=NOW(),received_by=?,"
                + " updated_at=NOW() WHERE stage_id=?", actor.getUserId(), stageId);
            event(order, stageId, attempt, "RECEIVED_STARTED", "WAIT_RECEIVE", "IN_PROGRESS",
                actor.getUserId(), operation + ":start", "冲压开始按批品检");
        }
        String summary = "批次 " + batchNo + "，应检 " + expected + " 件，实点 " + actual + " 件";
        if (!reason.isEmpty()) summary += "，" + reason;
        event(order, stageId, attempt, approved ? "STAMPING_BATCH_APPROVED" : "STAMPING_BATCH_REJECTED",
            "IN_PROGRESS", "IN_PROGRESS", actor.getUserId(), operation, summary);

        long currentStageId = number(order, "currentStageId");
        if (approved) {
            long approvedQuantity = actual + records.stream().filter(row -> row.get("nextStageName") != null)
                .mapToLong(row -> number(row, "actual")).sum();
            boolean complete = approvedQuantity == integer(order, "quantity");
            boolean toPlating = "FORGEFLOW-N008".equals(order.get("nextStageCode"));
            if ((toPlating || complete) && ("BLOCKED".equals(nextStageStatus) || "WAIT_RECEIVE".equals(nextStageStatus))) {
                String status = toPlating ? "IN_PROGRESS" : "WAIT_RECEIVE";
                jdbc.update("UPDATE badge_order_stage SET stage_status=?,handed_off_at=NOW(),"
                    + " updated_at=NOW() WHERE stage_id=?", status, nextStageId);
                event(order, nextStageId, integer(order, "nextAttemptNo"), "HANDOFF_READY", nextStageStatus, status,
                    actor.getUserId(), operation + ":handoff", "品检已放行 " + (toPlating ? actual : approvedQuantity) + " 件");
            }
            if (complete) {
                jdbc.update("UPDATE badge_order_stage SET stage_status='DONE',completed_at=NOW(),completed_by=?,"
                    + " updated_at=NOW() WHERE stage_id=?", actor.getUserId(), stageId);
                event(order, stageId, attempt, "STAGE_COMPLETED", "IN_PROGRESS", "DONE", actor.getUserId(),
                    operation + ":complete", "全部品检通过，累计 " + approvedQuantity + " 件");
                currentStageId = nextStageId;
            }
        }
        jdbc.update("UPDATE badge_order_flow SET current_stage_id=?,version=version+1,updated_at=NOW()"
            + " WHERE flow_id=?", currentStageId, number(order, "flowId"));
        Map<String, Object> updated = findOrder(actor, orderId);
        return detail(updated, upstream, batches(updated));
    }

    private LoginUser actor() {
        LoginUser user = SecurityUtils.getLoginUser();
        if (user.getUser().isAdmin()) return user;
        if (user.getPermissions() == null || !user.getPermissions().contains(PERMISSION) || materialGroup(user) == null
            || jdbc.queryForObject("SELECT COUNT(*) FROM badge_user_department ud JOIN md_workshop d"
                + " ON d.workshop_id=ud.workshop_id WHERE ud.user_id=? AND d.workshop_code='FORGEFLOW-N005'"
                + " AND d.enable_flag='Y'", Integer.class, user.getUserId()) == 0) {
            throw error("需要冲压品检权限、材料组角色和冲压品检部门分配", 403);
        }
        return user;
    }

    private void lockFlow(LoginUser actor, long orderId) {
        List<Object> lockArgs = new ArrayList<>();
        lockArgs.add(orderId);
        String lockSql = "SELECT f.flow_id FROM badge_order_flow f WHERE f.workorder_id=?";
        if (!actor.getUser().isAdmin()) {
            lockSql += " AND EXISTS (SELECT 1 FROM mes_stamping_order a WHERE a.workorder_id=f.workorder_id"
                + " AND a.material_group=?)";
            lockArgs.add(materialGroup(actor));
        }
        if (jdbc.queryForList(lockSql + " FOR UPDATE", Long.class, lockArgs.toArray()).isEmpty())
            throw error("没有可核对的冲压订单", 404);
    }

    private String scope(LoginUser actor, List<Object> args, String exactSearch) {
        String sql = SCOPE + " AND (" + ORDINARY_VISIBILITY;
        if (exactSearch != null) {
            sql += " OR (" + ADJACENT_EXCEPTION + " AND (CAST(w.serial_no AS CHAR)=? OR w.design_no=?))";
            args.add(exactSearch);
            args.add(exactSearch);
        }
        sql += ")";
        if (actor.getUser().isAdmin()) return sql;
        args.add(materialGroup(actor));
        args.add(actor.getUserId());
        return sql + " AND a.material_group=? AND EXISTS (SELECT 1 FROM badge_user_department ud"
            + " WHERE ud.user_id=? AND ud.workshop_id=s.workshop_id)";
    }

    public static String materialGroup(LoginUser actor) {
        if (actor.getUser().isAdmin() || actor.getUser().getRoles() == null) return null;
        String assigned = null;
        for (SysRole role : actor.getUser().getRoles()) {
            if (role == null || !"0".equals(role.getStatus()) || "2".equals(role.getDelFlag())) continue;
            String group = groupForRole(role);
            if (group == null) continue;
            if (assigned != null && !assigned.equals(group))
                throw error("冲压账号分配了多个材料组，请联系管理员核对", 403);
            assigned = group;
        }
        return assigned;
    }

    public static boolean stampingRoleAccount(LoginUser actor) {
        return !actor.getUser().isAdmin() && actor.getUser().getRoles() != null
            && actor.getUser().getRoles().stream().anyMatch(role -> groupForRole(role) != null);
    }

    private static String groupForRole(SysRole role) {
        if (role == null) return null;
        switch (Objects.toString(role.getRoleKey(), "")) {
            case "stamping_operator": return "IRON";
            case "stamping_alloy_operator": return "ALLOY";
            case "stamping_other_operator": return "OTHER";
            default: return null;
        }
    }

    private Map<String, Object> findOrder(LoginUser actor, long orderId) {
        List<Map<String, Object>> matches = orderRows(actor, orderId);
        if (matches.size() != 1) throw error("没有可核对的冲压订单", 404);
        return matches.get(0);
    }

    private List<Map<String, Object>> orderRows(LoginUser actor, long orderId) {
        List<Object> args = new ArrayList<>();
        String sql = scope(actor, args, null);
        args.add(orderId);
        return jdbc.queryForList(sql + " AND w.workorder_id=?", args.toArray());
    }

    private List<Map<String, Object>> mouldPhotos(Map<String, Object> order) {
        if (order.get("mouldStageId") == null) return Collections.emptyList();
        long orderId = number(order, "workorderId");
        List<Map<String, Object>> upstream = photos.mouldPhotos(orderId,
            number(order, "mouldStageId"), integer(order, "mouldAttemptNo"));
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> photo : upstream) {
            Object mime = photo.get("mimeType");
            if (!"image/jpeg".equals(mime) && !"image/png".equals(mime)) continue;
            String photoId = Objects.toString(photo.get("photoId"));
            Map<String, Object> visible = new LinkedHashMap<>();
            visible.put("photoId", photoId);
            visible.put("contentUrl", "/mes/stamping/orders/" + orderId + "/photos/" + photoId);
            result.add(visible);
        }
        return result;
    }

    private void requireMouldPhoto(Map<String, Object> order, List<Map<String, Object>> upstream) {
        if (order.get("mouldStageId") == null) return;
        for (Map<String, Object> photo : upstream) {
            try {
                photos.mouldPhotoContent(number(order, "workorderId"), number(order, "mouldStageId"),
                    integer(order, "mouldAttemptNo"), Long.parseLong((String) photo.get("photoId")));
                return;
            } catch (ServiceException unavailable) {
                // A damaged or removed image does not invalidate other images from the same attempt.
            }
        }
        throw error("上道刻模工序没有可读取的实物照片，请核对原始证据", 409);
    }

    private List<Map<String, Object>> batches(Map<String, Object> order) {
        long orderId = number(order, "workorderId"), stageId = number(order, "stageId");
        int attempt = integer(order, "attemptNo");
        List<Map<String, Object>> result = jdbc.queryForList("SELECT b.batch_no AS batchNo,"
            + " b.expected_quantity AS expected, b.actual_quantity AS actual, b.photo_pass AS photoPass,"
            + " b.quantity_pass AS quantityPass, b.reason, b.shortage_quantity AS shortage,"
            + " GREATEST(b.actual_quantity-b.expected_quantity,0) AS excess,"
            + " n.workshop_name_snapshot AS nextStageName"
            + " FROM mes_stamping_batch b LEFT JOIN badge_order_stage n ON n.stage_id=b.next_stage_id"
            + " WHERE b.workorder_id=? AND b.stage_id=? AND b.attempt_no=? ORDER BY b.batch_id",
            orderId, stageId, attempt);
        if (result.isEmpty()) return result;
        Map<String, List<Map<String, Object>>> evidenceByBatch = new LinkedHashMap<>();
        for (Map<String, Object> photo : photos.stampingInspectionPhotos(orderId, stageId, attempt, null)) {
            evidenceByBatch.computeIfAbsent((String)photo.get("batchNo"), key -> new ArrayList<>()).add(photo);
        }
        for (Map<String, Object> batch : result) {
            batch.put("photoPass", booleanValue(batch.get("photoPass")));
            batch.put("quantityPass", booleanValue(batch.get("quantityPass")));
            batch.put("photos", evidenceByBatch.getOrDefault(batch.get("batchNo"), Collections.emptyList()));
        }
        return result;
    }

    private Map<String, Object> detail(Map<String, Object> order, List<Map<String, Object>> upstream,
                                        List<Map<String, Object>> batches) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (String key : new String[]{"workorderId", "serialNo", "designNo", "material", "materialGroup", "quantity",
            "stageId", "attemptNo", "stageStatus", "nextStageName"}) result.put(key, order.get(key));
        int remaining = remaining(order, batches);
        boolean received = mouldReceived(order, batches);
        result.put("remainingExpected", remaining);
        result.put("mouldReceipt", mouldReceipt(order));
        result.put("mouldReceived", received);
        result.put("mouldReceiptLegacy", received && order.get("mouldReceiptId") == null);
        result.put("canReceiveMould", canWork(order) && !received);
        result.put("canReview", canWork(order) && received && remaining > 0);
        result.put("canExceptionIntake", booleanValue(order.get("adjacentException")));
        if (canWork(order) && !received) {
            result.put("reviewBlockedReason", order.get("mouldReceiptId") == null ? "先确认模具实收套数及外观"
                : "模具外观核验未通过，复检合格后再登记件数品检");
        }
        result.put("photos", upstream);
        result.put("batches", batches);
        return result;
    }

    private static boolean mouldReceived(Map<String, Object> order, List<Map<String, Object>> batches) {
        // Older rounds already in piece-count inspection retain their recorded progress.
        return booleanValue(order.get("mouldAppearancePassed")) || !batches.isEmpty();
    }


    private static Map<String, Object> mouldReceipt(Map<String, Object> order) {
        if (order.get("mouldReceiptId") == null) return null;
        Map<String, Object> receipt = new LinkedHashMap<>();
        receipt.put("receiptId", order.get("mouldReceiptId"));
        receipt.put("receivedSets", order.get("mouldReceivedSets"));
        receipt.put("appearancePassed", booleanValue(order.get("mouldAppearancePassed")));
        receipt.put("reason", order.get("mouldReceiptReason"));
        receipt.put("receivedAt", order.get("mouldReceivedAt"));
        return receipt;
    }

    private static boolean isCurrent(Map<String, Object> order) {
        return "ACTIVE".equals(order.get("flowStatus")) && order.get("currentStageId") instanceof Number
            && number(order, "currentStageId") == number(order, "stageId")
            && ("WAIT_RECEIVE".equals(order.get("stageStatus")) || "IN_PROGRESS".equals(order.get("stageStatus")));
    }

    private static boolean canWork(Map<String, Object> order) {
        return isCurrent(order) || booleanValue(order.get("lateNativeRelease"));
    }

    private static void requireAttempt(Map<String, Object> order, int attempt) {
        if (attempt != integer(order, "attemptNo"))
            throw error("冲压工序轮次已变化，请刷新后重试", 409);
    }

    private static String requireBatchNo(String batchNo) {
        String batch = batchNo == null ? "" : batchNo.trim();
        if (batch.isEmpty() || batch.length() > 64 || batch.chars().anyMatch(Character::isISOControl)) {
            throw error("请填写不超过 64 字的有效批次号", 400);
        }
        return batch;
    }

    private static int remaining(Map<String, Object> order, List<Map<String, Object>> batches) {
        long registered = batches.stream()
            .filter(row -> !"multi-v1".equals(order.get("routeVersion")) || row.get("nextStageName") != null)
            .mapToLong(row -> number(row, "expected")).sum();
        return (int) Math.max(0, integer(order, "quantity") - registered);
    }

    private void event(Map<String, Object> order, long stageId, int attempt, String type, String from, String to,
                       Long actor, String operation, String remark) {
        jdbc.update("INSERT INTO badge_order_flow_event(flow_id,workorder_id,stage_id,event_type,attempt_no,"
            + " from_status,to_status,actor_user_id,actor_workshop_id,remark,operation_id,source,created_at)"
            + " VALUES (?,?,?,?,?,?,?,?,?,?,?,'AUTHENTICATED_API',NOW())", number(order, "flowId"),
            number(order, "workorderId"), stageId, type, attempt, from, to, actor,
            number(order, "workshopId"), remark, operation);
    }

    private static int quantity(BigDecimal value, int min, String message) {
        if (value != null) {
            try {
                int result = value.intValueExact();
                if (result >= min) return result;
            } catch (ArithmeticException ignored) {
                // Fractions and values outside the supported integer range are rejected below.
            }
        }
        throw error(message, 400);
    }

    private static boolean booleanValue(Object value) {
        return Boolean.TRUE.equals(value) || (value instanceof Number && ((Number) value).intValue() == 1);
    }

    private static int integer(Map<String, Object> row, String key) {
        return ((Number) row.get(key)).intValue();
    }

    private static long number(Map<String, Object> row, String key) {
        return ((Number) row.get(key)).longValue();
    }

    private static ServiceException error(String message, int status) {
        return new ServiceException(message, status);
    }

    public static class ReviewInput {
        public String batchNo;
        public Long resumeCheckId;
        public Integer attemptNo;
        public BigDecimal expected;
        public BigDecimal actual;
        public Boolean photoPass;
        public Boolean quantityPass;
        public String reason;
    }

    public static class MouldReceiptInput {
        public String operationId;
        public Integer attemptNo;
        public BigDecimal receivedSets;
        public Boolean appearancePassed;
        public String reason;
    }
}
