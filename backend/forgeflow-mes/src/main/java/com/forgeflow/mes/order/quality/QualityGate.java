package com.forgeflow.mes.order.quality;

import com.forgeflow.common.utils.SecurityUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import java.math.BigDecimal;
import java.util.*;

import static com.forgeflow.mes.order.OrderFields.*;
import static com.forgeflow.mes.order.quality.QualityPolicy.*;

/** Called after the workplace's own authorization and quantity checks, inside its transaction. */
public final class QualityGate {
    private QualityGate() {}

    public static void check(JdbcTemplate db,long stage) {
        require(db,stage,"",null,0,false,false);
    }
    public static void check(JdbcTemplate db,long stage,String batch,int quantity) {
        require(db,stage,batch,quantity,0,false,false);
    }
    /** A complete receipt with a short qualified count is an inspection, never a release. */
    public static void reportAlloyDefect(JdbcTemplate db,long stage,int quantity,int rejected) {
        try {
            check(db,stage,"ALLOY",quantity);
        } catch(Required prompt) {
            prompt.data.put("reportedDefects",rejected);
            throw prompt;
        }
        throw conflict("请核对本批复检结果，合格件数与整单一致后才能交接");
    }
    public static void checkExisting(JdbcTemplate db,long stage,String batch,int passed,boolean photo) {
        checkExisting(db,stage,batch,passed,0,photo);
    }
    public static void checkExisting(JdbcTemplate db,long stage,String batch,int passed,int rejected,boolean photo) {
        checkExisting(db,stage,batch,passed,rejected,photo,Collections.emptyMap());
    }
    public static void checkExisting(JdbcTemplate db,long stage,String batch,int passed,int rejected,boolean photo,Map<String,Object> source) {
        require(db,stage,batch,Math.addExact(passed,rejected),rejected,true,photo,source);
    }

    /** The route's N026 form already contains an explicit full inspection, even when quality policy is off. */
    public static void samplePassed(JdbcTemplate db,long stage,int quantity) {
        checkExisting(db,stage,"SAMPLE",quantity,false);
        if(!enabled(db,stage)) recordSample(db,stage,quantity,0,null,null,SecurityUtils.getUserId(),null,"");
    }

    /** Reuse the original sample photo. A prepared result stays outside totals until the existing route approval. */
    public static void sampleDefect(JdbcTemplate db,long stage,int qty,int rejected,long target,String requestHash,Long photo) {
        if(QualityArtwork.active(db,stage)==null)return;
        Map<String,Object> row=context(db,stage);
        if(row==null)throw conflict(QualityArtwork.CHANGED);
        String batch="SAMPLE-"+requestHash;
        String key=key(row,batch);
        String sha=sampleEvidence(db,stage,row.get("attemptNo"),photo);
        row.putAll(map("batchKey",batch,"checkKey",key,"quantity",qty,"existingRejected",rejected,"sourcePhoto",true,
            "samplePhotoId",photo,"samplePhotoSha",sha,"sampleTarget",target,"targets",targets(db,stage),
            "photoRequired",false,"authorization",authorization(db)));
        QualityArtwork.attach(db,row,1);
        List<Map<String,Object>> first=first(db,key);
        if(first.isEmpty())throw new Required(row);
        long check=num(first.get(0),"id");
        if(db.update("UPDATE mes_route_request q JOIN mes_quality_check c ON c.id=? AND c.actor=q.applicant AND c.stage_id=q.stage_id "+
            "AND c.attempt_no=q.attempt_no AND c.quantity=q.inspected_quantity AND c.rejected=q.defect_quantity "+
            "AND c.target_stage_id=q.target_stage_id AND c.origin='REQUEST' JOIN mes_quality_art_result a ON a.check_id=c.id "+
            "SET q.quality_check_id=c.id,q.inspection_photo_id=? WHERE q.stage_id=? AND q.status='PENDING' AND q.applicant=? "+
            "AND q.quality_check_id IS NULL AND c.photo_sha=? AND a.scope_hash=?",check,photo,stage,SecurityUtils.getUserId(),
            sha,object(row.get("artCheck")).get("scope"))!=1)throw conflict("样品检查已变化，请重新申请并核对照片");
    }

    static String sampleEvidence(JdbcTemplate db,long stage,Object attempt,Long photo) {
        if(photo==null)throw conflict("请先上传本轮上色样品品检照片，再登记图稿不良");
        List<String> rows=db.queryForList("SELECT p.sha256 FROM badge_order_stage_photo p WHERE p.photo_id=? AND p.stage_id=? "+
            "AND p.attempt_no=? AND NOT EXISTS(SELECT 1 FROM badge_order_stage_photo_removal d WHERE d.photo_id=p.photo_id)",
            String.class,photo,stage,attempt);
        if(rows.size()!=1)throw conflict("样品品检照片已变化，请重新核对");
        return rows.get(0);
    }

    /** Called under the source flow lock only after a supervisor approves the exact inspected quantity. */
    public static long sampleRework(JdbcTemplate db,long stage,int quantity,int rejected,long target,long request,long inspector,Long photo,String reason) {
        if(rejected<1||rejected>quantity)throw bad("请核对样品品检不良件数");
        if(enabled(db,stage)&&photo==null)throw conflict("启用专检时请先核对并上传本轮上色样品品检照片");
        Map<String,Object> rule=QualityArtwork.active(db,stage);
        if(rule!=null) {
            List<Map<String,Object>> saved=db.queryForList("SELECT c.id,c.batch_key batchKey,a.scope_hash scopeHash "+
                "FROM mes_route_request q JOIN mes_quality_check c ON c.id=q.quality_check_id "+
                "JOIN mes_quality_art_result a ON a.check_id=c.id WHERE q.id=? AND q.status='PENDING' AND q.inspection_photo_id=? "+
                "AND c.stage_id=? AND c.attempt_no=? AND c.actor=? AND c.origin='REQUEST' AND c.quantity=? AND c.rejected=? "+
                "AND c.target_stage_id=? AND c.photo_sha=? FOR UPDATE",request,photo,stage,rule.get("attemptNo"),inspector,quantity,rejected,
                target,sampleEvidence(db,stage,rule.get("attemptNo"),photo));
            if(saved.size()!=1||!saved.get(0).get("scopeHash").equals(QualityArtwork.scope(rule,(String)saved.get(0).get("batchKey"),null,1).get("scope")))
                throw conflict("样品版本、照片或图稿检查已变化，请驳回后按当前版本重新申请");
            long id=num(saved.get(0),"id");
            cancelPreliminaryPass(db,key(rule,"SAMPLE"),quantity);
            db.update("UPDATE mes_quality_check SET origin='NATIVE' WHERE id=? AND origin='REQUEST'",id);
            return id;
        }
        return recordSample(db,stage,quantity,rejected,target,request,inspector,photo,reason);
    }

    private static void cancelPreliminaryPass(JdbcTemplate db,String key,int quantity) {
        db.update("UPDATE mes_quality_check SET origin='CANCELED',check_key=SHA2(CONCAT(check_key,':superseded:',id),256) "+
            "WHERE check_key=? AND round_no=1 AND quantity=? AND status='PASS' AND rejected=0",key,quantity);
    }

    public static void rejectSample(JdbcTemplate db,long request) {
        db.update("UPDATE mes_quality_check c JOIN mes_route_request r ON r.quality_check_id=c.id "+
            "SET c.origin='CANCELED' WHERE r.id=? AND r.status='REJECTED' AND c.origin='REQUEST'",request);
    }

    /** A revoked approval never transferred goods. Preserve its audit trail while allowing a new verified inspection. */
    public static void revokeSampleRework(JdbcTemplate db,long request) {
        db.update("UPDATE mes_quality_check c JOIN mes_route_request r ON r.quality_check_id=c.id "+
            "SET c.origin='CANCELED',c.check_key=SHA2(CONCAT(c.check_key,':revoked:',r.id),256) "+
            "WHERE r.id=? AND r.status='REVOKED' AND c.origin='NATIVE'",request);
    }

    private static long recordSample(JdbcTemplate db,long stage,int quantity,int rejected,Long target,Long request,long inspector,Long photo,String reason) {
        Map<String,Object> source=db.queryForMap("SELECT s.workorder_id AS orderId,s.stage_id AS stageId,s.attempt_no AS attemptNo,"+
            "s.workshop_code_snapshot AS code,w.quantity AS orderQty FROM badge_order_stage s JOIN pro_workorder w USING(workorder_id) WHERE s.stage_id=?",stage);
        if(!"FORGEFLOW-N026".equals(source.get("code"))||quantity!=num(source,"orderQty"))throw conflict("品检件数或工序已变化，请重新核对");
        String key=key(source,"SAMPLE");
        List<Map<String,Object>> previous=first(db,key);
        if(!previous.isEmpty()) {
            Map<String,Object> existing=previous.get(0);
            if(request==null&&num(existing,"quantity")==quantity&&"PASS".equals(existing.get("status"))&&num(existing,"rejected")==0)
                return num(existing,"id");
            // The original quality dialog can have registered PASS before its route form submitted.
            // A newly approved rework supersedes that earlier result while no goods have been released.
            if(request!=null&&num(existing,"quantity")==quantity&&"PASS".equals(existing.get("status"))&&num(existing,"rejected")==0) {
                cancelPreliminaryPass(db,key,quantity);
            } else throw conflict("本轮样品已有质检记录，请在质量中心核对原记录后重新申请");
        }
        Map<String,Object> rule=policy(db,num(source,"orderId"));
        if(num(rule,"id")==0) {
            // Preserve the effective disabled rule for this existing order; it can later be explicitly tightened.
            db.update("INSERT IGNORE INTO mes_quality_policy(workorder_id,start_after,enabled,strict_photos,modes,actor) VALUES(?,0,0,0,'{}',?)",source.get("orderId"),inspector);
            rule=policy(db,num(source,"orderId"));
        }
        String sha=null;
        if(photo!=null) {
            List<String> evidence=db.queryForList("SELECT sha256 FROM badge_order_stage_photo p WHERE p.photo_id=? AND p.stage_id=? AND p.attempt_no=? "+
                "AND NOT EXISTS(SELECT 1 FROM badge_order_stage_photo_removal r WHERE r.photo_id=p.photo_id)",String.class,photo,stage,source.get("attemptNo"));
            if(evidence.size()!=1)throw conflict("本轮质检照片已变化，请重新核对");
            sha=evidence.get(0);
        }
        String operation=UUID.randomUUID().toString();
        db.update("INSERT INTO mes_quality_check(stage_id,attempt_no,batch_key,check_key,round_no,policy_id,mode,origin,"+
            "quantity,rejected,status,reason,disposition,target_stage_id,remark,photo_sha,source_photo,actor,operation_id,request_hash) "+
            "VALUES(?,?, 'SAMPLE',?,1,?,'SPECIAL','NATIVE',?,?,?,?,?,?,?,?,?,?,?,?)",stage,source.get("attemptNo"),key,rule.get("id"),
            quantity,rejected,rejected==0?"PASS":"CLOSED",rejected==0?"":"上色细检不合格",rejected==0?"":"REWORK",target,
            request==null?"本轮全部产品已检查合格":reason,sha,photo!=null,inspector,operation,key);
        long check=db.queryForObject("SELECT id FROM mes_quality_check WHERE operation_id=?",Long.class,operation);
        if(request!=null&&db.update("UPDATE mes_route_request SET quality_check_id=?,inspection_photo_id=? WHERE id=? AND status='PENDING' AND quality_check_id IS NULL",check,photo,request)!=1)
            throw conflict("申请的质检记录已变化，请刷新核对");
        return check;
    }

    /** Native form retries are idempotent first. A resumed form must still refer to its exact pending inspection. */
    public static void requirePending(JdbcTemplate db,long stage,String batch,Long checkId) {
        if(checkId!=null&&(checkId<1||!pending(db,stage,batch).contains(checkId)))
            throw conflict("本次待提交记录已变化、撤销或提交，请回质量中心刷新后核对");
    }
    public static void requireNoPending(JdbcTemplate db,long stage,String batch) {
        if(!pending(db,stage,batch).isEmpty())
            throw conflict("本批已有待提交的质检记录，不能改为实检 0 件。请按原数量续交或由主管核实后撤销重办");
    }
    private static List<Long> pending(JdbcTemplate db,long stage,String batch) {
        if(!installed(db))return Collections.emptyList();
        return db.queryForList("SELECT c.id FROM mes_quality_check c JOIN badge_order_stage s "+
            "ON s.stage_id=c.stage_id AND s.attempt_no=c.attempt_no WHERE c.stage_id=? AND c.batch_key=BINARY ? "+
            "AND c.origin='PENDING' AND c.round_no=1 FOR UPDATE",Long.class,stage,batch);
    }

    private static boolean installed(JdbcTemplate db) {
        return Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM information_schema.tables "+
                "WHERE table_schema=DATABASE() AND table_name='mes_quality_policy')",Boolean.class));
    }
    public static boolean enabled(JdbcTemplate db,long stage) {
        return installed(db)&&context(db,stage)!=null;
    }
    /** Correlated to the route queue's flow, including current lots on paused stages. */
    public static String outstandingForFlow(JdbcTemplate db) {
        if(!installed(db))return "0";
        return "EXISTS(SELECT 1 FROM mes_quality_check c JOIN badge_order_stage s ON s.stage_id=c.stage_id "
            +"WHERE s.flow_id=f.flow_id AND "+QualityService.OUTSTANDING+")";
    }
    // Batch numbers may change on a new phone. Check all outstanding lots before closing this attempt.
    public static void requireClear(JdbcTemplate db,long stage) {
        if(installed(db)&&Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM mes_quality_check c "+
                "JOIN badge_order_stage s ON s.stage_id=c.stage_id AND s.attempt_no=c.attempt_no "+
                "WHERE c.stage_id=? AND (c.status IN ('OPEN','REPAIRED') OR c.origin='PENDING' OR "+
            "(c.disposition='SCRAP' AND c.status='CLOSED' AND c.origin NOT IN ('CANCELED','LOT'))))",Boolean.class,stage)))
            throw conflict("本工序仍有不良件，请在质量中心核对原表并完成返工和复检。报废件不能作为合格件整批放行");
    }
    /** Also runs while the route is on hold, before approval and before the actual reset. */
    public static String returnIssue(JdbcTemplate db,long order) {
        if(!installed(db))return null;
        List<Map<String,Object>> rows=db.queryForList("SELECT c.batch_key AS batchKey,c.quantity,c.rejected,c.disposition,c.origin,c.status,"+
            "s.workshop_name_snapshot AS sourceName,t.workshop_name_snapshot AS targetName,"+
            "COALESCE(NULLIF(receiver.nick_name,''),receiver.user_name,NULLIF(u.nick_name,''),u.user_name) AS actor FROM mes_quality_check c "+
            "JOIN badge_order_stage s ON s.stage_id=c.stage_id "+
            "LEFT JOIN badge_order_stage t ON t.stage_id=c.target_stage_id LEFT JOIN sys_user u ON u.user_id=c.actor "+QualityHandoff.JOINS+
            "WHERE s.workorder_id=? AND "+QualityService.OUTSTANDING+" ORDER BY c.id",order);
        return returnIssue(rows);
    }
    static String returnIssue(List<Map<String,Object>> rows) {
        if(rows.isEmpty())return null;
        long rejected=0;
        StringJoiner next=new StringJoiner("。");
        for(Map<String,Object> row:rows) {
            rejected+=num(row,"rejected");
            String batch=Objects.toString(row.get("batchKey"),"");
            String task;
            if("PENDING".equals(row.get("origin")))task=Objects.toString(row.get("actor"),"原质检人")+"续交原表，换班请主管核对授权";
            else if("REPAIRED".equals(row.get("status")))task=Objects.toString(row.get("actor"),"原质检人")+"复检，换班请主管核对授权";
            else if("REWORK".equals(row.get("disposition")))task=Objects.toString(row.get("targetName"),"责任工序")+"返工后交回复检";
            else task="质量主管核实处置";
            String count=num(row,"rejected")>0?row.get("rejected")+" 件":"实检 "+row.get("quantity")+" 件";
            next.add(row.get("sourceName")+(batch.isEmpty()?"":" "+batch)+" "+count+"，请"+task);
        }
        String reason=rejected>0?rejected+" 件不良未结":"待提交的质检原表";
        return "本轮有 "+reason+"，暂不能整单退回。请核对质量中心记录。"+next;
    }
    static Map<String,Object> context(JdbcTemplate db,long stage) {
        List<Map<String,Object>> rows=db.queryForList(
            "SELECT s.stage_id AS stageId,s.workorder_id AS orderId,s.attempt_no AS attemptNo,s.workshop_code_snapshot AS code,"+
            "s.workshop_name_snapshot AS stageName,s.seq_no AS seqNo,s.stage_status AS stageStatus,f.flow_status AS flowStatus,"+
            "w.workorder_code AS orderNo,CAST(w.serial_no AS CHAR) AS serialNo,w.quantity AS orderQty "+
            "FROM badge_order_stage s JOIN badge_order_flow f ON s.flow_id=f.flow_id AND f.workorder_id=s.workorder_id "+
            "JOIN pro_workorder w ON w.workorder_id=f.workorder_id WHERE s.stage_id=? AND s.seq_no>0 AND f.template_version='multi-v1'",stage);
        if(rows.isEmpty())return null;
        Map<String,Object> row=rows.get(0);
        Map<String,Object> policy=policy(db,num(row,"orderId"));
        if(!yes(policy.get("enabled"))&&QualityArtwork.active(db,stage)==null)return null;
        String mode=mode(row.get("code").toString(),modes(policy));
        row.put("mode",mode);
        row.put("policyId",num(policy,"id"));
        // Packaging binds the finished-product photo at final release. Defects and rechecks retain their own evidence.
        row.put("photoRequired",!"FORGEFLOW-N020".equals(row.get("code")) && (yes(policy.get("strictPhotos"))||"SPECIAL".equals(mode)));
        return row;
    }
    static List<Map<String,Object>> targets(JdbcTemplate db,long stage) {
        return db.queryForList("SELECT t.stage_id AS stageId,t.workshop_name_snapshot AS name FROM badge_order_stage s "+
            "JOIN badge_order_stage t ON t.flow_id=s.flow_id AND t.seq_no BETWEEN 1 AND s.seq_no "+
            "WHERE s.stage_id=? AND t.stage_status NOT IN ('SKIPPED','CANCELED') ORDER BY t.seq_no DESC",stage);
    }
    static String key(Map<String,Object> row,String batch) {
        return hash(Arrays.asList(num(row,"stageId"),num(row,"attemptNo"),batch));
    }
    static List<Map<String,Object>> first(JdbcTemplate db,String key) {
        return db.queryForList("SELECT id,actor,quantity,rejected,status,origin,target_stage_id AS targetStageId,"+
            "source_photo AS sourcePhoto,photo_key AS photoKey "+
            "FROM mes_quality_check WHERE check_key=? AND round_no=1 FOR UPDATE",key);
    }
    static String authorization(JdbcTemplate db) {
        return hash(Arrays.asList(SecurityUtils.getUserId(),new TreeSet<>(SecurityUtils.getLoginUser().getPermissions()),
            db.queryForList("SELECT d.workshop_id FROM badge_user_department d JOIN md_workshop m USING(workshop_id) "+
            "WHERE d.user_id=? AND m.enable_flag='Y' ORDER BY d.workshop_id",Long.class,SecurityUtils.getUserId())));
    }
    private static void require(JdbcTemplate db,long stage,String batch,Integer amount,int rejected,boolean existing,boolean photo) {
        require(db,stage,batch,amount,rejected,existing,photo,Collections.emptyMap());
    }
    private static void require(JdbcTemplate db,long stage,String batch,Integer amount,int rejected,boolean existing,boolean photo,
                                Map<String,Object> source) {
        // Old work orders (including an installation in the middle of an upgrade) keep their original flow.
        if(!installed(db))return;
        Map<String,Object> row=context(db,stage);
        if(row==null)return;
        if(batch==null||batch.length()>200||batch.chars().anyMatch(Character::isISOControl))throw bad("请核对质检批号");
        int qty=amount==null?new BigDecimal(row.get("orderQty").toString()).intValueExact():amount;
        if(qty<1||rejected<0||rejected>qty)throw bad("请先填写本次实际检查的正整数件数");
        String key=key(row,batch);
        List<Map<String,Object>> first=first(db,key);
        if(!first.isEmpty()) {
            Map<String,Object> root=first.get(0);
            long originalRejects="INLINE".equals(root.get("origin")) ? 0 : num(root,"rejected");
            if(num(root,"quantity")!=qty||originalRejects!=rejected)
                throw conflict("同一批次的数量或原质检结果已变化，请按原记录核对，待提交的异常请主管核实后撤销重办");
            if(yes(root.get("sourcePhoto"))&&!photo)throw conflict("请重新附上本批次原质检照片");
            // Publish native defects only inside the transaction that actually writes the source photos and lot.
            if("PENDING".equals(root.get("origin"))) {
                if(!existing)throw conflict("请回到原工作台继续提交此批次");
                QualityArtwork.verifyPending(db,num(root,"id"),stage,batch);
                QualityHandoff.verifyResume(db,root,source);
                boolean assigned=Arrays.asList("FORGEFLOW-N005","FORGEFLOW-N020").contains(row.get("code"));
                db.update("UPDATE mes_quality_check SET origin='NATIVE',status=? WHERE id=?",
                    assigned?"OPEN":"CLOSED",root.get("id"));
                QualityHandoff.log(db,UUID.randomUUID().toString(),key,num(root,"id"),"RESUME",root.get("targetStageId"),
                    "原表已核对并提交",null,null,null,null,qty,null);
                return;
            }
            if(Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM mes_quality_check "+
                    "WHERE check_key=? AND status='CLOSED' AND disposition='SCRAP')",Boolean.class,key)))
                throw conflict("此批已有报废记录，不能按整批合格放行。请主管核实补件或按流程整单退回后重新质检");
            // A later strict override applies to unchecked lots. Previously accepted evidence remains valid.
            if(Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM mes_quality_check "+
                    "WHERE check_key=? AND status IN ('OPEN','REPAIRED'))",Boolean.class,key)))
                throw conflict("该批次有未处理的不良品，请先在质量中心完成返工和复检");
            return;
        }
        row.put("batchKey",batch);
        QualityArtwork.attach(db,row,1);
        if(!row.containsKey("artCheck")&&existing&&rejected==0&&(photo||!yes(row.get("photoRequired")))) {
            // A named operator has explicitly inspected this exact batch in its original form.
            db.update("INSERT INTO mes_quality_check(stage_id,attempt_no,batch_key,check_key,round_no,policy_id,mode,origin,"+
                "quantity,rejected,status,reason,disposition,remark,source_photo,actor,operation_id,request_hash) "+
                "VALUES(?,?,?,?,1,?,?,'NATIVE',?,0,'PASS','','','沿用本批原质检结果',?,?,?,?)",
                stage,row.get("attemptNo"),batch,key,row.get("policyId"),row.get("mode"),qty,photo,SecurityUtils.getUserId(),
                UUID.randomUUID().toString(),key);
            return;
        }
        row.put("quantity",qty);
        row.put("existingRejected",rejected);
        row.put("sourcePhoto",photo);
        row.put("photoRequired",!photo&&(rejected>0||yes(row.get("photoRequired"))));
        if(rejected>0) {
            row.put("source",source);
            row.put("generation",QualityHandoff.generation(db,stage,row.get("attemptNo"),batch));
        }
        row.put("checkKey",key);
        row.put("targets",targets(db,stage));
        row.put("authorization",authorization(db));
        throw new Required(row);
    }
    static final class Required extends RuntimeException {
        final Map<String,Object> data;
        Required(Map<String,Object> data) {
            super("请完成本次质检",null,false,false);
            this.data=data;
        }
    }
}
