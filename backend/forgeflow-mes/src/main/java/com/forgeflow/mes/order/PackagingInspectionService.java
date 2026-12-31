package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.order.boxing.PackingTotals;
import com.forgeflow.mes.order.quality.QualityGate;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.badge.service.BadgeFlowActionService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Service
public class PackagingInspectionService {
    private static final String PERMISSION = "mes:packaging-qc:work";
    private static final String LATE_PACKAGING = "(f.flow_status='ACTIVE' AND f.current_stage_id=n.stage_id"
        + " AND n.workshop_code_snapshot='FORGEFLOW-N021' AND n.stage_status='IN_PROGRESS' AND s.stage_status='IN_PROGRESS'"
        + " AND EXISTS(SELECT 1 FROM mes_stage_exception_case x WHERE x.workorder_id=w.workorder_id"
        + " AND x.kind='EXCEPTION' AND x.source_stage_id=s.stage_id AND x.source_attempt_no=s.attempt_no"
        + " AND x.target_stage_id=n.stage_id AND x.target_attempt_no=n.attempt_no"
        + " AND x.status IN ('PENDING','APPROVED','REJECTED')))";
    private static final String ADJACENT_SEARCH = "(w.serial_no=? AND f.flow_status='ACTIVE' AND f.current_stage_id=p.stage_id"
        + " AND p.stage_status='IN_PROGRESS' AND s.stage_status='BLOCKED'"
        + " AND (EXISTS(SELECT 1 FROM sys_config cfg WHERE cfg.config_key='forgeflow.flow.stageHandoffs.enabled'"
        + " AND LOWER(TRIM(cfg.config_value))='true') OR EXISTS(SELECT 1 FROM mes_stage_exception_trial e"
        + " WHERE e.workorder_id=w.workorder_id)))";
    private static final String SCOPE = "SELECT w.workorder_id AS workorderId,w.serial_no AS serialNo,"
        + " w.design_no AS designNo,w.packaging_requirements AS packagingRequirements,w.accessory_requirements AS accessoryRequirements,w.quantity,"
        + " f.flow_status AS flowStatus,f.current_stage_id AS currentStageId,f.version,"
        + " s.stage_id AS stageId,s.attempt_no AS attemptNo,s.stage_status AS stageStatus,"
        + " p.workshop_name_snapshot AS previousStageName,p.stage_status AS previousStageStatus,"
        + " p.workshop_code_snapshot AS previousStageCode,"
        + " n.stage_id AS nextStageId,n.workshop_name_snapshot AS nextStageName,"+LATE_PACKAGING+" AS latePackaging"
        + " FROM badge_order_stage s JOIN badge_order_flow f ON f.flow_id=s.flow_id"
        + " JOIN pro_workorder w ON w.workorder_id=f.workorder_id AND w.workorder_id=s.workorder_id"
        + " JOIN md_workshop d ON d.workshop_id=s.workshop_id AND d.workshop_code='FORGEFLOW-N020' AND d.enable_flag='Y'"
        + " LEFT JOIN badge_order_stage p ON p.flow_id=f.flow_id AND p.seq_no=(SELECT MAX(t.seq_no)"
        + " FROM badge_order_stage t WHERE t.flow_id=s.flow_id AND t.seq_no>0 AND t.seq_no<s.seq_no"
        + " AND t.stage_status<>'SKIPPED' AND t.workshop_name_snapshot NOT IN ('待接单','圆模比对','圆模对比'))"
        + " LEFT JOIN badge_order_stage n ON n.flow_id=f.flow_id AND n.seq_no=(SELECT MIN(t.seq_no)"
        + " FROM badge_order_stage t WHERE t.flow_id=s.flow_id AND t.seq_no>s.seq_no)"
        + " WHERE s.seq_no>0 AND s.workshop_code_snapshot='FORGEFLOW-N020' AND w.status<>'CANCELED'"
        + " AND f.flow_status<>'CANCELED' AND COALESCE(w.parent_id,0)=0";
    private static final String WORK_QUEUE = "(f.flow_status='ACTIVE' AND f.current_stage_id=s.stage_id"
        + " AND s.stage_status IN ('WAIT_RECEIVE','IN_PROGRESS'))"
        + " OR (s.stage_status='DONE' AND EXISTS (SELECT 1 FROM mes_packaging_qc_batch b"
        + " WHERE b.stage_id=s.stage_id AND b.attempt_no=s.attempt_no)) OR " + LATE_PACKAGING;

    private final JdbcTemplate jdbc;
    private final OrderArtworkService artwork;
    private final BadgeFlowActionService flow;
    private final CommercePhotos evidence;
    @Autowired(required=false)
    private StageExceptionService stageExceptions;

    public PackagingInspectionService(JdbcTemplate jdbc, OrderArtworkService artwork, BadgeFlowActionService flow, CommercePhotos evidence) {
        this.jdbc = jdbc;
        this.artwork = artwork;
        this.flow = flow;
        this.evidence = evidence;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<Map<String, Object>> orders(String search) {
        return orders(search, BusinessDateRange.parse(null, null));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<Map<String, Object>> orders(String search, BusinessDateRange range) {
        LoginUser actor = actor();
        String query = search == null ? "" : search.trim();
        if (query.length() > 80) throw error("查询内容最多 80 字", 400);
        List<Object> args = new ArrayList<>();
        Long exactSerial = query.matches("[0-9]{1,18}") ? Long.valueOf(query) : null;
        String sql = scope(actor, args, exactSerial);
        if (!query.isEmpty()) {
            String pattern = "%" + query.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
            sql += " AND (CAST(w.serial_no AS CHAR) LIKE ? ESCAPE '!' OR w.design_no LIKE ? ESCAPE '!')";
            args.add(pattern);
            args.add(pattern);
        }
        sql += range.stageArrivals("s", args);
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> order : jdbc.queryForList(sql + " ORDER BY w.serial_no,w.workorder_id", args.toArray())) {
            result.add(detail(order, batches(order)));
        }
        return result;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public OrderArtworkService.Content photo(long orderId, long photoId) {
        find(actor(), orderId);
        return artwork.shippingArtwork(orderId, photoId, true);
    }

    public Map<String,Object> box(long orderId, BoxInput input) {
        LoginUser actor = actor();
        if (input==null || input.attemptNo==null || input.attemptNo<1 || input.version==null || input.version<0)
            throw error("请核对包装轮次和工单版本",400);
        return flow.shippingTransaction(orderId, context -> {
            Map<String,Object> order = find(actor,orderId);
            if (input.attemptNo!=number(order,"attemptNo")) throw error("包装轮次已变化，请刷新后核对",409);
            PackingTotals.box(jdbc,orderId,actor.getUserId(),input.attemptNo,input.version,input.operationId);
            Map<String,Object> updated = find(actor,orderId);
            return detail(updated,batches(updated));
        });
    }

    /** Existing completed attempts may add their missing evidence without repeating an inspection. */
    public Map<String,Object> addFinalPhoto(long orderId, int attempt, long version, long photoId) {
        LoginUser actor = actor();
        requireFinalPhoto(true,photoId);
        return flow.shippingTransaction(orderId, context -> {
            Map<String,Object> order = find(actor,orderId);
            if (attempt!=number(order,"attemptNo")) throw error("包装轮次已变化，请刷新后核对",409);
            long stage = number(order,"stageId");
            Map<String,Object> totals = PackingTotals.read(jdbc,orderId);
            if (Objects.equals(photoId,totals.get("finalPhotoId")) && Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM mes_commerce_photo WHERE photo_id=? AND created_by=? AND version=?)",
                Boolean.class,photoId,actor.getUserId(),version))) return detail(order,batches(order));
            requireVersion(order,version);
            if (isCurrent(order) && "IN_PROGRESS".equals(order.get("stageStatus"))) {
                LotPacking lots=LotPacking.read(jdbc,orderId,stage,attempt);
                if(lots!=null) {
                    if (stageExceptions!=null) stageExceptions.assertSpecializedReleaseAllowed(orderId,stage,attempt);
                    QualityGate.requireClear(jdbc,stage);
                    String operation=lots.release(jdbc,evidence,orderId,orderCount(order),actor.getUserId(),
                        number(order,"nextStageId"),version,photoId);
                    context.recordPackagingReview(stage,operation,true,true,"本轮批次已终检，按实物合格数量包装并留存成品照片");
                    Map<String,Object> updated=find(actor,orderId);
                    return detail(updated,batches(updated));
                }
            }
            if (!Boolean.TRUE.equals(totals.get("canAddFinalPhoto")))
                throw error(totals.get("finalPhotoId")!=null ? "本轮已留存成品照片，请勿重复上传" : (String)totals.get("boxBlockedReason"),409);
            Map<String,Object> batch = jdbc.queryForMap("SELECT b.batch_id,COALESCE(p.batch_no,b.batch_no) AS batchNo"
                + " FROM mes_packaging_qc_batch b LEFT JOIN mes_packaging_qc_batch p ON p.batch_id=b.source_batch_id"
                + " WHERE b.workorder_id=? AND b.stage_id=? AND b.attempt_no=? AND b.photo_pass=1 AND b.quantity_pass=1"
                + " ORDER BY b.batch_id DESC LIMIT 1 FOR UPDATE",orderId,stage,attempt);
            evidence.bind(orderId,stage,attempt,"PACKAGING",photoId,(String)batch.get("batchNo"));
            if (jdbc.update("UPDATE mes_packaging_qc_batch SET final_photo_id=? WHERE batch_id=? AND final_photo_id IS NULL",
                photoId,batch.get("batch_id"))!=1) throw error("本轮已有成品照片，请刷新后核对",409);
            jdbc.update("UPDATE badge_order_flow SET version=version+1,updated_at=NOW() WHERE workorder_id=?",orderId);
            Map<String,Object> updated = find(actor,orderId);
            return detail(updated,batches(updated));
        });
    }

    private static void requireVersion(Map<String,Object> order, Long version) {
        if (version==null || version<0) throw error("请刷新后核对工单版本",400);
        if (version!=number(order,"version")) throw error("工单已变化，请刷新后重新核对本批件数",409);
    }

    static void requireFinalPhoto(boolean finished, Long photoId) {
        if (finished && (photoId==null || photoId<1)) throw error("请包装品检人员上传最终成品照片后再放行",400);
        if (!finished && photoId!=null) throw error("本轮尚未完成终检，请在最后一批放行时提交成品照片",409);
    }

    public Map<String, Object> review(long orderId, ReviewInput input) {
        LoginUser actor = actor();
        if (input == null || input.attemptNo == null || input.attemptNo < 1) throw error("请核对工序轮次", 400);
        String batchNo = input.batchNo == null ? "" : input.batchNo.trim();
        if (batchNo.isEmpty() || batchNo.length() > 64 || batchNo.startsWith("QC-RELEASE-")
                || batchNo.chars().anyMatch(Character::isISOControl))
            throw error("请填写不超过 64 字的有效批次号", 400);
        if (Boolean.TRUE.equals(input.releaseRecheck)) return releaseRecheck(orderId, actor, input, batchNo);
        if (input.photoPass == null || input.quantityPass == null)
            throw error("请核对实物包装和数量，完成两项判定后再保存", 400);
        int expected = count(input.expected);
        int actual = count(input.actual);
        if (expected < 1 || actual < 0) throw error("应检数量必须为正整数，实检数量必须为非负整数", 400);
        if (input.quantityPass != (expected == actual)) throw error("数量判定与应检数、实际清点数不一致", 400);
        int rejected = rejected(input, actual);
        int approved = input.quantityPass ? actual - rejected : 0;
        String reason = reviewReason(input, expected, actual);

        return flow.shippingTransaction(orderId, context -> {
            Map<String, Object> order = find(actor, orderId);
            if (input.attemptNo != number(order, "attemptNo")) throw error("工序轮次已变化，请刷新后重试", 409);
            LotPacking.requireManualReview(jdbc,orderId);
            List<Map<String, Object>> records = batches(order);
            for (Map<String, Object> record : records) {
                if (!batchNo.equals(record.get("batchNo"))) continue;
                if (Objects.equals(actor.getUserId(), number(record, "reviewedBy"))
                    && number(record, "expected") == expected && number(record, "actual") == actual
                    && number(record, "rejected") == rejected
                    && input.photoPass.equals(record.get("photoPass")) && input.quantityPass.equals(record.get("quantityPass"))
                    && reason.equals(record.get("reason")) && Objects.equals(input.version,record.get("reviewVersion"))
                    && Objects.equals(input.photoId,record.get("reviewPhotoId"))) return detail(order, records);
                throw error("此批次号已有审核结果，请刷新核对", 409);
            }
            if (!canWork(order)) throw error("订单当前未处于包装品检工序", 409);
            requireVersion(order,input.version);
            int remaining = remaining(order, records);
            Long receipt = receipt(order);
            String blocked = blockedReason(order, remaining, receipt);
            if (!blocked.isEmpty()) throw error(blocked, 409);
            if (expected > remaining) throw error("本单还需品检 " + remaining + " 件，请核对本批应检数", 409);

            boolean finished = approved == remaining;
            long stageId = number(order, "stageId");
            QualityGate.requirePending(jdbc, stageId, batchNo, input.resumeCheckId);
            if (actual == 0) QualityGate.requireNoPending(jdbc, stageId, batchNo);
            if (finished) QualityGate.requireClear(jdbc,stageId);
            int initial = availableInitial(remaining, records);
            if (expected > initial) throw error("还可初检 " + initial + " 件。返工件请在原批次复检通过后确认放行", 409);
            long pending = jdbc.queryForObject("SELECT COALESCE(SUM(quantity),0) FROM mes_quality_check"
                + " WHERE stage_id=? AND attempt_no=? AND origin='PENDING' AND batch_key<>BINARY ?",
                Long.class, stageId, input.attemptNo, batchNo);
            if (pending > initial - expected)
                throw error("本单还有 " + pending + " 件待提交原表，请在质量中心核对原批次并续交，或请主管核实后撤销", 409);
            if (input.quantityPass) requireReceipt(order, remaining, receipt, actual);
            requireFinalPhoto(finished,input.photoId);
            if (actual > 0) {
                Map<String,Object> source = new LinkedHashMap<>();
                source.put("expected", expected);
                source.put("quantityPass", input.quantityPass);
                source.put("reason", reason);
                QualityGate.checkExisting(jdbc, stageId, batchNo, actual - rejected, rejected, false, source);
            }
            if (finished) evidence.bind(orderId,stageId,input.attemptNo,"PACKAGING",input.photoId,batchNo);
            jdbc.update("INSERT INTO mes_packaging_qc_batch(workorder_id,stage_id,attempt_no,batch_no,expected_quantity,"
                + "actual_quantity,photo_pass,quantity_pass,reason,reviewed_by,next_stage_id,rejected_quantity,final_photo_id,review_version)"
                + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                orderId, stageId, input.attemptNo, batchNo, expected, actual, input.photoPass, input.quantityPass,
                reason, actor.getUserId(), finished ? order.get("nextStageId") : null, rejected,input.photoId,input.version);
            if (rejected > 0 && approved > 0) {
                long source = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
                recordRelease(order, source, "INITIAL", approved, actor, null);
            }

            String summary = "批次 " + batchNo + "，应检 " + expected + " 件，实点 " + actual + " 件";
            if (rejected > 0) summary += "，不良 " + rejected + " 件，放行 " + approved + " 件";
            if (!reason.isEmpty()) summary += "，" + reason;
            context.recordPackagingReview(stageId, UUID.randomUUID().toString(), approved > 0, finished, summary);
            Map<String, Object> updated = find(actor, orderId);
            return detail(updated, batches(updated));
        });
    }

    static int rejected(ReviewInput input, int actual) {
        int rejected = input.rejected == null ? (input.photoPass ? 0 : actual) : count(input.rejected);
        if (rejected < 0 || rejected > actual || input.photoPass && rejected != 0
                || !input.photoPass && actual > 0 && rejected == 0)
            throw error("不良件数须与实物包装判定一致，且不能超过实际清点数", 400);
        return rejected;
    }

    private Map<String,Object> releaseRecheck(long orderId, LoginUser actor, ReviewInput input, String batchNo) {
        if (input.resumeCheckId != null || input.expected != null || input.actual != null || input.photoPass != null || input.quantityPass != null
                || input.rejected != null || input.reason != null) throw error("复检放行请按原批次确认，不能改填数量或判定", 400);
        return flow.shippingTransaction(orderId, context -> {
            Map<String,Object> order = find(actor, orderId);
            if (input.attemptNo != number(order, "attemptNo")) throw error("工序轮次已变化，请刷新后重试", 409);
            LotPacking.requireManualReview(jdbc,orderId);
            List<Map<String,Object>> records = batches(order);
            Map<String,Object> original = records.stream().filter(b -> batchNo.equals(b.get("batchNo"))).findFirst()
                .orElseThrow(() -> error("未找到本轮原包装批次，请刷新核对", 409));
            if (original.get("releasedBy") != null) {
                if (Objects.equals(actor.getUserId(), number(original,"releasedBy"))
                    && Objects.equals(input.version,original.get("releaseVersion"))
                    && Objects.equals(input.photoId,original.get("releasePhotoId"))) return detail(order, records);
                throw error("该批次复检件已由其他人员放行，请刷新核对", 409);
            }
            if (!canWork(order)) throw error("订单当前未处于包装品检工序", 409);
            requireVersion(order,input.version);
            int remaining = remaining(order, records);
            int quantity = Math.toIntExact(number(original, "readyToRelease"));
            Long receipt = receipt(order);
            String blocked = blockedReason(order, remaining, receipt);
            if (!blocked.isEmpty()) throw error(blocked, 409);
            if (quantity < 1 || quantity > remaining) throw error("请先核对原批数量、照片并在质量中心完成返工和复检", 409);
            requireReceipt(order, remaining, receipt, quantity);
            long stage = number(order, "stageId");
            boolean finished = quantity == remaining;
            if (finished) QualityGate.requireClear(jdbc, stage);
            requireFinalPhoto(finished,input.photoId);
            if (finished) evidence.bind(orderId,stage,input.attemptNo,"PACKAGING",input.photoId,batchNo);
            recordRelease(order, number(original, "batchId"), "RECHECK", quantity, actor, input.photoId);
            context.recordPackagingReview(stage, UUID.randomUUID().toString(), true, finished,
                "原批次 " + batchNo + "，复检合格，确认放行 " + quantity + " 件");
            Map<String,Object> updated = find(actor, orderId);
            return detail(updated, batches(updated));
        });
    }

    private static void requireReceipt(Map<String,Object> order, int remaining, Long receipt, int quantity) {
        long already = orderCount(order) - remaining;
        if (receipt != null && already + quantity > receipt) {
            long available = receipt - already;
            throw error("本轮实收还可放行 " + available + " 件，本批差 " + (quantity - available)
                + " 件。请核对本批应检数，收到余件后在「异常收货」登记", 409);
        }
    }

    // Existing production totals and receipt corrections count approved rows. Never overwrite a failed inspection.
    private void recordRelease(Map<String,Object> order, long source, String kind, int quantity, LoginUser actor, Long photoId) {
        jdbc.update("INSERT INTO mes_packaging_qc_batch(workorder_id,stage_id,attempt_no,batch_no,expected_quantity,"
            + "actual_quantity,photo_pass,quantity_pass,reason,reviewed_by,next_stage_id,source_batch_id,release_kind,final_photo_id,review_version)"
            + " VALUES (?,?,?,?,?,?,1,1,'',?,?,?,?,?,?)", order.get("workorderId"), order.get("stageId"), order.get("attemptNo"),
            "QC-RELEASE-" + UUID.randomUUID(), quantity, quantity, actor.getUserId(), photoId!=null ? order.get("nextStageId") : null,
            source, kind, photoId, order.get("version"));
    }

    private static String reviewReason(ReviewInput input, int expected, int actual) {
        String reason = input.reason == null ? "" : input.reason.trim();
        if (reason.length() > 500 || reason.indexOf(0) >= 0) throw error("请填写 500 字以内的有效原因", 400);
        if (!input.photoPass && reason.isEmpty()) throw error("请填写包装不合格的部位和原因", 400);
        if (!input.quantityPass && reason.isEmpty())
            return actual < expected ? "缺 " + (expected - actual) + " 件" : "多 " + (actual - expected) + " 件";
        return reason;
    }

    private LoginUser actor() {
        LoginUser user = SecurityUtils.getLoginUser();
        if (user.getUser().isAdmin()) return user;
        if (user.getPermissions() == null || !user.getPermissions().contains(PERMISSION)
            || !Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM badge_user_department ud"
                + " JOIN md_workshop d ON d.workshop_id=ud.workshop_id WHERE ud.user_id=?"
                + " AND d.workshop_code='FORGEFLOW-N020' AND d.enable_flag='Y')", Boolean.class, user.getUserId()))) {
            throw error("需要包装质检权限和包装品检部门分配", 403);
        }
        return user;
    }

    private static String scope(LoginUser actor, List<Object> args, Long exactSerial) {
        String candidates = SCOPE + " AND (" + WORK_QUEUE;
        if (exactSerial != null) {
            candidates += " OR " + ADJACENT_SEARCH;
            args.add(exactSerial);
        }
        candidates += ")";
        if (actor.getUser().isAdmin()) return candidates;
        args.add(actor.getUserId());
        return candidates + " AND EXISTS (SELECT 1 FROM badge_user_department ud"
            + " WHERE ud.user_id=? AND ud.workshop_id=s.workshop_id)";
    }

    private Map<String, Object> find(LoginUser actor, long orderId) {
        List<Object> args = new ArrayList<>();
        String sql = scope(actor, args, null);
        args.add(orderId);
        List<Map<String, Object>> rows = jdbc.queryForList(sql + " AND w.workorder_id=?", args.toArray());
        if (rows.size() != 1) throw error("没有可核对的包装质检订单", 404);
        return rows.get(0);
    }

    private List<Map<String, Object>> orderArtworks(Map<String, Object> order) {
        List<Map<String, Object>> result = new ArrayList<>();
        if ("BLOCKED".equals(order.get("stageStatus"))) return result;
        long orderId = number(order, "workorderId");
        for (Long id : jdbc.queryForList("SELECT artwork_id FROM pro_workorder_artwork WHERE workorder_id=?"
                + " AND status='READY' AND mime_type IN ('image/jpeg','image/png') AND (caption IS NULL OR caption<>?)"
                + OrderArtworkService.CURRENT_ART
                + " ORDER BY sort_order,artwork_id", Long.class, orderId, "进度识别照片")) {
            Map<String, Object> visible = new LinkedHashMap<>();
            visible.put("photoId", id.toString());
            visible.put("contentUrl", "/mes/packaging-qc/orders/" + orderId + "/photos/" + id);
            result.add(visible);
        }
        return result;
    }

    private Long receipt(Map<String, Object> order) {
        if (stageExceptions == null || !canWork(order)) return null;
        return stageExceptions.exceptionReceiptQuantity(number(order, "workorderId"), number(order, "stageId"),
            (int) number(order, "attemptNo"));
    }

    private static String blockedReason(Map<String, Object> order, int remaining, Long receipt) {
        if (!canWork(order) && !"BLOCKED".equals(order.get("stageStatus"))) return "";
        if ("BLOCKED".equals(order.get("stageStatus")) || "IN_PROGRESS".equals(order.get("previousStageStatus"))) {
            if ("FORGEFLOW-N017".equals(order.get("previousStageCode")))
                return "印刷回还未完成，请印刷人员在「印刷订单」核对回厂件数并完成交接，再查找本单。";
            if (receipt == null)
                return "请联系" + order.get("previousStageName") + "人员核对交接，确认到货后再办理收货。";
        }
        int planned = orderCount(order);
        if (planned < 1) return "订单数量无效，请联系开单人员核对数量后刷新。";
        if (remaining > 0 && receipt != null && receipt <= planned - remaining)
            return "已登记实收 " + receipt + " 件，还差 " + (planned - receipt)
                + " 件。请与上道工序核对，收到余件后在「异常收货」登记。";
        return "";
    }

    private List<Map<String, Object>> batches(Map<String, Object> order) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT b.batch_id AS batchId,b.batch_no AS batchNo,b.expected_quantity AS expected,"
            + " b.actual_quantity AS actual,b.photo_pass AS photoPass,b.quantity_pass AS quantityPass,b.reason,"
            + " COALESCE(b.rejected_quantity,IF(b.photo_pass=1,0,b.actual_quantity)) AS rejected,"
            + " COALESCE(i.actual_quantity,IF(b.photo_pass=1 AND b.quantity_pass=1,b.actual_quantity,0)) AS initialReleased,"
            + " COALESCE(r.actual_quantity,0) AS recheckReleased,r.reviewed_by AS releasedBy,"
            + " b.review_version AS reviewVersion,b.final_photo_id AS reviewPhotoId,"
            + " r.review_version AS releaseVersion,r.final_photo_id AS releasePhotoId,"
            + " IF(q.id IS NOT NULL AND r.batch_id IS NULL,q.rejected,0) AS reworkReserved,"
            + " IF(r.batch_id IS NULL AND q.status='CLOSED' AND q.disposition='REWORK' AND q.photo_key<>'' AND q.photo_sha<>''"
            + " AND NOT EXISTS(SELECT 1 FROM mes_quality_check t WHERE t.check_key=q.check_key AND t.round_no>1"
            + " AND (t.status IN ('OPEN','REPAIRED') OR t.disposition='SCRAP' OR COALESCE(t.photo_key,'')=''"
            + " OR COALESCE(t.photo_sha,'')=''))"
            + " AND EXISTS(SELECT 1 FROM mes_quality_check t WHERE t.check_key=q.check_key AND t.round_no>1"
            + " AND t.origin='RECHECK' AND t.status='PASS' AND t.rejected=0 AND t.photo_key<>'' AND t.photo_sha<>'')"
            + " AND q.rejected=(SELECT SUM(t.quantity-t.rejected) FROM mes_quality_check t"
            + " WHERE t.check_key=q.check_key AND t.round_no>1 AND t.origin='RECHECK'"
            + " AND t.status IN ('CLOSED','PASS') AND t.photo_key<>'' AND t.photo_sha<>''),q.rejected,0) AS readyToRelease,"
            + " b.reviewed_by AS reviewedBy,GREATEST(b.expected_quantity-b.actual_quantity,0) AS shortage,"
            + " GREATEST(b.actual_quantity-b.expected_quantity,0) AS excess,n.workshop_name_snapshot AS nextStageName"
            + " FROM mes_packaging_qc_batch b"
            + " LEFT JOIN mes_packaging_qc_batch i ON i.source_batch_id=b.batch_id AND i.release_kind='INITIAL'"
            + " LEFT JOIN mes_packaging_qc_batch r ON r.source_batch_id=b.batch_id AND r.release_kind='RECHECK'"
            + " LEFT JOIN badge_order_stage n ON n.stage_id=COALESCE(r.next_stage_id,b.next_stage_id)"
            + " LEFT JOIN mes_quality_check q ON q.stage_id=b.stage_id AND q.attempt_no=b.attempt_no"
            + " AND q.batch_key=BINARY b.batch_no AND q.round_no=1 AND q.origin='NATIVE'"
            + " AND b.photo_pass=0 AND b.quantity_pass=1 AND q.quantity=b.actual_quantity"
            + " AND q.rejected=COALESCE(b.rejected_quantity,b.actual_quantity)"
            + " WHERE b.workorder_id=? AND b.stage_id=? AND b.attempt_no=? AND b.source_batch_id IS NULL ORDER BY b.batch_id",
            number(order, "workorderId"), number(order, "stageId"), number(order, "attemptNo"));
        for (Map<String, Object> row : rows) {
            row.put("photoPass", passed(row.get("photoPass")));
            row.put("quantityPass", passed(row.get("quantityPass")));
        }
        return rows;
    }

    private Map<String, Object> detail(Map<String, Object> order, List<Map<String, Object>> batches) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (String key : new String[]{"workorderId", "serialNo", "designNo", "packagingRequirements", "accessoryRequirements", "quantity","version",
            "stageId", "attemptNo", "stageStatus", "previousStageName", "nextStageName", "flowStatus"}) result.put(key, order.get(key));
        int remaining = remaining(order, batches);
        Long receipt = receipt(order);
        String blocked = blockedReason(order, remaining, receipt);
        result.put("receivedQuantity", receipt);
        result.put("remainingExpected", remaining);
        int initial = availableInitial(remaining, batches);
        result.put("remainingInitial", initial);
        result.put("canReview", canWork(order) && initial > 0 && blocked.isEmpty());
        if (canWork(order) && remaining > 0 && initial == 0 && blocked.isEmpty()) {
            boolean ready = batches.stream().anyMatch(row -> number(row, "readyToRelease") > 0);
            blocked = ready ? "本单初检已登记，请核对原批次并确认放行复检件。"
                            : "本单初检已登记。请责任岗位返工，原质检人员在「质量中心」复检后刷新。";
        }
        result.put("reviewBlockedReason", blocked);
        result.put("photos", orderArtworks(order));
        List<Map<String, Object>> history = new ArrayList<>();
        for (Map<String, Object> batch : batches) {
            Map<String, Object> visible = new LinkedHashMap<>(batch);
            visible.remove("reviewedBy");
            visible.remove("releasedBy");
            visible.remove("batchId");
            visible.keySet().removeAll(java.util.Arrays.asList("reviewVersion","reviewPhotoId","releaseVersion","releasePhotoId"));
            long quantity = number(batch, "readyToRelease");
            if (!canWork(order) || remaining == 0) visible.put("readyToRelease", 0);
            else if (quantity > 0) {
                String reason = "";
                if (quantity > remaining) reason = "本轮可放行数量已变化，请刷新核对。";
                else if (receipt != null && receipt - (orderCount(order) - remaining) < quantity)
                    reason = "实收还不足以放行本批，请核对到货并在「异常收货」登记。";
                else reason = blockedReason(order, remaining, receipt);
                visible.put("releaseBlockedReason", reason);
            }
            history.add(visible);
        }
        result.put("batches", history);
        if ("DONE".equals(order.get("stageStatus"))) {
            result.putAll(PackingTotals.read(jdbc,number(order,"workorderId")));
        } else {
            result.put("qualifiedQuantity",batches.stream().mapToLong(b -> number(b,"initialReleased")+number(b,"recheckReleased")).sum());
            result.put("boxedQuantity",0L);
            result.put("spareQuantity",0L);
            result.put("canBox",false);
            result.put("canAddFinalPhoto",false);
            result.put("boxes",java.util.Collections.emptyList());
            result.put("boxBlockedReason","请包装品检人员先完成本轮终检");
            LotPacking lots=LotPacking.read(jdbc,number(order,"workorderId"),number(order,"stageId"),(int)number(order,"attemptNo"));
            if(lots!=null) lots.preview(result,orderCount(order),isCurrent(order) && "IN_PROGRESS".equals(order.get("stageStatus")));
        }
        return result;
    }

    private static boolean isCurrent(Map<String, Object> order) {
        return "ACTIVE".equals(order.get("flowStatus")) && order.get("currentStageId") != null
            && number(order, "currentStageId") == number(order, "stageId")
            && ("WAIT_RECEIVE".equals(order.get("stageStatus")) || "IN_PROGRESS".equals(order.get("stageStatus")));
    }

    private static boolean canWork(Map<String, Object> order) {
        return isCurrent(order) || passed(order.get("latePackaging"));
    }

    private static int remaining(Map<String, Object> order, List<Map<String, Object>> batches) {
        long approved = batches.stream().mapToLong(row -> number(row, "initialReleased") + number(row, "recheckReleased")).sum();
        return (int) Math.max(0, orderCount(order) - approved);
    }

    private static int availableInitial(int remaining, List<Map<String,Object>> batches) {
        return (int) Math.max(0, remaining - batches.stream().mapToLong(row -> number(row, "reworkReserved")).sum());
    }

    private static int orderCount(Map<String, Object> order) {
        Object quantity = order.get("quantity");
        return quantity == null ? -1 : count(new BigDecimal(quantity.toString()));
    }

    private static int count(BigDecimal value) {
        if (value == null) return -1;
        try {
            return value.intValueExact();
        } catch (ArithmeticException invalid) {
            return -1;
        }
    }

    private static long number(Map<String, Object> row, String key) {
        return ((Number) row.get(key)).longValue();
    }

    private static boolean passed(Object value) {
        return Boolean.TRUE.equals(value) || (value instanceof Number && ((Number) value).intValue() == 1);
    }

    private static ServiceException error(String message, int status) {
        return new ServiceException(message, status);
    }

    public static class BoxInput {
        public Integer attemptNo;
        public Long version;
        public String operationId;
    }

    public static class ReviewInput {
        public Long version;
        public Long photoId;
        public String batchNo;
        public Integer attemptNo;
        public BigDecimal expected;
        public BigDecimal actual;
        public Boolean photoPass;
        public Boolean quantityPass;
        public BigDecimal rejected;
        public Boolean releaseRecheck;
        public Long resumeCheckId;
        public String reason;
    }
}
