package com.forgeflow.mes.order.quality;

import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.order.OrderAccess;
import com.forgeflow.mes.order.PlatingMobileService;
import com.forgeflow.mes.order.StagePhotoService;
import com.forgeflow.mes.order.StampingInspectionService;
import com.forgeflow.mes.order.batch.BatchEvidenceStore;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.web.multipart.MultipartFile;

import static com.forgeflow.mes.order.OrderFields.*;
import static com.forgeflow.mes.order.quality.QualityPolicy.*;

@Service
public class QualityService {
    private final JdbcTemplate db;
    private final OrderAccess access;
    private final QualityChallenge challenges;
    private final BatchEvidenceStore files;

    public QualityService(JdbcTemplate db,OrderAccess access,QualityChallenge challenges,BatchEvidenceStore files) {
        this.db=db; this.access=access; this.challenges=challenges; this.files=files;
    }
    private long user() {return SecurityUtils.getUserId();}
    private boolean manager() {return access.has("mes:route:manage");}
    private boolean supervisor() {return manager()||access.has("badge:flow:rework:approve");}

    static String field(Object raw,int max,boolean required) {
        if(raw!=null&&!(raw instanceof String))throw bad("请核对输入格式");
        String s=Objects.toString(raw,"").trim();
        if(s.length()>max||s.indexOf(0)>=0||(required&&s.isEmpty()))throw bad("请填写有效内容，不超过"+max+"字");
        return s;
    }
    static String uuid(Object raw) {
        String id=field(raw,36,true);
        if(!id.matches("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")) throw bad("请刷新后重新提交");
        return id.toLowerCase(Locale.ROOT);
    }
    static void validateResult(int qty,int rejected,String reason,String disposition,String remark,
                               int existingRejected,boolean photoRequired,boolean photo) {
        if(qty<=0||rejected<0||rejected>qty)throw bad("不良件数不能超过本次实检件数");
        if(existingRejected>0&&(existingRejected!=rejected||!"REWORK".equals(disposition)))
            throw bad("请保留原质检结果和返工处理方式");
        if((photoRequired||rejected>0)&&!photo)throw bad("本次质检需要照片，请拍照或从相册添加");
        if(rejected>0) {
            if(!Arrays.asList("色差","划痕","漏色","变形","脱落","其他").contains(reason)||
                    ("其他".equals(reason)&&remark.isEmpty()))throw bad("请选择不良原因，选择其他时请补充说明");
            if(!Arrays.asList("REWORK","HOLD","SCRAP").contains(disposition))throw bad("请选择处理方式");
        } else if(!reason.isEmpty()||!disposition.isEmpty())throw bad("合格记录不应包含异常处置");
    }

    @Transactional(rollbackFor=Exception.class)
    public void settings(Map<String,Object> body) {
        if(!manager())throw denied();
        keys(body,"enabled","strict","policies");
        if(!(body.get("enabled") instanceof Boolean)||!(body.get("strict") instanceof Boolean))
            throw bad("请确认是否启用和加严");
        Map<String,Object> modes=validate(body.get("policies"));
        db.update("INSERT INTO mes_quality_policy(start_after,enabled,strict_photos,modes,actor) "+
            "SELECT COALESCE(MAX(workorder_id),0),?,?,?,? FROM pro_workorder",
            body.get("enabled"),body.get("strict"),json(modes),user());
    }

    @Transactional(rollbackFor=Exception.class,isolation=Isolation.READ_COMMITTED)
    public void strict(Map<String,Object> body) {
        if(!manager())throw denied();
        keys(body,"orderNo");
        List<Long> orders=db.queryForList("SELECT f.workorder_id FROM badge_order_flow f JOIN pro_workorder w USING(workorder_id) "+
            "LEFT JOIN mes_partial_rework_batch b USING(workorder_id) WHERE w.workorder_code=? AND f.template_version='multi-v1' "+
            "AND (f.flow_status IN ('ACTIVE','WAIT_CLOSE') OR b.state='SPLIT' AND b.parent_order_id IS NULL OR b.state='ACTIVE' AND f.flow_status='ON_HOLD')",
            Long.class,field(body.get("orderNo"),100,true));
        if(orders.size()!=1)throw conflict("请核对完整工单号，只能加严生产中的新路线工单");
        long order=orders.get(0);
        List<Map<String,Object>> batches=db.queryForList("SELECT root_order_id,parent_order_id,state FROM mes_partial_rework_batch WHERE workorder_id=?",order);
        if(batches.isEmpty()) {
            lockOrder(order);
            if(Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM mes_partial_rework_batch WHERE workorder_id=?)",Boolean.class,order)))
                throw conflict("生产批次已变化，请刷新后重新加严");
            tighten(order);
            return;
        }
        Map<String,Object> selected=batches.get(0);
        if(selected.get("parent_order_id")!=null) {
            lockOrder(order);
            if(!Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM mes_partial_rework_batch WHERE workorder_id=? AND state='ACTIVE')",Boolean.class,order)))
                throw conflict("该批次已拆分或汇总，请核对原订单");
            tighten(order);
            return;
        }
        // Order-level tightening propagates to currently active descendants and any future split.
        // Lock flows before the common batch ledger, in the same order used by split and printing merge.
        List<Long> active=db.queryForList("SELECT workorder_id FROM mes_partial_rework_batch WHERE root_order_id=? AND parent_order_id IS NOT NULL AND state='ACTIVE' ORDER BY workorder_id",Long.class,order);
        for(long leaf:active)lockOrder(leaf);
        db.queryForList("SELECT workorder_id FROM mes_partial_rework_batch WHERE workorder_id=? FOR UPDATE",Long.class,order);
        List<Long> latest=db.queryForList("SELECT workorder_id FROM mes_partial_rework_batch WHERE root_order_id=? AND parent_order_id IS NOT NULL AND state='ACTIVE' ORDER BY workorder_id",Long.class,order);
        if(!active.containsAll(latest))throw conflict("生产批次已变化，请刷新后重新加严");
        lockOrder(order);
        tighten(order);
        for(long leaf:latest)tighten(leaf);
    }

    private void tighten(long order) {
        Map<String,Object> p=policy(db,order);
        if(yes(p.get("enabled"))&&yes(p.get("strictPhotos")))return;
        db.update("INSERT INTO mes_quality_policy(workorder_id,start_after,enabled,strict_photos,modes,actor) VALUES(?,0,1,1,?,?) "+
            "ON DUPLICATE KEY UPDATE enabled=1,strict_photos=1,modes=VALUES(modes),actor=VALUES(actor)",
            order,p.get("modes"),user());
    }

    private void lockOrder(long order) {
        List<Long> flow=db.queryForList("SELECT flow_id FROM badge_order_flow WHERE workorder_id=? FOR UPDATE",Long.class,order);
        if(flow.size()!=1)throw conflict("工单状态已变化，请刷新");
    }
    private long target(long stage,Object raw) {
        long id=version(raw);
        for(Map<String,Object> t:QualityGate.targets(db,stage)) if(num(t,"stageId")==id)return id;
        throw bad("请选择本单的当前工序或实际经过的上游工序");
    }
    private Map<String,Object> replay(String op,String fingerprint) {
        List<Map<String,Object>> rows=db.queryForList("SELECT actor,request_hash AS fingerprint,rejected,origin FROM mes_quality_check "+
            "WHERE operation_id=? FOR UPDATE",op);
        if(rows.isEmpty())return null;
        Map<String,Object> old=rows.get(0);
        if(num(old,"actor")!=user()||!fingerprint.equals(old.get("fingerprint")))throw conflict("操作编号已使用，请刷新核对");
        if("CANCELED".equals(old.get("origin")))throw conflict("本次确认已由主管撤销，请从原工作台重新办理");
        return map("passed",num(old,"rejected")==0||Arrays.asList("PENDING","NATIVE","REQUEST").contains(old.get("origin")));
    }

    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> submit(Map<String,String> input,MultipartFile file) {
        Map<String,Object> body=object(input);
        keys(body,"ticket","operationId","rejected","reason","targetStageId","disposition","remark","artCheck");
        String ticket=uuid(input.get("ticket")),op=uuid(input.get("operationId"));
        Map<String,Object> data=challenges.read(ticket);
        long stage=num(data,"stageId");
        StagePhotoService.PreparedPhoto photo=file==null?null:StagePhotoService.prepare(file);
        String fingerprint=hash(Arrays.asList(new TreeMap<>(input),photo==null?"":photo.sha));
        lockOrder(num(data,"orderId"));
        if(data.containsKey("artCheck"))db.queryForList("SELECT workorder_id FROM pro_workorder WHERE workorder_id=? FOR UPDATE",data.get("orderId"));
        Map<String,Object> replay=replay(op,fingerprint);
        if(replay!=null)return replay;
        Map<String,Object> now=QualityGate.context(db,stage);
        if(now==null||num(data,"attemptNo")!=num(now,"attemptNo")||num(data,"policyId")!=num(now,"policyId")||
                !Arrays.asList("ACTIVE","WAIT_CLOSE").contains(now.get("flowStatus"))||
                Arrays.asList("DONE","SKIPPED","CANCELED").contains(now.get("stageStatus"))||
                !Objects.equals(data.get("checkKey"),QualityGate.key(now,(String)data.get("batchKey")))||
                yes(now.get("photoRequired"))&&!yes(data.get("photoRequired"))&&!yes(data.get("sourcePhoto")))
            throw conflict("工序状态或质检要求已变化，请刷新工单");
        if(!QualityGate.authorization(db).equals(data.get("authorization")))throw denied();

        int qty=(int)num(data,"quantity"),existing=(int)num(data,"existingRejected");
        long count=version(input.get("rejected"));
        if(count>qty)throw bad("不良件数超过检查件数");
        int rejected=(int)count;
        if(data.containsKey("reportedDefects") && num(data,"reportedDefects")!=rejected)
            throw bad("不良件数必须与实收和合格件数的差额一致");
        String reason=field(input.get("reason"),32,false),disposition=field(input.get("disposition"),12,false);
        String remark=field(input.get("remark"),300,false);
        boolean sourcePhoto=yes(data.get("sourcePhoto"));
        validateResult(qty,rejected,reason,disposition,remark,existing,yes(data.get("photoRequired")),sourcePhoto||photo!=null);
        Long target=rejected==0?null:target(stage,input.get("targetStageId"));
        String checkKey=(String)data.get("checkKey");
        boolean recheck=yes(data.get("recheck"));
        int round=1;
        if(recheck) {
            Map<String,Object> previous=record(num(data,"parentId"),true);
            if(!yes(previous.get("canRecheck"))||!checkKey.equals(previous.get("checkKey"))||
                    num(previous,"rejected")!=qty)throw conflict("这批不良件尚未交回或已复检，请刷新核对");
            round=(int)num(previous,"roundNo")+1;
            db.update("UPDATE mes_quality_check SET status='CLOSED' WHERE id=?",data.get("parentId"));
        } else {
            if(!QualityGate.first(db,checkKey).isEmpty())throw conflict("该批已经检查，请回到原工序核对");
            if(existing>0&&QualityHandoff.generation(db,stage,now.get("attemptNo"),(String)data.get("batchKey"))!=
                (data.get("generation")==null?0:num(data,"generation")))
                throw conflict("本批确认已撤销，请回到原工作台重新核对数量和照片");
        }
        Map<String,Object> art=QualityArtwork.ticket(db,data);
        if(art!=null&&num(art,"roundNo")!=round)throw conflict(QualityArtwork.CHANGED);
        boolean sample=data.containsKey("samplePhotoId");
        String photoSha=photo==null?null:photo.sha;
        if(sample) {
            if(target==null||target!=num(data,"sampleTarget")||art==null||file!=null)throw conflict("请保留样品申请的责任工序及原照片");
            photoSha=QualityGate.sampleEvidence(db,stage,now.get("attemptNo"),num(data,"samplePhotoId"));
            if(!photoSha.equals(data.get("samplePhotoSha")))throw conflict("样品照片已变化，请重新核对");
        }
        List<?> verdicts=QualityArtwork.validate(art,QualityArtwork.parse(input.get("artCheck")),rejected,photoSha!=null);
        String storage=photo==null?null:files.save(UUID.nameUUIDFromBytes(("quality:"+user()+":"+op+":"+photo.sha)
            .getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString(),photo.bytes,photo.mime);
        String status=rejected==0?"PASS":existing>0?"CLOSED":"OPEN";
        db.update("INSERT INTO mes_quality_check(stage_id,attempt_no,batch_key,check_key,round_no,policy_id,mode,origin,"+
            "quantity,rejected,status,reason,disposition,target_stage_id,remark,photo_key,photo_sha,source_photo,actor,operation_id,request_hash) "+
            "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            stage,now.get("attemptNo"),data.get("batchKey"),checkKey,round,now.get("policyId"),now.get("mode"),
            sample?"REQUEST":recheck?"RECHECK":existing>0?"PENDING":"INLINE",qty,rejected,status,reason,disposition,target,
            remark,storage,photoSha,sourcePhoto,user(),op,fingerprint);
        if(existing>0||art!=null) {
            long id=db.queryForObject("SELECT id FROM mes_quality_check WHERE operation_id=?",Long.class,op);
            QualityArtwork.record(db,id,art,null,verdicts);
            if(existing>0&&!sample)QualityHandoff.log(db,UUID.randomUUID().toString(),fingerprint,id,"PREPARE",target,
                "异常已确认，待提交原表",disposition,null,null,null,qty,QualityHandoff.sourceFields(data.get("source")));
        }
        return map("passed",rejected==0||existing>0);
    }

    public static final String FROM=" FROM mes_quality_check c JOIN badge_order_stage s ON s.stage_id=c.stage_id "+
        "JOIN pro_workorder w ON w.workorder_id=s.workorder_id JOIN badge_order_flow f ON f.flow_id=s.flow_id "+
        "AND "+com.forgeflow.mes.order.ExecutionGuard.LEGACY_FLOW+" AND c.origin NOT IN ('LOT','REQUEST') "+
        "LEFT JOIN badge_order_stage t ON t.stage_id=c.target_stage_id "+
        "LEFT JOIN mes_stamping_order stamp ON stamp.workorder_id=s.workorder_id "+
        "LEFT JOIN badge_order_stage dispatch ON dispatch.flow_id=s.flow_id AND dispatch.seq_no=s.seq_no-1 "+
        "AND s.workshop_code_snapshot='FORGEFLOW-N009' AND dispatch.workshop_code_snapshot='FORGEFLOW-N008' "+
        "LEFT JOIN sys_user u ON u.user_id=c.actor "+QualityHandoff.JOINS;
    private static final String CURRENT="(s.attempt_no=c.attempt_no AND s.seq_no>0 AND s.stage_status NOT IN ('SKIPPED','CANCELED','DONE'))";
    public static final String CURRENT_ATTEMPT="("+CURRENT+" AND f.flow_status IN ('ACTIVE','WAIT_CLOSE'))";
    public static final String OUTSTANDING="("+CURRENT+" AND (c.origin='PENDING' OR c.status IN ('OPEN','REPAIRED')))";
    // Both the quality workbench and order evidence index resolve only the approved, unchanged sample photo.
    public static final String SAMPLE_PHOTO_LINK="r.quality_check_id=c.id AND r.kind='REWORK' AND r.status='APPROVED' "+
        "AND r.attempt_no=c.attempt_no AND r.applicant=c.actor AND r.inspected_quantity=c.quantity AND r.defect_quantity=c.rejected "+
        "AND ((r.original_order_id IS NULL AND r.workorder_id=s.workorder_id AND r.stage_id=c.stage_id AND r.target_stage_id=c.target_stage_id) "+
        // PartialRework.split moves the request to the rework child. The inspection and photo stay with the parent.
        "OR (r.rework_mode='PARTIAL' AND r.original_order_id=s.workorder_id AND EXISTS(SELECT 1 FROM mes_partial_rework_batch b "+
        "JOIN badge_order_stage src ON src.workorder_id=b.workorder_id JOIN badge_order_stage dst ON dst.workorder_id=b.workorder_id "+
        "JOIN badge_order_stage prev ON prev.workorder_id=b.parent_order_id WHERE b.workorder_id=r.workorder_id "+
        "AND src.stage_id=r.stage_id AND dst.stage_id=r.target_stage_id AND prev.stage_id=c.target_stage_id "+
        "AND b.parent_order_id=s.workorder_id AND b.request_id=r.id AND b.quantity=c.rejected "+
        "AND src.workshop_code_snapshot=s.workshop_code_snapshot AND dst.workshop_code_snapshot='FORGEFLOW-N011' "+
        "AND prev.workshop_code_snapshot=dst.workshop_code_snapshot))) "+
        "AND c.photo_key IS NULL AND c.source_photo=1 AND c.origin='NATIVE' AND c.round_no=1 AND s.workshop_code_snapshot='FORGEFLOW-N026' "+
        "AND p.photo_id=r.inspection_photo_id AND p.workorder_id=s.workorder_id AND p.stage_id=c.stage_id AND p.attempt_no=c.attempt_no "+
        "AND p.sha256=c.photo_sha AND NOT EXISTS(SELECT 1 FROM badge_order_stage_photo_removal removed WHERE removed.photo_id=p.photo_id)";
    static final String FIELDS="SELECT c.id,c.stage_id AS stageId,s.workorder_id AS orderId,s.workshop_name_snapshot AS stageName,"+
        "s.workshop_id AS sourceDept,t.workshop_id AS targetDept,c.actor AS inspector,c.round_no AS roundNo,c.check_key AS checkKey,"+
        "c.attempt_no AS attemptNo,s.attempt_no AS currentAttemptNo,c.origin,c.target_stage_id AS targetStageId,"+
        "hand.id AS handoffId,hand.assignee_id AS assigneeId,COALESCE(NULLIF(receiver.nick_name,''),receiver.user_name) AS assignee,"+
        "s.workshop_code_snapshot AS sourceCode,t.workshop_code_snapshot AS targetCode,"+
        "dispatch.workshop_id AS dispatchDept,stamp.material_group AS materialGroup,"+
        "NOT "+CURRENT+" AND (c.origin='PENDING' OR c.status IN ('OPEN','REPAIRED')) AS archived,"+
        CURRENT_ATTEMPT+" AS currentAttempt,c.mode,c.batch_key AS batchKey,c.quantity,"+
        "c.quantity-c.rejected AS passed,c.rejected,c.status,c.reason,c.disposition,c.remark,c.created_at AS createdAt,"+
        "t.workshop_name_snapshot AS targetName,c.photo_key AS photoKey,c.source_photo AS sourcePhoto,"+
        "(SELECT p.photo_id FROM mes_route_request r JOIN badge_order_stage_photo p ON p.photo_id=r.inspection_photo_id "+
        "WHERE "+SAMPLE_PHOTO_LINK+") AS linkedPhotoId,"+
        "COALESCE(u.nick_name,u.user_name) AS actor,CAST(w.serial_no AS CHAR) AS serialNo,w.workorder_code AS orderNo ";
    private List<Long> departments() {
        List<String> permissions=Arrays.asList("badge:flow:complete","mes:route:inspect","mes:printing:work","mes:printing:manage",
            "mes:coloring:work","mes:plating:work","mes:plating:manage","mes:mould:intake","mes:stamping:work",
            "mes:packaging-qc:work","mes:shipping:work","badge:flow:receive","badge:progress:report:any");
        if(!supervisor()&&permissions.stream().noneMatch(access::has))throw denied();
        return db.queryForList("SELECT d.workshop_id FROM badge_user_department d JOIN md_workshop m USING(workshop_id) "+
            "WHERE d.user_id=? AND m.enable_flag='Y'",Long.class,user());
    }
    private boolean coloringOperator() {
        return com.forgeflow.mes.order.coloring.v2.ColoringV2Service.canOperateColoring(SecurityUtils.getLoginUser());
    }
    public String workshopScope(List<Object> args) {return visibility(args,departments());}
    private String visibility(List<Object> args,List<Long> departments) {
        if(supervisor())return "1=1";
        List<String> forms=new ArrayList<>();
        if(access.has("mes:plating:manage"))forms.add("s.workshop_code_snapshot='FORGEFLOW-N009'");
        if(coloringOperator())forms.add("s.workshop_code_snapshot='FORGEFLOW-N014'");
        if(!departments.isEmpty()) {
            String in=" IN ("+String.join(",",Collections.nCopies(departments.size(),"?"))+")";
            if(access.has("mes:packaging-qc:work"))forms.add("(s.workshop_code_snapshot='FORGEFLOW-N020' AND s.workshop_id"+in+")");
            if(access.has("mes:stamping:work"))forms.add("(s.workshop_code_snapshot='FORGEFLOW-N005' AND s.workshop_id"+in+")");
        }
        String filter="(c.origin NOT IN ('PENDING','CANCELED') OR (c.actor=? OR hand.assignee_id=?) AND ("+
                (forms.isEmpty()?"1=0":String.join(" OR ",forms))+"))";
        args.add(user());args.add(user());
        if(access.has("mes:packaging-qc:work"))args.addAll(departments);
        if(access.has("mes:stamping:work"))args.addAll(departments);
        if(access.has("badge:progress:report:any"))return filter;
        filter+=" AND (c.actor=?";
        args.add(user());
        if(coloringOperator()) {
            filter+=" OR t.workshop_code_snapshot IN ('FORGEFLOW-N011','FORGEFLOW-N013','FORGEFLOW-N014')"+
                " OR hand.assignee_id=? AND s.workshop_code_snapshot IN ('FORGEFLOW-N011','FORGEFLOW-N013','FORGEFLOW-N014')";
            args.add(user());
        }
        if(access.has("mes:plating:manage")) {
            filter+=" OR t.workshop_code_snapshot IN ('FORGEFLOW-N008','FORGEFLOW-N009')"+
                " OR hand.assignee_id=? AND s.workshop_code_snapshot IN ('FORGEFLOW-N008','FORGEFLOW-N009')";
            args.add(user());
        }
        if(access.has("mes:plating:work")&&!departments.isEmpty()) {
            filter+=" OR hand.assignee_id=? AND dispatch.workshop_id IN ("+String.join(",",Collections.nCopies(departments.size(),"?"))+")";
            args.add(user());args.addAll(departments);
        }
        if(!departments.isEmpty()) {
            String in=" IN ("+String.join(",",Collections.nCopies(departments.size(),"?"))+")";
            filter+=" OR s.workshop_id"+in+" OR t.workshop_id"+in;
            args.addAll(departments); args.addAll(departments);
        }
        filter+=")";
        if(StampingInspectionService.stampingRoleAccount(SecurityUtils.getLoginUser())) {
            String group=StampingInspectionService.materialGroup(SecurityUtils.getLoginUser());
            if(group==null)throw denied();
            filter+=" AND stamp.material_group=?";
            args.add(group);
        }
        return filter;
    }
    private boolean canOperate(Map<String,Object> row,List<Long> departments,boolean source) {
        String code=Objects.toString(row.get(source?"sourceCode":"targetCode"),"");
        String dept=source?"sourceDept":"targetDept";
        boolean assigned=row.get(dept)!=null&&departments.contains(num(row,dept));
        switch(code) {
            case "FORGEFLOW-N011": case "FORGEFLOW-N013": case "FORGEFLOW-N014":
                return coloringOperator();
            case "FORGEFLOW-N008": case "FORGEFLOW-N009":
                // The original return inspection is authorized against its N008 dispatch.
                if(source&&row.get("dispatchDept")!=null)assigned=departments.contains(num(row,"dispatchDept"));
                return access.has("mes:plating:manage")||assigned&&access.has("mes:plating:work");
            case "FORGEFLOW-N015":
                // The original sample reporter works from an assigned print task.
                return (source||assigned)&&(access.has("mes:printing:work")||access.has("mes:printing:manage"));
            case "FORGEFLOW-N016": case "FORGEFLOW-N017":
                return assigned&&(access.has("mes:printing:work")||access.has("mes:printing:manage")||access.has("badge:flow:complete"));
            case "FORGEFLOW-N005":
                return assigned&&access.has("mes:stamping:work")&&row.get("materialGroup")!=null&&
                    row.get("materialGroup").equals(StampingInspectionService.materialGroup(SecurityUtils.getLoginUser()));
            case "FORGEFLOW-N020": return assigned&&access.has("mes:packaging-qc:work");
            case "FORGEFLOW-N021": return assigned&&access.has("mes:shipping:work");
            case "FORGEFLOW-N025": case "FORGEFLOW-N026": case "FORGEFLOW-EXTRA":
                return assigned&&(access.has("mes:route:inspect")||access.has("badge:flow:complete"));
            case "FORGEFLOW-N001": case "FORGEFLOW-N002":
                return assigned&&(access.has("mes:mould:intake")||access.has("badge:flow:complete"));
            default: return false;
        }
    }
    void permissions(Map<String,Object> row,List<Long> departments) {
        boolean live=yes(row.get("currentAttempt")), open=live&&"OPEN".equals(row.get("status"));
        boolean pending=live&&"PENDING".equals(row.get("origin"));
        boolean recheck=live&&"REPAIRED".equals(row.get("status"));
        boolean all=access.has("badge:progress:report:any");
        boolean original=num(row,"inspector")==user();
        boolean assigned=row.get("assigneeId")!=null&&num(row,"assigneeId")==user();
        boolean allowed=(pending||recheck)&&(original||assigned)&&canOperate(row,departments,true);
        row.put("canHandoff",(pending||recheck)&&supervisor());
        row.put("canCancel",pending&&supervisor());
        row.put("canResume",pending&&(allowed||original&&all)&&
            (!"FORGEFLOW-N009".equals(row.get("sourceCode"))||access.has("mes:plating:manage")));
        row.put("canScrap",open&&"SCRAP".equals(row.get("disposition"))&&supervisor());
        row.put("canDecide",open&&supervisor()&&!"REWORK".equals(row.get("disposition")));
        row.put("canRepair",open&&"REWORK".equals(row.get("disposition"))&&
            (all||canOperate(row,departments,false)));
        row.put("canRecheck",recheck&&(all||allowed));
    }
    private Map<String,Object> record(long id,boolean lock) {
        List<Long> depts=departments();
        List<Object> args=new ArrayList<>(); args.add(id);
        List<Map<String,Object>> rows=db.queryForList(FIELDS+FROM+"WHERE c.id=? AND "+visibility(args,depts)+
            (lock?" FOR UPDATE":""),args.toArray());
        if(rows.size()!=1)throw denied();
        Map<String,Object> row=rows.get(0);
        if(lock)QualityHandoff.lockGrant(db,row);
        permissions(row,depts);
        if(row.get("assigneeId")!=null&&num(row,"assigneeId")==user()&&!supervisor()&&
                QualityHandoff.candidates(db,row,user()).isEmpty())throw denied();
        return row;
    }
    @Transactional(readOnly=true)
    public Map<String,Object> center(String scope,String search,int page) {
        return center(scope,search,page,null);
    }
    @Transactional(readOnly=true)
    public Map<String,Object> center(String scope,String search,int page,Long checkId) {
        if(checkId!=null&&checkId<=0)throw bad("请核对质检记录编号");
        if(!Arrays.asList("OPEN","HISTORY").contains(scope)||page<1||page>1000000)throw bad("请核对记录范围及页码");
        String term=field(search,100,false);
        List<Long> depts=departments();
        List<Object> args=new ArrayList<>();
        String where="WHERE "+visibility(args,depts);
        if(!term.isEmpty()) {
            where+=" AND (LOCATE(?,w.workorder_code)>0 OR LOCATE(?,CAST(w.serial_no AS CHAR))>0 OR EXISTS(SELECT 1 "+
                "FROM mes_partial_rework_batch batch JOIN pro_workorder root ON root.workorder_id=batch.root_order_id "+
                "WHERE batch.workorder_id=w.workorder_id AND (LOCATE(?,root.workorder_code)>0 OR LOCATE(?,CAST(root.serial_no AS CHAR))>0 OR LOCATE(?,batch.batch_code)>0)))";
            for(int i=0;i<5;i++)args.add(term);
        }
        String list=FROM+where+("OPEN".equals(scope)?" AND "+OUTSTANDING:"");
        List<Object> listArgs=new ArrayList<>(args);
        if(checkId!=null) {list+=" AND c.id=?";listArgs.add(checkId);}
        int total=db.queryForObject("SELECT COUNT(*)"+list,Integer.class,listArgs.toArray());
        List<Map<String,Object>> rows=db.queryForList(FIELDS+list+" ORDER BY c.id DESC LIMIT 30 OFFSET "+((page-1)*30),listArgs.toArray());
        QualityLots.enrich(db,rows);
        QualityArtwork.enrich(db,rows);
        Map<Long,List<Map<String,Object>>> history=new HashMap<>();
        if(!rows.isEmpty()) {
            List<Object> ids=new ArrayList<>();
            for(Map<String,Object> row:rows)ids.add(row.get("id"));
            for(Map<String,Object> a:db.queryForList("SELECT a.check_id AS checkId,a.action_name AS action,a.remark,"+
                "COALESCE(u.nick_name,u.user_name) AS actor,a.created_at AS createdAt,h.original_disposition AS originalDisposition,"+
                "h.external_no AS externalNo,h.approved_by AS approvedBy,h.quantity,"+
                "COALESCE(NULLIF(person.nick_name,''),person.user_name) AS assignee,t.workshop_name_snapshot AS targetName "+
                "FROM mes_quality_action a LEFT JOIN mes_quality_recovery h ON h.operation_id=a.operation_id "+
                "LEFT JOIN sys_user person ON person.user_id=h.assignee_id LEFT JOIN badge_order_stage t ON t.stage_id=a.target_stage_id "+
                "LEFT JOIN sys_user u ON u.user_id=a.actor WHERE a.action_name<>'PREPARE' AND a.check_id IN ("+
                String.join(",",Collections.nCopies(ids.size(),"?"))+") ORDER BY a.created_at,h.id",ids.toArray()))
                history.computeIfAbsent(num(a,"checkId"),n->new ArrayList<>()).add(a);
        }
        for(Map<String,Object> row:rows) {
            permissions(row,depts);
            row.put("hasPhoto",row.remove("photoKey")!=null||row.get("linkedPhotoId")!=null);
            row.put("sourcePhoto",yes(row.get("sourcePhoto")));
            row.put("archived",yes(row.get("archived")));
            row.put("paused",!yes(row.get("archived"))&&!yes(row.get("currentAttempt"))&&
                    ("PENDING".equals(row.get("origin"))||Arrays.asList("OPEN","REPAIRED").contains(row.get("status"))));
            List<Map<String,Object>> events=history.getOrDefault(num(row,"id"),Collections.emptyList());
            row.put("actions",events);
            row.put("originalDisposition",row.get("disposition"));
            for(Map<String,Object> event:events)if("ASSIGN".equals(event.get("action")))
                row.put("originalDisposition",event.get("originalDisposition"));
            if("FORGEFLOW-N014".equals(row.get("sourceCode"))&&yes(row.get("sourcePhoto"))&&
                    Arrays.asList("PENDING","CANCELED").contains(row.get("origin")))row.put("unsubmittedPhoto",true);
            if("PENDING".equals(row.get("origin"))) {
                row.put("resumeStage",row.get("sourceCode"));
                if(yes(row.get("canResume"))||supervisor())row.put("source",QualityHandoff.source(db,num(row,"id")));
            }
            if(yes(row.get("canDecide")))row.put("targets",QualityGate.targets(db,num(row,"stageId")));
            for(String key:Arrays.asList("checkKey","currentAttempt","inspector","targetDept","sourceDept",
                    "sourceCode","targetCode","dispatchDept","materialGroup","assigneeId","targetStageId"))row.remove(key);
        }
        Map<String,Object> out=map("rows",rows,"pageSize",30,"total",total,"manager",manager());
        // Native plating lots are handled by their own workshop. Keep them visible without
        // creating a second repair action or adding them to the initial inspection totals.
        if("OPEN".equals(scope)&&page==1&&checkId==null&&(manager()||PlatingMobileService.supervisor())) {
            List<Map<String,Object>> lots=QualityLots.pendingPlating(db,term);
            out.put("platingTotal",lots.size());
            out.put("platingLots",lots.subList(0,Math.min(lots.size(),5)));
        }
        if(manager()) {
            Map<String,Object> p=policy(db,null);
            out.put("enabled",yes(p.get("enabled")));
            out.put("strict",yes(p.get("strictPhotos")));
            out.put("policies",describe(p));
            String initial=QualityLots.initialSql("c"),recheck=QualityLots.recheckSql("c");
            String submitted=FROM+where+" AND c.origin NOT IN ('PENDING','CANCELED')";
            out.put("stats",db.queryForList("SELECT stageName,SUM(IF(isInitial,qty,0)) AS quantity,"+
                "SUM(IF(isInitial,qty-badQty,0)) AS passed,SUM(IF(isInitial,badQty,0)) AS rejected,"+
                "SUM(IF(isRecheck,qty,0)) AS rechecked,SUM(IF(unverified,qty,0)) AS unverifiedQuantity,"+
                "IF(SUM(unverified)>0,NULL,SUM(IF((isInitial OR isRecheck) AND NOT wholeSampleReturned AND NOT repeatedRoughPass,qty-badQty,0))) AS finalPassed,"+
                "SUM(badQty>0) AS abnormal,SUM(disposition='REWORK') AS rework FROM ("+
                "SELECT s.workshop_name_snapshot AS stageName,c.quantity AS qty,c.rejected AS badQty,c.disposition,"+
                initial+" AS isInitial,"+recheck+" AS isRecheck,"+QualityLots.legacyUnverifiedSql("c")+" AS unverified,"+
                QualityLots.wholeSampleReturnedSql("c")+" AS wholeSampleReturned,"+QualityLots.repeatedRoughPassSql("c")+" AS repeatedRoughPass"+
                submitted+") q GROUP BY stageName ORDER BY rejected DESC,stageName",args.toArray()));
            out.put("reasons",db.queryForList("SELECT c.reason,COUNT(*) AS count"+submitted+
                " AND c.rejected>0 GROUP BY c.reason ORDER BY count DESC,c.reason",args.toArray()));
        }
        return out;
    }

    @Transactional(readOnly=true)
    public Map<String,Object> recheck(long id) {
        Map<String,Object> parent=record(id,false);
        if(!yes(parent.get("canRecheck")))throw denied();
        long stage=num(parent,"stageId");
        Map<String,Object> data=QualityGate.context(db,stage);
        if(data==null)throw conflict("请刷新工单后再复检");
        data.putAll(map("checkKey",parent.get("checkKey"),"parentId",id,"recheck",true,"quantity",parent.get("rejected"),
            "existingRejected",0,"sourcePhoto",false,"batchKey",parent.get("batchKey"),"photoRequired",true,
            "targets",QualityGate.targets(db,stage),"authorization",QualityGate.authorization(db)));
        QualityArtwork.attach(db,data,num(parent,"roundNo")+1);
        return challenges.issue(data);
    }
    public byte[] photo(long id) {
        Map<String,Object> row=record(id,false);
        String key=(String)row.get("photoKey");
        if(key!=null) {
            byte[] bytes=files.read(key);
            String expected=db.queryForObject("SELECT photo_sha FROM mes_quality_check WHERE id=?",String.class,id);
            if(expected!=null&&!sha(bytes).equals(expected))throw conflict("质检照片与原始证据不符，请主管核对");
            return bytes;
        }
        if(row.get("linkedPhotoId")==null)throw bad("该记录没有单独上传的质检照片");
        Map<String,Object> photo=db.queryForMap("SELECT p.storage_key,p.sha256,p.size_bytes FROM badge_order_stage_photo p "+
            "JOIN mes_route_request r ON r.inspection_photo_id=p.photo_id JOIN mes_quality_check c ON c.id=r.quality_check_id "+
            "JOIN badge_order_stage s ON s.stage_id=c.stage_id WHERE c.id=? AND "+SAMPLE_PHOTO_LINK,id);
        byte[] bytes=files.read((String)photo.get("storage_key"));
        if(bytes.length!=num(photo,"size_bytes")||!sha(bytes).equals(photo.get("sha256")))throw conflict("工序照片校验失败，请核对原始证据");
        return bytes;
    }

    @Transactional(readOnly=true)
    public List<Map<String,Object>> candidates(long id) {
        Map<String,Object> row=record(id,false);
        if(!yes(row.get("canHandoff")))throw denied();
        List<Map<String,Object>> candidates=QualityHandoff.candidates(db,row,null);
        if(row.get("assigneeId")!=null)candidates.removeIf(person->num(person,"userId")==num(row,"assigneeId"));
        return candidates;
    }

    @Transactional(readOnly=true)
    public Map<String,Object> resume(long id) {
        Map<String,Object> row=record(id,false);
        if(!yes(row.get("canResume")))throw denied();
        Map<String,Object> out=map("source",QualityHandoff.source(db,id),"sourcePhoto",yes(row.get("sourcePhoto")),
            "resumeStage",row.get("sourceCode"));
        if("FORGEFLOW-N014".equals(row.get("sourceCode"))) {
            String batch=Objects.toString(row.get("batchKey"),"");
            if(!batch.matches("ASSIGN-[1-9][0-9]{0,18}-[0-9]{1,19}"))throw conflict("上色原表分工不明确，请主管核对");
            String[] parts=batch.split("-");
            List<Map<String,Object>> tasks=db.queryForList("SELECT j.job_id AS jobId,a.assignment_id AS assignmentId "+
                "FROM mes_coloring_assignment a JOIN mes_coloring_job j ON j.job_id=a.job_id "+
                "WHERE j.workorder_id=? AND a.assignment_id=? AND a.voided=0 AND j.status IN ('WAIT_INSPECT','REWORK','WAIT_REPORT') "+
                "AND (SELECT COALESCE(MAX(i.inspection_id),0) FROM mes_coloring_inspection i "+
                "WHERE i.job_id=j.job_id AND i.assignment_id=a.assignment_id)=?",row.get("orderId"),version(parts[1]),version(parts[2]));
            if(tasks.size()!=1)throw conflict("上色原分工已变更或已提交，请回质量中心核对");
            out.putAll(tasks.get(0));
        }
        for(String key:Arrays.asList("id","orderId","orderNo","serialNo","stageId","attemptNo","batchKey","quantity","passed","rejected"))
            out.put(key,row.get(key));
        return out;
    }

    static String documentField(Object value,String label) {
        String text=field(value,80,false);
        if(text.isEmpty()||text.chars().anyMatch(Character::isISOControl)||text.chars().noneMatch(Character::isLetterOrDigit)||
                Arrays.asList("无","未知","待定","待补","暂无","待填写","未审批").contains(text))
            throw bad("请按已批准的原单据填写真实"+label+"，最多 80 字");
        return text;
    }
    static long confirmQuantity(Object value,long expected) {
        if(value==null||!String.valueOf(expected).equals(value.toString())||expected<=0)
            throw bad("请核实实物，本次须确认 "+expected+" 件，数量不同请先核实原记录");
        return expected;
    }

    @Transactional(rollbackFor=Exception.class)
    public void action(long id,Map<String,Object> body) {
        String op=uuid(body.get("operationId")),fingerprint=hash(body);
        String action=field(body.get("action"),12,true),note=field(body.get("remark"),300,true);
        // Acquire the flow before reading the assignment. A waiting request must see the latest decision.
        if(db.queryForList("SELECT flow_id FROM badge_order_flow WHERE flow_id=(SELECT s.flow_id FROM mes_quality_check c "+
                "JOIN badge_order_stage s ON s.stage_id=c.stage_id WHERE c.id=?) FOR UPDATE",Long.class,id).isEmpty())throw denied();
        Map<String,Object> row=record(id,true);
        List<Map<String,Object>> prior=db.queryForList("SELECT actor,check_id AS checkId,request_hash AS fingerprint "+
            "FROM mes_quality_action WHERE operation_id=? FOR UPDATE",op);
        if(!prior.isEmpty()) {
            Map<String,Object> prev=prior.get(0);
            if(num(prev,"actor")==user()&&num(prev,"checkId")==id&&fingerprint.equals(prev.get("fingerprint")))return;
            throw conflict("该操作编号已使用");
        }
        Object target=row.get("targetStageId"),original=null,assignee=null,external=null,approver=null;
        long quantity=num(row,"rejected");
        if("ASSIGN".equals(action)&&yes(row.get("canDecide"))) {
            keys(body,"operationId","action","remark","targetStageId");
            target=target(num(row,"stageId"),body.get("targetStageId"));
            original=row.get("disposition");
            db.update("UPDATE mes_quality_check SET disposition='REWORK',target_stage_id=? WHERE id=?",target,id);
        } else if("REPAIR".equals(action)&&yes(row.get("canRepair"))) {
            keys(body,"operationId","action","remark");
            db.update("UPDATE mes_quality_check SET status='REPAIRED' WHERE id=?",id);
        } else if("HANDOFF".equals(action)&&yes(row.get("canHandoff"))) {
            keys(body,"operationId","action","remark","assigneeId","quantity","previousHandoffId");
            if(!Objects.equals(Objects.toString(body.get("previousHandoffId"),""),Objects.toString(row.get("handoffId"),"")))
                throw conflict("接手人员已变化，请刷新后重新核实");
            quantity=confirmQuantity(body.get("quantity"),"PENDING".equals(row.get("origin"))?num(row,"quantity"):quantity);
            long selected=version(body.get("assigneeId"));
            if(row.get("assigneeId")!=null&&selected==num(row,"assigneeId"))throw conflict("该人员已获本批授权，请勿重复指定");
            if(QualityHandoff.candidates(db,row,selected).isEmpty())throw denied();
            assignee=selected;
        } else if("CANCEL".equals(action)&&yes(row.get("canCancel"))) {
            keys(body,"operationId","action","remark","previousHandoffId");
            if(!Objects.equals(Objects.toString(body.get("previousHandoffId"),""),Objects.toString(row.get("handoffId"),"")))
                throw conflict("接手人员已变化，请刷新后重新核实");
            quantity=num(row,"quantity");
            db.update("UPDATE mes_quality_check SET origin='CANCELED',check_key=? WHERE id=? AND origin='PENDING'",
                hash(Arrays.asList("CANCELED",id,row.get("checkKey"))),id);
        } else if("SCRAP".equals(action)&&yes(row.get("canScrap"))) {
            keys(body,"operationId","action","remark","externalNo","approvedBy","quantity");
            original=row.get("disposition");
            quantity=confirmQuantity(body.get("quantity"),quantity);
            external=documentField(body.get("externalNo"),"外部单号");
            approver=documentField(body.get("approvedBy"),"批准人");
            db.update("UPDATE mes_quality_check SET status='CLOSED' WHERE id=? AND status='OPEN' AND disposition='SCRAP'",id);
        } else throw denied();
        QualityHandoff.log(db,op,fingerprint,id,action,target,note,original,assignee,external,approver,quantity,null);
    }
}
