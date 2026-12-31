package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
public class PlatingScanService {
    private static final String TRACE = "d.stage_key AS stageKey,d.dispatch_id AS dispatchId,l.dispatch_line_id AS dispatchLineId,"
            + "l.workorder_id AS workorderId,CAST(w.serial_no AS CHAR) AS serialNo,w.design_no AS designNo,"
            + "l.source_batch AS sourceBatch,l.batch_kind AS batchKind,"
            + "COALESCE(NULLIF(l.plating_color,''),w.plating_requirements,'') AS platingColor,";
    private static final String DISPATCH_LINE = " FROM mes_plating_dispatch_line l "
            + "JOIN mes_plating_dispatch d ON d.dispatch_id=l.dispatch_id "
            + "JOIN pro_workorder w ON w.workorder_id=l.workorder_id "
            + "JOIN badge_order_stage source ON source.stage_id=l.stage_id ";
    private static final String RETURN_LINE = " JOIN mes_plating_return_line rl ON rl.dispatch_line_id=l.dispatch_line_id ";
    private static final String FIRST_REMAINING = "l.sent_quantity-COALESCE((SELECT SUM(q.quantity) "
            + "FROM mes_plating_return_line q WHERE q.dispatch_line_id=l.dispatch_line_id AND q.is_replate=0),0) "
            + "-COALESCE((SELECT SUM(q.settled_quantity) FROM mes_plating_shortage_resolution q "
            + "WHERE q.dispatch_line_id=l.dispatch_line_id AND q.resolution_type='CLOSE_SHORT'),0) "
            + "-COALESCE((SELECT SUM(q.quantity) FROM mes_plating_dispatch_line child "
            + "JOIN mes_plating_return_line q ON q.dispatch_line_id=child.dispatch_line_id AND q.is_replate=0 "
            + "WHERE child.remake_parent_line_id=l.dispatch_line_id),0)";
    private static final String QC_REMAINING = "rl.quantity-COALESCE((SELECT SUM(q.quantity) "
            + "FROM mes_plating_inspection q WHERE q.return_line_id=rl.return_line_id),0)"
            + "-COALESCE((SELECT SUM(x.quantity) FROM mes_plating_handoff_line x WHERE x.coat_return_line_id=rl.return_line_id AND x.inspection_id IS NULL AND "+CoatingService.SHIPMENT_REPLACES_CHECK+"),0)";
    private static final String REPLATE_SUPPLIER = "CASE WHEN rp.target_type='INTERNAL' THEN '厂内返镀' "
            + "ELSE COALESCE(rp.supplier_name,d.supplier_name) END";
    private static final String RETURN_CODE = "CONCAT('R-',rl.return_line_id)";
    private static final String GENERIC_BATCH = "(l.source_batch=? OR CAST(w.serial_no AS CHAR)=? OR w.design_no=?)";
    private static final String HANDOFF_AVAILABLE = "i.qualified_quantity-COALESCE((SELECT SUM(hl.quantity) "
            + "FROM mes_plating_handoff_line hl WHERE hl.inspection_id=i.inspection_id),0)";
    private final JdbcTemplate jdbc;
    private final PlatingService plating;

    public PlatingScanService(JdbcTemplate jdbc, PlatingService plating) {
        this.jdbc = jdbc;
        this.plating = plating;
    }

    public Map<String, Object> lookup(String stage, String lane, String batch, String color) {
        Query query = new Query(stage, lane, batch, color);
        List<Map<String, Object>> candidates = new ArrayList<>();
        if (query.work) {
            if ("RETURN".equals(query.lane)) {
                candidates.addAll(returnCandidates(query));
            } else if ("INSPECTION".equals(query.lane)) {
                candidates.addAll(inspectionCandidates(query));
            } else if (!query.batch.startsWith("H-")) {
                candidates.addAll(readyCandidates(query));
            }
        }
        if ("HANDOFF".equals(query.lane) && query.receive && !query.batch.startsWith("R-")) {
            candidates.addAll(receiveCandidates(query));
        }
        if (candidates.isEmpty()) {
            return result("REVIEW", "找不到可识别的批次，请登记待核对", candidates);
        }
        if (candidates.size() > 1) {
            return result("REVIEW", "批次对应多条记录，请用具体批次标签核对", Collections.emptyList());
        }
        Map<String, Object> match = candidates.get(0);
        if (!query.color.isEmpty() && !query.color.equalsIgnoreCase(String.valueOf(match.get("platingColor")).trim())) {
            return result("REJECTED", "电镀颜色与批次记录不一致", Collections.emptyList());
        }
        if (((Number) match.get("quantity")).longValue() <= 0) {
            return result("REJECTED", "该批次在此工序没有剩余待处理数量", Collections.emptyList());
        }
        if ("READY".equals(match.get("mode"))) {
            plating.addRoutePreview(match);
            match.put("lines", jdbc.queryForList("SELECT i.inspection_id AS inspectionId," + HANDOFF_AVAILABLE
                    + " AS qualifiedUnhandedQuantity FROM mes_plating_inspection i WHERE i.return_line_id=? AND "
                    + HANDOFF_AVAILABLE + ">0 ORDER BY i.inspection_id", match.get("returnLineId")));
        } else if ("RECEIVE".equals(match.get("mode"))) {
            match.put("adminOverride", PlatingService.isSet(match.get("adminOverride")));
            match.put("lines", Collections.singletonList(new LinkedHashMap<>(match)));
        }
        return result("MATCH", null, candidates);
    }

    public Map<String, Object> fileReview(ReviewInput input) {
        Query query = new Query(input.stageKey, input.lane, input.batch, input.color);
        Map<String, Object> resolution = lookup(input.stageKey, query.lane, query.batch, query.color);
        if (!"REVIEW".equals(resolution.get("status"))) {
            throw new ServiceException("该批次已有明确处理结果，请刷新后核对", 409);
        }
        String reason = (String) resolution.get("reason");
        jdbc.update("INSERT INTO mes_plating_scan_review(stage_key,lane,batch_code,plating_color,reason,actor_id,actor_name) "
                + "VALUES (?,?,?,?,?,?,?)", query.stage, query.lane, query.batch, query.color, reason,
                query.actor, SecurityUtils.getUsername());
        Map<String, Object> receipt = new LinkedHashMap<>();
        receipt.put("reviewId", jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class));
        receipt.put("status", "PENDING_REVIEW");
        receipt.put("reason", reason);
        return receipt;
    }

    public Map<String, Object> reviews(String stage, int page, int size) {
        String key = select(stage, "工序", "BEFORE", "AFTER");
        int limit = Math.min(Math.max(size, 1), 100);
        long offset = (Math.max(page, 1) - 1L) * limit;
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("rows", jdbc.queryForList("SELECT review_id AS reviewId,stage_key AS stageKey,lane,"
                + "batch_code AS batch,plating_color AS color,reason,actor_name AS recordedBy,created_at AS recordedAt "
                + "FROM mes_plating_scan_review WHERE stage_key IN (?,'ANY') ORDER BY review_id DESC LIMIT ? OFFSET ?", key, limit, offset));
        response.put("total", jdbc.queryForObject("SELECT COUNT(*) FROM mes_plating_scan_review WHERE stage_key IN (?,'ANY')", Long.class, key));
        return response;
    }

    private List<Map<String, Object>> returnCandidates(Query query) {
        List<Object> args = new ArrayList<>();
        args.add(query.stage);
        boolean replate = query.batch.startsWith("RPD-");
        String sql;
        if (replate) {
            sql = "SELECT " + TRACE + REPLATE_SUPPLIER + " AS supplierName,rp.replate_dispatch_id AS replateDispatchId,"
                    + "rl.return_line_id AS sourceReturnLineId,rp.target_type AS targetType,'REPLATE' AS mode,"
                    + "rp.quantity-COALESCE((SELECT SUM(q.quantity) FROM mes_plating_return_line q "
                    + "WHERE q.replate_dispatch_id=rp.replate_dispatch_id),0) AS quantity" + DISPATCH_LINE + RETURN_LINE
                    + "JOIN mes_plating_replate_dispatch rp ON rp.source_return_line_id=rl.return_line_id "
                    + "WHERE d.stage_key=? AND CONCAT('RPD-',rp.replate_dispatch_id)=?";
            args.add(query.batch);
        } else {
            sql = "SELECT " + TRACE + "d.supplier_name AS supplierName,'FIRST' AS mode,"
                    + FIRST_REMAINING + " AS quantity" + DISPATCH_LINE + "WHERE d.stage_key=? AND " + generic(query, args);
        }
        return scoped(sql, args, query);
    }

    private List<Map<String, Object>> inspectionCandidates(Query query) {
        List<Object> args = new ArrayList<>();
        args.add(query.stage);
        String match = returnedBatch(query, args);
        String sql = "SELECT " + TRACE + REPLATE_SUPPLIER + " AS supplierName,rl.return_id AS returnId,"
                + "rl.return_line_id AS returnLineId,rl.is_replate AS isReplate," + RETURN_CODE + " AS receiptBatch,"
                + QC_REMAINING + " AS quantity" + DISPATCH_LINE + RETURN_LINE
                + "LEFT JOIN mes_plating_replate_dispatch rp ON rp.replate_dispatch_id=rl.replate_dispatch_id "
                + "WHERE d.stage_key=? AND " + match;
        return scoped(sql, args, query);
    }

    private List<Map<String, Object>> readyCandidates(Query query) {
        List<Object> args = new ArrayList<>();
        args.add(query.stage);
        String match = returnedBatch(query, args);
        String quantity = "COALESCE((SELECT SUM(GREATEST(0," + HANDOFF_AVAILABLE
                + ")) FROM mes_plating_inspection i WHERE i.return_line_id=rl.return_line_id),0)";
        String sql = "SELECT " + TRACE + REPLATE_SUPPLIER + " AS supplierName,'READY' AS mode,rl.return_id AS returnId,"
                + "rl.return_line_id AS returnLineId," + RETURN_CODE + " AS receiptBatch,"
                + "l.stage_id AS stageId,l.stage_attempt_no AS attemptNo," + quantity + " AS quantity" + DISPATCH_LINE + RETURN_LINE
                + "LEFT JOIN mes_plating_replate_dispatch rp ON rp.replate_dispatch_id=rl.replate_dispatch_id "
                + "WHERE d.stage_key=? AND " + match;
        return scoped(sql, args, query);
    }

    private List<Map<String, Object>> receiveCandidates(Query query) {
        List<Object> args = new ArrayList<>();
        args.add(query.stage);
        String match;
        if (query.batch.startsWith("H-")) {
            match = "CONCAT('H-',hl.handoff_line_id)=?";
            args.add(query.batch);
        } else {
            match = generic(query, args);
        }
        String sql = "SELECT " + TRACE + REPLATE_SUPPLIER + " AS supplierName,'RECEIVE' AS mode,"
                + plating.receiptOverrideSql(query.actor) + " AS adminOverride,"
                + "h.handoff_id AS handoffId,hl.handoff_line_id AS handoffLineId,h.next_stage_name AS nextStageName,h.next_receiver_id AS nextReceiverId,"
                + "rl.return_id AS returnId,rl.return_line_id AS returnLineId," + RETURN_CODE + " AS receiptBatch,"
                + "hl.quantity,CASE WHEN hl.received_at IS NOT NULL THEN hl.received_quantity END AS receivedQuantity,"
                + "hl.received_at AS receivedAt,"
                + "hl.receiver_remark AS receiverRemark" + DISPATCH_LINE + RETURN_LINE
                + "JOIN mes_plating_inspection i ON i.return_line_id=rl.return_line_id "
                + "JOIN mes_plating_handoff_line hl ON hl.inspection_id=i.inspection_id "
                + "JOIN mes_plating_handoff h ON h.handoff_id=hl.handoff_id "
                + "LEFT JOIN mes_plating_replate_dispatch rp ON rp.replate_dispatch_id=rl.replate_dispatch_id "
                + "WHERE d.stage_key=COALESCE(NULLIF(?,'ANY'),d.stage_key) AND " + match + " AND hl.received_at IS NULL "
                + "AND " + plating.receiptScope(query.actor, args);
        return jdbc.queryForList(sql + " LIMIT 2", args.toArray());
    }

    private List<Map<String, Object>> scoped(String sql, List<Object> args, Query query) {
        if (!query.manage) {
            sql += " AND " + PlatingService.DISPATCH_DEPARTMENT_SCOPE;
            args.add(query.actor);
        }
        return jdbc.queryForList(sql + " LIMIT 2", args.toArray());
    }

    private static String generic(Query query, List<Object> args) {
        Collections.addAll(args, query.batch, query.batch, query.batch);
        return GENERIC_BATCH;
    }

    private static String returnedBatch(Query query, List<Object> args) {
        if (query.batch.startsWith("R-")) {
            args.add(query.batch);
            return RETURN_CODE + "=?";
        }
        return generic(query, args);
    }

    private static Map<String, Object> result(String status, String reason, List<Map<String, Object>> matches) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", status);
        result.put("reason", reason);
        result.put("matches", matches);
        return result;
    }

    private static String select(String value, String label, String... options) {
        String selected = value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
        if (!Arrays.asList(options).contains(selected)) {
            throw new ServiceException(label + "无效", 400);
        }
        return selected;
    }

    private static class Query {
        final String stage, lane, batch, color;
        final long actor;
        final boolean work, manage, receive;

        Query(String stage, String lane, String batch, String color) {
            this.lane = select(lane, "扫码入口", "RETURN", "INSPECTION", "HANDOFF");
            PlatingService.requireWorkbenchAccess(this.lane);
            this.batch = batch == null ? "" : batch.trim().toUpperCase(Locale.ROOT);
            this.color = color == null ? "" : color.trim();
            if (this.batch.isEmpty() || this.batch.length() > 120 || this.color.length() > 120) {
                throw new ServiceException("请填写 120 字以内的批次号与电镀颜色", 400);
            }
            LoginUser user = SecurityUtils.getLoginUser();
            this.actor = SecurityUtils.getUserId();
            this.manage = user.getUser().isAdmin() || user.getPermissions().contains("*:*:*")
                    || user.getPermissions().contains("mes:plating:manage");
            this.work = manage || user.getPermissions().contains("mes:plating:work");
            this.receive = user.getUser().isAdmin() || user.getPermissions().contains("*:*:*")
                    || user.getPermissions().contains("badge:flow:receive");
            this.stage = stage == null ? (work ? "BEFORE" : "ANY") : select(stage, "工序", "BEFORE", "AFTER");
        }
    }

    public static class ReviewInput {
        public String operationId, stageKey, lane, batch, color, reason;
    }
}
