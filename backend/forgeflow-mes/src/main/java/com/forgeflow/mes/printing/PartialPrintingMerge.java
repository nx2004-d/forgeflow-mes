package com.forgeflow.mes.printing;

import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

/** The final print return is the rendezvous for independently processed rework batches. */
public final class PartialPrintingMerge {
    private PartialPrintingMerge() {}

    public static final String CHILD = "EXISTS (SELECT 1 FROM mes_partial_rework_batch b WHERE b.workorder_id=w.workorder_id"
        + " AND b.root_order_id<>b.workorder_id AND b.state IN ('ACTIVE','MERGED'))";
    public static final String PRINT_ORDER = "(COALESCE(w.parent_id,0)=0 OR "+CHILD+") AND "+
        com.forgeflow.mes.order.ExecutionGuard.LEGACY_ORDER;
    public static final String BATCH_FIELDS = ", (SELECT CAST(root.serial_no AS CHAR) FROM mes_partial_rework_batch b"
        + " JOIN pro_workorder root ON root.workorder_id=b.root_order_id WHERE b.workorder_id=w.workorder_id"
        + " AND b.root_order_id<>b.workorder_id) AS rootSerialNo"
        + ", (SELECT root.workorder_code FROM mes_partial_rework_batch b"
        + " JOIN pro_workorder root ON root.workorder_id=b.root_order_id WHERE b.workorder_id=w.workorder_id"
        + " AND b.root_order_id<>b.workorder_id) AS rootOrderNo"
        + ", (SELECT b.batch_code FROM mes_partial_rework_batch b WHERE b.workorder_id=w.workorder_id"
        + " AND b.root_order_id<>b.workorder_id) AS batchCode"
        + ", (SELECT b.quantity FROM mes_partial_rework_batch b WHERE b.workorder_id=w.workorder_id"
        + " AND b.root_order_id<>b.workorder_id) AS batchQuantity"
        + ", (SELECT b.state FROM mes_partial_rework_batch b WHERE b.workorder_id=w.workorder_id) AS partialBatchState";

    public static boolean child(JdbcTemplate db,long id) {
        return Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM mes_partial_rework_batch"
            +" WHERE workorder_id=? AND root_order_id<>workorder_id AND state='ACTIVE')",Boolean.class,id));
    }

    public static boolean knownChild(JdbcTemplate db,long id) {
        return Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM mes_partial_rework_batch"
            +" WHERE workorder_id=? AND root_order_id<>workorder_id)",Boolean.class,id));
    }

    public static boolean parked(JdbcTemplate db,long id) {
        return Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM mes_partial_rework_batch"
            +" WHERE workorder_id=? AND state='SPLIT')",Boolean.class,id));
    }

    /** Called with the leaf flow locked after its N017 return ledger and stage completion have been written. */
    public static void complete(JdbcTemplate db,long leaf,String op,LoginUser user) {
        List<Map<String,Object>> rows=db.queryForList("SELECT root_order_id AS rootId,quantity FROM mes_partial_rework_batch"
            +" WHERE workorder_id=? AND root_order_id<>workorder_id AND state='ACTIVE'",leaf);
        if(rows.size()!=1) throw conflict("返工批次已变化，请刷新核对");
        long root=num(rows.get(0),"rootId"), quantity=num(rows.get(0),"quantity");
        // A split and a final return both lock their own leaf flow first, then this common root batch.
        Map<String,Object> master=db.queryForMap("SELECT quantity,state FROM mes_partial_rework_batch"
            +" WHERE workorder_id=? AND root_order_id=workorder_id FOR UPDATE",root);
        if(!"SPLIT".equals(master.get("state"))) throw conflict("主订单汇总状态已变化");
        long returned=db.queryForObject("SELECT COALESCE(SUM(m.quantity),0) FROM badge_order_stage s"
            +" JOIN mes_print_production_movement m ON m.stage_id=s.stage_id AND m.attempt_no=s.attempt_no"
            +" WHERE s.workorder_id=? AND s.workshop_code_snapshot='FORGEFLOW-N017' AND s.stage_status='DONE'",Long.class,leaf);
        if(returned!=quantity) throw conflict("本批实际印刷回厂件数未达到批次数量，不能汇总");
        if(db.update("UPDATE mes_partial_rework_batch SET state='MERGED',merged_at=NOW()"
                +" WHERE workorder_id=? AND state='ACTIVE'",leaf)!=1) throw conflict("本批返工已经汇总");
        db.update("UPDATE badge_order_stage SET stage_status='SKIPPED',updated_at=NOW() WHERE workorder_id=?"
            +" AND workshop_code_snapshot IN ('FORGEFLOW-N020','FORGEFLOW-N021') AND stage_status='BLOCKED'",leaf);
        db.update("UPDATE pro_workorder SET status='FINISHED',update_by=?,update_time=NOW() WHERE workorder_id=?",user.getUsername(),leaf);
        Map<String,Object> sum=db.queryForMap("SELECT COALESCE(SUM(quantity),0) AS total,"
            +" COALESCE(SUM(IF(state='MERGED',quantity,0)),0) AS returned,"
            +" SUM(state='ACTIVE') AS active FROM mes_partial_rework_batch WHERE root_order_id=?"
            +" AND workorder_id<>root_order_id AND state IN ('ACTIVE','MERGED')",root);
        if(num(sum,"total")!=num(master,"quantity")) throw conflict("主订单返工批次数量不守恒，请主管核对");
        if(num(sum,"active")!=0) return;
        if(num(sum,"returned")!=num(master,"quantity")) throw conflict("主订单印刷回厂汇总数量不正确");
        Map<String,Object> flow=db.queryForMap("SELECT flow_id AS id,flow_status AS status,current_stage_id AS currentStage"
            +" FROM badge_order_flow WHERE workorder_id=? FOR UPDATE",root);
        if(!"ON_HOLD".equals(flow.get("status"))) throw conflict("主订单已离开返工汇总状态");
        long flowId=num(flow,"id");
        List<Map<String,Object>> stages=db.queryForList("SELECT stage_id AS id,seq_no AS seqNo,attempt_no AS attempt,"
            +" s.workshop_id AS workshop,stage_status AS status,workshop_code_snapshot AS code,m.enable_flag AS enabled FROM badge_order_stage s"
            +" JOIN md_workshop m ON m.workshop_id=s.workshop_id"
            +" WHERE flow_id=? AND s.seq_no>0 AND workshop_code_snapshot IN ('FORGEFLOW-N026','FORGEFLOW-N015','FORGEFLOW-N016','FORGEFLOW-N017','FORGEFLOW-N020')"
            +" ORDER BY seq_no FOR UPDATE",flowId);
        String[] codes={"FORGEFLOW-N026","FORGEFLOW-N015","FORGEFLOW-N016","FORGEFLOW-N017","FORGEFLOW-N020"};
        if(stages.size()!=codes.length || num(stages.get(0),"id")!=num(flow,"currentStage")) throw conflict("主订单汇总路线不正确");
        for(int i=0;i<stages.size();i++) {
            Map<String,Object> stage=stages.get(i);
            if(!codes[i].equals(stage.get("code")) || !(i==0?"ROUTE_HOLD":"BLOCKED").equals(stage.get("status")))
                throw conflict("主订单工序状态已变化，请主管核对返工汇总");
            boolean next=i==stages.size()-1;
            if(next && !"Y".equals(stage.get("enabled"))) throw conflict("包装品检部门已停用，请主管恢复后再汇总");
            String state=next?"WAIT_RECEIVE":"DONE";
            long stageId=num(stage,"id");
            db.update("UPDATE badge_order_stage SET stage_status=?,completed_at=IF(?='DONE',NOW(),NULL),"
                +" completed_by=IF(?='DONE',?,NULL),handed_off_at=IF(?='WAIT_RECEIVE',NOW(),handed_off_at),updated_at=NOW()"
                +" WHERE stage_id=?",state,state,state,user.getUserId(),state,stageId);
            db.update("INSERT INTO badge_order_flow_event(flow_id,workorder_id,stage_id,event_type,attempt_no,from_status,to_status,"
                +" actor_user_id,actor_workshop_id,remark,operation_id,source,created_at)"
                +" VALUES(?,?,?,?,?,?,?,?,?,?,?,'AUTHENTICATED_API',NOW())",flowId,root,stageId,
                next?"HANDOFF_READY":"PARTIAL_BATCH_MERGED",num(stage,"attempt"),stage.get("status"),state,user.getUserId(),
                num(stage,"workshop"),"印刷回厂各批次已全部核对汇总，共 "+num(master,"quantity")+" 件",op+":merge:"+stageId);
        }
        db.update("UPDATE badge_order_flow SET flow_status='ACTIVE',current_stage_id=?,version=version+1,updated_at=NOW() WHERE flow_id=?",
            num(stages.get(stages.size()-1),"id"),flowId);
        db.update("UPDATE mes_partial_rework_batch SET state='MERGED',merged_at=NOW() WHERE workorder_id=? AND state='SPLIT'",root);
    }

    private static long num(Map<String,Object> row,String key) {
        Object value=row.get(key);
        return value==null?0:((Number)value).longValue();
    }
    private static ServiceException conflict(String text) { return new ServiceException(text,409); }
}
