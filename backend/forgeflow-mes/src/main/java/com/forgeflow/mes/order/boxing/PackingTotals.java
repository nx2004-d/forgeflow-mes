package com.forgeflow.mes.order.boxing;

import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.order.OrderFields;
import com.forgeflow.mes.order.LotPacking;
import com.forgeflow.mes.order.quality.QualityGate;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.*;
import static com.forgeflow.mes.order.boxing.BoxTraceController.*;

/** Called from the authorized packaging or shipping transaction, after its order lock. */
public final class PackingTotals {
    private PackingTotals() {}

    public static Map<String,Object> read(JdbcTemplate db, long orderId) {
        return summarize(db, orderId, load(db, orderId, false));
    }

    static Map<String,Object> summarize(JdbcTemplate db, long orderId, State state) {
        List<Map<String,Object>> rows = db.queryForList("SELECT s.stage_id AS stageId,s.stage_status AS status,s.attempt_no AS attempt,"
            + " CASE WHEN w.quantity_specified=1 THEN w.quantity END AS ordered,"
            + " f.flow_status='ACTIVE' AND f.current_stage_id=n.stage_id AND n.stage_status IN ('WAIT_RECEIVE','IN_PROGRESS') AS active,"
            + " b.batch_id AS releaseId,b.final_photo_id AS recordedPhotoId,c.photo_id AS finalPhotoId"
            + " FROM badge_order_flow f JOIN pro_workorder w USING(workorder_id)"
            + " JOIN badge_order_stage s ON s.flow_id=f.flow_id AND s.workorder_id=f.workorder_id"
            + " LEFT JOIN badge_order_stage n ON n.flow_id=f.flow_id AND n.seq_no=s.seq_no+1 AND n.workshop_code_snapshot='FORGEFLOW-N021'"
            + " LEFT JOIN mes_packaging_qc_batch b ON b.batch_id=(SELECT MAX(x.batch_id) FROM mes_packaging_qc_batch x"
            + " WHERE x.workorder_id=f.workorder_id AND x.stage_id=s.stage_id AND x.attempt_no=s.attempt_no"
            + " AND x.photo_pass=1 AND x.quantity_pass=1)"
            + " LEFT JOIN mes_packaging_qc_batch src ON src.batch_id=b.source_batch_id"
            + " LEFT JOIN mes_commerce_photo c ON c.photo_id=b.final_photo_id AND c.workorder_id=f.workorder_id"
            + " AND c.stage_id=s.stage_id AND c.attempt_no=s.attempt_no AND c.purpose='PACKAGING'"
            + " AND c.subject=BINARY COALESCE(src.batch_no,b.batch_no)"
            + " WHERE f.workorder_id=? AND s.seq_no>0 AND s.workshop_code_snapshot='FORGEFLOW-N020'"
            + " AND s.stage_status NOT IN ('SKIPPED','CANCELED')", orderId);
        Map<String,Object> row = rows.size()==1 ? rows.get(0) : Collections.emptyMap();
        long ordered = 0;
        if (row.get("ordered")!=null) {
            try { ordered = new BigDecimal(row.get("ordered").toString()).intValueExact(); }
            catch (ArithmeticException invalid) { ordered = 0; }
        }
        long qualified = state.getBatches().stream().mapToLong(batch -> batch.quantity).sum();
        long boxed = 0;
        String reason = state.blockedReason;
        LotPacking lots=row.isEmpty()?null:LotPacking.read(db,orderId,((Number)row.get("stageId")).longValue(),
            ((Number)row.get("attempt")).intValue());
        if(lots!=null && reason.isEmpty()) {
            Map<Long,Long> batches=new HashMap<>();
            for(Source source:state.getBatches()) batches.put(source.id,source.quantity);
            reason=lots.packedReason(ordered,batches);
        }
        List<Map<String,Object>> boxes = new ArrayList<>();
        for (Revision revision : state.history) {
            if (!revision.active || revision.lines.isEmpty()) continue;
            long pieces = 0;
            boolean invalid = false;
            for (Line line : revision.lines) {
                if (line.invalid || line.quantity < 1) invalid = true;
                pieces += line.quantity;
            }
            if (invalid) {
                if (reason.isEmpty()) reason = "装箱来源已变化，请由装箱管理员核对本轮放行批次和签收记录";
                continue;
            }
            Map<String,Object> label = new LinkedHashMap<>();
            label.put("boxNo",revision.boxNo);
            label.put("revision",revision.revision);
            label.put("quantity",pieces);
            boxes.add(label);
            boxed += pieces;
        }
        boolean active = Boolean.TRUE.equals(row.get("active")) || "1".equals(String.valueOf(row.get("active")));
        if (reason.isEmpty() && (!"DONE".equals(row.get("status")) || !active))
            reason = "请包装品检人员完成本轮全部终检并移交出货";
        if (reason.isEmpty() && (row.get("releaseId")==null ||
            state.getBatches().stream().noneMatch(b -> b.id==((Number)row.get("releaseId")).longValue())))
            reason = "本轮缺少有效的包装放行批次，请包装品检人员核对原始记录";
        if (reason.isEmpty()) {
            try { QualityGate.requireClear(db, ((Number) row.get("stageId")).longValue()); }
            catch (ServiceException pending) { reason = pending.getMessage(); }
        }
        if (reason.isEmpty()) reason = unavailable(ordered, qualified, boxed, true);
        boolean canAdd = reason.isEmpty() && row.get("recordedPhotoId")==null;
        if (reason.isEmpty() && row.get("finalPhotoId")==null)
            reason = canAdd ? unavailable(ordered,qualified,boxed,false) : "成品照片与本轮包装批次不符，请包装主管核对";
        Map<String,Object> result = new LinkedHashMap<>();
        if(lots!=null) lots.describe(result);
        result.put("qualifiedQuantity",qualified);
        result.put("boxedQuantity",boxed);
        result.put("spareQuantity",ordered>0 ? Math.max(0,qualified-ordered) : 0L);
        result.put("boxes",boxes);
        result.put("finalPhotoId",row.get("finalPhotoId"));
        result.put("canAddFinalPhoto",canAdd);
        result.put("canBox",reason.isEmpty() && boxed<ordered);
        result.put("boxBlockedReason",reason.isEmpty() ? (boxed<ordered ? "" : "本单已足数装箱，可按原箱号补打") : reason);
        result.put("blockedReason",reason.isEmpty() && boxed<ordered ?
            "还差 "+(ordered-boxed)+" 件未装箱，请包装品检人员装箱后刷新" : reason);
        return result;
    }

    static String unavailable(long ordered, long qualified, long boxed, boolean photo) {
        if (ordered<1) return "请开单员核对本单订购数量";
        if (qualified<ordered) return "包装合格数还差 "+(ordered-qualified)+" 件，请生产主管核对补产或备用件";
        if (boxed>ordered) return "装箱数量超过订购量，请装箱管理员核对并留出备用件";
        return photo ? "" : "请包装品检人员核对本轮放行件并补登最终成品照片";
    }

    public static void box(JdbcTemplate db, long orderId, long actor, int attempt, long version, String operation) {
        com.forgeflow.mes.order.ExecutionGuard.requireBulk(db,orderId);
        if (operation==null || !operation.matches("(?i)[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}"))
            throw new ServiceException("缺少有效的装箱操作编号",400);
        String hash = OrderFields.hash(Arrays.asList("PACKAGING_BOX",orderId,actor,attempt,version));
        List<String> prior = db.queryForList("SELECT request_hash FROM mes_box_revision WHERE workorder_id=? AND operation_id=?",
            String.class,orderId,operation);
        if (!prior.isEmpty()) {
            if (!hash.equals(prior.get(0))) throw new ServiceException("操作编号已用于其他内容，请核对原箱号",409);
            return;
        }
        State state = load(db, orderId, false);
        Map<String,Object> totals = summarize(db,orderId,state);
        if (!Boolean.TRUE.equals(totals.get("canBox")))
            throw new ServiceException((String)totals.get("boxBlockedReason"),409);
        long count = (Long)totals.get("qualifiedQuantity") - (Long)totals.get("spareQuantity") - (Long)totals.get("boxedQuantity");
        List<Line> lines = allocate(state.getBatches(),count);
        if (db.update("UPDATE badge_order_flow SET version=version+1,updated_at=NOW() WHERE workorder_id=? AND version=?",
            orderId,version)!=1) throw new ServiceException("工单版本已变化，请刷新后核对装箱记录",409);
        Set<String> used = new HashSet<>();
        for (Revision revision : state.history) used.add(revision.boxNo);
        String prefix = "P-"+orderId+"-"+attempt+"-";
        int sequence = 1;
        while (used.contains(prefix+sequence)) sequence++;
        saveRevision(db,orderId,boxNo(prefix+sequence),1,operation,hash,"包装品检装箱",actor,lines);
    }

    static List<Line> allocate(Collection<Source> sources, long count) {
        List<Line> lines = new ArrayList<>();
        if (count<=0) throw new ServiceException("本轮没有可装箱余量",409);
        for (Source source : sources) {
            if (source.remaining<=0) continue;
            Line line = new Line();
            line.batchId = source.id;
            line.batchLabel = source.label;
            line.quantity = Math.toIntExact(Math.min(count,source.remaining));
            lines.add(line);
            count -= line.quantity;
            if (count==0) return lines;
        }
        throw new ServiceException("本轮放行余量不足，请包装品检人员核对实物",409);
    }
}
