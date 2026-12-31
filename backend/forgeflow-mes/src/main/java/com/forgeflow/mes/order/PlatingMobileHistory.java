package com.forgeflow.mes.order;

import org.springframework.jdbc.core.JdbcTemplate;

import java.util.*;
import java.util.stream.Collectors;
import static com.forgeflow.mes.order.PlatingMobileQueries.num;

/** A dispatch is a timeline batch. Returns/inspections/rework retain their individual lot ids underneath it. */
final class PlatingMobileHistory {
    private PlatingMobileHistory() {}
    private static final Map<String,String> STATUS = new LinkedHashMap<>();
    static {
        STATUS.put("INSPECTION","已回货，待质检");
        STATUS.put("REINSPECTION","返镀回货，待复检");
        STATUS.put("HANDOFF","合格待派单");
        STATUS.put("REPLATE","待返镀");
        STATUS.put("REPLATE_RETURN","返镀中");
        STATUS.put("RETURN","已外发，待回货");
        STATUS.put("RECEIVE","待接收");
        STATUS.put("HOLD","暂扣，待主管处理");
        STATUS.put("SEND","已核对，待外发");
    }

    private static final String BATCH = " (CASE WHEN l.is_remake=1 THEN NULL ELSE COALESCE(l.outbound_seq,"
        + " (SELECT COUNT(DISTINCT prev.dispatch_id) FROM mes_plating_dispatch_line prev"
        + " WHERE prev.workorder_id=l.workorder_id AND prev.stage_id=l.stage_id AND prev.is_remake=0 AND prev.dispatch_id<=l.dispatch_id)) END) AS batchNo,"
        + " l.is_remake AS isRemake,";
    private static final String LOT_IDS = BATCH+" r.return_id AS returnId,r.return_line_id AS returnLineId,d.dispatch_no AS dispatchNo,";

    static List<Map<String,Object>> batches(JdbcTemplate jdbc, long id,List<Map<String,Object>> tasks) {
        List<Object> args=new ArrayList<>();
        args.add(id);
        String scope = PlatingMobileQueries.scope(args);
        List<Map<String,Object>> batches=jdbc.queryForList("SELECT l.dispatch_id AS dispatchId,l.dispatch_line_id AS dispatchLineId,"
            + " d.dispatch_no AS dispatchNo,"+BATCH+" l.sent_quantity AS quantity,d.sent_at AS sentAt,"
            + " COALESCE(SUM(h.quantity),0) AS handed,"
            + " COALESCE(SUM(CASE WHEN h.received_at IS NOT NULL THEN h.received_quantity END),0) AS signed,"
            + " COALESCE(SUM(CASE WHEN h.received_at IS NULL THEN h.quantity END),0) AS awaitingReceipt"
            + " FROM mes_plating_dispatch_line l JOIN mes_plating_dispatch d ON d.dispatch_id=l.dispatch_id"
            + " JOIN badge_order_stage s ON s.stage_id=l.stage_id"
            + " LEFT JOIN mes_plating_return_line r ON r.dispatch_line_id=l.dispatch_line_id"
            + " LEFT JOIN (mes_plating_handoff_line h LEFT JOIN mes_plating_inspection i ON i.inspection_id=h.inspection_id)"
            + " ON COALESCE(i.return_line_id,h.coat_return_line_id)=r.return_line_id"
            + " WHERE l.workorder_id=?"+scope+" GROUP BY l.workorder_id,l.dispatch_id,l.dispatch_line_id,l.sent_quantity,d.sent_at,d.dispatch_no"
            + " ORDER BY l.dispatch_line_id",args.toArray());
        for (Map<String,Object> batch:batches) {
            List<Map<String,Object>> related=tasks.stream().filter(t->Objects.equals(batch.get("dispatchLineId"),t.get("dispatchLineId")))
                .collect(Collectors.toList());
            batch.put("status",progress(batch,related));
        }
        for (Map<String,Object> task:tasks) if (task.get("dispatchId")==null) {
            batches.add(PlatingMobileService.map("batchNo",task.get("batchNo"),"quantity",task.get("quantity"),
                "status",STATUS.get(task.get("lane")),"sourceBatch",task.get("sourceBatch"),"key",task.get("key")));
        }
        return batches;
    }

    static String progress(Map<String,Object> batch,List<Map<String,Object>> related) {
        long total=num(batch,"quantity"),signed=num(batch,"signed"),pending=num(batch,"awaitingReceipt");
        long difference=num(batch,"handed")-signed-pending;
        List<String> parts=new ArrayList<>();
        if (signed>0) parts.add(signed+" 件已签收");
        if (pending>0) parts.add("合格 "+pending+" 件已发起交接");
        if (difference>0) parts.add(difference+" 件签收差异待核对");
        Map<String,Long> counts=new LinkedHashMap<>();
        for (Map<String,Object> task:related)
            counts.merge((String)task.get("lane"),num(task,"quantity"),Long::sum);
        for (Map.Entry<String,Long> entry:counts.entrySet()) {
            String status=STATUS.get(entry.getKey());
            if (parts.isEmpty() && counts.size()==1 && entry.getValue()==total) return status;
            parts.add(entry.getValue()+" 件"+status.replace("已外发，","").replace("已回货，",""));
        }
        return parts.isEmpty() ? "查看订单记录" : String.join(" · ",parts);
    }

    private static final String BASE=" FROM mes_plating_dispatch_line l JOIN badge_order_stage s ON s.stage_id=l.stage_id";
    private static final String LOT=BASE+" JOIN mes_plating_dispatch d ON d.dispatch_id=l.dispatch_id"
        + " JOIN mes_plating_return_line r ON r.dispatch_line_id=l.dispatch_line_id";
    private static final String HANDOFF=LOT+" LEFT JOIN mes_plating_inspection i ON i.return_line_id=r.return_line_id"
        + " JOIN mes_plating_handoff_line h ON h.inspection_id=i.inspection_id OR (h.inspection_id IS NULL"
        + " AND i.inspection_id IS NULL AND h.coat_return_line_id=r.return_line_id)"
        + " JOIN mes_plating_handoff outbox ON outbox.handoff_id=h.handoff_id";

    static List<Map<String,Object>> records(JdbcTemplate jdbc,long id) {
        List<Object> args=new ArrayList<>();
        args.add(id);
        String scope=PlatingMobileQueries.scope(args);
        List<Map<String,Object>> rows=jdbc.queryForList("SELECT CASE t.decision WHEN 'HOLD' THEN '暂扣' WHEN 'RELEASE'"
            + " THEN '主管放行' ELSE '核对实物' END AS title,t.quantity,t.created_at AS createdAt,t.reason AS remark,"
            + " t.actor_id AS actorId,t.source_batch AS sourceBatch FROM mes_plating_intake t"
            + " JOIN badge_order_stage s ON s.stage_id=t.stage_id WHERE t.workorder_id=?"+scope,args.toArray());
        String where=" WHERE l.workorder_id=?"+scope;
        Object[] bind=args.toArray();
        for (String query:Arrays.asList(
            "SELECT "+BATCH+"'登记外发' AS title,l.sent_quantity AS quantity,d.sent_at AS createdAt,d.supplier_name AS remark,"
                + " d.created_by AS actorId,l.dispatch_id AS dispatchId,d.dispatch_no AS dispatchNo"+BASE+" JOIN mes_plating_dispatch d ON d.dispatch_id=l.dispatch_id",
            "SELECT "+LOT_IDS+"IF(r.is_replate=1,'返镀回货','登记回货') AS title,r.quantity,t.received_at AS createdAt,t.created_by AS actorId"+LOT+" JOIN mes_plating_return t ON t.return_id=r.return_id",
            "SELECT "+LOT_IDS+"IF(r.is_replate=1,'复检','质检') AS title,i.quantity,i.inspected_at AS createdAt,"
                + " CONCAT('合格 ',i.qualified_quantity,' 件，待返镀 ',i.replate_quantity,' 件') AS remark,i.created_by AS actorId"
                + LOT+" JOIN mes_plating_inspection i ON i.return_line_id=r.return_line_id",
            "SELECT "+LOT_IDS+"'送返镀' AS title,p.quantity,p.sent_at AS createdAt,p.supplier_name AS remark,p.actor_id AS actorId"
                + LOT+" JOIN mes_plating_replate_dispatch p ON p.source_return_line_id=r.return_line_id",
            "SELECT "+LOT_IDS+"'发起交接' AS title,h.quantity,outbox.handoff_at AS createdAt,outbox.next_stage_name AS remark,"
                + " outbox.created_by AS actorId,outbox.handoff_id AS handoffId"+HANDOFF,
            "SELECT "+LOT_IDS+"'下游签收' AS title,h.received_quantity AS quantity,h.received_at AS createdAt,h.receiver_remark AS remark,"
                + " h.received_by AS actorId"+HANDOFF+" AND h.received_at IS NOT NULL",
            "SELECT "+LOT_IDS+"'镀层凭证' AS title,p.created_at AS createdAt,"
                + " p.photo_id AS photoId,p.created_by AS actorId,CONCAT('/mes/coating/lots/',r.return_line_id,"
                + " '/proof-photos/',p.photo_id,'/content') AS photoUrl"+LOT+" JOIN mes_coat_event e ON e.return_line_id=r.return_line_id"
                + " JOIN mes_coat_proof_photo c ON c.event_id=e.event_id JOIN badge_order_stage_photo p ON p.photo_id=c.photo_id"
                + " AND NOT EXISTS (SELECT 1 FROM badge_order_stage_photo_removal x WHERE x.photo_id=p.photo_id)",
            "SELECT DISTINCT "+BATCH+"'回货照片' AS title,p.created_at AS createdAt,r.return_id AS returnId,p.photo_id AS photoId,"
                + " p.created_by AS actorId,d.dispatch_no AS dispatchNo,CONCAT('/mes/plating/returns/',r.return_id,'/photos/',p.photo_id,'/content') AS photoUrl"
                + LOT+" JOIN mes_plating_return_photo p ON p.return_id=r.return_id"
                + " AND NOT EXISTS (SELECT 1 FROM badge_order_stage_photo sp JOIN mes_coat_proof_photo cp"
                + " ON cp.photo_id=sp.photo_id WHERE BINARY sp.storage_key=BINARY p.storage_key)",
            "SELECT DISTINCT "+BATCH+"'更正' AS title,c.created_at AS createdAt,c.reason AS remark,c.created_by AS actorId,"
                + " c.correction_id AS correctionId,c.status,d.dispatch_no AS dispatchNo"+BASE
                + " LEFT JOIN mes_plating_dispatch d ON d.dispatch_id=l.dispatch_id"
                + " LEFT JOIN mes_plating_return_line r ON r.dispatch_line_id=l.dispatch_line_id"
                + " LEFT JOIN mes_plating_inspection i ON i.return_line_id=r.return_line_id LEFT JOIN mes_plating_handoff_line h"
                + " ON h.inspection_id=i.inspection_id JOIN mes_plating_correction c ON (c.record_type='DISPATCH' AND c.record_id=l.dispatch_id)"
                + " OR (c.record_type='DISPATCH_LINE' AND c.record_id=l.dispatch_line_id) OR (c.record_type='RETURN' AND c.record_id=r.return_id)"
                + " OR (c.record_type='RETURN_LINE' AND c.record_id=r.return_line_id) OR (c.record_type='INSPECTION' AND c.record_id=i.inspection_id)"
                + " OR (c.record_type='HANDOFF' AND c.record_id=h.handoff_line_id)"
        )) rows.addAll(jdbc.queryForList(query+where,bind));
        rows.addAll(jdbc.queryForList("SELECT DISTINCT '交接更正' AS title,c.requested_at AS createdAt,c.reason AS remark,"
            + " c.requested_by AS actorId,c.correction_id AS correctionId,c.status,c.new_quantity AS quantity"
            + " FROM mes_stage_delivery_correction c JOIN mes_stage_exception_case x ON x.case_id=c.case_id"
            + " JOIN badge_order_stage s ON s.stage_id IN (x.source_stage_id,x.target_stage_id)"
            + " WHERE c.workorder_id=? AND s.workshop_code_snapshot IN ('FORGEFLOW-N008','FORGEFLOW-N009')"+scope,bind));
        Set<Long> actors=rows.stream().filter(row->row.get("actorId")!=null)
            .map(row->num(row,"actorId")).collect(Collectors.toSet());
        if (!actors.isEmpty()) {
            Map<Long,String> names=new HashMap<>();
            String placeholders=String.join(",",Collections.nCopies(actors.size(),"?"));
            for (Map<String,Object> actor:jdbc.queryForList("SELECT user_id AS id,COALESCE(NULLIF(TRIM(nick_name),''),"
                    + " user_name) AS name FROM sys_user WHERE user_id IN ("+placeholders+")",actors.toArray()))
                names.put(num(actor,"id"),(String)actor.get("name"));
            for (Map<String,Object> row:rows) if (row.get("actorId")!=null)
                row.put("actorName",names.getOrDefault(num(row,"actorId"),"操作员 #"+row.get("actorId")));
        }
        for (Map<String,Object> row : rows) {
            if (!row.containsKey("batchNo")) row.put("batchNo", null);
            if (!row.containsKey("isRemake")) row.put("isRemake", null);
            if (!row.containsKey("dispatchNo")) row.put("dispatchNo", null);
        }
        rows.sort(Comparator.comparing((Map<String,Object> row)->String.valueOf(row.get("createdAt"))).reversed());
        return rows;
    }
}
