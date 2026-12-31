package com.forgeflow.mes.order;

import java.util.*;
import com.forgeflow.mes.order.quality.QualityArtwork;
import com.forgeflow.mes.order.batch.BatchEvidenceStore;
import org.springframework.jdbc.core.JdbcTemplate;
import com.forgeflow.mes.order.execution.SampleService;
import com.forgeflow.mes.order.RouteLotOrder.FirstReceipt;
import static com.forgeflow.mes.order.ExecutionRegistry.*;
import static com.forgeflow.mes.order.RouteLotOrder.*;
import static com.forgeflow.mes.order.RouteLotRules.*;
import static com.forgeflow.mes.order.OrderFields.*;

/** One command, one flow lock and one receipt. No external side effects inside a movement. */
final class RouteLotAction {
    final RouteLotOrder o;
    final JdbcTemplate db;
    final Map<String,Object> b,s,l,result;
    final String action,op,digest,c;
    final long id,stage,user=actor();
    final int q;
    Map<String,Object> issue;

    final BatchEvidenceStore files;
    RouteLotAction(RouteLotOrder o,Map<String,Object> b,String op,String hash,BatchEvidenceStore files) {
        this.files=files;
        this.o=o;this.db=o.db;this.id=o.id;this.b=b;this.op=op;digest=hash;
        action=Objects.toString(b.get("action"),"");
        stage=version(b.get("stageId"));s=o.stages.get(stage);c=code(s);
        l=b.get("lotId")==null?null:o.balances.get(version(b.get("lotId")));
        if(b.get("issueId")!=null) {
            long n=version(b.get("issueId"));
            issue=o.issues.stream().filter(i->number(i.get("issueId"))==n && l!=null && i.get("lotId").equals(l.get("lotId")))
                .findFirst().orElseThrow(()->conflict("该异常已处理或不属于本批"));
        }
        List<String> allowed=issue!=null?o.decisions(issue):l==null?o.startActions():o.actions(l);
        if(!allowed.contains(action)) {
            if("RESTART".equals(action) && o.restartReason!=null && o.restartTargets.isEmpty()) throw conflict(o.restartReason);
            if(Arrays.asList("CHECK","RECEIVE","CLAIM","SEND","REPORT","BACKFILL","MAKEUP","PROVISIONAL","JUDGE","APPROVE","REJECT","ASSIGN").contains(action) &&
                    !("RECEIVE".equals(action) && o.mayReceive(c)) && !("MAKEUP".equals(action) && o.access.manage(c))
                    && !("CLAIM".equals(action) && o.access.produce(c,o.order))) throw denied();
            throw conflict(o.reason(l));
        }
        if(Arrays.asList("SUPPLY","CORRECT","APPROVE","REJECT","JUDGE").contains(action) && issue==null &&
                !("CORRECT".equals(action) && state(l,"WORKING") && o.firstReceipt(l)!=null))
            throw bad("请从对应异常记录办理");
        if(issue!=null && "PARTIAL".equals(issue.get("kind"))) q=(int)qty(issue);
        else if(!Arrays.asList("PARTIAL","RELEASE","CLAIM","SEND","REPORT","CHECK","RECEIVE","CORRECT","SUPPLY","MAKEUP",
            "PROVISIONAL","BACKFILL","REPAIR").contains(action)) q=l==null?(int)o.required:(int)qty(l);
        else q=pieces(b.get("quantity"));
        if(l!=null && q>qty(l) && !Arrays.asList("CORRECT","MAKEUP").contains(action)) throw conflict("本次件数超过当前批次可用余量");
        result=map("workorderId",id,"serialNo",o.order.get("serialNo"),"operationId",op,"stageId",stage,
            "action",action,"quantity",q,"lotId",l==null?null:l.get("lotId"));
        if(b.containsKey("receivedSets")) {
            if(!"CLAIM".equals(action) || !STAMP.equals(c) || l!=null) throw bad("仅首次领取冲压任务时登记实收模具");
            result.put("receivedSets",receivedSets(b.get("receivedSets")));
        }
    }
    String text(String field,int max) {
        Object v=b.get(field);
        if(!(v instanceof String) || ((String)v).trim().isEmpty() || v.toString().length()>max ||
            v.toString().codePoints().anyMatch(Character::isISOControl)) throw bad("请填写有效的"+("supplier".equals(field)?"加工厂家":"原因或处理意见"));
        return v.toString().trim();
    }
    String reason() {return text("reason",300);}
    long inserted() {return db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);}
    void consume(Map<String,Object> row,long amount) {
        if(amount<1 || db.update("UPDATE mes_route_lot SET quantity=quantity-? WHERE lot_id=? AND workorder_id=? AND quantity>=? "+
            "AND paused_at IS NULL",amount,row.get("lotId"),id,amount)!=1) throw conflict("原批次可用数量已变化，请核对实物");
    }
    long add(Map<String,Object> dest,String state,long amount,Object owner,Object supplier,Object check,int round) {
        return addFrom(l==null?null:l.get("lotId"),dest,state,amount,owner,supplier,check,round);
    }
    private long addFrom(Object parent,Map<String,Object> dest,String state,long amount,Object owner,Object supplier,Object check,int round) {
        if(dest==null || !o.active(dest)) throw conflict("下一工序未启用或变更待审，请主管核对");
        db.update("INSERT INTO mes_route_lot(workorder_id,parent_id,stage_id,attempt_no,phase,sample_round,revision,round_no,state,"+
            "initial_qty,quantity,actor,owner_id,supplier,check_id) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",id,
            parent,dest.get("stageId"),dest.get("attemptNo"),o.order.get("phase"),o.order.get("sampleRound"),
            o.revision,round,state,amount,amount,user,owner,supplier,check);
        long nr=inserted();
        result.put("lotId",nr);
        return nr;
    }
    int round() {return l==null?1:(int)number(l.get("roundNo"));}
    long split(String state,long amount,Object owner) {
        return add(s,state,amount,owner,l.get("supplier"),l.get("checkId"),round());
    }
    void open(long lot,String kind,long quantity,String note) {
        db.update("INSERT INTO mes_route_issue(workorder_id,lot_id,kind,status,quantity,reason,actor) VALUES(?,?,?,'OPEN',?,?,?)",
            id,lot,kind,quantity,note,user);
        result.put("issueId",inserted());
    }
    void close(Map<String,Object> record,String note) {
        if(record==null || db.update("UPDATE mes_route_issue SET status='CLOSED',decision=?,decided_by=?,decided_at=NOW() "+
            "WHERE issue_id=? AND workorder_id=? AND status='OPEN'",note,user,record.get("issueId"),id)!=1)
            throw conflict("原异常已处理，请核对记录");
    }
    long lotId() {return number(l.get("lotId"));}
    Map<String,Object> target(String field) {
        Map<String,Object> t=o.stages.get(version(b.get(field)));
        if(t==null || !o.active(t) || !INSPECT.contains(code(t)) && !COLOR.equals(code(t)) ||
            number(t.get("seq"))>number(s.get("seq"))) throw bad("请核对本单已到达的实际工序");
        return t;
    }
    Map<String,Object> run() {
        switch(action) {
            case "CLAIM":
            case "SEND":
                if(o.sample && q!=o.required || l!=null && q!=qty(l)) throw conflict("样品或补产请按已核数量办理");
                if(l!=null) consume(l,q);
                if("CLAIM".equals(action)) add(s,"WORKING",q,user,null,null,1);
                else {
                    Map<String,Object> dest=ALLOY.equals(c)?s:o.next(s);
                    Object supplier=ALLOY.equals(c)?text("supplier",100):vendor(dest);
                    if(l==null && !ALLOY.equals(c) && q!=o.required) throw conflict("请按本单核定来料数办理");
                    add(dest,"OUTSIDE",q,null,supplier,null,1);
                }
                break;
            case "REPORT":
                if(!(b.get("final") instanceof Boolean)) throw bad("请确认本次是否已全部做完");
                if(q!=qty(l) && (o.sample || COLOR.equals(c) && Boolean.TRUE.equals(b.get("final"))))
                    throw conflict("请按实物余量核对，分次报工不能提前结束，样品须完整交检");
                consume(l,Boolean.TRUE.equals(b.get("final"))?qty(l):q);
                if(b.get("photoId")!=null) proof("WORK");
                add(COLOR.equals(c)?o.next(s):s,"WAIT_CHECK",q,null,null,null,round());
                break;
            case "PROVISIONAL":
                consume(l,q);
                open(add(o.next(s),"PROVISIONAL",q,user,null,null,round()),"PROVISIONAL",q,reason());
                break;
            case "BACKFILL":
                if(q!=qty(l)) throw conflict("请逐批核对暂收件数");
                close(o.issue(l,"PROVISIONAL"),reason());
                consume(l,q);
                add(o.stages.get(l.get("sourceId")),"WAIT_CHECK",q,null,null,null,round());
                break;
            case "CHECK": inspect(); break;
            case "DISPOSE":
            case "JUDGE": dispose(); break;
            case "REPAIR":
                reason();consume(l,q);
                add(COLOR.equals(c)?o.next(s):s,"WAIT_CHECK",q,null,l.get("supplier"),l.get("checkId"),round()+1);break;
            case "PARTIAL": open(lotId(),"PARTIAL",q,reason());break;
            case "APPROVE":
            case "REJECT": decide();break;
            case "RELEASE": release();break;
            case "RECEIVE":
            case "SUPPLY": receive();break;
            case "CORRECT":
                FirstReceipt receipt=o.firstReceipt(l);
                if(receipt!=null) {
                    receipt.validate(q);
                    if(q==receipt.received && receipt.difference==null) throw conflict("实收数未变化，无需申请更正");
                } else if(q!=number(l.get("sourceQty"))-qty(l)) throw conflict("更正数须等于已清点实收数");
                open(lotId(),"CORRECT",q,reason());break;
            case "WITHDRAW": withdraw();break;
            case "MAKEUP":
                long target=version(b.get("targetStageId"));
                if(!o.makeupTargets.contains(target) || q>o.required-o.total("PASS")) throw conflict("请核实实际缺口和原路线的补件起点");
                Map<String,Object> t=o.stages.get(target);
                reason();add(t,"MAKEUP",q,null,null,null,1);break;
            case "MERGE": merge();break;
            case "RESTART": restart();break;
            case "ASSIGN": assign();break;
            case "PAUSE":
                reason();
                db.update("UPDATE mes_route_lot SET paused_at=NOW(),paused_by=? WHERE lot_id=?",user,lotId());break;
            case "RESUME":
                reason();
                db.update("UPDATE mes_route_lot SET paused_seconds=paused_seconds+TIMESTAMPDIFF(SECOND,paused_at,NOW()),"+
                    "paused_at=NULL,paused_by=NULL WHERE lot_id=?",lotId());break;
            default: throw bad("未知批次操作");
        }
        return result;
    }

    private Object vendor(Map<String,Object> stage) {
        Object selected=o.spec.get(PLATE.equals(code(stage))?"platingFactory":"printOperator");
        if(selected==null) throw conflict("开单加工方待核");
        for(String key:Arrays.asList("supplier","platingFactory","printOperator"))
            if(b.containsKey(key) && !selected.equals(b.get(key))) throw conflict("加工方与核定生产单不一致，禁止更换");
        return selected;
    }

    private Map<String,Object> proof(String purpose) {
        long photo=version(b.get("photoId"));
        if(db.update("UPDATE mes_route_photo SET used_by=? WHERE photo_id=? AND lot_id=? AND stage_id=? AND attempt_no=? "+
            "AND revision=? AND actor=? AND used_by IS NULL AND (purpose=? OR (purpose='DEFECT' AND ?='INSPECT'))",
            op,photo,lotId(),stage,s.get("attemptNo"),o.revision,user,purpose,purpose)!=1)
            throw conflict("请使用本人在本批本轮上传的未用照片");
        result.put("photoId",photo);
        Map<String,Object> proof=db.queryForMap("SELECT storage_key,sha256 FROM mes_route_photo WHERE photo_id=?",photo);
        RouteLotService.original(files,proof);
        return proof;
    }
    private void inspect() {
        long p=version(b.get("passed")),r=version(b.get("rejected"));
        if(p>q || r>q) throw bad("请核对实检与合格、不合格数");
        balance(q,(int)p,(int)r);
        String note=r==0?"":reason();
        if(photo(c,o.sample,(int)r) && b.get("photoId")==null) throw bad("请上传本批品检照片后提交");
        Map<String,Object> picture=b.get("photoId")==null?Collections.emptyMap():proof("INSPECT");
        db.update("INSERT IGNORE INTO mes_quality_policy(workorder_id,start_after,enabled,strict_photos,modes,actor) "+
            "VALUES(?,0,1,1,'{}',?)",id,user);
        db.update("INSERT INTO mes_quality_check(stage_id,attempt_no,batch_key,check_key,round_no,policy_id,mode,origin,quantity,"+
            "rejected,status,reason,disposition,remark,photo_key,photo_sha,actor,operation_id,request_hash) "+
            "SELECT ?,?,?,?,?,id,'SPECIAL','LOT',?,?,?,?,?,?,?,?,?,?,? FROM mes_quality_policy WHERE workorder_id=?",
            stage,s.get("attemptNo"),"B"+lotId(),hash(Arrays.asList(id,lotId(),op)),round(),q,r,r==0?"PASS":"OPEN",
            r==0?"":"DEFECT",r==0?"PASS":"PENDING",note,picture.get("storage_key"),picture.get("sha256"),user,op,digest,id);
        long check=inserted();
        QualityArtwork.recordLot(db,check,stage,lotId(),round(),b.get("artCheck"),r,picture.get("sha256")!=null);
        consume(l,q);
        if(r>0) open(add(s,"DEFECT",r,user,l.get("supplier"),check,round()),"DEFECT",r,note);
        if(p>0) add(s,"PASS",p,user,l.get("supplier"),check,round());
        result.put("checkId",check);
    }

    private void dispose() {
        Map<String,Object> responsible=target("responsibleStageId"),handling=target("handlingStageId");
        String mode=text("mode",12),note=reason();
        if("DISPUTE".equals(mode) && issue==null) {
            open(lotId(),"DISPUTE",q,note);return;
        }
        if(issue!=null) close(issue,note);
        close(o.issue(l,"DEFECT"),note);
        boolean supervisorLoss=issue!=null && PACK.equals(c) && !o.sample && "LOSS".equals(mode)
            && Arrays.asList(STAMP,COLOR_QC,PACK).contains(code(responsible));
        String duty=EXTERNAL.contains(c)?c:code(responsible);
        disposition(duty,mode,o.checked(s),supervisorLoss?0:o.required);
        Object supplier=null;
        if("RETURN".equals(mode)) {
            if(!duty.equals(code(handling))) throw conflict("请退回原加工工序复检");
            supplier=originalSupplier(number(handling.get("stageId")));
            if(b.containsKey("supplier") && !supplier.equals(b.get("supplier"))) throw conflict("请退回该批原加工方");
            if(!ALLOY.equals(duty) && !supplier.equals(vendor(handling))) throw conflict("原厂与核定生产单不符，请主管核对");
        } else if("REPAIR".equals(mode) && (PLATE.equals(code(handling)) || PRINT.equals(code(handling)))) {
            throw conflict("该加工工序只能退原厂复检");
        }
        db.update("UPDATE mes_quality_check SET status='CLOSED',disposition=?,target_stage_id=? WHERE id=? AND origin='LOT'",
            "LOSS".equals(mode)?"SCRAP":mode,handling.get("stageId"),l.get("checkId"));
        consume(l,q);
        if("LOSS".equals(mode)) split("LOSS",q,user);
        else if("RETURN".equals(mode)) add(handling,"OUTSIDE",q,null,supplier,l.get("checkId"),round()+1);
        else add(handling,"REPAIRING",q,null,l.get("supplier"),l.get("checkId"),round());
    }

    private String originalSupplier(long sourceStage) {
        // A merged lot may have multiple parents. Require the source itself, never match by quantity.
        Map<Long,List<Long>> parents=new HashMap<>();
        Map<Long,String> vendors=new HashMap<>();
        db.query("SELECT l.lot_id,l.parent_id,l.supplier,l.stage_id,m.source_id FROM mes_route_lot l "+
            "LEFT JOIN mes_route_merge m ON m.lot_id=l.lot_id WHERE l.workorder_id=? AND l.phase=?",rs->{
            long key=rs.getLong(1);
            long parent=rs.getLong(2);
            if(parent==0) parent=rs.getLong(5);
            if(parent>0) parents.computeIfAbsent(key,k->new ArrayList<>()).add(parent);
            if(rs.getLong(4)==sourceStage && rs.getString(3)!=null) vendors.put(key,rs.getString(3));
        },id,o.order.get("phase"));
        Deque<Long> queue=new ArrayDeque<>();
        Set<Long> visited=new HashSet<>();
        Set<String> matched=new HashSet<>();
        queue.add(lotId());
        while(!queue.isEmpty()) {
            long key=queue.removeFirst();
            if(!visited.add(key)) continue;
            if(vendors.containsKey(key)) matched.add(vendors.get(key));
            else queue.addAll(parents.getOrDefault(key,Collections.emptyList()));
        }
        if(matched.size()!=1) throw conflict("无法确认唯一原加工方，请主管核对来源批次");
        return matched.iterator().next();
    }

    private void decide() {
        FirstReceipt receipt=o.firstReceipt(l);
        if(receipt!=null && "CORRECT".equals(issue.get("kind"))) {
            result.put("firstReceipt",true);
            result.put("requestedQuantity",qty(issue));
            if("APPROVE".equals(action)) {
                adjustFirstReceipt(receipt);
                return;
            }
            // Rejecting a correction leaves the signed total intact, even if the lot is just the shortage.
            result.put("receivedQuantity",receipt.received);
            result.put("differenceQuantity",receipt.planned-receipt.received);
        }
        close(issue,reason());
        if("REJECT".equals(action)) return;
        if("PARTIAL".equals(issue.get("kind"))) {
            open(lotId(),"APPROVED",q,reason());
        } else {
            close(o.issue(l,"DIFFERENCE"),reason());
            consume(l,q);
            List<Map<String,Object>> originals=db.queryForList("SELECT p.stage_id stageId,p.supplier,p.check_id checkId,p.owner_id ownerId "+
                "FROM mes_route_lot sent JOIN mes_route_lot p ON p.lot_id=sent.parent_id AND p.workorder_id=sent.workorder_id "+
                "JOIN badge_order_stage s ON s.stage_id=p.stage_id AND s.attempt_no=p.attempt_no "+
                "WHERE sent.lot_id=? AND p.workorder_id=? AND p.phase=sent.phase AND p.state='PASS'",l.get("parentId"),id);
            if(originals.size()!=1) throw conflict("原交接批次或工序已变化，请主管核对原申请后驳回或补收");
            Map<String,Object> original=originals.get(0);
            add(o.stage(original),"PASS",q,original.get("ownerId"),original.get("supplier"),original.get("checkId"),round());
        }
    }
    private void adjustFirstReceipt(FirstReceipt receipt) {
        long actual=qty(issue),delta=actual-receipt.received,missing=receipt.planned-actual;
        receipt.validate(actual);
        if(!Objects.equals(l.get("ownerId"),o.colorOwner())) throw conflict("上色负责人已变化，请主管核对实收");
        close(issue,reason());
        result.put("quantity",actual);
        result.put("receivedQuantity",actual);
        result.put("differenceQuantity",missing);
        if(delta==0) return;
        if(receipt.difference!=null) {
            close(o.issue(receipt.difference,"DIFFERENCE"),reason());
            consume(receipt.difference,qty(receipt.difference));
        }
        if(delta>0) addFrom(l.get("parentId"),s,"WORKING",delta,l.get("ownerId"),null,null,round());
        else {
            long remove=-delta;
            for(Map<String,Object> row:receipt.working) {
                long used=Math.min(remove,qty(row));
                consume(row,used);
                remove-=used;
                if(remove==0) break;
            }
            if(remove>0) throw conflict("可更正的在手数量已变化，请重新清点");
        }
        if(missing>0) {
            long lot=addFrom(l.get("parentId"),s,"DIFFERENCE",missing,l.get("ownerId"),null,null,round());
            open(lot,"DIFFERENCE",missing,"派单 "+receipt.planned+" 件，核准实收 "+actual+" 件，请补收剩余实物");
        }
    }
    private void release() {
        Map<String,Object> approval=o.issue(l,"APPROVED");
        if(approval!=null) {
            if(q>qty(approval)) throw conflict("本次交出数量超过主管批准数");
            close(approval,"交接已登记");
            if(q<qty(approval)) open(lotId(),"APPROVED",qty(approval)-q,"本批剩余批准数");
        }
        Map<String,Object> target=o.next(s);
        if(o.sample && (q!=qty(l) || o.checked(s)!=o.required || o.incomplete(s))) throw conflict("样品须完整检验后交接");
        boolean outside=EXTERNAL.contains(code(target));
        consume(l,q);
        add(target,outside?"OUTSIDE":"HANDOVER",q,null,outside?vendor(target):null,null,1);
    }
    private void receive() {
        boolean supply="SUPPLY".equals(action);
        if(supply) {
            if(q!=qty(l)) throw conflict("本次请核对全部差额");
            close(issue,"实物已补收");
        }
        consume(l,q);
        if(q<qty(l) && state(l,"HANDOVER")) {
            consume(l,qty(l)-q);
            open(split("DIFFERENCE",qty(l)-q,user),"DIFFERENCE",qty(l)-q,"交出 "+qty(l)+" 件，实收 "+q+" 件，请双方核对差异");
        }
        if(supply && o.firstReceipt(l)!=null) addFrom(l.get("parentId"),s,"WORKING",q,user,null,null,round());
        else split(COLOR.equals(c)?"WORKING":"WAIT_CHECK",q,user);
    }
    private void withdraw() {
        reason();
        if(COLOR.equals(l.get("sourceCode")) && "WORKING".equals(l.get("sourceState")) &&
            !Objects.equals(l.get("sourceOwner"),o.colorOwner()))
            throw conflict("上色已换班，请主管核对更正，不能恢复旧任务");
        consume(l,q);
        if(db.update("UPDATE mes_route_lot SET quantity=quantity+? WHERE lot_id=? AND workorder_id=? AND stage_id=? "+
            "AND quantity+?<=initial_qty AND paused_at IS NULL AND state IN ('PASS','WORKING')",
            q,l.get("parentId"),id,l.get("sourceId"),q)!=1) throw conflict("原批已有占用，请联系主管更正");
        result.put("lotId",l.get("parentId"));
    }
    private void merge() {
        if(!(b.get("lotIds") instanceof List)) throw bad("请选择本轮合格批");
        List<?> ids=(List<?>)b.get("lotIds");
        Set<Long> used=new LinkedHashSet<>();
        long amount=0;
        for(Object value:ids) {
            long lot=version(value);
            Map<String,Object> row=o.balances.get(lot);
            if(!used.add(lot) || row==null || o.stage(row)!=s || !state(row,"PASS") || row.get("pausedAt")!=null ||
                !Objects.equals(row.get("supplier"),l.get("supplier")) ||
                o.issues.stream().anyMatch(i->i.get("lotId").equals(lot))) throw conflict("只能合并同单同工序已核实的不同合格批次");
            consume(row,qty(row));
            amount+=qty(row);
        }
        if(!used.contains(lotId()) || used.size()<2 || amount>Integer.MAX_VALUE) throw bad("请核对合并批次和件数");
        long merged=add(s,"PASS",amount,user,l.get("supplier"),null,round());
        db.update("UPDATE mes_route_lot SET parent_id=NULL WHERE lot_id=?",merged);
        for(long source:used) db.update("INSERT INTO mes_route_merge(lot_id,source_id,quantity) VALUES(?,?,?)",
            merged,source,qty(o.balances.get(source)));
        result.put("quantity",amount);
    }
    private void restart() {
        reason();
        long target=version(b.get("targetStageId"));
        if(!o.restartTargets.contains(target)) throw conflict(o.restartReason);
        Map<String,Object> t=o.stages.get(target);
        long amount=o.total("PASS");
        for(Map<String,Object> x:o.lots) if(state(x,"PASS")) consume(x,qty(x));
        long newId=add(t,"REPAIRING",amount,null,null,null,round()+1);
        db.update("UPDATE mes_route_lot SET parent_id=NULL WHERE lot_id=?",newId);
        for(Map<String,Object> x:o.lots) if(state(x,"PASS"))
            db.update("INSERT INTO mes_route_merge(lot_id,source_id,quantity) VALUES(?,?,?)",newId,x.get("lotId"),qty(x));
        result.put("quantity",amount);
    }
    private void assign() {
        long owner=version(b.get("ownerId"));
        if(o.colorUsers().stream().noneMatch(u->number(u.get("userId"))==owner)) throw denied();
        boolean makeup=l!=null && state(l,"MAKEUP");
        if(o.colorOwner()!=null && (!makeup || !Objects.equals(owner,o.colorOwner()))) {
            reason();
            if(o.lots.stream().anyMatch(x->COLOR.equals(code(x)) && x.get("pausedAt")!=null))
                throw conflict("请先核对并恢复暂停中的上色批次，再整单换班");
            if(o.lots.stream().anyMatch(x->COLOR.equals(code(x)) && state(x,"WORKING","DIFFERENCE","REPAIRING"))) throw conflict("请先完成已接收的上色批次，不能多人并行分色");
        }
        if(b.get("quantity")!=null) throw conflict("上色按整单指定一位负责人，不能拆量");
        if(makeup) consume(l,q);
        if(l==null || makeup) add(s,"HANDOVER",q,owner,null,null,1);
        db.update("UPDATE mes_route_lot SET owner_id=? WHERE workorder_id=? AND stage_id=? "+
            "AND attempt_no=? AND phase=? AND state='HANDOVER' AND quantity>0",
            owner,id,stage,s.get("attemptNo"),o.order.get("phase"));
    }

    void advance(SampleService samples) {
        RouteLotOrder after=new RouteLotOrder(db,o.access,id,false);
        // A released sample stays on the prior PASS lot until physical handover. Its proofs are already in use.
        boolean preserveSampleStage=("RESUME".equals(action) && o.sampleHold(s)) ||
            (("PAUSE".equals(action) || "RESUME".equals(action)) && o.sampleReleased(s));
        Map<String,Object> first=preserveSampleStage?after.current:null;
        if(!preserveSampleStage) for(Map<String,Object> step:after.steps) {
            if(o.sample && number(step.get("seq"))<number(o.order.get("firstProduction"))) continue;
            String name=code(step);
            if(Arrays.asList("FORGEFLOW-N001","FORGEFLOW-N002","FORGEFLOW-N021").contains(name)) continue;
            boolean occupied=after.lots.stream().anyMatch(x->after.stage(x)==step && !state(x,"LOSS"));
            // An old loss stays in the ledger, but cannot move a restarted order past inspection.
            boolean reached=occupied || after.lots.stream().anyMatch(x->!state(x,"LOSS") &&
                number(after.stage(x).get("seq"))>number(step.get("seq")));
            if(!reached) {
                if("RESTART".equals(action) && first!=null && number(step.get("seq"))>number(first.get("seq"))) {
                    db.update("UPDATE badge_order_stage SET stage_status='BLOCKED',handed_off_at=NULL,received_at=NULL,"+
                        "received_by=NULL,completed_at=NULL,completed_by=NULL,updated_at=NOW() WHERE stage_id=? "+
                        "AND stage_status IN ('WAIT_RECEIVE','IN_PROGRESS','DONE')",step.get("stageId"));
                } else if(("WITHDRAW".equals(action) || "BACKFILL".equals(action)) && step.get("stageId").equals(stage))
                    db.update("UPDATE badge_order_stage SET stage_status='BLOCKED',handed_off_at=NULL,received_at=NULL,"+
                        "received_by=NULL,updated_at=NOW() WHERE stage_id=? AND stage_status='WAIT_RECEIVE'",stage);
                continue;
            }
            if(occupied && first==null) first=step;
            boolean waiting=occupied && after.lots.stream().filter(x->after.stage(x)==step && !state(x,"LOSS")).allMatch(x->
                state(x,"HANDOVER","PROVISIONAL","MAKEUP") || state(x,"OUTSIDE") && number(x.get("roundNo"))==1);
            String to=!occupied?"DONE":waiting?"WAIT_RECEIVE":"IN_PROGRESS";
            if(!to.equals(step.get("status"))) db.update("UPDATE badge_order_stage SET stage_status=?,handed_off_at=COALESCE(handed_off_at,NOW()),"+
                "received_at=IF(?,received_at,COALESCE(received_at,NOW())),received_by=IF(?,received_by,COALESCE(received_by,?)),"+
                "completed_at=IF(?='DONE',NOW(),NULL),completed_by=IF(?='DONE',?,NULL),updated_at=NOW() WHERE stage_id=?",
                to,waiting,waiting,user,to,to,user,step.get("stageId"));
        }
        if(first==null) first=s;
        db.update("INSERT INTO badge_order_flow_event(flow_id,workorder_id,stage_id,attempt_no,event_type,from_status,to_status,"+
            "actor_user_id,remark,operation_id,source,created_at) SELECT flow_id,workorder_id,stage_id,attempt_no,?,?,stage_status,?,?,?,"+
            "'AUTHENTICATED_API',NOW() FROM badge_order_stage WHERE stage_id=?","LOT_"+action,s.get("status"),user,
            "批次 B"+result.get("lotId")+" · "+result.get("quantity")+" 件 "+
            (result.containsKey("receivedSets")?"· 实收模具 "+result.get("receivedSets")+" 套 ":"")+Objects.toString(b.get("reason"),""),op,stage);
        if(o.sample && !preserveSampleStage && !after.samplePaused() && ("CHECK".equals(action) ||
                "RESUME".equals(action) && after.current==after.stages.get(stage)) &&
                !after.incomplete(after.stages.get(stage)) && after.lots.stream()
                .filter(x->x.get("stageId").equals(stage) && state(x,"PASS")).mapToLong(RouteLotOrder::qty).sum()==o.required) {
            List<SampleService.Evidence> evidence=db.query("SELECT q.id,q.actor,l.quantity,q.photo_key,q.photo_sha FROM mes_route_lot l "+
                "JOIN mes_quality_check q ON q.id=l.check_id WHERE l.workorder_id=? AND l.phase='SAMPLE' AND l.stage_id=? AND "+
                "l.attempt_no=? AND l.state='PASS' AND l.quantity>0 ORDER BY q.id",
                (rs,i)->new SampleService.Evidence("BATCH",rs.getLong(1),rs.getLong(2),rs.getInt(3),rs.getString(4),rs.getString(5)),
                id,stage,s.get("attemptNo"));
            if(samples.afterInspection(id,stage,evidence)) return;
        }
        if(db.update("UPDATE badge_order_flow SET current_stage_id=?,version=version+1,updated_at=NOW() "+
            "WHERE workorder_id=? AND version=?",first.get("stageId"),id,o.version)!=1) throw conflict("工单已更新，请刷新");
    }
}
