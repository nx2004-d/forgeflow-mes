package com.forgeflow.mes.order.routing;

import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.order.OrderSerialSequence;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.*;

import static com.forgeflow.mes.order.OrderFields.bad;
import static com.forgeflow.mes.order.routing.RoutePlanService.*;

/** Split a single inspected lot into independently routed internal batches. */
public final class PartialRework {
    private PartialRework() {}

    private static final List<String> TRIAL_STAGES = Arrays.asList("FORGEFLOW-N011","FORGEFLOW-N013","FORGEFLOW-N014",
        "FORGEFLOW-N026","FORGEFLOW-N015","FORGEFLOW-N016","FORGEFLOW-N017","FORGEFLOW-N020","FORGEFLOW-N021");

    public static Map<String,Object> batch(JdbcTemplate jdbc,long id) {
        List<Map<String,Object>> rows=jdbc.queryForList("SELECT b.workorder_id AS workorderId,b.root_order_id AS rootOrderId,"+
            "b.parent_order_id AS parentOrderId,b.batch_code AS batchCode,b.quantity,b.state AS batchState,"+
            "w.serial_no AS rootSerialNo FROM mes_partial_rework_batch b JOIN pro_workorder w ON w.workorder_id=b.root_order_id WHERE b.workorder_id=?",id);
        return rows.isEmpty()?Collections.emptyMap():rows.get(0);
    }

    public static long rootId(JdbcTemplate jdbc,long id) {
        Map<String,Object> batch=batch(jdbc,id);
        return batch.isEmpty()?id:number(batch.get("rootOrderId"));
    }

    public static boolean parked(JdbcTemplate jdbc,long id) { return "SPLIT".equals(batch(jdbc,id).get("batchState")); }

    public static boolean child(JdbcTemplate jdbc,long id) {
        return batch(jdbc,id).get("parentOrderId")!=null;
    }

    public static void decorate(JdbcTemplate jdbc,Map<String,Object> row) {
        long id=number(row.get("workorderId"));
        Map<String,Object> batch=batch(jdbc,id);
        if(batch.isEmpty()) return;
        for(String key:Arrays.asList("rootOrderId","rootSerialNo","batchCode","batchState","parentOrderId")) row.put(key,batch.get(key));
        row.put("partialParked","SPLIT".equals(batch.get("batchState")));
    }

    static boolean eligible(JdbcTemplate jdbc,long id,Map<String,Object> row,List<Map<String,Object>> stages) {
        if(!"FORGEFLOW-N026".equals(row.get("code")) || row.get("quantity")==null ||
            !Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM badge_order_flow f JOIN mes_order_route r USING(workorder_id) "+
                "WHERE f.workorder_id=? AND f.template_version='multi-v1' AND r.needs_print=1)",Boolean.class,id))) return false;
        Map<String,Object> batch=batch(jdbc,id);
        if(!batch.isEmpty() && !"ACTIVE".equals(batch.get("batchState"))) return false;
        List<Map<String,Object>> tail=stages.stream().filter(s->number(s.get("seqNo"))>=number(row.get("seqNo"))-3).collect(java.util.stream.Collectors.toList());
        if(tail.size()!=TRIAL_STAGES.size()) return false;
        for(int i=0;i<tail.size();i++) if(!TRIAL_STAGES.get(i).equals(tail.get(i).get("code")) || !"Y".equals(tail.get(i).get("departmentEnabled"))) return false;
        return true;
    }

    static String split(JdbcTemplate jdbc,long id,Map<String,Object> row,List<Map<String,Object>> stages,long request,int defects,String operation) {
        if(!eligible(jdbc,id,row,stages)) throw conflict("此路线暂不支持部分返工，请核对上色、细检及完整印刷路线");
        int quantity=new java.math.BigDecimal(row.get("quantity").toString()).intValueExact();
        if(defects<1 || defects>=quantity) throw bad("部分返工件数必须少于本批全部件数");
        long root=rootId(jdbc,id);
        if(root==id) jdbc.update("INSERT INTO mes_partial_rework_batch(workorder_id,root_order_id,batch_code,quantity,state) "+
            "VALUES(?,?,?,?,'SPLIT')",id,root,String.valueOf(row.get("serialNo")),quantity);
        // Every split and printing merge first locks its own flow, then this original quantity ledger row.
        if(jdbc.queryForList("SELECT workorder_id FROM mes_partial_rework_batch WHERE workorder_id=? AND state='SPLIT' FOR UPDATE",root).isEmpty())
            throw conflict("批次已汇总，请刷新工单");
        if(root!=id && jdbc.update("UPDATE mes_partial_rework_batch SET state='SPLIT' WHERE workorder_id=? AND state='ACTIVE' AND quantity=?",id,quantity)!=1)
            throw conflict("本批状态已变化，请刷新工单");
        long good=createChild(jdbc,root,id,request,quantity-defects,false,operation);
        long bad=createChild(jdbc,root,id,request,defects,true,operation);
        long source=stage(jdbc,bad,"FORGEFLOW-N026"), target=stage(jdbc,bad,"FORGEFLOW-N011");
        if(jdbc.update("UPDATE mes_route_request SET original_order_id=?,workorder_id=?,stage_id=?,target_stage_id=? "+
            "WHERE id=? AND workorder_id=? AND status='APPROVED' AND quality_check_id IS NOT NULL",id,bad,source,target,request,id)!=1) throw conflict("返工审批或质检记录已变化，请刷新核对");
        jdbc.update("UPDATE mes_order_route SET return_stage_id=? WHERE workorder_id=?",target,bad);
        long total=jdbc.queryForObject("SELECT COALESCE(SUM(quantity),0) FROM mes_partial_rework_batch WHERE root_order_id=? AND workorder_id<>root_order_id "+
            "AND state IN ('ACTIVE','MERGED')",Long.class,root);
        long expected=jdbc.queryForObject("SELECT quantity FROM mes_partial_rework_batch WHERE workorder_id=?",Long.class,root);
        if(total!=expected) throw conflict("生产批次数量与原订单不符，请核对");
        return "部分返工已分批：合格 "+(quantity-defects)+" 件待印刷，返工 "+defects+" 件待退回（批次 "+
            batch(jdbc,bad).get("batchCode")+"）；合格批次 "+batch(jdbc,good).get("batchCode");
    }

    static Long inspectionPhoto(JdbcTemplate jdbc,long id,Map<String,Object> row) {
        List<Long> photos=jdbc.queryForList("SELECT p.photo_id FROM badge_order_stage_photo p WHERE p.workorder_id=? AND p.stage_id=? AND p.attempt_no=? "+
            "AND p.mime_type IN ('image/png','image/jpeg') AND NOT EXISTS(SELECT 1 FROM badge_order_stage_photo_removal d WHERE d.photo_id=p.photo_id) "+
            "AND NOT EXISTS(SELECT 1 FROM badge_order_stage_photo r WHERE r.workorder_id=p.workorder_id AND r.stage_id=p.stage_id "+
            "AND r.attempt_no=p.attempt_no AND r.photo_id>p.photo_id AND r.mould_slot IS NULL AND p.mould_slot IS NULL AND r.replacement=1) "+
            "ORDER BY p.photo_id DESC LIMIT 1",Long.class,id,row.get("currentStageId"),row.get("attemptNo"));
        return photos.isEmpty()?null:photos.get(0);
    }

    private static long createChild(JdbcTemplate jdbc,long root,long parent,long request,int quantity,boolean rework,String operation) {
        long serial=new OrderSerialSequence(jdbc).next();
        String code="RP"+serial;
        String batchCode=jdbc.queryForObject("SELECT CONCAT(serial_no,'-B',?) FROM pro_workorder WHERE workorder_id=?",String.class,serial,root);
        jdbc.update("INSERT INTO pro_workorder(workorder_code,serial_no,serial_origin,workorder_name,order_source,source_code,product_id,product_code,product_name,"+
            "product_spc,unit_of_measure,unit_name,quantity,quantity_produced,client_id,client_code,client_name,request_date,parent_id,ancestors,status,remark,"+
            "batch_code,workorder_type,design_no,production_sheet_version,business_order_type,order_date,purchase_order_no,delivery_note,packaging_requirements,"+
            "process_requirements,polishing_requirements,plating_requirements,accessory_requirements,back_requirements,size_description,material_description,"+
            "thickness_description,production_instructions,quantity_specified,create_by,create_time) "+
            "SELECT ?,?,'NORMAL',workorder_name,'ORDER',source_code,product_id,product_code,product_name,product_spc,unit_of_measure,unit_name,?,0,"+
            "client_id,client_code,client_name,request_date,?,CONCAT('0,',?),'CONFIRMED',remark,?,workorder_type,design_no,production_sheet_version,"+
            "business_order_type,order_date,purchase_order_no,delivery_note,packaging_requirements,process_requirements,polishing_requirements,plating_requirements,"+
            "accessory_requirements,back_requirements,size_description,material_description,thickness_description,production_instructions,1,?,NOW() "+
            "FROM pro_workorder WHERE workorder_id=?",code,serial,quantity,root,root,batchCode,SecurityUtils.getUsername(),parent);
        long child=jdbc.queryForObject("SELECT workorder_id FROM pro_workorder WHERE workorder_code=?",Long.class,code);
        String childOp=UUID.randomUUID().toString();
        jdbc.update("INSERT INTO badge_order_flow(workorder_id,flow_status,qr_payload,create_operation_id,created_by,version,created_at,started_at,updated_at,template_version) "+
            "SELECT ?,?,REPLACE(qr_payload,(SELECT workorder_code FROM pro_workorder WHERE workorder_id=?),?),?,?,0,NOW(),NOW(),NOW(),template_version "+
            "FROM badge_order_flow WHERE workorder_id=?",child,rework?"ON_HOLD":"ACTIVE",parent,code,childOp,SecurityUtils.getUserId(),parent);
        long flow=jdbc.queryForObject("SELECT flow_id FROM badge_order_flow WHERE workorder_id=?",Long.class,child);
        String currentCode=rework?"FORGEFLOW-N026":"FORGEFLOW-N015";
        int currentSeq=jdbc.queryForObject("SELECT seq_no FROM badge_order_stage WHERE workorder_id=? AND workshop_code_snapshot=? AND seq_no>0",Integer.class,parent,currentCode);
        jdbc.update("INSERT INTO badge_order_stage(flow_id,workorder_id,seq_no,workshop_id,workshop_code_snapshot,workshop_name_snapshot,workstation_id,stage_status,"+
            "attempt_no,handed_off_at,updated_at) SELECT ?,?,seq_no,workshop_id,workshop_code_snapshot,workshop_name_snapshot,workstation_id,"+
            "CASE WHEN seq_no<? THEN 'DONE' WHEN seq_no=? THEN ? ELSE 'BLOCKED' END, attempt_no,IF(seq_no=?,NOW(),NULL),NOW() "+
            "FROM badge_order_stage WHERE workorder_id=? AND seq_no>0 ORDER BY seq_no",flow,child,currentSeq,currentSeq,rework?"ROUTE_HOLD":"WAIT_RECEIVE",currentSeq,parent);
        long current=stage(jdbc,child,currentCode);
        jdbc.update("UPDATE badge_order_flow SET current_stage_id=? WHERE workorder_id=?",current,child);
        jdbc.update("INSERT INTO mes_order_route(workorder_id,craft,material,needs_print,reuse_mould,mould_serial,template_id,template_version,source) "+
            "SELECT ?,craft,material,needs_print,reuse_mould,mould_serial,template_id,template_version,source FROM mes_order_route WHERE workorder_id=?",child,parent);
        // Pin an inherited effective policy so a later global activation cannot silently change an existing lot.
        jdbc.update("INSERT INTO mes_quality_policy(workorder_id,start_after,enabled,strict_photos,modes,actor) "+
            "SELECT ?,0,enabled,strict_photos,modes,actor FROM mes_quality_policy WHERE workorder_id=? OR (workorder_id IS NULL AND start_after<?) "+
            "ORDER BY workorder_id IS NOT NULL DESC,id DESC LIMIT 1",child,parent,parent);
        jdbc.update("INSERT IGNORE INTO mes_quality_policy(workorder_id,start_after,enabled,strict_photos,modes,actor) VALUES(?,0,0,0,'{}',?)",child,SecurityUtils.getUserId());
        jdbc.update("INSERT INTO mes_partial_rework_batch(workorder_id,root_order_id,parent_order_id,request_id,batch_code,quantity,state) "+
            "VALUES(?,?,?,?,?,?,'ACTIVE')",child,root,parent,request,batchCode,quantity);
        com.forgeflow.mes.order.quality.QualityArtworkService.inherit(jdbc,parent,child);
        jdbc.update("INSERT INTO badge_order_flow_event(flow_id,workorder_id,stage_id,event_type,attempt_no,to_status,actor_user_id,remark,operation_id,source,created_at) "+
            "SELECT ?,?,stage_id,?,attempt_no,stage_status,?,?,?,'ROUTE',NOW() FROM badge_order_stage WHERE stage_id=?",flow,child,
            rework?"PARTIAL_REWORK_BATCH":"HANDOFF_READY",SecurityUtils.getUserId(),"部分返工分批：承接来源工单实检记录，"+quantity+" 件",operation+(rework?":bad":":good"),current);
        return child;
    }

    private static long stage(JdbcTemplate jdbc,long id,String code) {
        return jdbc.queryForObject("SELECT stage_id FROM badge_order_stage WHERE workorder_id=? AND workshop_code_snapshot=? AND seq_no>0",Long.class,id,code);
    }

    public static Map<String,Object> summary(JdbcTemplate jdbc,long id) {
        Map<String,Object> batch=batch(jdbc,id);
        if(batch.isEmpty()) return Collections.emptyMap();
        long root=number(batch.get("rootOrderId"));
        List<Map<String,Object>> batches=jdbc.queryForList("SELECT b.workorder_id AS workorderId,b.parent_order_id AS parentOrderId,b.batch_code AS batchCode,"+
            "b.quantity,b.state,b.created_at AS createdAt,b.merged_at AS mergedAt,w.serial_no AS serialNo,f.flow_status AS flowStatus,"+
            "s.workshop_name_snapshot AS currentStageName,s.workshop_code_snapshot AS currentStageCode,s.attempt_no AS attemptNo "+
            "FROM mes_partial_rework_batch b JOIN pro_workorder w USING(workorder_id) JOIN badge_order_flow f USING(workorder_id) "+
            "LEFT JOIN badge_order_stage s ON s.stage_id=f.current_stage_id WHERE b.root_order_id=? AND b.workorder_id<>b.root_order_id ORDER BY b.workorder_id",root);
        Map<String,Object> original=batch(jdbc,root);
        long active=batches.stream().filter(b->"ACTIVE".equals(b.get("state"))).mapToLong(b->number(b.get("quantity"))).sum();
        long merged=batches.stream().filter(b->"MERGED".equals(b.get("state"))).mapToLong(b->number(b.get("quantity"))).sum();
        return map("rootOrderId",root,"rootSerialNo",original.get("rootSerialNo"),"orderQuantity",original.get("quantity"),
            "activeQuantity",active,"mergedQuantity",merged,"state",original.get("batchState"),"batches",batches);
    }
}
