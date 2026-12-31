package com.forgeflow.mes.order.execution;

import com.forgeflow.mes.badge.domain.BadgeFlowOrder;
import com.forgeflow.mes.badge.domain.BadgeFlowOrder.Stage;
import com.forgeflow.mes.badge.service.BadgeFlowActionService.BatchContext;
import com.forgeflow.mes.order.OrderFields;
import com.forgeflow.mes.order.ReviewArtwork;
import com.forgeflow.mes.order.quality.QualityGate;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import java.util.function.LongConsumer;
import static com.forgeflow.mes.order.execution.SampleFlow.*;

/** One immutable, signed comparison per physical mould. Product pieces are never written here. */
public final class MouldReports {
    private final JdbcTemplate db;
    public MouldReports(JdbcTemplate db) { this.db=db; }

    public static boolean explicit(BatchContext ctx) {
        return "explicit-v1".equals(ctx.order().getTemplateVersion());
    }

    public static void legacyOnly(BatchContext ctx) {
        if(explicit(ctx)) throw conflict("本单由指定刻模人员核实旧模或逐套对稿报工，不能跳转或直接完工");
    }

    public static String queueScope() {
        return " AND (COALESCE(f.template_version,'')<>'explicit-v1' OR (m.seq_no>0 AND "+
            "(m.stage_id=f.current_stage_id OR m.stage_status='DONE') AND EXISTS ("+
            "SELECT 1 FROM mes_order_execution e JOIN badge_user_department a ON a.user_id=e.mould_user_id "+
            "AND a.workshop_id=m.workshop_id WHERE e.workorder_id=w.workorder_id AND e.mould_user_id=? "+
            "AND "+activeAt("m.seq_no")+" AND e.artwork_id IS NOT NULL)))";
    }

    private Map<String,Object> assigned(long id,Stage stage) {
        if(!permission("mes:mould:intake") || stage.getSeqNo()<1 || !"FORGEFLOW-N002".equals(stage.getWorkshopCodeSnapshot())) throw denied();
        List<Map<String,Object>> rows=db.queryForList(
            "SELECT "+activeAt("?")+" AS allowed,e.mould_count AS mouldCount,art.artwork_id AS artworkId,e.revision,w.reorder_source_id AS sourceOrderId,"+
            "w.design_no AS designNo,w.process_requirements AS processRequirements,w.production_instructions AS productionInstructions,"+
            "JSON_UNQUOTE(JSON_EXTRACT(e.spec_json,'$.reuse')) AS requested "+
            "FROM mes_order_execution e JOIN pro_workorder w USING(workorder_id) "+
            "JOIN badge_user_department a ON a.user_id=e.mould_user_id AND a.workshop_id=? "+
            "JOIN md_workshop m ON m.workshop_id=a.workshop_id AND m.workshop_code='FORGEFLOW-N002' AND m.enable_flag='Y' "+
            "LEFT JOIN pro_workorder_artwork art ON art.artwork_id=e.artwork_id AND art.workorder_id=w.workorder_id AND art.status='READY' "+
            "AND art.sha256=JSON_UNQUOTE(JSON_EXTRACT(e.spec_json,'$.artworkSha256')) "+
            "WHERE e.workorder_id=? AND e.mould_user_id=? AND w.status<>'CANCELED' FOR UPDATE",
            stage.getSeqNo(),stage.getWorkshopId(),id,actor());
        if(rows.size()!=1) throw denied();
        Map<String,Object> row=rows.get(0);
        if(row.get("artworkId")==null) throw conflict("有效黑白稿缺失或已变化，请联系开单员核对本版图稿");
        if(!yes(row.remove("allowed")) || row.get("mouldCount")==null || number(row,"mouldCount")<1)
            throw conflict("请开单员核对本版图稿、刻模人员和需要的模具套数");
        return row;
    }

    public Map<String,Object> details(BatchContext ctx,Stage stage) {
        if(!explicit(ctx)) return Collections.emptyMap();
        long order=ctx.order().getWorkorderId();
        Map<String,Object> info=assigned(order,stage);
        if(!"DONE".equals(stage.getStageStatus()) && !stage.getStageId().equals(ctx.order().getCurrentStageId()))
            throw conflict("尚未到达刻模，请先由开单员核对已批准的图稿");
        String reuse="true".equals(info.remove("requested")) && stage.getAttemptNo()==1?"REQUESTED":"NEW";
        List<Map<String,Object>> sets=new ArrayList<>();
        for(Map<String,Object> r:db.queryForList("SELECT action_name AS decision,set_no AS setNo,photo_id*2 AS photoId,"+
                "reason,checked_at AS checkedAt FROM mes_mould_report WHERE workorder_id=? AND stage_id=? AND attempt_no=? ORDER BY set_no",
                order,stage.getStageId(),stage.getAttemptNo())) {
            if(number(r,"setNo")==0) {
                reuse=(String)r.get("decision");
                info.put("reuseReason",r.get("reason"));
            } else sets.add(r);
        }
        info.put("reuseStatus",reuse);
        info.put("reportedSets",sets);
        List<Object> reported=new ArrayList<>();
        for (Map<String,Object> set : sets) reported.add(Arrays.asList(set.get("setNo"),set.get("photoId")));
        info.put("reviewVersion",OrderFields.hash(Arrays.asList(ReviewArtwork.version(db,order),
            info.get("mouldCount"),info.get("sourceOrderId"),reuse,reported)));
        return info;
    }

    public void checkPhotoChange(BatchContext ctx,Stage stage,String slot,long publicId) {
        if(!explicit(ctx)) return;
        Map<String,Object> info=details(ctx,stage);
        ctx.authorizeMouldPhoto();
        if("REQUESTED".equals(info.get("reuseStatus"))) throw conflict("请先核实历史模具能否复用");
        if(slot!=null && !Arrays.asList("front","back","upper","lower").contains(slot))
            throw OrderFields.bad("请在刻模照片区添加新照片");
        if(publicId>0 && db.queryForObject("SELECT COUNT(*) FROM mes_mould_report WHERE photo_id=?",Integer.class,publicId/2)>0)
            throw conflict("这张照片已用于模具对稿，不能删除，请联系主管核对更正");
    }

    static Map<Integer,Long> sets(Object raw,int count) {
        if(!(raw instanceof List) || ((List<?>)raw).isEmpty() || ((List<?>)raw).size()>count)
            throw OrderFields.bad("请为本次报工的每套模具选择对应照片");
        Map<Integer,Long> selected=new TreeMap<>();
        Set<Long> photos=new HashSet<>();
        for(Object item:(List<?>)raw) {
            Map<String,Object> row=OrderFields.object(item);
            OrderFields.keys(row,"setNo","photoId");
            long index=OrderFields.version(row.get("setNo")),photo=OrderFields.version(row.get("photoId"));
            if(index<1 || index>count || selected.containsKey((int)index)) throw OrderFields.bad("请核对模具套号，不能超出所需套数或重复报工");
            if(photo<2 || photo%2!=0 || !photos.add(photo)) throw OrderFields.bad("请为每套模具分别选择本轮照片");
            selected.put((int)index,photo);
        }
        return selected;
    }

    public Map<String,Object> submit(BatchContext ctx,Stage stage,String op,Map<String,Object> body,
                                     boolean reuse,LongConsumer readPhoto,Runnable allowHandoff) {
        if(!explicit(ctx)) throw conflict("原路线订单请使用原刻模报工入口");
        BadgeFlowOrder flow=ctx.order();
        long id=flow.getWorkorderId(),stageId=stage.getStageId();
        Map<String,Object> info=details(ctx,stage);
        String hash=OrderFields.hash(Arrays.asList(reuse?"REUSE":"SETS",id,new TreeMap<>(body)));
        Map<String,Object> prior=replay(db,id,op,hash);
        if(prior!=null) return prior;
        ctx.authorizeMouldPhoto();
        long version=OrderFields.version(body.get("flowVersion"));
        if(body.containsKey("reviewVersion") && !info.get("reviewVersion").equals(body.get("reviewVersion")))
            throw conflict("图稿、制作要求或已报套数已变化，请刷新重新核对");
        if(flow.getVersion()!=version || number(info,"artworkId")!=OrderFields.version(body.get("artworkId")))
            throw conflict("图稿或工单版本已变化，请刷新并重新对稿");
        if(!Boolean.TRUE.equals(body.get("checked"))) throw OrderFields.bad("请先对照本版图稿核实模具");
        if(reuse!="REQUESTED".equals(info.get("reuseStatus"))) throw conflict(reuse?"本轮未申请复用或已核实旧模":"请先核实历史模具能否复用");
        boolean complete;
        String action,note;
        if(reuse) {
            if(!(body.get("usable") instanceof Boolean) || info.get("sourceOrderId")==null || number(info,"sourceOrderId")==id)
                throw OrderFields.bad("请核实续单原单及历史模具是否可用");
            String reason=text(body.get("reason"),500,"旧模核验结果");
            complete=Boolean.TRUE.equals(body.get("usable"));
            save(id,stage,info,0,complete?"APPROVED":"DECLINED",info.get("sourceOrderId"),null,reason,op);
            action=complete?"MOULD_REUSED":"MOULD_REUSE_DECLINED";
            note=complete?"刻模人员已核对原模并确认复用":"原模不可用，按本版图稿刻制新模";
        } else {
            int count=(int)number(info,"mouldCount");
            Map<Integer,Long> selected=sets(body.get("sets"),count);
            List<Map<String,Object>> previous=db.queryForList("SELECT set_no,photo_id FROM mes_mould_report "+
                "WHERE stage_id=? AND attempt_no=? AND set_no>0",stageId,stage.getAttemptNo());
            complete=previous.size()+selected.size()==count;
            for(Map<String,Object> existing:previous) {
                long photo=2*number(existing,"photo_id");
                if(selected.containsKey((int)number(existing,"set_no")) || selected.containsValue(photo))
                    throw conflict("这套模具或照片已经报工，请核对剩余模具");
                if(complete) readPhoto.accept(photo);
            }
            for(long photo:selected.values()) {
                if(db.queryForObject("SELECT COUNT(*) FROM badge_order_stage_photo WHERE workorder_id=? AND stage_id=? "+
                        "AND attempt_no=? AND photo_id=? AND mould_slot IN ('upper','lower','front','back') AND created_by=?",
                        Integer.class,id,stageId,stage.getAttemptNo(),photo/2,actor())!=1)
                    throw conflict("请选择本人上传的本单本轮模具照片");
                readPhoto.accept(photo);
            }
            for(Map.Entry<Integer,Long> set:selected.entrySet())
                save(id,stage,info,set.getKey(),"MADE",null,set.getValue()/2,null,op);
            action=complete?"MOULD_COMPLETED":"MOULD_SET_CHECKED";
            note="模具已对稿 "+(previous.size()+selected.size())+" / "+count+" 套";
        }
        String from=stage.getStageStatus();
        if("WAIT_RECEIVE".equals(from)) {
            db.update("UPDATE badge_order_stage SET received_at=NOW(),received_by=?,stage_status='IN_PROGRESS',updated_at=NOW() WHERE stage_id=?",actor(),stageId);
            event(db,id,stageId,op+":receive","RECEIVED_STARTED",from,"IN_PROGRESS",actor(),"刻模人员接收图稿");
        }
        long next=stageId;
        if(complete) {
            allowHandoff.run();
            QualityGate.requireClear(db,stageId);
            Stage target=flow.getStages().stream().filter(s->s.getSeqNo()>stage.getSeqNo())
                .min(Comparator.comparingInt(Stage::getSeqNo)).orElseThrow(()->conflict("请开单员核对制胚工序"));
            if(!Arrays.asList("FORGEFLOW-N005","FORGEFLOW-N025").contains(target.getWorkshopCodeSnapshot()))
                throw conflict("模具后缺少冲压或合金制胚，请主管核对材料和路线");
            next=target.getStageId();
            db.update("UPDATE badge_order_stage SET stage_status='DONE',completed_at=NOW(),completed_by=?,updated_at=NOW() WHERE stage_id=?",actor(),stageId);
        }
        event(db,id,stageId,op,action,"IN_PROGRESS",complete?"DONE":"IN_PROGRESS",actor(),note);
        if(complete) handoff(db,id,next,op);
        setFlow(db,id,version,next,"ACTIVE");
        return record(db,id,stageId,op,hash,action,version+1);
    }

    private void save(long order,Stage stage,Map<String,Object> info,int setNo,String action,Object source,Long photo,String note,String op) {
        db.update("INSERT INTO mes_mould_report(workorder_id,stage_id,attempt_no,revision,artwork_id,set_no,action_name,"+
            "source_order_id,photo_id,checked_by,reason,operation_id) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
            order,stage.getStageId(),stage.getAttemptNo(),info.get("revision"),info.get("artworkId"),setNo,action,source,photo,actor(),note,op);
    }
}
