package com.forgeflow.mes.order.quality;

import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.order.OrderAccess;
import com.forgeflow.mes.order.OrderQualityArtwork;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import static com.forgeflow.mes.order.OrderFields.*;
import static com.forgeflow.mes.order.quality.QualityPolicy.*;
import static com.forgeflow.mes.order.quality.QualityArtwork.*;
import static com.forgeflow.mes.order.quality.QualityService.field;

@Service
public class QualityArtworkService {
    private final JdbcTemplate db;
    private final OrderAccess access;
    private final OrderQualityArtwork artwork;
    private final QualityChallenge challenges;
    public QualityArtworkService(JdbcTemplate db,OrderAccess access,OrderQualityArtwork artwork,QualityChallenge challenges) {
        this.db=db;this.access=access;this.artwork=artwork;this.challenges=challenges;
    }

    static List<Map<String,Object>> items(Object value,boolean enabled) {
        if(!(value instanceof List)||((List<?>)value).size()>20||enabled==((List<?>)value).isEmpty())
            throw bad("启用时请填写 1 至 20 项检查标准，停用时请提交空清单");
        List<Map<String,Object>> items=new ArrayList<>();
        Set<String> names=new HashSet<>();
        for(Object raw:(List<?>)value) {
            Map<String,Object> item=object(raw);
            keys(item,"name","standard");
            String name=field(item.get("name"),32,true),standard=field(item.get("standard"),200,true);
            if(!names.add(name)||name.chars().anyMatch(Character::isISOControl))throw bad("检查项名称无效或重复");
            items.add(map("name",name,"standard",standard));
        }
        return items;
    }

    private static Map<String,Object> selected(Map<String,Object> facts,long id) {
        for(Object value:(List<?>)facts.get("originals")) {
            Map<String,Object> row=object(value);
            if(num(row,"artworkId")==id)return row;
        }
        throw conflict("本单有效图稿已变化，请重新查单核对");
    }

    private static List<Map<String,Object>> stages(JdbcTemplate db,Map<String,Object> facts) {
        List<Map<String,Object>> result=db.queryForList("SELECT s.stage_id stageId,s.workshop_code_snapshot code,"+
            "s.workshop_name_snapshot name,s.seq_no seqNo,s.attempt_no attemptNo,r.id ruleId,r.artwork_id artworkId,r.revision,"+
            "r.items_json items,r.context_hash contextHash,r.enabled FROM badge_order_stage s "+
            "LEFT JOIN mes_quality_art_rule r ON r.id=(SELECT MAX(i.id) FROM mes_quality_art_rule i WHERE i.workorder_id=s.workorder_id "+
            "AND i.phase=? AND i.stage_code=s.workshop_code_snapshot AND (i.phase<>'LEGACY' OR i.stage_id=s.stage_id)) "+
            "WHERE s.workorder_id=? AND s.seq_no>0 "+
            "AND s.stage_status NOT IN ('CANCELED','SKIPPED') "+
            ("LEGACY".equals(facts.get("phase"))?"":"AND s.workshop_code_snapshot IN ('FORGEFLOW-N005','FORGEFLOW-N025','FORGEFLOW-N009','FORGEFLOW-N017','FORGEFLOW-N026','FORGEFLOW-N020') ")+
            "ORDER BY s.seq_no",facts.get("phase"),facts.get("orderId"));
        for(Map<String,Object> row:result) {
            row.put("snapshot",hash(Arrays.asList(context(facts,row,0),row.get("ruleId"),row.get("attemptNo"),facts.get("sampleRound"))));
            boolean enabled=yes(row.get("enabled"));
            row.put("enabled",enabled);
            row.put("items",enabled?list(row.get("items")):Collections.emptyList());
            Object prior=row.remove("contextHash");
            row.put("review",enabled&&!context(facts,row,num(row,"artworkId")).equals(prior));
        }
        return result;
    }

    private static String blocked(Map<String,Object> facts) {
        if(!Arrays.asList("ACTIVE","WAIT_CLOSE").contains(facts.get("flowStatus")) ||
            facts.get("executionState")!=null&&!"ACTIVE".equals(facts.get("executionState")))
            return "当前工单未在生产或处于变更中，请主管核对路线状态及改版进度";
        if(((List<?>)facts.get("originals")).isEmpty())return "暂无有效原稿，请开单员先核对本单图稿";
        if(Objects.toString(facts.get("productName"),"").trim().isEmpty()||Objects.toString(facts.get("craft"),"").trim().isEmpty())
            return "产品或工艺未确认，请先由开单员补齐";
        return null;
    }

    @Transactional(readOnly=true)
    public Map<String,Object> lookup(String query) {
        access.permission("mes:route:manage");
        String term=field(query,128,true);
        List<Long> matches=db.queryForList("SELECT workorder_id FROM pro_workorder WHERE workorder_code=? OR serial_no=? LIMIT 2",
            Long.class,term,term.matches("[1-9][0-9]{0,17}")?Long.valueOf(term):null);
        if(matches.size()!=1)throw conflict("请核对完整工单号或流水号，只能查询一张订单");
        long order=matches.get(0);
        access.readBusiness(order);
        Map<String,Object> data=facts(db,order);
        data.put("stages",stages(db,data));
        data.put("blocked",blocked(data));
        boolean canRead=access.has("mes:order:artwork:read");
        data.put("canRead",canRead);
        List<Map<String,Object>> images=new ArrayList<>();
        for(Object raw:(List<?>)data.get("originals")) {
            Map<String,Object> image=object(raw);
            image.remove("sha256");
            if(!canRead)image.remove("name");
            images.add(image);
        }
        data.put("originals",images);
        for(String key:Arrays.asList("rootId","processDetails","currentSha","executionState"))data.remove(key);
        List<Map<String,Object>> history=db.queryForList("SELECT c.id,c.batch_key batchKey,c.rejected,c.quantity,c.attempt_no attemptNo,"+
            "c.round_no roundNo,c.created_at createdAt,c.origin,s.workshop_name_snapshot stageName "+
            "FROM mes_quality_art_result a JOIN mes_quality_check c ON c.id=a.check_id JOIN badge_order_stage s ON s.stage_id=c.stage_id "+
            "WHERE s.workorder_id=? AND c.origin<>'REQUEST' ORDER BY c.id DESC LIMIT 100",order);
        enrich(db,history);
        data.put("history",history);
        return data;
    }

    @Transactional(rollbackFor=Exception.class,isolation=Isolation.READ_COMMITTED)
    public Map<String,Object> save(Map<String,Object> body) {
        access.permission("mes:route:manage");
        keys(body,"orderId","stageId","artworkId","snapshot","enabled","items","operationId");
        long order=version(body.get("orderId")),stage=version(body.get("stageId")),art=version(body.get("artworkId"));
        access.readBusiness(order);
        if(!(body.get("enabled") instanceof Boolean))throw bad("请选择启用或停用");
        boolean enabled=(Boolean)body.get("enabled");
        List<Map<String,Object>> items=items(body.get("items"),enabled);
        String operation=QualityService.uuid(body.get("operationId"));
        long actor=SecurityUtils.getUserId();
        String fingerprint=hash(Arrays.asList(actor,order,stage,art,body.get("snapshot"),enabled,items));
        if(db.queryForList("SELECT flow_id FROM badge_order_flow WHERE workorder_id=? FOR UPDATE",order).isEmpty())throw conflict(CHANGED);
        List<Map<String,Object>> existing=db.queryForList("SELECT id,request_hash FROM mes_quality_art_rule WHERE operation_id=?",operation);
        if(!existing.isEmpty()) {
            if(!fingerprint.equals(existing.get(0).get("request_hash")))throw conflict("操作编号已用于另一份规则，请重新查单");
            return map("ruleId",existing.get(0).get("id"));
        }
        db.queryForList("SELECT workorder_id FROM pro_workorder WHERE workorder_id=? FOR UPDATE",order);
        Map<String,Object> data=facts(db,order);
        if(blocked(data)!=null)throw conflict(blocked(data));
        Map<String,Object> current=stages(db,data).stream().filter(s->num(s,"stageId")==stage).findFirst().orElseThrow(()->conflict(CHANGED));
        if(!current.get("snapshot").equals(body.get("snapshot")))throw conflict(CHANGED);
        if(!enabled&&!yes(current.get("enabled")))throw bad("当前工序没有生效的图稿检查项");
        Map<String,Object> original=selected(data,art);
        boolean legacy="LEGACY".equals(data.get("phase"));
        if(!enabled&&Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM mes_quality_check "+
            "WHERE stage_id=? AND attempt_no=? AND (origin='PENDING' OR status IN ('OPEN','REPAIRED'))) OR "+
            "EXISTS(SELECT 1 FROM mes_route_lot WHERE stage_id=? AND attempt_no=? AND quantity>0 AND "+
            "(state IN ('DEFECT','REPAIRING') OR state IN ('WAIT_CHECK','OUTSIDE') AND round_no>1))",
            Boolean.class,stage,current.get("attemptNo"),stage,current.get("attemptNo"))))
            throw conflict("本轮尚有待交原表或待处理不良，请先完成处置与复检");
        if(legacy) {
            if(num(policy(db,order),"id")==0)db.update("INSERT IGNORE INTO mes_quality_policy(workorder_id,start_after,enabled,strict_photos,modes,actor) "+
                "VALUES(?,0,0,0,'{}',?)",order,actor);
        }
        append(db,data,current,original,items,enabled,actor,operation,fingerprint);
        return map("ruleId",db.queryForObject("SELECT LAST_INSERT_ID()",Long.class));
    }

    private static void append(JdbcTemplate db,Map<String,Object> data,Map<String,Object> current,Map<String,Object> original,
                               Object items,boolean enabled,long actor,String operation,String fingerprint) {
        long order=num(data,"orderId"),stage=num(current,"stageId"),art=num(original,"artworkId");
        boolean legacy="LEGACY".equals(data.get("phase"));
        db.update("INSERT INTO mes_quality_art_rule(workorder_id,stage_id,stage_code,phase,revision,artwork_id,artwork_sha,design_no,"+
            "product_name,craft,context_hash,items_json,enabled,actor,operation_id,request_hash) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            order,stage,current.get("code"),data.get("phase"),legacy?art:data.get("revision"),art,original.get("sha256"),
            data.get("designNo"),data.get("productName"),data.get("craft"),context(data,current,art),json(items),enabled,actor,operation,fingerprint);
    }

    /** Split children receive the matching standards only. Inspection scopes and photos stay with their source. */
    public static void inherit(JdbcTemplate db,long parent,long child) {
        if(!installed(db)||!Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM mes_quality_art_rule "+
                "WHERE workorder_id=? AND phase='LEGACY')",Boolean.class,parent)))return;
        Map<String,Object> before=facts(db,parent),after=facts(db,child);
        for(String field:Arrays.asList("rootId","productName","designNo","craft","processDetails","originals"))
            if(!Objects.deepEquals(before.get(field),after.get(field)))return;
        List<Map<String,Object>> children=stages(db,after);
        for(Map<String,Object> original:stages(db,before)) {
            if(!yes(original.get("enabled"))||yes(original.get("review")))continue;
            for(Map<String,Object> stage:children) {
                if(num(stage,"seqNo")!=num(original,"seqNo")||!stage.get("code").equals(original.get("code"))||stage.get("ruleId")!=null)continue;
                String fingerprint=hash(Arrays.asList("SPLIT",parent,child,original.get("ruleId"),stage.get("stageId")));
                append(db,after,stage,selected(after,num(original,"artworkId")),original.get("items"),true,
                    SecurityUtils.getUserId(),UUID.randomUUID().toString(),fingerprint);
            }
        }
    }

    @Transactional(readOnly=true)
    public byte[] original(Map<String,Object> body) {
        keys(body,"ticket");
        Map<String,Object> data=challenges.read(QualityService.uuid(body.get("ticket")));
        if(!QualityGate.authorization(db).equals(data.get("authorization")))throw denied();
        Map<String,Object> current=ticket(db,data);
        Map<String,Object> stage=QualityGate.context(db,num(data,"stageId"));
        if(current==null||stage==null||num(data,"attemptNo")!=num(stage,"attemptNo")||
                !Arrays.asList("ACTIVE","WAIT_CLOSE").contains(stage.get("flowStatus"))||
                Arrays.asList("DONE","SKIPPED","CANCELED").contains(stage.get("stageStatus")))throw conflict(CHANGED);
        long order=num(data,"orderId"),id=num(current,"artworkId");
        return artwork.read(order,id,(String)selected(facts(db,order),id).get("sha256"));
    }
}
