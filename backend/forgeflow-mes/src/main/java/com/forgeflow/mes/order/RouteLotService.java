package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.badge.service.BadgeOrderFlowService;
import com.forgeflow.mes.order.batch.BatchEvidenceStore;
import com.forgeflow.mes.order.execution.SampleService;
import java.util.*;
import java.nio.file.Files;
import java.time.LocalDateTime;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import static com.forgeflow.mes.order.ExecutionRegistry.*;
import static com.forgeflow.mes.order.OrderFields.*;
import static com.forgeflow.mes.order.RouteLotRules.*;

@Service
public class RouteLotService {
    private static final int PAGE_SIZE=100;
    final JdbcTemplate db;
    private final SampleService samples;
    private final BatchEvidenceStore files;
    private final OrderArtworkService artwork;
    public RouteLotService(JdbcTemplate db,SampleService samples,BatchEvidenceStore files,OrderArtworkService artwork) {
        this.db=db;this.samples=samples;this.files=files;this.artwork=artwork;
    }

    @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public List<Map<String,Object>> list(String search,String orderNo) {
        RouteLotRules rules=new RouteLotRules(db);
        boolean scan=orderNo!=null,inbox=!scan && search.trim().isEmpty();
        String query=scan?orderNo.trim():search.trim();
        if(scan ? !search.trim().isEmpty() || query.isEmpty() || query.length()>128 : !query.matches("[0-9]{0,18}"))
            return Collections.emptyList();
        Set<String> codes=rules.chief?Collections.emptySet():rules.routeDepartments();
        if(!rules.chief && codes.isEmpty()) return Collections.emptyList();
        if(inbox) return inbox(rules,codes);
        List<Map<String,Object>> result=new ArrayList<>();
        for(RouteLotOrder order:RouteLotSnapshot.exact(db,rules,codes,query,scan)) result.add(order.view(false));
        return result;
    }

    private List<Map<String,Object>> inbox(RouteLotRules rules,Set<String> codes) {
        String sql="SELECT e.workorder_id workorderId,f.updated_at sortAt FROM mes_order_execution e "+
            "JOIN badge_order_flow f USING(workorder_id) JOIN badge_order_stage currentStep ON currentStep.stage_id=f.current_stage_id "+
            "WHERE e.artwork_id IS NOT NULL AND e.state IN ('ACTIVE','CHANGE_PENDING') AND f.template_version='explicit-v1' "+
            "AND (f.flow_status='ACTIVE' OR (e.phase='SAMPLE' AND f.flow_status='ON_HOLD' AND currentStep.stage_status='SAMPLE_HOLD' "+
            "AND EXISTS(SELECT 1 FROM mes_route_lot p WHERE p.workorder_id=e.workorder_id AND p.stage_id=currentStep.stage_id "+
            "AND p.phase='SAMPLE' AND p.attempt_no=currentStep.attempt_no AND p.quantity>0 AND p.paused_at IS NOT NULL))) "+
            "AND currentStep.workshop_code_snapshot NOT IN ('FORGEFLOW-N001','FORGEFLOW-N002','FORGEFLOW-N021') ";
        sql+=rules.routeFilter(codes);
        List<Map<String,Object>> result=new ArrayList<>();
        Map<String,Object> last=null;
        while(true) {
            List<Object> args=new ArrayList<>();
            args.addAll(codes);
            if(last!=null) Collections.addAll(args,last.get("sortAt"),last.get("sortAt"),last.get("workorderId"));
            String cursor=last==null?"":"AND (f.updated_at<? OR (f.updated_at=? AND e.workorder_id<?)) ";
            List<Map<String,Object>> page=db.queryForList(sql+cursor+
                "ORDER BY f.updated_at DESC,e.workorder_id DESC LIMIT "+PAGE_SIZE,args.toArray());
            List<Long> ids=new ArrayList<>();
            for(Map<String,Object> candidate:page) ids.add(number(candidate.get("workorderId")));
            for(RouteLotOrder order:RouteLotSnapshot.batch(db,rules,ids)) {
                Map<String,Object> row=order.view(true);
                if(row!=null) result.add(row);
            }
            if(page.size()<PAGE_SIZE) return result;
            last=page.get(page.size()-1);
        }
    }

    /** Used by arrival messages inside the caller's read transaction. Never infer access from an event alone. */
    public static Map<Long,Set<Long>> receivableLotIds(JdbcTemplate db,Collection<Long> orderIds) {
        if(orderIds.isEmpty() || !RouteLotRules.canUse(SecurityUtils.getLoginUser())) return Collections.emptyMap();
        RouteLotRules rules=new RouteLotRules(db);
        List<Long> ids=new ArrayList<>(new LinkedHashSet<>(orderIds));
        Map<Long,Set<Long>> result=new LinkedHashMap<>();
        for(int offset=0;offset<ids.size();offset+=PAGE_SIZE) {
            List<Long> page=ids.subList(offset,Math.min(ids.size(),offset+PAGE_SIZE));
            for(RouteLotOrder order:RouteLotSnapshot.batch(db,rules,page)) {
                for(Map<String,Object> lot:order.lots) {
                    if(RouteLotOrder.state(lot,"OUTSIDE","HANDOVER") && order.actions(lot).contains("RECEIVE"))
                        result.computeIfAbsent(order.id,key->new LinkedHashSet<>()).add(number(lot.get("lotId")));
                }
            }
        }
        return result;
    }
    private RouteLotOrder order(long id,boolean lock) {return new RouteLotOrder(db,new RouteLotRules(db),id,lock);}
    @Transactional(readOnly=true)
    public Map<String,Object> detail(long id) {return order(id,false).view(false);}

    @Transactional(readOnly=true)
    public Map<String,Object> receipt(long id,String op) {
        order(id,false);
        List<String> rows=db.queryForList("SELECT result_json FROM mes_route_movement WHERE operation_id=? AND workorder_id=? "+
            "AND actor=?",String.class,BadgeOrderFlowService.normalizeOperation(op),id,actor());
        if(rows.isEmpty()) throw new ServiceException("未查到本人该笔回执，请核对原操作号",404);
        return storedReceipt(rows.get(0));
    }
    private static Map<String,Object> storedReceipt(Object json) {
        Map<String,Object> receipt=object(parse(json,Map.class));
        // Older receipts stored BIGINT as a JSON number, which may lose digits in JavaScript.
        Object serial=receipt.get("serialNo");
        if(serial instanceof Number) receipt.put("serialNo",serial.toString());
        return receipt;
    }
    static void validate(RouteLotOrder o,Map<String,?> b) {
        if(o.version!=version(b.get("expectedVersion")) || o.revision!=version(b.get("revision")))
            throw conflict("工单已更新，请刷新后核对当前版本、数量与批次");
        Map<String,Object> s=o.stages.get(version(b.get("stageId")));
        boolean heldResume="RESUME".equals(b.get("action")) && b.get("lotId")!=null && o.sampleHold(s);
        if(!(o.active(s) || heldResume) || number(s.get("attemptNo"))!=version(b.get("attemptNo")))
            throw conflict("当前工序或轮次已变化，请核对审批与交接状态");
        if(b.get("lotId")!=null) {
            Map<String,Object> l=o.balances.get(version(b.get("lotId")));
            if(l==null || o.stage(l)!=s) throw conflict("该批次已使用或不属于本轮工序，请刷新核对");
        } else if(s!=o.current) throw conflict("请核对当前生产工序");
    }
    @Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Map<String,Object> act(long id,Map<String,Object> b) {
        RouteLotOrder o=order(id,true);
        keys(b,"action","expectedVersion","revision","stageId","attemptNo","operationId","lotId","lotIds","quantity",
            "final","supplier","reason","photoId","passed","rejected","mode","responsibleStageId","handlingStageId","issueId",
            "targetStageId","ownerId","printOperator","platingFactory","receivedSets","artCheck");
        if(b.containsKey("artCheck")&&!"CHECK".equals(b.get("action")))throw bad("仅专检可提交图稿检查结果");
        String op=BadgeOrderFlowService.normalizeOperation((String)b.get("operationId"));
        String hash=hash(Arrays.asList(id,actor(),new TreeMap<>(b)));
        List<Map<String,Object>> replay=db.queryForList("SELECT request_hash,result_json FROM mes_route_movement WHERE operation_id=?",op);
        if(!replay.isEmpty()) {
            if(!hash.equals(replay.get(0).get("request_hash"))) throw conflict("原操作号已用于不同内容，请核对原回执");
            return storedReceipt(replay.get(0).get("result_json"));
        }
        validate(o,b);
        RouteLotAction action=new RouteLotAction(o,b,op,hash,files);
        Map<String,Object> result=action.run();
        action.advance(samples);
        result.put("time",LocalDateTime.now().withNano(0).toString());
        result.put("version",o.version+1);
        db.update("INSERT INTO mes_route_movement(operation_id,request_hash,workorder_id,stage_id,attempt_no,phase,sample_round,"+
            "lot_id,action,actor,quantity,request_json,result_json) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",op,hash,id,b.get("stageId"),
            b.get("attemptNo"),o.order.get("phase"),o.order.get("sampleRound"),result.get("lotId"),b.get("action"),actor(),
            result.get("quantity"),json(b),json(result));
        return result;
    }
    static String json(Object v) {
        try {return JSON.writeValueAsString(v);} catch(Exception e) {throw bad("请核对提交格式");}
    }
    @Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Map<String,Object> upload(long id,Map<String,String> b,MultipartFile file) {
        RouteLotOrder order=order(id,true);
        String op=BadgeOrderFlowService.normalizeOperation(b.get("operationId")),purpose=b.get("purpose");
        StagePhotoService.PreparedPhoto data=StagePhotoService.prepare(file);
        String hash=hash(Arrays.asList(id,actor(),new TreeMap<>(b),data.sha));
        List<Map<String,Object>> replay=db.queryForList("SELECT photo_id,request_hash FROM mes_route_photo WHERE operation_id=?",op);
        long photo;
        if(!replay.isEmpty()) {
            if(!hash.equals(replay.get(0).get("request_hash"))) throw conflict("该操作号已用于不同照片或批次");
            photo=number(replay.get(0).get("photo_id"));
        } else {
            validate(order,b);
            Map<String,Object> l=order.balances.get(version(b.get("lotId")));
            if(l==null) throw bad("请指定实际批次");
            List<String> actions=order.actions(l);
            if(!("INSPECT".equals(purpose) || "DEFECT".equals(purpose) ? actions.contains("CHECK") :
                    "WORK".equals(purpose) && actions.contains("REPORT"))) throw denied();
            String key=files.save(UUID.randomUUID().toString(),data.bytes,data.mime);
            db.update("INSERT INTO mes_route_photo(workorder_id,stage_id,attempt_no,lot_id,revision,actor,purpose,storage_key,mime_type,"+
                "sha256,operation_id,request_hash) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",id,b.get("stageId"),b.get("attemptNo"),b.get("lotId"),
                order.revision,actor(),purpose,key,data.mime,data.sha,op,hash);
            photo=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
        }
        return map("photoId",photo,"contentUrl","/mes/routes/orders/"+id+"/lots/photos/"+photo);
    }
    public ResponseEntity<byte[]> photo(long id,long photo) {
        RouteLotOrder o=order(id,false);
        List<Map<String,Object>> rows=db.queryForList("SELECT p.*,s.workshop_code_snapshot code FROM mes_route_photo p "+
            "JOIN badge_order_stage s ON s.stage_id=p.stage_id WHERE p.workorder_id=? AND p.photo_id=?",id,photo);
        if(rows.isEmpty()) throw denied();
        Map<String,Object> r=rows.get(0);
        String code=RouteLotOrder.code(r);
        if(!o.access.inspect(code,o.order) && !(number(r.get("actor"))==actor() && o.access.produce(code,o.order))) throw denied();
        return response((String)r.get("mime_type"),original(files,r));
    }
    static byte[] original(BatchEvidenceStore files,Map<String,Object> r) {
        byte[] bytes=files.read((String)r.get("storage_key"));
        if(!sha(bytes).equals(r.get("sha256"))) throw conflict("原图校验失败，请联系主管");
        return bytes;
    }
    public ResponseEntity<byte[]> art(long id,boolean thumb) {
        RouteLotOrder o=order(id,false);
        if(!o.mayReadArt()) throw denied();
        OrderArtworkService.Content data=artwork.shippingArtwork(id,number(o.order.get("artworkId")),!thumb);
        try {
            byte[] bytes=Files.readAllBytes(data.path);
            if(!thumb && !sha(bytes).equals(o.spec.get("artworkSha256"))) throw conflict("核定图稿与原件不符，请联系开单员复核");
            return response(data.mime,bytes);
        }
        catch(java.io.IOException e) {throw new ServiceException("核定图稿暂不可读",503);}
    }
    private ResponseEntity<byte[]> response(String mime,byte[] data) {
        return ResponseEntity.ok().header("X-Content-Type-Options","nosniff").cacheControl(CacheControl.noStore().cachePrivate()).contentType(MediaType.parseMediaType(mime)).body(data);
    }
}
