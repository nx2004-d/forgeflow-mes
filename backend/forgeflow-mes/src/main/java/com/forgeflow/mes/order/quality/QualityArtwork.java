package com.forgeflow.mes.order.quality;

import com.forgeflow.mes.JdbcJson;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;

import static com.forgeflow.mes.order.OrderFields.*;
import static com.forgeflow.mes.order.quality.QualityPolicy.*;

/** A rule describes a version of a design. An inspection always concerns one real batch and one pass. */
public final class QualityArtwork {
    private static final ObjectMapper JSON=new ObjectMapper();
    static final String CHANGED="图稿、产品工艺或检查项已变化，请刷新。若仍提示换版，请路线主管在质量中心重新核对本工序";
    private QualityArtwork() {}

    // Older isolated installations with only the original inspection tables still support their original checks.
    static boolean installed(JdbcTemplate db) {
        return Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM information_schema.tables "+
            "WHERE table_schema=DATABASE() AND table_name='mes_quality_art_rule')",Boolean.class));
    }

    public static boolean references(JdbcTemplate db,long artwork) {
        return installed(db)&&Boolean.TRUE.equals(db.queryForObject(
            "SELECT EXISTS(SELECT 1 FROM mes_quality_art_rule WHERE artwork_id=?)",Boolean.class,artwork));
    }

    static Map<String,Object> facts(JdbcTemplate db,long order) {
        List<Map<String,Object>> rows=db.queryForList("SELECT w.workorder_id orderId,w.workorder_code orderNo,"+
            "CAST(w.serial_no AS CHAR) serialNo,COALESCE(w.design_no,'') designNo,w.product_name productName,"+
            "COALESCE(NULLIF(r.craft,''),w.process_requirements,'') craft,COALESCE(b.root_order_id,w.workorder_id) rootId,"+
            "JSON_ARRAY(r.material,r.needs_print,w.size_description,w.material_description,w.thickness_description,"+
            "w.plating_requirements,w.process_requirements,w.polishing_requirements,w.back_requirements,"+
            "w.accessory_requirements,w.packaging_requirements,e.content_hash) processDetails,"+
            "f.template_version route,f.flow_status flowStatus,COALESCE(e.phase,'LEGACY') phase,"+
            "COALESCE(e.sample_round,0) sampleRound,e.revision,e.artwork_id currentArt,"+
            "JSON_UNQUOTE(JSON_EXTRACT(e.spec_json,'$.artworkSha256')) currentSha,e.state executionState "+
            "FROM pro_workorder w JOIN badge_order_flow f USING(workorder_id) JOIN mes_order_route r USING(workorder_id) "+
            "LEFT JOIN mes_order_execution e USING(workorder_id) LEFT JOIN mes_partial_rework_batch b USING(workorder_id) "+
            "WHERE w.workorder_id=? AND ((f.template_version='multi-v1' AND e.workorder_id IS NULL) "+
            "OR (f.template_version='explicit-v1' AND e.artwork_id IS NOT NULL))",order);
        if(rows.size()!=1)throw conflict("请核对完整工单号、当前路线和已核定图稿");
        Map<String,Object> row=rows.get(0);
        List<Map<String,Object>> originals=db.queryForList("SELECT artwork_id artworkId,sha256,original_name name "+
            "FROM pro_workorder_artwork WHERE workorder_id=? AND status='READY' AND (caption IS NULL OR caption<>'进度识别照片') "+
            ("LEGACY".equals(row.get("phase"))?"":"AND artwork_id=? AND sha256=? ")+"ORDER BY artwork_id DESC",
            "LEGACY".equals(row.get("phase"))?new Object[]{row.get("rootId")}:new Object[]{order,row.get("currentArt"),row.get("currentSha")});
        row.put("originals",originals);
        return row;
    }

    // Include the whole eligible set on multi-v1. An additional original needs a supervisor's explicit selection.
    static String context(Map<String,Object> facts,Map<String,Object> stage,long art) {
        return hash(Arrays.asList(facts.get("orderId"),stage.get("stageId"),stage.get("code"),facts.get("phase"),
            facts.get("revision"),facts.get("designNo"),facts.get("productName"),facts.get("craft"),facts.get("processDetails"),
            facts.get("originals"),art));
    }
    static List<?> list(Object raw) {
        try {return JSON.readValue(JdbcJson.text(raw),List.class);}
        catch(Exception e){throw conflict("检查项记录不完整，请主管核对");}
    }

    static final String COLUMNS="r.id ruleId,r.stage_id ruleStage,r.stage_code code,r.phase,r.revision,r.artwork_id artworkId,"+
        "r.artwork_sha artworkSha,r.design_no designNo,r.product_name productName,r.craft,r.context_hash contextHash,"+
        "r.items_json items,r.enabled";
    static Map<String,Object> active(JdbcTemplate db,long stage) {
        if(!installed(db))return null;
        List<Map<String,Object>> rows=db.queryForList("SELECT "+COLUMNS+",s.stage_id stageId,s.attempt_no attemptNo,s.workorder_id orderId "+
            "FROM badge_order_stage s LEFT JOIN mes_order_execution e ON e.workorder_id=s.workorder_id "+
            "JOIN mes_quality_art_rule r ON r.workorder_id=s.workorder_id AND r.stage_code=s.workshop_code_snapshot "+
            "AND r.phase=COALESCE(e.phase,'LEGACY') AND (e.workorder_id IS NOT NULL OR r.stage_id=s.stage_id) "+
            "WHERE s.stage_id=? ORDER BY r.id DESC LIMIT 1",stage);
        if(rows.isEmpty()||!yes(rows.get(0).get("enabled")))return null;
        Map<String,Object> rule=rows.get(0);
        Map<String,Object> facts=facts(db,num(rule,"orderId"));
        rule.put("sampleRound",facts.get("sampleRound"));
        rule.put("items",list(rule.get("items")));
        if(!context(facts,rule,num(rule,"artworkId")).equals(rule.get("contextHash")))rule.put("issue",CHANGED);
        return rule;
    }

    static Map<String,Object> scope(Map<String,Object> rule,String batch,Long lot,long round) {
        if(rule==null)return null;
        if(rule.get("issue")!=null)return map("issue",CHANGED);
        String scope=hash(Arrays.asList(rule.get("contextHash"),rule.get("ruleId"),rule.get("orderId"),rule.get("stageId"),
            rule.get("attemptNo"),rule.get("sampleRound"),batch,lot,round));
        return map("scope",scope,"ruleId",rule.get("ruleId"),"phase",rule.get("phase"),"revision",rule.get("revision"),
            "sampleRound",rule.get("sampleRound"),"artworkId",rule.get("artworkId"),"designNo",rule.get("designNo"),
            "productName",rule.get("productName"),"craft",rule.get("craft"),"items",rule.get("items"),"roundNo",round);
    }
    static void attach(JdbcTemplate db,Map<String,Object> data,long round) {
        Map<String,Object> rule=scope(active(db,num(data,"stageId")),(String)data.get("batchKey"),null,round);
        if(rule==null)return;
        if(rule.containsKey("issue"))throw conflict(CHANGED);
        data.put("artCheck",rule);
        data.put("roundNo",round);
    }
    /** Only local CHECK actions reach this method. Several open lots can share the same inspection stage. */
    public static void attachLots(JdbcTemplate db,List<Map<String,Object>> rows) {
        Map<Long,Map<String,Object>> stages=new HashMap<>();
        for(Map<String,Object> row:rows) {
            if(!((List<?>)row.get("actions")).contains("CHECK"))continue;
            long stage=num(row,"stageId"),lot=num(row,"lotId");
            if(!stages.containsKey(stage))stages.put(stage,active(db,stage));
            Map<String,Object> rule=scope(stages.get(stage),"B"+lot,lot,num(row,"roundNo"));
            if(rule!=null)row.put("artCheck",rule);
        }
    }

    static void verifyPending(JdbcTemplate db,long check,long stage,String batch) {
        if(!installed(db))return;
        List<String> hashes=db.queryForList("SELECT scope_hash FROM mes_quality_art_result WHERE check_id=?",String.class,check);
        if(hashes.isEmpty())return;
        Map<String,Object> current=scope(active(db,stage),batch,null,1);
        if(current==null||!hashes.get(0).equals(current.get("scope")))
            throw conflict("待交原表的图稿或检查项已变化，请主管在质量中心撤销重办，再按当前图稿核对");
    }
    static Map<String,Object> ticket(JdbcTemplate db,Map<String,Object> data) {
        Map<String,Object> rule=active(db,num(data,"stageId"));
        Map<String,Object> current=scope(rule,(String)data.get("batchKey"),null,data.containsKey("roundNo")?num(data,"roundNo"):1);
        if(current==null?data.containsKey("artCheck"):current.containsKey("issue")||
                !current.get("scope").equals(object(data.get("artCheck")).get("scope")))throw conflict(CHANGED);
        return current;
    }
    static Map<String,Object> parse(String input) {
        if(input==null)return null;
        if(input.length()>12000)throw bad("图稿检查记录过长");
        try {return object(JSON.readValue(input,Map.class));}
        catch(Exception e){throw bad("请核对图稿检查记录格式");}
    }

    /** Coordinates are ten-thousandths of the original artwork, from its top left, independent of viewport size. */
    static List<?> validate(Map<String,Object> rule,Object raw,long rejected,boolean evidence) {
        if(rule==null) {
            if(raw!=null)throw conflict(CHANGED);
            return Collections.emptyList();
        }
        Map<String,Object> input=object(raw);
        keys(input,"scope","verdicts");
        if(rule.get("issue")!=null||!Objects.equals(rule.get("scope"),input.get("scope")))throw conflict(CHANGED);
        Object answers=input.get("verdicts");
        if(!(answers instanceof List)||((List<?>)answers).size()!=((List<?>)rule.get("items")).size())
            throw bad("请按当前图稿逐项检查，不可遗漏");
        int i=0,failed=0;
        for(Object entry:(List<?>)answers) {
            Map<String,Object> answer=object(entry);
            if(!Integer.valueOf(i++).equals(answer.get("item"))||!(answer.get("pass") instanceof Boolean))
                throw bad("请按顺序逐项判定，不得跳项或重复");
            if(Boolean.TRUE.equals(answer.get("pass")))keys(answer,"item","pass");
            else {
                failed++;
                keys(answer,"item","pass","x","y","note");
                for(String axis:Arrays.asList("x","y")) {
                    Object v=answer.get(axis);
                    if(!(v instanceof Integer)||(Integer)v<0||(Integer)v>10000)throw bad("请在当前图稿上点选不良位置");
                }
                QualityService.field(answer.get("note"),120,false);
            }
        }
        if((failed>0)!=(rejected>0))throw bad("图稿检查结果与不良件数不一致，请核对实物");
        if(failed>0&&!evidence)throw bad("请上传本批不良照片作为证据");
        return (List<?>)answers;
    }

    public static void record(JdbcTemplate db,long check,Map<String,Object> rule,Long lot,List<?> verdicts) {
        if(rule!=null)db.update("INSERT INTO mes_quality_art_result(check_id,rule_id,lot_id,sample_round,scope_hash,verdicts_json) "+
            "VALUES(?,?,?,?,?,?)",check,rule.get("ruleId"),lot,rule.get("sampleRound"),rule.get("scope"),json(verdicts));
    }
    public static void recordLot(JdbcTemplate db,long check,long stage,long lot,long round,Object raw,long rejected,boolean evidence) {
        Map<String,Object> rule=scope(active(db,stage),"B"+lot,lot,round);
        record(db,check,rule,lot,validate(rule,raw,rejected,evidence));
    }

    /** Bind only already authorized photos. Old checks without an artwork result retain their existing metadata. */
    public static void bindEvidence(JdbcTemplate db,long order,List<Map<String,Object>> rows) {
        Set<Long> ids=new HashSet<>();
        for(Map<String,Object> row:rows)if(row.get("checkId")!=null)ids.add(num(row,"checkId"));
        if(ids.isEmpty()||!installed(db))return;
        Map<Long,Map<String,Object>> rules=new HashMap<>();
        List<Map<String,Object>> saved=db.queryForList("SELECT a.check_id checkId,a.lot_id lotId,a.scope_hash scopeHash,"+
            "a.sample_round sampleRound,c.attempt_no attemptNo,c.batch_key batchKey,c.round_no roundNo,r.id ruleId,"+
            "r.context_hash contextHash,r.stage_id stageId,r.workorder_id orderId,r.phase,r.revision,r.design_no designNo,"+
            "p.artwork_id artworkId,EXISTS(SELECT 1 FROM mes_quality_art_rule newer WHERE newer.workorder_id=r.workorder_id "+
            "AND newer.stage_code=r.stage_code AND newer.phase=r.phase AND newer.id>r.id "+
            "AND (r.phase<>'LEGACY' OR newer.stage_id=r.stage_id)) replaced "+
            "FROM mes_quality_art_result a JOIN mes_quality_check c ON c.id=a.check_id JOIN badge_order_stage s ON s.stage_id=c.stage_id "+
            "LEFT JOIN mes_quality_art_rule r ON r.id=a.rule_id AND r.workorder_id=s.workorder_id AND r.stage_id=c.stage_id "+
            "AND r.stage_code=s.workshop_code_snapshot AND r.enabled=1 LEFT JOIN mes_partial_rework_batch b ON b.workorder_id=s.workorder_id "+
            "LEFT JOIN pro_workorder_artwork p ON p.artwork_id=r.artwork_id AND p.sha256=r.artwork_sha AND p.status='READY' "+
            "AND p.workorder_id=COALESCE(b.root_order_id,s.workorder_id) WHERE a.check_id IN ("+
            String.join(",",Collections.nCopies(ids.size(),"?"))+")",ids.toArray());
        for(Map<String,Object> rule:saved)rules.put(num(rule,"checkId"),rule);
        rows.removeIf(row->row.get("checkId")!=null&&!bindPhoto(order,row,rules.get(num(row,"checkId"))));
    }

    static boolean bindPhoto(long order,Map<String,Object> row,Map<String,Object> rule) {
        if(rule==null)return true;
        if(rule.get("artworkId")==null||num(rule,"orderId")!=order||num(row,"attemptNo")!=num(rule,"attemptNo")||
                num(row,"roundNo")!=num(rule,"roundNo"))return false;
        Long lot=rule.get("lotId")==null?null:num(rule,"lotId");
        if("LEGACY".equals(rule.get("phase"))) {
            if(!"quality".equals(row.get("kind"))||lot!=null||num(rule,"sampleRound")!=0||
                    num(rule,"revision")!=num(rule,"artworkId"))return false;
        } else if(lot==null||row.get("qualityLot")==null||num(row,"qualityLot")!=lot||
                !("B"+lot).equals(rule.get("batchKey"))||!rule.get("phase").equals(row.get("qualityPhase"))||
                row.get("versionArt")==null||num(row,"versionArt")!=num(rule,"artworkId")||
                num(row,"revision")!=num(rule,"revision")||
                num(row,"lot".equals(row.get("kind"))?"qualitySample":"sampleRound")!=num(rule,"sampleRound"))return false;
        Map<String,Object> check=scope(rule,(String)rule.get("batchKey"),lot,num(rule,"roundNo"));
        if(!check.get("scope").equals(rule.get("scopeHash")))return false;
        row.put("ruleId",rule.get("ruleId"));
        row.put("artworkId",rule.get("artworkId"));
        row.put("designNo",rule.get("designNo"));
        if(yes(rule.get("replaced")))row.put("usageLabel","历史留档");
        return true;
    }

    static void enrich(JdbcTemplate db,List<Map<String,Object>> rows) {
        if(rows.isEmpty()||!installed(db))return;
        Map<Long,Map<String,Object>> byId=new HashMap<>();
        for(Map<String,Object> row:rows)byId.put(num(row,"id"),row);
        List<Map<String,Object>> results=db.queryForList("SELECT a.check_id checkId,r.id ruleId,r.phase,r.revision,r.artwork_id artworkId,"+
            "r.design_no designNo,r.product_name productName,r.craft,r.items_json items,a.verdicts_json verdicts,a.sample_round sampleRound "+
            "FROM mes_quality_art_result a JOIN mes_quality_art_rule r ON r.id=a.rule_id WHERE a.check_id IN ("+
            String.join(",",Collections.nCopies(byId.size(),"?"))+")",byId.keySet().toArray());
        for(Map<String,Object> result:results) {
            result.put("items",list(result.get("items")));
            result.put("verdicts",list(result.get("verdicts")));
            byId.get(num(result,"checkId")).put("artCheck",result);
        }
    }
}
