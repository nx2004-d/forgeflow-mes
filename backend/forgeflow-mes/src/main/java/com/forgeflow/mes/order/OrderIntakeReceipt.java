package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.badge.service.BadgeOrderFlowService;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import static com.forgeflow.mes.order.ExecutionRegistry.*;
import static com.forgeflow.mes.order.OrderFields.*;

/** One actor and one immutable submission. A new workbook or changed input needs a new request UUID. */
final class OrderIntakeReceipt {
    private final JdbcTemplate db;
    private final String operation,fingerprint,source;
    private final Long serial,batch,row;
    private final long user=actor();

    OrderIntakeReceipt(JdbcTemplate db,OrderAccess access,Map<String,Object> input,ExecutionPlan plan) {
        this.db=db;
        operation=BadgeOrderFlowService.normalizeOperation(Objects.toString(input.get(plan==null?"operationId":"createOperationId"),null));
        fingerprint=hash(input);
        serial=plan==null?null:plan.serial;
        source=plan==null?"EXCEL":plan.source;
        batch=ExecutionPlan.id(input.get("batchId"));
        row=ExecutionPlan.id(input.get("rowNo"));
        if(batch!=null || row!=null || plan==null) {
            if(!"EXCEL".equals(source) || batch==null || row==null || row<2 || row>20001) throw bad("请核对工作簿批次和原始行号");
            access.permission("mes:pro:workorder:list");
            if(db.queryForObject("SELECT COUNT(*) FROM mes_order_intake_batch WHERE batch_id=? AND actor=?",Integer.class,batch,user)!=1)
                throw new ServiceException("请使用本人已留存的导入批次",403);
        }
        List<Map<String,Object>> previous=db.queryForList("SELECT actor,request_hash,outcome FROM mes_order_intake_receipt WHERE operation_id=?",operation);
        if(!previous.isEmpty()) {
            verify(previous.get(0));
            if("REVIEW".equals(previous.get(0).get("outcome"))) throw conflict("本次入单已有待核对回执，请核对原单与变更记录");
        }
    }

    private void verify(Map<String,Object> saved) {
        if(number(saved.get("actor"))!=user || !fingerprint.equals(saved.get("request_hash")))
            throw conflict("入单操作号已用于其他内容或人员，请核对原回执");
    }

    Map<String,Object> record(Long id,String outcome,String issue,String proposal) {
        db.update("INSERT INTO mes_order_intake_receipt(operation_id,actor,request_hash,source,batch_id,row_no,workorder_id,serial_no,"+
            "outcome,issue,proposal_hash) VALUES(?,?,?,?,?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE receipt_id=receipt_id",
            operation,user,fingerprint,source,batch,row,id,serial,outcome,issue,proposal);
        Map<String,Object> saved=db.queryForMap("SELECT receipt_id,actor,request_hash,workorder_id,outcome FROM mes_order_intake_receipt WHERE operation_id=?",operation);
        verify(saved);
        if(!Objects.equals(id,saved.get("workorder_id"))) throw conflict("回执关联的工单不一致，请核对原操作");
        return map("receiptId",saved.get("receipt_id"),"operationId",operation,"outcome",saved.get("outcome"),
            "batchId",batch,"rowNo",row,"workorderId",id);
    }

    static Map<String,Object> parseError(JdbcTemplate db,OrderAccess access,Map<String,Object> input) {
        access.permission("mes:pro:workorder:add");
        keys(input,"batchId","rowNo","operationId","issue");
        String code=Objects.toString(input.get("issue"),"");
        String issue;
        switch (code) {
            case "SERIAL":issue="流水号无效";break;
            case "DUPLICATE":issue="工作表内同号资料不一致";break;
            case "ROW":issue="单元格、公式或图稿位置异常";break;
            case "FIELDS":issue="必填项、日期或人员需核对";break;
            default:throw bad("只接受指定的解析异常类型");
        }
        return new OrderIntakeReceipt(db,access,input,null).record(null,"PARSE_ERROR",issue,null);
    }

    static Map<String,Object> page(JdbcTemplate db,OrderAccess access,Map<String,String> query) {
        access.permission("mes:pro:workorder:list");
        boolean reviewer=access.has("mes:order:approve");
        if(!reviewer) access.permission("mes:pro:workorder:add");
        keys(new HashMap<String,Object>(query),"serialNo","batchId","before","review");
        if(query.containsKey("review") && !Arrays.asList("true","false").contains(query.get("review"))) throw bad("待核对筛选项无效");
        List<Object> args=new ArrayList<>();
        StringBuilder where=new StringBuilder(" WHERE ");
        where.append(reviewer?"(r.actor=? OR r.workorder_id IS NOT NULL)":"r.actor=?");
        args.add(actor());
        Long serial=ExecutionPlan.id(query.get("serialNo")),batch=ExecutionPlan.id(query.get("batchId")),cursor=ExecutionPlan.id(query.get("before"));
        if(serial!=null) {where.append(" AND r.serial_no=?");args.add(serial);}
        if(batch!=null) {where.append(" AND r.batch_id=?");args.add(batch);}
        if(cursor!=null) {where.append(" AND r.receipt_id<?");args.add(cursor);}
        if("true".equals(query.get("review"))) where.append(" AND r.outcome IN ('REVIEW','PARSE_ERROR') AND (c.status IS NULL OR c.status='PENDING')");
        List<Map<String,Object>> rows=db.queryForList(
            "SELECT r.receipt_id receiptId,r.actor,r.source,r.batch_id batchId,r.row_no rowNo,r.workorder_id workorderId,"+
            "CAST(r.serial_no AS CHAR) serialNo,r.outcome,r.issue,r.created_at createdAt,b.sheet_name sheetName,"+
            "c.status reviewStatus,c.decided_by decidedBy,c.decided_at decidedAt,"+
            "(SELECT e.action FROM mes_execution_receipt e WHERE e.workorder_id=r.workorder_id "+
            "ORDER BY e.result_version DESC LIMIT 1) lastAction "+
            "FROM mes_order_intake_receipt r LEFT JOIN mes_order_intake_batch b ON b.batch_id=r.batch_id AND b.actor=r.actor "+
            "LEFT JOIN mes_execution_change c ON c.change_id=r.change_id AND c.workorder_id=r.workorder_id"+
            where+" ORDER BY r.receipt_id DESC LIMIT 31",args.toArray());
        boolean more=rows.size()>30;
        if(more) rows.remove(30);
        return map("rows",rows,"more",more);
    }
}
