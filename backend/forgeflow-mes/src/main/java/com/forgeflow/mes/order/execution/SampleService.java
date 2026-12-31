package com.forgeflow.mes.order.execution;

import com.forgeflow.mes.badge.service.BadgeOrderFlowService;
import com.forgeflow.mes.order.OrderFields;
import com.forgeflow.mes.order.batch.BatchEvidenceStore;
import com.forgeflow.mes.order.quality.QualityGate;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import static com.forgeflow.mes.order.execution.SampleFlow.*;

@Service
public class SampleService {
    private static final String SALES="mes:sales:work", OPEN="mes:pro:workorder:add";
    public static final String PAUSE_MESSAGE="本轮样品有暂停批次，请暂停人或主管在批次作业核实并恢复后，再送样、登记客户意见或放行";
    private static final List<String> INSPECTION=Arrays.asList("FORGEFLOW-N005","FORGEFLOW-N025","FORGEFLOW-N009","FORGEFLOW-N026","FORGEFLOW-N017");
    private final JdbcTemplate db;
    private final BatchEvidenceStore files;

    public SampleService(JdbcTemplate db,BatchEvidenceStore files) {
        this.db=db;
        this.files=files;
    }

    // Match order creation grants. Every read and release also checks opened_by.
    private static boolean openerPermission() {
        return permission(OPEN) || permission("*:*:*");
    }

    /** The inspection service verifies source ownership, stage and attempt in its transaction. */
    public static final class Evidence {
        public final String source,storageKey,sha256;
        public final long inspectionId,inspectorId;
        public final int qualified;
        public Evidence(String source,long inspectionId,long inspectorId,int qualified,String storageKey,String sha256) {
            this.source=source;
            this.inspectionId=inspectionId;
            this.inspectorId=inspectorId;
            this.qualified=qualified;
            this.storageKey=storageKey;
            this.sha256=sha256;
        }
    }

    static boolean required(String confirmation,String code,boolean last) {
        if(!"FINAL".equals(confirmation) && !"STAGED".equals(confirmation))
            throw conflict("请开单员确定样品的客户确认方式");
        return last || ("STAGED".equals(confirmation) && ("FORGEFLOW-N026".equals(code)||"FORGEFLOW-N017".equals(code)));
    }

    static boolean production(String code) {
        return Arrays.asList("FORGEFLOW-N002","FORGEFLOW-N005","FORGEFLOW-N025","FORGEFLOW-N008","FORGEFLOW-N011","FORGEFLOW-N016").contains(code);
    }

    static void checkProofs(int expected,List<Evidence> proofs) {
        Set<String> ids=new HashSet<>();
        long total=0;
        for(Evidence e:proofs) {
            if(e==null || e.inspectionId<1 || e.inspectorId<1 || e.qualified<1 || e.source==null ||
                    !e.source.matches("[A-Z][A-Z0-9_]{0,31}") || !ids.add(e.source+":"+e.inspectionId) ||
                    e.sha256==null || !e.sha256.matches("[a-f0-9]{64}") || e.storageKey==null || e.storageKey.isEmpty())
                throw conflict("请专检人员核对本轮检验记录和样品原图，不能遗漏或重复使用凭证");
            total+=e.qualified;
        }
        if(expected<1 || total!=expected) throw conflict("本轮需专检合格 "+expected+" 件样品，当前凭证合计 "+total+" 件，请专检人员核对");
    }

    private byte[] verify(String key,String sha) {
        byte[] bytes=files.read(key);
        if(!OrderFields.sha(bytes).equals(sha)) throw conflict("样品原图校验失败，请专检人员核对原始凭证");
        return bytes;
    }

    private List<Map<String,Object>> route(long order) {
        return db.queryForList("SELECT stage_id AS stageId,seq_no AS seq,attempt_no AS attempt,workshop_code_snapshot AS code,"+
            "workshop_name_snapshot AS name,stage_status AS status FROM badge_order_stage WHERE workorder_id=? "+
            "AND seq_no>0 AND stage_status NOT IN ('CANCELED','SKIPPED') ORDER BY seq_no",order);
    }

    private static Map<String,Object> step(List<Map<String,Object>> route,long id) {
        return route.stream().filter(s->number(s,"stageId")==id).findFirst()
            .orElseThrow(()->conflict("工序不在本单有效路线，请开单员核对"));
    }

    private Map<String,Object> locked(long order) {
        List<Long> flows=db.queryForList("SELECT flow_id FROM badge_order_flow WHERE workorder_id=? FOR UPDATE",Long.class,order);
        if(flows.isEmpty()) throw conflict("未找到本单有效路线");
        List<Map<String,Object>> rows=db.queryForList("SELECT e.*,f.flow_status,f.current_stage_id,f.version,"+
            "r.first_seq AS resume_first,r.resume_stage_id,r.revision AS resume_revision,"+
            "CASE WHEN w.quantity_specified=1 AND w.quantity BETWEEN 1 AND 2147483647 AND w.quantity=FLOOR(w.quantity) "+
            "THEN CAST(w.quantity AS UNSIGNED) END AS bulk_quantity,stamp.iron_quantity,"+
            "a.sales_user_id,w.status AS order_status,art.status AS artwork_status,"+activeAt("s.seq_no")+" AS allowed "+
            "FROM mes_order_execution e "+
            "JOIN badge_order_flow f USING(workorder_id) JOIN pro_workorder w USING(workorder_id) "+
            "LEFT JOIN mes_sample_resume r USING(workorder_id) "+
            "LEFT JOIN mes_stamping_order stamp USING(workorder_id) "+
            "LEFT JOIN mes_order_sales a USING(workorder_id) LEFT JOIN pro_workorder_artwork art "+
            "ON art.artwork_id=e.artwork_id AND art.workorder_id=e.workorder_id "+
            "LEFT JOIN badge_order_stage s ON s.stage_id=f.current_stage_id WHERE e.workorder_id=? FOR UPDATE",order);
        return rows.isEmpty()?null:rows.get(0);
    }

    private static void activeSample(Map<String,Object> row,long stage,String expected) {
        if(!yes(row.get("allowed")) || !"SAMPLE".equals(row.get("phase")) ||
            !"READY".equals(row.get("artwork_status")) ||
            (row.get("resume_revision")!=null && number(row,"resume_revision")!=number(row,"revision")) ||
            !expected.equals(row.get("flow_status")) || row.get("current_stage_id")==null || number(row,"current_stage_id")!=stage ||
            Arrays.asList("FINISHED","CANCELED").contains(row.get("order_status")) ||
            row.get("sample_quantity")==null || number(row,"sample_round")<1 || number(row,"sample_quantity")<1)
            throw conflict("本单图稿、样品轮次或工序已变化，请开单员核对当前任务");
    }

    private boolean paused(long order) {
        return Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM mes_route_lot l "+
            "JOIN badge_order_stage s ON s.stage_id=l.stage_id AND s.workorder_id=l.workorder_id AND s.attempt_no=l.attempt_no "+
            "JOIN mes_order_execution e ON e.workorder_id=l.workorder_id AND e.sample_round=l.sample_round AND e.phase=l.phase "+
            "WHERE l.workorder_id=? AND s.seq_no>0 AND l.phase='SAMPLE' AND l.quantity>0 AND l.paused_at IS NOT NULL)",
            Boolean.class,order));
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public boolean afterInspection(long orderId,long stageId) {
        return afterInspection(orderId,stageId,null);
    }

    /** Called on full inspection release, before advancing the current route node. */
    @Transactional(propagation=Propagation.MANDATORY)
    public boolean afterInspection(long orderId,long stageId,List<Evidence> proofs) {
        Map<String,Object> exec=locked(orderId);
        if(exec==null || "BULK".equals(exec.get("phase"))) return false;
        activeSample(exec,stageId,"ACTIVE");
        List<Map<String,Object>> route=route(orderId);
        Map<String,Object> stage=step(route,stageId);
        String code=(String)stage.get("code");
        if(!INSPECTION.contains(code)) return false;
        long seq=number(stage,"seq");
        boolean last=route.stream().noneMatch(s->number(s,"seq")>seq && INSPECTION.contains(s.get("code")));
        String mode=(String)exec.get("confirmation");
        if(!required(mode,code,last)) return false;
        if(paused(orderId)) throw conflict(PAUSE_MESSAGE);
        if(!Arrays.asList("WAIT_RECEIVE","IN_PROGRESS").contains(stage.get("status")))
            throw conflict("请先核对本轮样品品检工序");
        checkEarlier(orderId,route,seq,exec);
        QualityGate.requireClear(db,stageId);
        if(proofs==null) {
            proofs=db.query("SELECT id,actor,quantity,photo_key,photo_sha FROM mes_quality_check WHERE stage_id=? AND attempt_no=? "+
                "AND mode='SPECIAL' AND origin NOT IN ('PENDING','CANCELED') AND status='PASS' AND rejected=0 ORDER BY id",
                (rs,i)->new Evidence("QUALITY",rs.getLong(1),rs.getLong(2),rs.getInt(3),rs.getString(4),rs.getString(5)),
                stageId,stage.get("attempt"));
        }
        checkProofs((int)number(exec,"sample_quantity"),proofs);
        for(Evidence e:proofs) {
            verify(e.storageKey,e.sha256);
            if(db.queryForObject("SELECT COUNT(*) FROM mes_sample_evidence WHERE source_type=? AND inspection_id=?",
                    Integer.class,e.source,e.inspectionId)!=0) throw conflict("该专检凭证已关联其他样品，请核对本单本轮原图");
        }
        db.update("INSERT INTO mes_sample_checkpoint(workorder_id,revision,sample_round,sample_quantity,confirmation,artwork_id,"+
            "stage_id,attempt_no,seq_no,final_stage,status) VALUES (?,?,?,?,?,?,?,?,?,?,'PENDING')",
            orderId,exec.get("revision"),exec.get("sample_round"),exec.get("sample_quantity"),mode,exec.get("artwork_id"),
            stageId,stage.get("attempt"),seq,last);
        long checkpoint=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
        for(Evidence e:proofs)
            db.update("INSERT INTO mes_sample_evidence(checkpoint_id,source_type,inspection_id,inspected_by,qualified_quantity,"+
                "storage_key,sha256) VALUES(?,?,?,?,?,?,?)",checkpoint,e.source,e.inspectionId,e.inspectorId,e.qualified,e.storageKey,e.sha256);
        long inspector=proofs.get(proofs.size()-1).inspectorId;
        db.update("UPDATE badge_order_stage SET stage_status='SAMPLE_HOLD',received_at=COALESCE(received_at,NOW()),"+
            "received_by=COALESCE(received_by,?),updated_at=NOW() WHERE stage_id=?",inspector,stageId);
        event(db,orderId,stageId,"sample:"+checkpoint,"SAMPLE_WAIT_CUSTOMER",(String)stage.get("status"),"SAMPLE_HOLD",inspector,
            "样品第 "+exec.get("sample_round")+" 轮已专检，待本单业务员登记客户意见");
        setFlow(db,orderId,number(exec,"version"),stageId,"ON_HOLD");
        return true;
    }

    private static long firstSampleStep(Map<String,Object> exec) {
        return exec.get("resume_first")==null?1:number(exec,"resume_first");
    }

    private void checkEarlier(long order,List<Map<String,Object>> route,long seq,Map<String,Object> exec) {
        long first=firstSampleStep(exec);
        if(first<1 || first>seq) throw conflict("本轮改样范围已变化，请开单员核对");
        for(Map<String,Object> prior:route) {
            if(number(prior,"seq")>=seq) break;
            boolean suspended=exec.get("resume_stage_id")!=null && number(prior,"seq")<first;
            if(!suspended && !"DONE".equals(prior.get("status"))) throw conflict("样品前序工序未完成，请核对原生产记录");
            if(!required((String)exec.get("confirmation"),(String)prior.get("code"),false)) continue;
            // Starting bulk increments production attempts. A later print-only change can
            // retain the same approved colour sample, even though bulk used a new attempt.
            if(db.queryForObject("SELECT COUNT(*) FROM mes_sample_checkpoint c JOIN mes_order_execution e USING(workorder_id) "+
                    "WHERE c.workorder_id=? AND c.stage_id=? AND c.status='RELEASED' AND c.artwork_id=e.artwork_id "+
                    "AND c.confirmation=e.confirmation AND c.sample_quantity=e.sample_quantity AND "+VALID_REVISION+
                    " AND (c.attempt_no=? OR (c.attempt_no<? AND c.revision<e.revision AND EXISTS ("+
                    "SELECT 1 FROM mes_sample_checkpoint last_sample WHERE last_sample.workorder_id=c.workorder_id "+
                    "AND last_sample.id>=c.id AND last_sample.revision<e.revision AND last_sample.final_stage=1 "+
                    "AND last_sample.released_by IS NOT NULL)))",
                    Integer.class,order,prior.get("stageId"),prior.get("attempt"),prior.get("attempt"))!=1)
                throw conflict("前一阶段样品仍缺客户确认或开单员放行，请先核对");
        }
    }

    /** Called before resetting the affected route, while the original sequence is still available. */
    public static void invalidate(JdbcTemplate db,long orderId,long firstAffectedStageId) {
        List<Integer> seq=db.queryForList("SELECT seq_no FROM badge_order_stage WHERE workorder_id=? AND stage_id=? AND seq_no>0",
            Integer.class,orderId,firstAffectedStageId);
        if(seq.size()!=1) throw conflict("请核对本次变更影响的首道工序");
        db.update("UPDATE mes_sample_checkpoint SET status='SUPERSEDED' WHERE workorder_id=? AND seq_no>=? "+
            "AND status IN ('PENDING','CONFIRMED','RELEASED')",orderId,seq.get(0));
    }

    // A downstream-only approved edit can keep the same physical sample and stage attempt.
    private static final String VALID_REVISION="(e.revision=c.revision OR (e.revision>c.revision AND EXISTS ("+
        "SELECT 1 FROM mes_execution_change x WHERE x.workorder_id=c.workorder_id AND x.revision=e.revision-1 "+
        "AND x.status='APPROVED' AND x.first_seq>c.seq_no)))";
    private static final String VISIBLE=" FROM mes_sample_checkpoint c JOIN mes_order_execution e USING(workorder_id) "+
        "JOIN badge_order_flow f USING(workorder_id) JOIN pro_workorder w USING(workorder_id) "+
        "LEFT JOIN mes_sample_resume r USING(workorder_id) "+
        "LEFT JOIN mes_order_sales a USING(workorder_id) JOIN badge_order_stage s ON s.stage_id=c.stage_id AND s.workorder_id=c.workorder_id "+
        "WHERE ((? AND a.sales_user_id=?) OR (? AND e.opened_by=?)) ";

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public List<Map<String,Object>> list(String search) {
        boolean sales=permission(SALES),opener=openerPermission();
        if(!sales && !opener) throw denied();
        String term=search==null?"":search.trim();
        if(term.length()>128) throw OrderFields.bad("请核对流水号或图号");
        List<Map<String,Object>> rows=db.queryForList("SELECT c.id,c.workorder_id AS workorderId,CAST(w.serial_no AS CHAR) AS serialNo,"+
            "w.design_no AS designNo,c.revision,c.sample_round AS sampleRound,c.sample_quantity AS sampleQuantity,c.confirmation,"+
            "c.stage_id AS stageId,s.workshop_code_snapshot AS stageCode,s.workshop_name_snapshot AS stageName,c.attempt_no AS attemptNo,"+
            "c.status,c.feedback,c.target_stage_id AS targetStageId,c.created_at AS createdAt,c.decided_at AS decidedAt,"+
            "c.released_at AS releasedAt,c.final_stage AS finalStage,f.version,a.sales_user_id AS salesperson,e.opened_by AS opener,"+
            "COALESCE(r.first_seq,1) AS firstSeq,("+activeAt("s.seq_no")+" AND e.phase='SAMPLE' "+
            "AND (r.revision IS NULL OR (r.revision=e.revision AND r.first_seq<=s.seq_no)) "+
            "AND f.flow_status='ON_HOLD' AND f.current_stage_id=s.stage_id "+
            "AND s.stage_status='SAMPLE_HOLD' AND c.stage_id=s.stage_id AND c.attempt_no=s.attempt_no AND s.seq_no>0 "+
            "AND e.sample_round=c.sample_round AND "+VALID_REVISION+" AND e.artwork_id=c.artwork_id) AS currentSample "+
            VISIBLE+"AND (?='' OR LOCATE(?,CAST(w.serial_no AS CHAR))>0 OR LOCATE(?,w.design_no)>0) "+
            "ORDER BY (c.status IN ('PENDING','CONFIRMED')) DESC,c.id DESC",
            sales,actor(),opener,actor(),term,term,term);
        for(Map<String,Object> row:rows) {
            long order=number(row,"workorderId"),id=number(row,"id");
            Object owner=row.remove("salesperson"),opened=row.remove("opener");
            long first=((Number)row.remove("firstSeq")).longValue();
            boolean current=yes(row.remove("currentSample"));
            if(current && paused(order)) {
                current=false;
                row.put("samplePauseReason",PAUSE_MESSAGE);
            }
            boolean decide=current && sales && Long.valueOf(actor()).equals(owner) && "PENDING".equals(row.get("status"));
            row.put("canDecide",decide);
            row.put("canRelease",current && opener && Long.valueOf(actor()).equals(opened) && "CONFIRMED".equals(row.get("status")));
            row.put("finalStage",yes(row.get("finalStage")));
            row.put("photos",db.queryForList("SELECT photo_id AS photoId,CONCAT('/mes/samples/',checkpoint_id,'/photos/',photo_id) AS contentUrl "+
                "FROM mes_sample_evidence WHERE checkpoint_id=? ORDER BY photo_id",id));
            List<Map<String,Object>> targets=new ArrayList<>();
            if(current) {
                List<Map<String,Object>> route=route(order);
                long seq=number(step(route,number(row,"stageId")),"seq");
                row.put("finalStage",route.stream().noneMatch(s->number(s,"seq")>seq && INSPECTION.contains(s.get("code"))));
                for(Map<String,Object> stage:route) {
                    if(!decide || number(stage,"seq")>seq) break;
                    if(number(stage,"seq")>=first && production((String)stage.get("code"))) {
                        Map<String,Object> target=new LinkedHashMap<>();
                        target.put("stageId",stage.get("stageId"));
                        target.put("name",stage.get("name"));
                        targets.add(target);
                    }
                }
            }
            row.put("targets",targets);
        }
        return rows;
    }

    public ResponseEntity<byte[]> photo(long id,long photoId) {
        List<Map<String,Object>> rows=db.queryForList("SELECT p.storage_key,p.sha256 FROM mes_sample_evidence p "+
            "JOIN mes_sample_checkpoint c ON c.id=p.checkpoint_id JOIN mes_order_execution e ON e.workorder_id=c.workorder_id "+
            "LEFT JOIN mes_order_sales a ON a.workorder_id=c.workorder_id WHERE c.id=? AND p.photo_id=? "+
            "AND ((? AND a.sales_user_id=?) OR (? AND e.opened_by=?))",id,photoId,permission(SALES),actor(),openerPermission(),actor());
        if(rows.size()!=1) throw denied();
        String key=(String)rows.get(0).get("storage_key");
        byte[] bytes=verify(key,(String)rows.get(0).get("sha256"));
        return ResponseEntity.ok().header("Cache-Control","private, no-store").header("X-Content-Type-Options","nosniff")
            .contentType(key.endsWith(".png")?MediaType.IMAGE_PNG:MediaType.IMAGE_JPEG).body(bytes);
    }

    @Transactional(rollbackFor=Exception.class,isolation=Isolation.READ_COMMITTED)
    public Map<String,Object> act(long id,Map<String,Object> body,boolean release) {
        if(!(release?openerPermission():permission(SALES))) throw denied();
        if(release) OrderFields.keys(body,"operationId","expectedVersion");
        else OrderFields.keys(body,"operationId","expectedVersion","approved","feedback","targetStageId");
        String op=BadgeOrderFlowService.normalizeOperation(Objects.toString(body.get("operationId"),""));
        long version=OrderFields.version(body.get("expectedVersion"));
        String hash=OrderFields.hash(Arrays.asList("SAMPLE",id,release,new TreeMap<>(body)));
        List<Long> orders=db.queryForList("SELECT workorder_id FROM mes_sample_checkpoint WHERE id=?",Long.class,id);
        if(orders.size()!=1) throw denied();
        long order=orders.get(0);
        Map<String,Object> exec=locked(order);
        if(exec==null || !Long.valueOf(actor()).equals(exec.get(release?"opened_by":"sales_user_id"))) throw denied();
        Map<String,Object> receipt=replay(db,order,op,hash);
        if(receipt!=null) return receipt;
        Map<String,Object> point=db.queryForMap("SELECT c.*,"+VALID_REVISION+" AS validRevision FROM mes_sample_checkpoint c "+
            "JOIN mes_order_execution e USING(workorder_id) WHERE c.id=? AND c.workorder_id=? FOR UPDATE",id,order);
        long stage=number(point,"stage_id"),seq=number(point,"seq_no");
        activeSample(exec,stage,"ON_HOLD");
        List<Map<String,Object>> route=route(order);
        Map<String,Object> current=step(route,stage);
        if(!(release?"CONFIRMED":"PENDING").equals(point.get("status")) || !"SAMPLE_HOLD".equals(current.get("status")) ||
            number(current,"attempt")!=number(point,"attempt_no") || number(current,"seq")!=seq ||
            version!=number(exec,"version") || !yes(point.get("validRevision")) ||
            number(point,"artwork_id")!=number(exec,"artwork_id") || number(point,"sample_round")!=number(exec,"sample_round") ||
            number(point,"sample_quantity")!=number(exec,"sample_quantity"))
            throw conflict("样品状态、图稿或轮次已变化，请核对当前待办");
        if(paused(order)) throw conflict(PAUSE_MESSAGE);
        checkEarlier(order,route,seq,exec);
        String action,note,stageResult="SAMPLE_HOLD";
        long next=stage;
        long resetFrom=0;
        boolean restore=false;
        if(release) {
            QualityGate.requireClear(db,stage);
            List<Evidence> proofs=db.query("SELECT source_type,inspection_id,inspected_by,qualified_quantity,storage_key,sha256 "+
                "FROM mes_sample_evidence WHERE checkpoint_id=? ORDER BY photo_id",
                (r,i)->new Evidence(r.getString(1),r.getLong(2),r.getLong(3),r.getInt(4),r.getString(5),r.getString(6)),id);
            checkProofs((int)number(point,"sample_quantity"),proofs);
            for(Evidence e:proofs) verify(e.storageKey,e.sha256);
            boolean last=route.stream().noneMatch(s->number(s,"seq")>seq && INSPECTION.contains(s.get("code")));
            if(last && "CHANGE_PENDING".equals(exec.get("state")) && pendingRoute(order))
                throw conflict("样品后续工序变更待审，请主管核对所需确认阶段后再放行大货");
            if(last && route.stream().anyMatch(s->"FORGEFLOW-N005".equals(s.get("code")))) {
                if(exec.get("bulk_quantity")==null || exec.get("iron_quantity")==null)
                    throw conflict("大货冲压数量或材料未核定，请开单员核对主单");
                db.update("UPDATE mes_stamping_order SET iron_quantity=? WHERE workorder_id=?",exec.get("bulk_quantity"),order);
            }
            db.update("UPDATE mes_sample_checkpoint SET status='RELEASED',released_by=?,released_at=NOW(),final_stage=? WHERE id=?",actor(),last,id);
            db.update("UPDATE badge_order_stage SET stage_status='DONE',completed_at=NOW(),completed_by=?,updated_at=NOW() WHERE stage_id=?",
                actor(),stage);
            stageResult="DONE";
            if(last) {
                Map<String,Object> start=route.stream().filter(s->production((String)s.get("code")) &&
                    !"FORGEFLOW-N002".equals(s.get("code")) && number(s,"seq")>=firstSampleStep(exec))
                    .findFirst().orElseThrow(()->conflict("请开单员核对大货首道生产工序"));
                resetFrom=number(start,"seq");
                next=number(start,"stageId");
                if(exec.get("resume_first")!=null) {
                    if(resetFrom!=firstSampleStep(exec)) throw conflict("改样起点已变化，请主管核对大货工序");
                    if(exec.get("resume_stage_id")!=null) {
                        next=number(exec,"resume_stage_id");
                        Map<String,Object> prior=step(route,next);
                        if(number(prior,"seq")>=resetFrom || !Arrays.asList("WAIT_RECEIVE","IN_PROGRESS").contains(prior.get("status")))
                            throw conflict("大货原工序已变化，请主管核对后恢复");
                        restore=true;
                    }
                    db.update("DELETE FROM mes_sample_resume WHERE workorder_id=?",order);
                }
                db.update("UPDATE mes_order_execution SET phase='BULK',sample_round=0 WHERE workorder_id=?",order);
                action="SAMPLE_BULK_RELEASED";
                note=restore?"改样确认，恢复原大货任务":"开单员核实样品确认，保留本轮样品并开始大货";
            } else {
                next=route.stream().filter(s->number(s,"seq")>seq).map(s->number(s,"stageId")).findFirst()
                    .orElseThrow(()->conflict("请核对样品的后续生产工序"));
                action="SAMPLE_STAGE_RELEASED";
                note="开单员核实本阶段客户确认，继续后续打样";
            }
        } else {
            if(!(body.get("approved") instanceof Boolean)) throw OrderFields.bad("请登记客户是否确认本阶段样品");
            boolean approved=Boolean.TRUE.equals(body.get("approved"));
            String feedback=text(body.get("feedback"),1000,"客户反馈");
            Long target=null;
            if(approved) {
                if(body.get("targetStageId")!=null) throw OrderFields.bad("已确认样品无需退回工序");
                action="SAMPLE_CONFIRMED";
                note="业务员已传达客户确认，待开单员核实放行";
            } else {
                target=OrderFields.version(body.get("targetStageId"));
                Map<String,Object> to=step(route,target);
                if(number(to,"seq")<firstSampleStep(exec) || number(to,"seq")>seq || !production((String)to.get("code")))
                    throw conflict("请在本轮实际经过的生产工序中选择改样起点");
                next=target;
                action="SAMPLE_REJECTED";
                note="客户要求修改样品，退回"+to.get("name");
                stageResult="BLOCKED";
                resetFrom=number(to,"seq");
            }
            db.update("UPDATE mes_sample_checkpoint SET status=?,feedback=?,decided_at=NOW(),decided_by=?,target_stage_id=? WHERE id=?",
                approved?"CONFIRMED":"REJECTED",feedback,actor(),target,id);
            if(!approved) {
                invalidate(db,order,next);
                db.update("UPDATE mes_order_execution SET sample_round=sample_round+1 WHERE workorder_id=?",order);
            }
        }
        event(db,order,stage,op,action,"SAMPLE_HOLD",stageResult,actor(),note);
        if(resetFrom>0) {
            db.update("UPDATE badge_order_stage SET stage_status='BLOCKED',attempt_no=attempt_no+1,handed_off_at=NULL,"+
                "received_at=NULL,received_by=NULL,completed_at=NULL,completed_by=NULL,updated_at=NOW() "+
                "WHERE workorder_id=? AND seq_no BETWEEN ? AND ? AND stage_status NOT IN ('SKIPPED','CANCELED')",order,resetFrom,seq);
        }
        if((release || resetFrom>0) && !restore) handoff(db,order,next,op);
        setFlow(db,order,version,next,release||resetFrom>0?"ACTIVE":"ON_HOLD");
        return record(db,order,stage,op,hash,action,version+1);
    }

    private boolean pendingRoute(long order) {
        return db.queryForObject("SELECT COUNT(*) FROM mes_execution_change x JOIN mes_order_execution e USING(workorder_id) "+
            "WHERE e.workorder_id=? AND x.status='PENDING' AND x.revision=e.revision AND NOT ("+
            "JSON_EXTRACT(x.draft_json,'$.execution.plating') <=> JSON_EXTRACT(e.spec_json,'$.plating') AND "+
            "JSON_EXTRACT(x.draft_json,'$.execution.coloring') <=> JSON_EXTRACT(e.spec_json,'$.coloring') AND "+
            "JSON_EXTRACT(x.draft_json,'$.execution.print') <=> JSON_EXTRACT(e.spec_json,'$.print'))",Integer.class,order)>0;
    }
}
