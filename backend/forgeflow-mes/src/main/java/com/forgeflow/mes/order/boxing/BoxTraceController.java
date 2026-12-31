package com.forgeflow.mes.order.boxing;

import com.fasterxml.jackson.databind.JsonNode;
import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.order.OrderFields;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@PreAuthorize("isAuthenticated()")
@RequestMapping("/mes/operations/boxes")
public class BoxTraceController {
    private final JdbcTemplate jdbc;

    public BoxTraceController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static Long admin() {
        Long actor = SecurityUtils.getUserId();
        if (!SecurityUtils.isAdmin(actor)) throw new ServiceException("仅限超级管理员核对逐箱来源", 403);
        return actor;
    }

    @GetMapping
    public AjaxResult find(@RequestParam("boxNo") String number) {
        admin();
        return AjaxResult.success(jdbc.queryForList("SELECT b.workorder_id AS orderId,w.serial_no AS serialNo,"
            + " w.workorder_code AS orderCode,b.box_no AS boxNo,MAX(b.revision_no) AS revision"
            + " FROM mes_box_revision b JOIN pro_workorder w ON w.workorder_id=b.workorder_id"
            + " WHERE b.box_no=? GROUP BY b.workorder_id,w.serial_no,w.workorder_code,b.box_no"
            + " ORDER BY b.workorder_id DESC", boxNo(number)));
    }

    @GetMapping("/{orderId}")
    @Transactional(readOnly = true)
    public AjaxResult detail(@PathVariable("orderId") long orderId) {
        admin();
        return AjaxResult.success(load(jdbc, orderId, false));
    }

    @PostMapping("/{orderId}")
    @Transactional
    public AjaxResult save(@PathVariable("orderId") long orderId, @RequestBody JsonNode input) {
        Long actor = admin();
        String box = boxNo(input.path("boxNo").textValue());
        String operation = input.path("operationId").asText("");
        if (!operation.matches("(?i)[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}"))
            throw new ServiceException("缺少有效的操作编号", 400);
        int previous = integer(input.path("revision"), true);
        String reason = input.path("reason").asText("").trim();
        if ((!input.path("reason").isMissingNode() && !input.path("reason").isTextual())
                || reason.length() > 300 || previous > 0 && reason.isEmpty())
            throw new ServiceException("更正或作废时请填写 300 字以内的原因", 400);
        JsonNode lines = input.path("lines");
        if (!lines.isArray() || lines.size() > 200 || previous == 0 && lines.size() == 0)
            throw new ServiceException("新箱至少添加一个来源，每箱最多 200 行", 400);
        String hash = OrderFields.hash(input);
        // All mutations for one order serialize before the first consistent read.
        State state = load(jdbc, orderId, true);
        com.forgeflow.mes.order.ExecutionGuard.requireBulk(jdbc,orderId);
        List<String> seen = jdbc.queryForList("SELECT request_hash FROM mes_box_revision"
            + " WHERE workorder_id=? AND operation_id=?", String.class, orderId, operation);
        if (!seen.isEmpty()) {
            if (!hash.equals(seen.get(0))) throw new ServiceException("操作编号已用于其他内容", 409);
            return AjaxResult.success(state);
        }
        if (!state.blockedReason.isEmpty()) throw new ServiceException(state.blockedReason, 409);
        Revision old = state.current.get(box);
        if (previous != (old == null ? 0 : old.revision))
            throw new ServiceException("该箱已变更，请刷新并核对最新版本", 409);
        if (old != null) {
            if (old.lines.isEmpty() && lines.size() == 0) throw new ServiceException("该箱已作废", 409);
            for (Line line : old.lines) state.adjust(line, line.quantity);
        }

        List<Line> proposed = new ArrayList<>();
        for (JsonNode row : lines) {
            Line line = new Line();
            line.quantity = integer(row.path("quantity"), false);
            line.batchId = id(row.path("batchId"));
            if (!row.path("handoffLineId").isNull()) line.handoffLineId = id(row.path("handoffLineId"));
            state.adjust(line, -line.quantity);
            Source batch = state.batches.get(line.batchId);
            if (batch == null || batch.remaining < 0)
                throw new ServiceException("包装批次无效或超过本轮放行余量，请核对包装品检记录", 409);
            line.batchLabel = batch.label;
            if (line.handoffLineId != null) {
                Source receipt = state.receipts.get(line.handoffLineId);
                if (receipt == null || receipt.remaining < 0)
                    throw new ServiceException("签收记录无效或超过本单实收余量，请核对上游签收", 409);
                line.handoffLabel = receipt.label;
            }
            proposed.add(line);
        }

        if (!proposed.isEmpty() && Boolean.TRUE.equals(jdbc.queryForObject(
            "SELECT EXISTS(SELECT 1 FROM badge_order_stage WHERE workorder_id=? AND seq_no>0"
            + " AND workshop_code_snapshot='FORGEFLOW-N021' AND stage_status NOT IN ('CANCELED','SKIPPED'))",Boolean.class,orderId))) {
            // New split boxes use the same final-release evidence as the packaging workstation.
            // Existing revisions stay correctable if an earlier source is no longer valid.
            Map<String,Object> totals = PackingTotals.summarize(jdbc,orderId,state);
            if (previous==0 && !Boolean.TRUE.equals(totals.get("canBox")))
                throw new ServiceException((String)totals.get("boxBlockedReason"),409);
            long used = state.getBatches().stream().mapToLong(batch -> batch.quantity-batch.remaining).sum();
            if (used>(Long)totals.get("qualifiedQuantity")-(Long)totals.get("spareQuantity"))
                throw new ServiceException("装箱合计超过客户订购量，请将多余合格件留厂备用",409);
        }
        saveRevision(jdbc, orderId, box, previous + 1, operation, hash, reason, actor, proposed);
        // Manual revisions must invalidate an open shipping form even if its total did not change.
        // Normal packing in PackingTotals already increments the version in its enclosing flow operation.
        jdbc.update("UPDATE badge_order_flow SET version=version+1,updated_at=NOW() WHERE workorder_id=?",orderId);
        return AjaxResult.success(load(jdbc, orderId, false));
    }

    static void saveRevision(JdbcTemplate jdbc, long orderId, String box, int revisionNo, String operation,
                             String hash, String reason, long actor, List<Line> proposed) {
        jdbc.update("INSERT INTO mes_box_revision(workorder_id,box_no,revision_no,operation_id,request_hash,"
            + "reason,created_by,created_at) VALUES (?,?,?,?,?,?,?,UTC_TIMESTAMP())",
            orderId, box, revisionNo, operation, hash, reason, actor);
        Long revision = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        int i = 0;
        for (Line line : proposed) {
            jdbc.update("INSERT INTO mes_box_source(revision_id,line_no,batch_id,batch_label,handoff_line_id,"
                + "handoff_label,quantity) VALUES (?,?,?,?,?,?,?)", revision, ++i, line.batchId,
                line.batchLabel, line.handoffLineId, line.handoffLabel, line.quantity);
        }
    }

    static State load(JdbcTemplate jdbc, long orderId, boolean lock) {
        String suffix = lock ? " FOR UPDATE" : "";
        State state = new State();
        List<String> flows = jdbc.queryForList("SELECT flow_status FROM badge_order_flow WHERE workorder_id=?" + suffix,
            String.class, orderId);
        List<String> orders = jdbc.queryForList("SELECT status FROM pro_workorder WHERE workorder_id=?" + suffix,
            String.class, orderId);
        if (orders.isEmpty()) throw new ServiceException("工单不存在", 404);
        if (flows.isEmpty() || "HISTORICAL_UNACTIVATED".equals(orders.get(0)))
            state.blockedReason = "历史工单未启用，仅供追溯";
        else if ("CANCELED".equals(orders.get(0)) || "CANCELED".equals(flows.get(0)))
            state.blockedReason = "工单已取消，仅供追溯";
        else if ("FINISHED".equals(orders.get(0)) || "CLOSED".equals(flows.get(0)))
            state.blockedReason = "工单已关单，仅供追溯";
        state.shipments = jdbc.queryForList("SELECT sh.carrier,sh.tracking_no AS trackingNo,"
            + "sh.quantity_result AS quantityResult,sh.quantity_difference AS difference,"
            + "DATE_FORMAT(DATE_ADD(sh.closed_at,INTERVAL 8 HOUR),'%Y-%m-%d %H:%i') AS closedAt FROM mes_shipping_dispatch sh"
            + " JOIN badge_order_stage s ON s.stage_id=sh.stage_id AND s.attempt_no=sh.attempt_no AND s.workorder_id=sh.workorder_id"
            + " WHERE sh.workorder_id=?" + suffix, orderId);
        if (!state.shipments.isEmpty()) state.blockedReason = "工单已出货，仅供追溯";
        jdbc.query("SELECT b.batch_id,CONCAT(COALESCE(p.batch_no,b.batch_no),"
            + " CASE b.release_kind WHEN 'INITIAL' THEN ' 初检' WHEN 'RECHECK' THEN ' 复检' ELSE '' END),"
            + " b.actual_quantity FROM mes_packaging_qc_batch b"
            + " JOIN badge_order_stage s ON s.stage_id=b.stage_id AND s.workorder_id=b.workorder_id"
            + " AND s.attempt_no=b.attempt_no AND s.seq_no>0 AND s.workshop_code_snapshot='FORGEFLOW-N020'"
            + " AND s.stage_status='DONE'"
            + " JOIN badge_order_flow f ON f.flow_id=s.flow_id AND f.workorder_id=b.workorder_id AND f.flow_status<>'CANCELED'"
            + " LEFT JOIN mes_packaging_qc_batch p ON p.batch_id=b.source_batch_id AND p.stage_id=b.stage_id"
            + " AND p.attempt_no=b.attempt_no AND p.workorder_id=b.workorder_id"
            + " WHERE b.workorder_id=? AND b.photo_pass=1 AND b.quantity_pass=1 AND b.actual_quantity>0"
            + " AND (b.source_batch_id IS NULL OR (p.source_batch_id IS NULL AND p.photo_pass=0 AND p.quantity_pass=1"
            + " AND b.actual_quantity=CASE b.release_kind WHEN 'INITIAL' THEN p.actual_quantity-COALESCE(p.rejected_quantity,p.actual_quantity)"
            + " WHEN 'RECHECK' THEN COALESCE(p.rejected_quantity,p.actual_quantity) END)) ORDER BY b.batch_id" + suffix,
            rs -> { state.batches.put(rs.getLong(1), new Source(rs.getLong(1), rs.getString(2), rs.getLong(3))); }, orderId);
        jdbc.query("SELECT hl.handoff_line_id,CONCAT(d.dispatch_no,' / ',dl.source_batch,' / R-',r.return_line_id,"
            + " ' / H-',hl.handoff_line_id),hl.received_quantity FROM mes_plating_dispatch_line dl"
            + " JOIN badge_order_stage s ON s.stage_id=dl.stage_id AND s.workorder_id=dl.workorder_id"
            + " AND s.attempt_no=dl.stage_attempt_no AND s.stage_status NOT IN ('SKIPPED','CANCELED','BLOCKED')"
            + " JOIN badge_order_flow f ON f.flow_id=s.flow_id AND f.workorder_id=dl.workorder_id AND f.flow_status<>'CANCELED'"
            + " JOIN mes_plating_dispatch d ON d.dispatch_id=dl.dispatch_id"
            + " JOIN mes_plating_return_line r ON r.dispatch_line_id=dl.dispatch_line_id"
            + " JOIN mes_plating_inspection i ON i.return_line_id=r.return_line_id"
            + " JOIN mes_plating_handoff_line hl ON hl.inspection_id=i.inspection_id"
            + " JOIN mes_plating_handoff h ON h.handoff_id=hl.handoff_id AND h.status='CONFIRMED'"
            + " WHERE dl.workorder_id=? AND hl.received_at IS NOT NULL AND hl.received_quantity>0"
            + " ORDER BY hl.handoff_line_id" + suffix,
            rs -> { state.receipts.put(rs.getLong(1), new Source(rs.getLong(1), rs.getString(2), rs.getLong(3))); }, orderId);
        jdbc.query("SELECT b.revision_id,b.box_no,b.revision_no,b.reason,b.created_by,"
            + "DATE_FORMAT(b.created_at,'%Y-%m-%d %H:%i:%s') AS recorded,s.line_no,s.batch_id,s.batch_label,"
            + "s.handoff_line_id,s.handoff_label,s.quantity FROM mes_box_revision b"
            + " LEFT JOIN mes_box_source s ON s.revision_id=b.revision_id WHERE b.workorder_id=?"
            + " ORDER BY b.revision_id DESC,s.line_no", rs -> {
                String box = rs.getString("box_no");
                long id = rs.getLong("revision_id");
                Revision rev = state.history.isEmpty() ? null : state.history.get(state.history.size()-1);
                if (rev == null || rev.id != id) {
                    rev = new Revision();
                    rev.id = id;
                    rev.boxNo = box;
                    rev.revision = rs.getInt("revision_no");
                    rev.reason = rs.getString("reason");
                    rev.actor = rs.getLong("created_by");
                    rev.recorded = rs.getString("recorded");
                    rev.active = state.current.putIfAbsent(box, rev) == null;
                    state.history.add(rev);
                }
                if (rs.getObject("line_no") == null) return;
                Line line = new Line();
                line.batchId = rs.getLong("batch_id");
                line.batchLabel = rs.getString("batch_label");
                line.handoffLineId = rs.getObject("handoff_line_id", Long.class);
                line.handoffLabel = rs.getString("handoff_label");
                line.quantity = rs.getInt("quantity");
                rev.lines.add(line);
                if (rev.active) state.adjust(line, -line.quantity);
            }, orderId);
        for (Revision revision : state.history) {
            for (Line line : revision.lines) {
                line.invalid = invalid(state.batches.get(line.batchId))
                    || line.handoffLineId != null && invalid(state.receipts.get(line.handoffLineId));
            }
        }
        return state;
    }

    private static boolean invalid(Source source) {
        return source == null || source.remaining < 0;
    }

    public static class State {
        public String blockedReason = "";
        public List<Map<String,Object>> shipments;
        public final List<Revision> history = new ArrayList<>();
        private final Map<String,Revision> current = new HashMap<>();
        private final Map<Long,Source> batches = new LinkedHashMap<>();
        private final Map<Long,Source> receipts = new LinkedHashMap<>();
        public Collection<Source> getBatches() { return batches.values(); }
        public Collection<Source> getReceipts() { return receipts.values(); }

        void adjust(Line line, int delta) {
            Source batch = batches.get(line.batchId);
            if (batch != null) batch.remaining += delta;
            Source receipt = receipts.get(line.handoffLineId);
            if (receipt != null) receipt.remaining += delta;
        }
    }

    public static class Source {
        public final long id, quantity;
        public final String label;
        public long remaining;
        Source(long id, String label, long quantity) {
            this.id = id;
            this.label = label;
            this.remaining = this.quantity = quantity;
        }
    }

    public static class Revision {
        public long id, actor;
        public String boxNo, reason, recorded;
        public int revision;
        public boolean active;
        public final List<Line> lines = new ArrayList<>();
    }

    public static class Line {
        public long batchId;
        public Long handoffLineId;
        public String batchLabel, handoffLabel;
        public int quantity;
        public boolean invalid;
    }

    static String boxNo(String input) {
        String value = input == null ? "" : input.trim();
        if (!value.matches("[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}"))
            throw new ServiceException("箱号请以字母或数字开头，限 64 位英文、数字、点、横线和下划线", 400);
        return value.toUpperCase(Locale.ROOT);
    }

    static long id(JsonNode value) {
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.asLong() < 1)
            throw new ServiceException("请选择包装批次和签收来源，未知来源请选择待核对", 400);
        return value.asLong();
    }

    static int integer(JsonNode value, boolean zeroAllowed) {
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.asInt() < (zeroAllowed ? 0 : 1))
            throw new ServiceException("请核对版本号，分配件数必须为正整数", 400);
        return value.asInt();
    }
}
