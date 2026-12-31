package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.util.*;

/** Reconcile the current physical balances before packaging and recheck the same sources before dispatch. */
public final class LotPacking {
    private final long stage;
    private final int attempt;
    private final List<Map<String,Object>> visible=new ArrayList<>();
    private final Map<Long,Long> available=new LinkedHashMap<>();
    private final Map<Long,Long> packed=new HashMap<>();
    private long qualified;
    private String blocked="";

    private static long n(Map<String,Object> row,String name) { return ((Number)row.get(name)).longValue(); }
    private static boolean yes(Object flag) { return Boolean.TRUE.equals(flag)||"1".equals(String.valueOf(flag)); }
    private static ServiceException conflict(String message) { return new ServiceException(message,409); }
    private static String batch(long lot) { return "LOT-"+lot; }

    public static boolean enabled(JdbcTemplate db,long order) {
        return Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM mes_route_lot l "+
            "JOIN badge_order_flow f USING(workorder_id) WHERE l.workorder_id=? AND f.template_version='explicit-v1')",
            Boolean.class,order));
    }

    static void requireManualReview(JdbcTemplate db,long order) {
        if(enabled(db,order)) throw conflict("本单须在包装批次逐批清点和终检，全部合格后再提交成品照片");
    }

    public static LotPacking read(JdbcTemplate db,long order,long stage,int attempt) {
        return enabled(db,order)?new LotPacking(db,order,stage,attempt):null;
    }

    private LotPacking(JdbcTemplate db,long order,long stage,int attempt) {
        this.stage=stage;
        this.attempt=attempt;
        Map<Long,Map<String,Object>> lots=new LinkedHashMap<>();
        List<Map<String,Object>> rows=db.queryForList("SELECT l.lot_id,l.stage_id,l.quantity,l.initial_qty,l.state,l.paused_at,"+
            "s.workshop_name_snapshot AS station,q.id AS proof,q.quantity-q.rejected AS passed,b.batch_id,b.actual_quantity,"+
            "EXISTS(SELECT 1 FROM mes_route_issue i WHERE i.lot_id=l.lot_id AND i.workorder_id=l.workorder_id AND i.status='OPEN') AS unresolved "+
            "FROM mes_route_lot l JOIN badge_order_stage s ON s.stage_id=l.stage_id AND s.workorder_id=l.workorder_id "+
            "AND s.seq_no>0 AND s.attempt_no=l.attempt_no AND s.stage_status NOT IN ('CANCELED','SKIPPED','SUPERSEDED') "+
            "LEFT JOIN mes_quality_check q ON q.id=l.check_id AND q.stage_id=l.stage_id AND q.attempt_no=l.attempt_no "+
            "AND q.origin='LOT' AND q.mode='SPECIAL' AND q.status IN ('PASS','CLOSED') "+
            "LEFT JOIN mes_packaging_route_lot m ON m.lot_id=l.lot_id "+
            "LEFT JOIN mes_packaging_qc_batch b ON b.batch_id=m.batch_id AND b.workorder_id=l.workorder_id "+
            "AND b.stage_id=l.stage_id AND b.attempt_no=l.attempt_no AND b.photo_pass=1 AND b.quantity_pass=1 "+
            "AND b.source_batch_id IS NULL AND b.actual_quantity=b.expected_quantity "+
            "WHERE l.workorder_id=? AND l.phase='BULK' AND l.sample_round=0 ORDER BY l.lot_id",order);
        for(Map<String,Object> row:rows) {
            long id=n(row,"lot_id"),qty=n(row,"quantity");
            if(yes(row.get("unresolved"))) block("第 "+id+" 批尚有待核事项，请责任岗位核对差异或审批");
            if(n(row,"stage_id")==stage) lots.put(id,row);
            if(qty==0 || "LOSS".equals(row.get("state"))) continue;
            if(row.get("paused_at")!=null) block("第 "+id+" 批已暂停，请暂停人先恢复");
            if(n(row,"stage_id")!=stage) {
                block(row.get("station")+"第 "+id+" 批还有 "+qty+" 件，请上游岗位完成检验和交接");
                continue;
            }
            Map<String,Object> item=new LinkedHashMap<>();
            item.put("lotId",id);
            item.put("batchNo",batch(id));
            item.put("quantity",qty);
            item.put("state",row.get("state"));
            visible.add(item);
            if("PASS".equals(row.get("state"))) available.put(id,qty);
            else if("PACKED".equals(row.get("state"))) {
                if(row.get("batch_id")==null || n(row,"actual_quantity")!=qty)
                    block("第 "+id+" 批与包装放行记录不一致，请包装主管核对实物");
                else packed.put(n(row,"batch_id"),qty);
            } else {
                block("第 "+id+" 批还有 "+qty+" 件，请包装品检人员在批次待办完成实收、终检或不良处置");
                continue;
            }
            qualified+=qty;
        }
        Map<Long,List<Map<String,Object>>> merges=new HashMap<>();
        for(Map<String,Object> link:db.queryForList("SELECT m.* FROM mes_route_merge m JOIN mes_route_lot l ON l.lot_id=m.lot_id "+
                "WHERE l.workorder_id=? AND l.stage_id=? AND l.attempt_no=? AND l.phase='BULK'",order,stage,attempt))
            merges.computeIfAbsent(n(link,"lot_id"),k->new ArrayList<>()).add(link);
        if(!verified(lots,merges)) block("包装批次的终检或合批来源不符，请包装主管核对原检验与本轮数量");
    }

    private void block(String message) {
        if(blocked.isEmpty()) blocked=message;
    }

    // Merged balances have no new inspection. Walk their original checks without counting a parent twice.
    private static boolean verified(Map<Long,Map<String,Object>> lots,Map<Long,List<Map<String,Object>>> merges) {
        Set<Long> visited=new HashSet<>(),checks=new HashSet<>();
        Deque<long[]> pending=new ArrayDeque<>();
        for(Map<String,Object> lot:lots.values())
            if(n(lot,"quantity")>0 && Arrays.asList("PASS","PACKED").contains(lot.get("state")))
                pending.add(new long[]{n(lot,"lot_id"),n(lot,"quantity")});
        while(!pending.isEmpty()) {
            long[] part=pending.removeFirst();
            long id=part[0],amount=part[1];
            Map<String,Object> lot=lots.get(id);
            // Packaging releases the full accepted portion. Merging cannot convert a loss or a missing piece into stock.
            if(lot==null || amount<1 || n(lot,"initial_qty")!=amount || !visited.add(id) ||
                !("PASS".equals(lot.get("state")) || "PACKED".equals(lot.get("state")) && n(lot,"quantity")>0)) return false;
            List<Map<String,Object>> links=merges.get(id);
            if(links==null) {
                if(lot.get("proof")==null || !checks.add(n(lot,"proof")) || n(lot,"passed")!=amount) return false;
                continue;
            }
            if(links.size()<2 || lot.get("proof")!=null) return false;
            long total=0;
            for(Map<String,Object> source:links) {
                long qty=n(source,"quantity");
                pending.add(new long[]{n(source,"source_id"),qty});
                total+=qty;
            }
            if(total!=amount) return false;
        }
        return true;
    }

    private String reason(long ordered) {
        if(!blocked.isEmpty()) return blocked;
        if(ordered<=0) return "请开单员核对订购件数";
        if(qualified<ordered) return "终检合格 "+qualified+" 件，还差 "+(ordered-qualified)+" 件，请生产主管核对补产或返工";
        return "";
    }

    public String packedReason(long ordered,Map<Long,Long> batches) {
        String reason=reason(ordered);
        if(!reason.isEmpty()) return reason;
        if(!available.isEmpty() || packed.isEmpty() || !packed.equals(batches))
            return "本轮实际合格批次与装箱来源不一致，请包装品检人员核对";
        return "";
    }

    public void describe(Map<String,Object> result) {
        result.put("lotBased",true);
        result.put("lotRows",visible);
    }

    void preview(Map<String,Object> result,long ordered,boolean current) {
        describe(result);
        result.put("canReview",false);
        result.put("qualifiedQuantity",qualified);
        result.put("spareQuantity",Math.max(0,qualified-ordered));
        String reason=current?reason(ordered):"请等待本轮包装终检和上游交接完成";
        boolean ready=reason.isEmpty() && !available.isEmpty() && packed.isEmpty();
        result.put("canAddFinalPhoto",ready);
        result.put("reviewBlockedReason",ready?"全部实物已终检，请提交成品照片并放行包装":reason);
        result.put("boxBlockedReason",ready?"请先提交成品照片并放行包装":reason);
    }

    String release(JdbcTemplate db,CommercePhotos evidence,long order,long ordered,long actor,long next,long version,long photo) {
        String reason=reason(ordered);
        if(!reason.isEmpty()) throw conflict(reason);
        if(available.isEmpty() || !packed.isEmpty() || db.queryForObject("SELECT COUNT(*) FROM mes_packaging_qc_batch "+
                "WHERE workorder_id=? AND stage_id=? AND attempt_no=?",Integer.class,order,stage,attempt)!=0)
            throw conflict("已有包装放行记录，请先核对本轮批次");
        int remaining=available.size();
        String operation=UUID.nameUUIDFromBytes(("PACK:"+order+":"+photo).getBytes(StandardCharsets.UTF_8)).toString();
        for(Map.Entry<Long,Long> entry:available.entrySet()) {
            long lot=entry.getKey(),qty=entry.getValue();
            boolean last=--remaining==0;
            if(last) evidence.bind(order,stage,attempt,"PACKAGING",photo,batch(lot));
            db.update("INSERT INTO mes_packaging_qc_batch(workorder_id,stage_id,attempt_no,batch_no,expected_quantity,"+
                "actual_quantity,photo_pass,quantity_pass,reason,reviewed_by,next_stage_id,rejected_quantity,final_photo_id,review_version) "+
                "VALUES (?,?,?,?,?,?,1,1,'',?,?,0,?,?)",order,stage,attempt,batch(lot),qty,qty,actor,next,last?photo:null,version);
            db.update("INSERT INTO mes_packaging_route_lot(batch_id,lot_id) VALUES (LAST_INSERT_ID(),?)",lot);
            if(db.update("UPDATE mes_route_lot SET state='PACKED' WHERE lot_id=? AND workorder_id=? AND stage_id=? AND attempt_no=? "+
                    "AND phase='BULK' AND sample_round=0 AND quantity=? AND state='PASS' AND paused_at IS NULL",lot,order,stage,attempt,qty)!=1)
                throw conflict("实物状态已变化，请刷新并重新核实放行数量");
            String op=UUID.nameUUIDFromBytes((operation+":"+lot).getBytes(StandardCharsets.UTF_8)).toString();
            Map<String,Object> receipt=new LinkedHashMap<>();
            receipt.put("operationId",op);
            receipt.put("workorderId",order);
            receipt.put("stageId",stage);
            receipt.put("lotId",lot);
            receipt.put("quantity",qty);
            receipt.put("version",version+1);
            receipt.put("action","PACK");
            db.update("INSERT INTO mes_route_movement(operation_id,request_hash,workorder_id,stage_id,attempt_no,phase,"+
                "sample_round,lot_id,action,actor,quantity,request_json,result_json) VALUES (?,?,?,?,?,'BULK',0,?,'PACK',?,?,?,?)",
                op,OrderFields.hash(receipt),order,stage,attempt,lot,actor,qty,
                OrderFields.json(Collections.singletonMap("finalPhotoId",photo)),OrderFields.json(receipt));
        }
        return operation;
    }
}
