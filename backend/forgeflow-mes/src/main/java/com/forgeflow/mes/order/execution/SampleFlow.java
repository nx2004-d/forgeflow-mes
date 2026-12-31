package com.forgeflow.mes.order.execution;

import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.order.OrderFields;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;

/** The caller holds the flow lock before the execution row. */
final class SampleFlow {
    private SampleFlow() {}

    static long actor() { return SecurityUtils.getUserId(); }
    static boolean permission(String key) {
        Set<String> permissions=SecurityUtils.getLoginUser().getPermissions();
        return permissions!=null && permissions.contains(key);
    }
    static long number(Map<String,Object> row,String name) { return ((Number)row.get(name)).longValue(); }
    static boolean yes(Object value) { return Boolean.TRUE.equals(value) || "1".equals(String.valueOf(value)); }
    static ServiceException conflict(String text) { return new ServiceException(text,409); }
    static ServiceException denied() { return new ServiceException("请由本单指定的经办人办理",403); }
    static String activeAt(String sequence) {
        return "(e.state='ACTIVE' OR (e.state='CHANGE_PENDING' AND EXISTS(SELECT 1 FROM mes_execution_change x "+
            "WHERE x.workorder_id=e.workorder_id AND x.revision=e.revision AND x.status='PENDING' AND x.first_seq>"+sequence+")))";
    }
    static String text(Object value,int max,String name) {
        String result=value instanceof String?((String)value).trim():"";
        if(result.length()>max || result.codePoints().allMatch(c->Character.isWhitespace(c)||Character.isSpaceChar(c)
                ||Character.getType(c)==Character.FORMAT) || result.codePoints().anyMatch(Character::isISOControl))
            throw OrderFields.bad("请填写"+name+"，最多 "+max+" 字");
        return result;
    }

    static Map<String,Object> replay(JdbcTemplate db,long order,String op,String hash) {
        List<Map<String,Object>> receipts=db.queryForList(
            "SELECT request_hash,actor_user_id,result_version,action_name FROM badge_order_flow_operation WHERE workorder_id=? AND operation_id=?",
            order,op);
        if(!receipts.isEmpty()) {
            Map<String,Object> receipt=receipts.get(0);
            if(!hash.equals(receipt.get("request_hash")) || actor()!=number(receipt,"actor_user_id"))
                throw conflict("此操作号已绑定其他请求，请刷新后核对");
            return result(order,op,number(receipt,"result_version"),(String)receipt.get("action_name"));
        }
        if(db.queryForObject("SELECT COUNT(*) FROM badge_order_flow_event WHERE workorder_id=? AND operation_id=?",
                Integer.class,order,op)>0) throw conflict("此操作号已用于其他工单动作");
        return null;
    }

    static Map<String,Object> record(JdbcTemplate db,long order,long stage,String op,String hash,String action,long version) {
        db.update("INSERT INTO badge_order_flow_operation(workorder_id,operation_id,actor_user_id,action_name,scope_stage_id,"+
            "request_hash,result_version,result_flow_status,result_current_stage_id,created_at) "+
            "SELECT workorder_id,?,?,?,?,?,version,flow_status,current_stage_id,NOW() FROM badge_order_flow WHERE workorder_id=?",
            op,actor(),action,stage,hash,order);
        return result(order,op,version,action);
    }

    private static Map<String,Object> result(long order,String op,long version,String action) {
        Map<String,Object> out=new LinkedHashMap<>();
        out.put("workorderId",order);
        out.put("operationId",op);
        out.put("version",version);
        if(action.startsWith("MOULD_")) out.put("completed","MOULD_REUSED".equals(action)||"MOULD_COMPLETED".equals(action));
        else out.put("phase","SAMPLE_BULK_RELEASED".equals(action)?"BULK":"SAMPLE");
        return out;
    }

    static void event(JdbcTemplate db,long order,long stage,String op,String action,String from,String to,long user,String note) {
        db.update("INSERT INTO badge_order_flow_event(flow_id,workorder_id,stage_id,attempt_no,event_type,from_status,"+
            "to_status,actor_user_id,remark,operation_id,source,created_at) SELECT flow_id,workorder_id,stage_id,attempt_no,"+
            "?,?,?,?,?,?,'AUTHENTICATED_API',NOW() FROM badge_order_stage WHERE workorder_id=? AND stage_id=?",
            action,from,to,user,note,op,order,stage);
    }

    static void setFlow(JdbcTemplate db,long order,long version,long stage,String status) {
        if("ACTIVE".equals(status) && db.queryForObject("SELECT COUNT(*) FROM badge_order_stage s "+
            "JOIN mes_order_execution e USING(workorder_id) WHERE s.workorder_id=? AND s.stage_id=? AND "+
            activeAt("s.seq_no"),Integer.class,order,stage)==0) status="ON_HOLD";
        if(db.update("UPDATE badge_order_flow SET flow_status=?,current_stage_id=?,version=version+1,updated_at=NOW() "+
                "WHERE workorder_id=? AND version=?",status,stage,order,version)!=1)
            throw conflict("订单工序已更新，请刷新并核对当前轮次");
    }

    static void handoff(JdbcTemplate db,long order,long next,String op) {
        if(db.update("UPDATE badge_order_stage s JOIN md_workshop m ON m.workshop_id=s.workshop_id "+
                "SET s.stage_status='WAIT_RECEIVE',s.handed_off_at=NOW(),s.updated_at=NOW() "+
                "WHERE s.workorder_id=? AND s.stage_id=? AND s.seq_no>0 AND s.stage_status='BLOCKED' AND m.enable_flag='Y'",order,next)!=1)
            throw conflict("下道工序已变更或停用，请主管核对路线");
        event(db,order,next,op+":next","HANDOFF_READY","BLOCKED","WAIT_RECEIVE",actor(),"按已核定的路线交接");
    }
}
