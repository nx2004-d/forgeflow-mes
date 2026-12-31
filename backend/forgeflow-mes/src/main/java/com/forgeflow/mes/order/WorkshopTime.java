package com.forgeflow.mes.order;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;

/** Read projections only. Database-generated DATETIMEs follow the MySQL session,
 * manual plating times are already in Beijing, and shipping always writes UTC. */
final class WorkshopTime {
    private WorkshopTime() { }

    static final String NOW="DATE_ADD(UTC_TIMESTAMP(),INTERVAL 8 HOUR)";
    static final String TODAY="DATE("+NOW+")";
    private static final String OFFSET="TIMESTAMPDIFF(SECOND,CURRENT_TIMESTAMP(),"+NOW+")";
    // Convert the bounds, not the indexed columns. Use a half-open interval for the factory day.
    static final String MIDNIGHT="TIMESTAMPADD(SECOND,-("+OFFSET+"),CAST(? AS DATETIME))";

    static String local(String column) {
        return "TIMESTAMPADD(SECOND,"+OFFSET+","+column+")";
    }

    // A linked physical arrival can be entered manually. Normal signatures use NOW(),
    // including automatic coating receipts that have no matching manual request.
    private static final String MANUAL=" JOIN mes_plating_request pr ON pr.request_id=LOWER(cr.operation_id)"
        +" AND pr.actor_id=cr.actor_id AND pr.request_route IN (CONCAT('coating/',cr.return_line_id,'/receive'),"
        +"CONCAT('coating/',cr.return_line_id,'/exception-receive'))";

    static String receipt(String line) {
        return "IF(EXISTS(SELECT 1 FROM mes_coat_allocation ca JOIN mes_coat_receipt cr ON cr.receipt_id=ca.receipt_id"
            +MANUAL+" WHERE ca.handoff_line_id="+line+".handoff_line_id AND cr.actual_at="+line+".received_at"
            +" AND cr.actor_id="+line+".received_by),"+line+".received_at,"+local(line+".received_at")+")";
    }

    static final String STAGE_RECEIPT=stageReceipt("s");

    static String stageReceipt(String stage) {
        String received=stage+".received_at";
        return "IF(EXISTS(SELECT 1 FROM mes_coat_route route"
            +" JOIN mes_plating_dispatch_line dl ON dl.stage_id=route.source_stage_id"
            +" JOIN mes_plating_return_line rl ON rl.dispatch_line_id=dl.dispatch_line_id"
            +" JOIN mes_coat_receipt cr ON cr.return_line_id=rl.return_line_id"+MANUAL
            +" WHERE dl.workorder_id="+stage+".workorder_id AND route.target_stage_id="+stage+".stage_id"
            +" AND route.arrival_only=0 AND cr.actual_at="+received+" AND cr.actor_id="+stage+".received_by),"
            +received+","+local(received)+")";
    }

    // Service projections for photos and replates already contain JDBC DATETIMEs.
    static void localCreatedAt(JdbcTemplate db,List<Map<String,Object>> records) {
        if(records.isEmpty())return;
        int offset=db.queryForObject("SELECT "+OFFSET,Integer.class);
        if(offset==0)return;
        for(Map<String,Object> row:records) {
            Object at=row.get("createdAt");
            if(at==null)continue;
            LocalDateTime time=at instanceof Timestamp?((Timestamp)at).toLocalDateTime():(LocalDateTime)at;
            row.put("createdAt",time.plusSeconds(offset));
        }
    }
}
