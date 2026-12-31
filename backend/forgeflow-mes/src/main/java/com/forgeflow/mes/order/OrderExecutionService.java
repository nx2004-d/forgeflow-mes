package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.badge.mapper.BadgeOrderFlowMapper;
import com.forgeflow.mes.badge.service.BadgeOrderFlowService;
import com.forgeflow.mes.order.execution.SampleService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
import java.nio.file.Files;
import java.io.IOException;
import static com.forgeflow.mes.order.OrderFields.*;
import static com.forgeflow.mes.order.ExecutionRegistry.*;

/** All changes acquire the same flow lock as shop-floor actions. No unapproved document can replace a released one. */
@Service
public class OrderExecutionService {
    private final JdbcTemplate db;
    private final BadgeOrderFlowMapper mapper;
    private final OrderAccess access;
    private final ExecutionRegistry registry;
    private final OrderManagementService orders;
    private final OrderArtworkService art;

    public OrderExecutionService(JdbcTemplate db,BadgeOrderFlowMapper mapper,OrderAccess access,OrderManagementService orders,OrderArtworkService art) {
        this.db=db;this.mapper=mapper;this.access=access;this.orders=orders;this.art=art;
        registry=new ExecutionRegistry(db,access);
    }
    public Map<String,Object> preview(Map<String,Object> input) {
        access.permission("mes:pro:workorder:add");
        return registry.preview(registry.prepare(input));
    }
    public Map<String,Object> options() {
        access.permission("mes:pro:workorder:add");
        return map("sales",registry.people("sales",null),"mould",registry.people("mould",null));
    }
    public Object detail(long id) {
        access.read(id);
        if(!access.has("mes:pro:workorder:add") && !access.has("mes:order:approve")) throw new ServiceException("仅开单员与审批人员可核对版本",403);
        Map<String,Object> result=map();
        registry.detail(id,result);
        return result.getOrDefault("execution",result);
    }
    private String validateArt(long id,Long artworkId,Map<String,Object> spec) {
        if(artworkId==null) throw bad("请上传本流水号和图号对应的黑白稿");
        List<String> valid=db.queryForList("SELECT sha256 FROM pro_workorder_artwork WHERE workorder_id=? AND artwork_id=? "+
            "AND status='READY' AND COALESCE(TRIM(caption),'')<>'进度识别照片' FOR UPDATE",
            String.class,id,artworkId);
        if(valid.size()!=1) throw conflict("请选择本单已上传的黑白稿，不能使用进度识别照片");
        String digest=valid.get(0);
        if(spec.get("artworkSha256")!=null && !digest.equals(spec.get("artworkSha256"))) throw conflict("图稿与本次开单原图不一致，请核实版本");
        try {
            if(!digest.equals(sha(Files.readAllBytes(art.content(id,artworkId,false,false).path)))) throw conflict("原图校验不一致，请恢复对应原图后重试");
        } catch(IOException e) {throw conflict("无法核对原图，请恢复原图后重试");}
        return digest;
    }

    // Re-validate at approval as well, including drafts saved by earlier versions.
    private String validateReplacement(long id,Map<String,Object> w,Map<String,Object> e,ExecutionPlan plan,Long picture) {
        boolean changed=!Objects.equals(picture,e.get("artwork_id"));
        if(!changed && !Objects.equals(w.get("design_no"),plan.sheet.get("designNo")))
            throw conflict("变更图号须同时上传对应的新图稿");
        String digest=validateArt(id,picture,plan.spec);
        if(changed && db.queryForObject(
            "SELECT COUNT(*) FROM mes_execution_version v JOIN pro_workorder_artwork a "+
            "ON a.artwork_id=v.artwork_id AND a.workorder_id=v.workorder_id "+
            "WHERE v.workorder_id=? AND (v.artwork_id=? OR a.sha256=?)",Integer.class,id,picture,digest)>0)
            throw conflict("旧版本图稿不能直接复用，请核实新版图稿");
        return digest;
    }
    @Transactional(rollbackFor=Exception.class,isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Object act(long id,String action,Map<String,Object> input) {
        access.read(id);
        String op=BadgeOrderFlowService.normalizeOperation((String)input.get("operationId"));
        long expected=version(input.get("expectedVersion"));
        boolean approval=Arrays.asList("approve","reject","cancel").contains(action);
        if(approval) access.permission("mes:order:approve"); else access.permission("mes:pro:workorder:add");
        List<Map<String,Object>> flows=db.queryForList("SELECT f.*,s.seq_no,s.stage_status FROM badge_order_flow f "+
            "LEFT JOIN badge_order_stage s ON s.stage_id=f.current_stage_id WHERE f.workorder_id=? FOR UPDATE",id);
        if(flows.isEmpty()) throw conflict("无可用生产流程，请主管核对历史单");
        Map<String,Object> flow=flows.get(0);
        long flowId=number(flow.get("flow_id")), current=number(flow.get("version"));
        List<Map<String,Object>> receipts=db.queryForList("SELECT * FROM mes_execution_receipt WHERE operation_id=?",op);
        String fingerprint=hash(input);
        if(!receipts.isEmpty()) {
            Map<String,Object> receipt=receipts.get(0);
            if(number(receipt.get("actor"))!=actor() || number(receipt.get("workorder_id"))!=id ||
               !action.equals(receipt.get("action")) || !fingerprint.equals(receipt.get("request_hash")))
                throw conflict("原操作号已用于其他订单、内容或人员");
            Map<String,Object> saved=object(detail(id));
            saved.put("operationId",op);saved.put("resultVersion",receipt.get("result_version"));
            return saved;
        }
        if(expected!=current) throw conflict("工序或图稿版本已更新，请重新扫码核对，旧请求不能提交");
        Map<String,Object> original=db.queryForMap("SELECT * FROM pro_workorder WHERE workorder_id=? FOR UPDATE",id);
        List<Map<String,Object>> rows=db.queryForList("SELECT * FROM mes_order_execution WHERE workorder_id=? FOR UPDATE",id);
        Map<String,Object> row=rows.isEmpty()?null:rows.get(0);
        String reason=Objects.toString(input.get("reason"),"").trim();
        if(reason.length()>500 || (reason.isEmpty() && !"bind".equals(action))) throw bad("请填写本次操作的原因或处置意见，最多 500 字");
        if("CANCELED".equals(original.get("status")) || "CANCELED".equals(flow.get("flow_status"))) throw conflict("订单已撤销，请核对原单");
        if(row!=null && "ON_HOLD".equals(flow.get("flow_status")) &&
                Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM mes_workshop_pause "+
                    "WHERE workorder_id=? AND ended_at IS NULL)",Boolean.class,id)))
            throw conflict("主管已暂停整单，请先核实并恢复，再变更订单");
        if("assign".equals(action)) {
            if(row!=null && "CHANGE_PENDING".equals(row.get("state"))) throw conflict("请先处理待审批变更再改派业务员");
            keys(input,"operationId","expectedVersion","reason","salesUserId");
            Long sales=ExecutionPlan.id(input.get("salesUserId"));
            if(sales==null || registry.people("sales",sales).size()!=1) throw bad("请选择有效业务员");
            List<Long> before=db.queryForList("SELECT sales_user_id FROM mes_order_sales WHERE workorder_id=?",Long.class,id);
            if(!before.isEmpty()) access.permission("mes:order:approve");
            if(row!=null) registry.checkEdit(row);
            registry.assign(id,sales);
            if(row!=null) {
                db.update("UPDATE mes_order_execution SET spec_json=JSON_SET(spec_json,'$.salesUserId',?) WHERE workorder_id=?",sales,id);
                orders.refreshContentHash(id);
            }
            reason="业务员 "+(before.isEmpty()?"待分配":before.get(0))+" → "+sales+" "+reason;
            if(reason.length()>500) throw bad("请缩短分配说明");
        } else {
            if(row==null || Arrays.asList("CLOSED","SHIPPED").contains(flow.get("flow_status")))
                throw conflict("既有历史、已发货或已关单的生产记录不能覆盖");
            if(!approval) registry.checkEdit(row);
            switch(action) {
                case "bind": bind(id,flowId,original,row,input,op);break;
                case "change": change(id,flow,original,row,input,reason,op);break;
                case "approve": case "reject": decide(id,flow,original,row,input,reason,op,"approve".equals(action));break;
                case "cancel": cancel(id,flowId,reason);break;
                default: throw bad("操作类型无效");
            }
        }
        db.update("UPDATE badge_order_flow SET version=version+1,updated_at=NOW() WHERE workorder_id=?",id);
        mapper.event(flowId,id,null,"EXECUTION_"+action.toUpperCase(Locale.ROOT),
            db.queryForObject("SELECT flow_status FROM badge_order_flow WHERE workorder_id=?",String.class,id),op,actor());
        db.update("INSERT INTO mes_execution_receipt(operation_id,workorder_id,actor,action,request_hash,result_version,reason) VALUES(?,?,?,?,?,?,?)",
            op,id,actor(),action,fingerprint,current+1,reason);
        Map<String,Object> result=object(detail(id));
        result.put("operationId",op);result.put("resultVersion",current+1);
        return result;
    }

    private Map<String,Object> current(Map<String,Object> w,Map<String,Object> e) {
        return map("productionSheet",ExecutionPlan.nonempty(OrderManagementService.project(w,SHEET)),
            "execution",parse(e.get("spec_json"),Map.class),"orderInfo",ExecutionPlan.nonempty(OrderManagementService.project(w,INFO)),
            "serialNo",w.get("serial_no"),"source",e.get("source"),"reorderSourceId",w.get("reorder_source_id"));
    }
    private void bind(long id,long flow,Map<String,Object> w,Map<String,Object> e,Map<String,Object> in,String op) {
        keys(in,"operationId","expectedVersion","serialNo","designNo","artworkId");
        if(!"WAIT_ARTWORK".equals(e.get("state"))) throw conflict("请先补齐待核资料，已核定的图稿须走变更审批");
        if(!Objects.equals(w.get("serial_no"),ExecutionPlan.id(in.get("serialNo"))) ||
           !Objects.equals(w.get("design_no"),in.get("designNo"))) throw conflict("流水号或图号不符，请重新核对原图");
        ExecutionPlan p=registry.prepare(current(w,e));
        if(!p.issues.isEmpty()) throw conflict(String.join("，",p.issues));
        Long artId=ExecutionPlan.id(in.get("artworkId"));
        String digest=validateArt(id,artId,p.spec);
        p.spec.put("artworkSha256",digest);
        db.update("UPDATE mes_order_execution SET artwork_id=?,spec_json=?,state='ACTIVE' WHERE workorder_id=?",artId,json(p.spec),id);
        versionRecord(id,number(e.get("revision")),artId,p);
        activate(id,flow,1,op);
    }
    private void versionRecord(long id,long revision,long artId,ExecutionPlan p) {
        db.update("INSERT INTO mes_execution_version(workorder_id,revision,artwork_id,snapshot_json,route_json,created_by) VALUES(?,?,?,?,?,?)",
            id,revision,artId,json(p.snapshot()),json(db.queryForList("SELECT stage_id AS stageId,workshop_code_snapshot AS code,"+
                "workshop_name_snapshot AS name FROM badge_order_stage WHERE workorder_id=? AND seq_no>0 ORDER BY seq_no",id)),actor());
    }
    private void activate(long id,long flow,int next,String op) {
        if(next==1) {
            long art=db.queryForObject("SELECT stage_id FROM badge_order_stage WHERE flow_id=? AND seq_no=1 AND workshop_code_snapshot='FORGEFLOW-N001'",Long.class,flow);
            db.update("UPDATE badge_order_stage SET stage_status='DONE',handed_off_at=NOW(),received_at=NOW(),completed_at=NOW(),"+
                "received_by=?,completed_by=?,updated_at=NOW() WHERE stage_id=?",actor(),actor(),art);
            mapper.event(flow,id,art,"ARTWORK_VERIFIED","DONE",op+":art",actor());
            next=2;
        }
        long stage=db.queryForObject("SELECT stage_id FROM badge_order_stage WHERE flow_id=? AND seq_no=?",Long.class,flow,next);
        if(db.update("UPDATE badge_order_stage SET stage_status='WAIT_RECEIVE',handed_off_at=NOW(),updated_at=NOW() "+
            "WHERE stage_id=? AND stage_status='BLOCKED'",stage)!=1) throw conflict("接收工序已改变，请核对流向");
        db.update("UPDATE badge_order_flow SET flow_status='ACTIVE',current_stage_id=? WHERE flow_id=?",stage,flow);
        mapper.event(flow,id,stage,"HANDOFF_READY","WAIT_RECEIVE",op+":handoff",actor());
    }

    private void change(long id,Map<String,Object> flow,Map<String,Object> w,Map<String,Object> e,
                        Map<String,Object> input,String reason,String op) {
        keys(input,"operationId","expectedVersion","reason","draft");
        if("CHANGE_PENDING".equals(e.get("state"))) throw conflict("已有待审变更，请先由主管处理");
        Map<String,Object> draft=object(input.get("draft"));
        keys(draft,"productionSheet","execution","artworkId");
        Map<String,Object> source=current(w,e);
        Map<String,Object> sheet=object(source.get("productionSheet"));
        sheet.putAll(object(draft.get("productionSheet")));
        source.put("productionSheet",sheet);
        if(draft.containsKey("execution")) source.put("execution",draft.get("execution"));
        ExecutionPlan plan=registry.prepare(source);
        if(!plan.issues.isEmpty()) throw conflict(String.join("，",plan.issues));
        List<Long> owners=db.queryForList("SELECT sales_user_id FROM mes_order_sales WHERE workorder_id=?",Long.class,id);
        if(!owners.isEmpty() && !owners.get(0).equals(plan.spec.get("salesUserId")))
            throw conflict("当前业务员已分配，请单独办理业务员改派");
        Long picture=ExecutionPlan.id(draft.getOrDefault("artworkId",e.get("artwork_id")));
        if(picture!=null) {
            String digest=validateReplacement(id,w,e,plan,picture);
            plan.spec.put("artworkSha256",digest);
        }
        if(e.get("artwork_id")==null) {
            apply(id,flow,e,plan,null,1,op);
            return;
        }
        access.permission("mes:order:edit:production");
        if(picture==null) throw conflict("请保留当前稿或上传已核实的新稿");
        int first=affected(id,w,e,plan,picture);
        Map<String,Object> proposal=plan.snapshot(); proposal.put("artworkId",picture);
        db.update("INSERT INTO mes_execution_change(workorder_id,revision,draft_json,first_seq,requested_by,reason,status) "+
            "VALUES(?,?,?,?,?,?,'PENDING')",id,e.get("revision"),json(proposal),first,actor(),reason);
        // Only a proposal with the same normalized fields, image, owner and order can resolve a discrepancy.
        db.update("UPDATE mes_order_intake_receipt SET change_id=LAST_INSERT_ID() WHERE workorder_id=? AND actor=? "+
            "AND outcome='REVIEW' AND change_id IS NULL AND proposal_hash=?",id,actor(),plan.proposalHash(null));
        db.update("UPDATE mes_order_execution SET state='CHANGE_PENDING' WHERE workorder_id=?",id);
        if(flow.get("seq_no")!=null && number(flow.get("seq_no"))>=first && "ACTIVE".equals(flow.get("flow_status")))
            db.update("UPDATE badge_order_flow SET flow_status='ON_HOLD' WHERE workorder_id=?",id);
    }
    static boolean changed(Map<String,Object> before,Map<String,Object> after,String... keys) {
        for(String k:keys) if(!Objects.toString(before.get(k),"").equals(Objects.toString(after.get(k),""))) return true;
        return false;
    }
    private int affected(long id,Map<String,Object> w,Map<String,Object> e,ExecutionPlan p,Long artId) {
        Map<String,Object> previous=parse(e.get("spec_json"),Map.class);
        Map<String,Object> prior=OrderManagementService.project(w,SHEET);
        if(!Objects.equals(e.get("artwork_id"),artId) ||
            changed(prior,p.sheet,"designNo","materialDescription","sizeDescription",
                "thicknessDescription","backRequirements") ||
            changed(previous,p.spec,"material","blank","mouldCount","mouldUserId","reuse","artwork3d")) return 1;
        List<String> old=db.queryForList("SELECT workshop_code_snapshot FROM badge_order_stage WHERE workorder_id=? AND seq_no>0 ORDER BY seq_no",String.class,id);
        List<String> planned=p.codes();
        int cut=Math.min(old.size(),planned.size());
        for(int i=0;i<cut;i++) if(!old.get(i).equals(planned.get(i))) {cut=i;break;}
        // A single draft may change both upstream instructions and a downstream assignee.
        if(changed(prior,p.sheet,"processRequirements","productionInstructions","polishingRequirements") ||
            changed(previous,p.spec,"sample","sampleQuantity","confirmation","craft") ||
            new java.math.BigDecimal(w.get("quantity").toString()).compareTo(new java.math.BigDecimal(p.sheet.get("quantity").toString()))!=0)
            cut=Math.min(cut,p.on("blank")?2:1);
        if(changed(previous,p.spec,"colorNote","coloring")) cut=earlier(old,cut,"FORGEFLOW-N011");
        if(changed(previous,p.spec,"printOperator","printMethod","printColorNote","print")) cut=earlier(old,cut,"FORGEFLOW-N016");
        if(changed(previous,p.spec,"platingFactory","plating") || changed(prior,p.sheet,"platingRequirements"))
            cut=earlier(old,cut,"FORGEFLOW-N008");
        if(cut>=old.size()) cut=earlier(old,cut,"FORGEFLOW-N020");
        if(p.on("sample") && cut==planned.indexOf("FORGEFLOW-N020") && cut>1 && old.indexOf("FORGEFLOW-N020")>cut) {
            // Removing the former last inspection changes what the customer must see.
            // A completed earlier checkpoint cannot automatically stand in for that approval.
            boolean done="BULK".equals(e.get("phase")) || db.queryForObject("SELECT COUNT(*) FROM badge_order_stage "+
                "WHERE workorder_id=? AND seq_no=? AND stage_status='DONE'",Integer.class,id,cut)>0;
            if(done) {
                cut--;
                if(Arrays.asList("FORGEFLOW-N009","FORGEFLOW-N026","FORGEFLOW-N017").contains(planned.get(cut))) cut--;
            }
        }
        return cut+1;
    }
    private static int earlier(List<String> list,int current,String key){
        int at=list.indexOf(key);return at<0?current:Math.min(at,current);
    }
    private void decide(long id,Map<String,Object> flow,Map<String,Object> w,Map<String,Object> e,
                        Map<String,Object> input,String reason,String op,boolean approve) {
        keys(input,"operationId","expectedVersion","reason","changeId","isolateLots");
        Long changeId=ExecutionPlan.id(input.get("changeId"));
        List<Map<String,Object>> matches=db.queryForList("SELECT * FROM mes_execution_change WHERE change_id=? AND workorder_id=? "+
            "AND status='PENDING' AND revision=? FOR UPDATE",changeId,id,e.get("revision"));
        if(matches.size()!=1 || !"CHANGE_PENDING".equals(e.get("state"))) throw conflict("当前订单没有这份待审变更");
        Map<String,Object> change=matches.get(0);
        if(number(change.get("requested_by"))==actor()) throw new ServiceException("请另一名获授权主管复核变更",403);
        if(approve) {
            Map<String,Object> source=current(w,e);
            source.putAll(parse(change.get("draft_json"),Map.class));
            ExecutionPlan p=registry.prepare(source);
            if(!p.issues.isEmpty()) throw conflict(String.join("，",p.issues));
            Long artId=ExecutionPlan.id(source.get("artworkId"));
            validateReplacement(id,w,e,p,artId);
            int cut=(int)number(change.get("first_seq"));
            List<Map<String,Object>> physical=registry.affectedLots(id,cut);
            if(!physical.isEmpty()) {
                requireSettled(physical);
                if(!Boolean.TRUE.equals(input.get("isolateLots")))
                    throw conflict("请逐批核对已制品，确认隔离旧版批次后再按新版投产");
                // Physical goods at a changed downstream operation cannot become invented fresh input.
                // Keep the previous mould if it is outside the change. Re-start blank production only
                // when there are no parallel unaffected balances that would be invalidated.
                int blank=p.on("blank")?3:2;
                if(cut>blank) {
                    if(registry.affectedLots(id,blank).size()!=physical.size())
                        throw conflict("上游尚有在制批次，请先驳回并逐批核对后再变更，避免覆盖未受影响的批次");
                    cut=blank;
                }
                for(Map<String,Object> lot:physical)
                    db.update("UPDATE mes_route_lot SET state='ISOLATED' WHERE workorder_id=? AND lot_id=?",id,lot.get("lotId"));
            }
            apply(id,flow,e,p,artId,cut,op);
        } else {
            db.update("UPDATE mes_order_execution SET state='ACTIVE' WHERE workorder_id=?",id);
            if("ON_HOLD".equals(flow.get("flow_status")) &&
                Arrays.asList("WAIT_RECEIVE","IN_PROGRESS").contains(flow.get("stage_status")))
                db.update("UPDATE badge_order_flow SET flow_status='ACTIVE' WHERE workorder_id=?",id);
        }
        db.update("UPDATE mes_execution_change SET status=?,decided_by=?,decided_at=NOW(),decision=? WHERE change_id=?",
            approve?"APPROVED":"REJECTED",actor(),reason,changeId);
    }

    private void apply(long id,Map<String,Object> flow,Map<String,Object> e,ExecutionPlan p,Long picture,int first,String op) {
        long flowId=number(flow.get("flow_id")), rev=number(e.get("revision"))+1;
        List<Long> affected=db.queryForList("SELECT stage_id FROM badge_order_stage WHERE flow_id=? AND seq_no=? FOR UPDATE",Long.class,flowId,first);
        boolean approved=picture!=null;
        if(approved && !affected.isEmpty()) {
            if(db.queryForObject("SELECT COUNT(*) FROM mes_box_revision WHERE workorder_id=?",Integer.class,id)>0)
                throw conflict("订单已有装箱历史，请先核对并解除实物占用");
            SampleService.invalidate(db,id,affected.get(0));
        }
        boolean restart=flow.get("seq_no")==null || number(flow.get("seq_no"))>=first;
        if(!restart && "SAMPLE_HOLD".equals(flow.get("stage_status")) && "FINAL".equals(p.text("confirmation")) &&
            number(flow.get("seq_no"))<p.codes().indexOf("FORGEFLOW-N020")) {
            // An added downstream operation has moved the single customer decision. Retain
            // the existing inspection and mark its old decision request as superseded.
            long current=number(flow.get("current_stage_id"));
            db.update("UPDATE mes_sample_checkpoint SET status='SUPERSEDED' WHERE stage_id=? AND status IN ('PENDING','CONFIRMED')",current);
            db.update("UPDATE badge_order_stage SET stage_status='DONE',completed_at=NOW(),updated_at=NOW() WHERE stage_id=?",current);
            mapper.event(flowId,id,current,"SAMPLE_CONFIRMATION_MOVED","DONE",op+":move",actor());
            restart=true;
        }
        boolean sample=p.on("sample") && ("SAMPLE".equals(e.get("phase")) || !approved ||
            first<=p.codes().indexOf("FORGEFLOW-N020"));
        int round=sample?Math.max(1,db.queryForObject("SELECT COALESCE(MAX(sample_round),0)+1 FROM mes_sample_checkpoint WHERE workorder_id=?",Integer.class,id)):0;
        if(!restart && sample && "SAMPLE".equals(e.get("phase"))) round=(int)number(e.get("sample_round"));
        if(approved && sample && "BULK".equals(e.get("phase")) && first>(p.on("blank")?3:2)) {
            if(!restart && !Arrays.asList("WAIT_RECEIVE","IN_PROGRESS").contains(flow.get("stage_status")))
                throw conflict("请先核对当前非生产状态，再启动下游改样");
            db.update("INSERT INTO mes_sample_resume(workorder_id,first_seq,resume_stage_id,revision) VALUES(?,?,?,?)",
                id,first,restart?null:flow.get("current_stage_id"),rev);
            restart=true;
        } else if(db.queryForObject("SELECT COUNT(*) FROM mes_sample_resume WHERE workorder_id=?",Integer.class,id)>0) {
            throw conflict("当前有改样待恢复的大货，请核对并完成该轮后再审批后续变更");
        }
        db.update("UPDATE badge_order_stage SET seq_no=-(?*1000+seq_no),stage_status=CASE WHEN stage_status IN ('DONE','SKIPPED') "+
            "THEN stage_status ELSE 'SUPERSEDED' END,updated_at=NOW() WHERE flow_id=? AND seq_no>=?",rev,flowId,first);
        for(int i=first-1;i<p.stations.size();i++) {
            long stage=mapper.insertStage(flowId,id,i+1,p.stations.get(i));
            if(i==0) db.update("UPDATE badge_order_stage SET stage_status='BLOCKED',handed_off_at=NULL WHERE stage_id=?",stage);
        }
        orders.updateFields("pro_workorder",id,p.sheet,SHEET);
        db.update("UPDATE pro_workorder SET data_version=data_version+1,quantity_specified=1,update_time=NOW() WHERE workorder_id=?",id);
        registry.route(id,p,sample,first<=3);
        registry.assign(id,(Long)p.spec.get("salesUserId"));
        db.update("UPDATE mes_order_execution SET phase=?,sample_round=?,revision=?,state=?,spec_json=?,issues_json='[]',content_hash=?,"+
            "artwork_id=?,mould_user_id=?,mould_count=?,sample_quantity=?,confirmation=? WHERE workorder_id=?",
            sample?"SAMPLE":"BULK",round,rev,approved?"ACTIVE":"WAIT_ARTWORK",json(p.spec),p.contentHash(),picture,
            p.spec.get("mouldUserId"),safeCount(p,"mouldCount"),safeCount(p,"sampleQuantity"),p.on("sample")?p.text("confirmation"):null,id);
        if(approved) {
            versionRecord(id,rev,picture,p);
            if(restart) {
                int next=first;
                if("SAMPLE_HOLD".equals(flow.get("stage_status")) && number(flow.get("seq_no"))<first)
                    next=(int)number(flow.get("seq_no"))+1;
                activate(id,flowId,next,op);
            }
        }
    }
    private static void requireSettled(List<Map<String,Object>> rows) {
        for(Map<String,Object> lot:rows) {
            if(lot.get("pausedAt")!=null || Arrays.asList("1","true").contains(String.valueOf(lot.get("unresolved"))) ||
                Arrays.asList("HANDOVER","OUTSIDE","PROVISIONAL","DIFFERENCE","DEFECT","REPAIRING","PACKED").contains(lot.get("state")))
                throw conflict("仍有在途、未结、暂停或占用件，请先处理实物。已提变更时请先驳回再核对");
        }
    }
    private void cancel(long id,long flowId,String reason) {
        requireSettled(registry.affectedLots(id,1));
        db.update("UPDATE mes_order_execution SET state='CANCELED' WHERE workorder_id=?",id);
        db.update("UPDATE pro_workorder SET status='CANCELED',data_version=data_version+1,update_time=NOW() WHERE workorder_id=?",id);
        db.update("UPDATE badge_order_flow SET flow_status='CANCELED',current_stage_id=NULL WHERE flow_id=?",flowId);
        db.update("UPDATE badge_order_stage SET stage_status='CANCELED',updated_at=NOW() WHERE flow_id=? "+
            "AND seq_no>0 AND stage_status NOT IN ('DONE','SKIPPED')",flowId);
        db.update("UPDATE mes_execution_change SET status='CANCELED',decided_at=NOW(),decided_by=?,decision=? "+
            "WHERE workorder_id=? AND status='PENDING'",actor(),reason,id);
        db.update("UPDATE mes_sample_checkpoint SET status='SUPERSEDED' WHERE workorder_id=? AND status IN ('PENDING','CONFIRMED')",id);
    }
}
