package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.badge.service.BadgeFlowActionService;
import com.forgeflow.mes.badge.service.BadgeOrderFlowService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.*;

import static com.forgeflow.mes.order.OrderFields.*;
import static com.forgeflow.mes.order.ShippingService.required;

@Service
public class CustomerService {
    private final JdbcTemplate db;
    private final BadgeFlowActionService flow;
    private final CommercePhotos evidence;
    private final OrderArtworkService artwork;
    public CustomerService(JdbcTemplate db,BadgeFlowActionService flow, CommercePhotos evidence, OrderArtworkService artwork) {
        this.evidence=evidence;
        this.artwork=artwork;
        this.db=db;
        this.flow=flow;
    }

    private static ServiceException denied() { return new ServiceException("请由本单业务员或获授权的售后主管处理",403); }
    private static ServiceException conflict(String message) { return new ServiceException(message,409); }
    private static long actor() { return SecurityUtils.getUserId(); }
    private static final String SELF_JUDGEMENT="本人登记的售后不能自行判责，请另一名有判责权限的主管核实。";

    private static boolean sameUser(Object id,long user) {
        return id instanceof Number && ((Number)id).longValue()==user;
    }

    private static String judgeBlock(Object creator,Object assigned,long user) {
        if(!(creator instanceof Number)) return "售后登记人待核，请主管核实原始登记记录后再判责。";
        if(sameUser(creator,user)) return SELF_JUDGEMENT;
        if(sameUser(assigned,user)) return "您是本单当前业务员，不能判责。请另一名有判责权限的主管核实。";
        return null;
    }

    private static String resolveBlock(Object judgedBy,long user) {
        if(!(judgedBy instanceof Number)) return "本条售后的判责人待核，请主管核实判责记录后再登记结果。";
        if(sameUser(judgedBy,user)) return "本条售后由您判责，不能自行确认解决。请主管将本单改派给另一名业务员核实处理结果。";
        return null;
    }

    static boolean judgementAccess(List<Map<String,Object>> issues,boolean judge,long user,Object assigned) {
        boolean allowed=false;
        for(Map<String,Object> issue:issues) {
            boolean open=judge && "OPEN".equals(issue.get("status"));
            String blocked=open?judgeBlock(issue.get("createdBy"),assigned,user):null;
            issue.put("canJudge",open && blocked==null);
            if(blocked!=null) issue.put("judgeBlockedReason",blocked);
            allowed|=open && blocked==null;
        }
        return allowed;
    }

    static boolean resolutionAccess(List<Map<String,Object>> issues,boolean owner,long user) {
        boolean allowed=false;
        for(Map<String,Object> issue:issues) {
            boolean pending=owner && "JUDGED".equals(issue.get("status"));
            String blocked=pending?resolveBlock(issue.get("judgedBy"),user):null;
            issue.put("canResolve",pending && blocked==null);
            if(blocked!=null) issue.put("resolveBlockedReason",blocked);
            allowed|=pending && blocked==null;
        }
        return allowed;
    }

    private ServiceException complaintConflict(long order,Long complaint,boolean judge) {
        List<Map<String,Object>> rows=db.queryForList(
            "SELECT c.created_by,c.judged_by,s.sales_user_id FROM mes_after_sales_case c "+
            "LEFT JOIN mes_order_sales s ON s.workorder_id=c.workorder_id "+
            "WHERE c.workorder_id=? AND c.id=? AND c.resolved_at IS NULL AND c.judged_at IS "+(judge?"NULL":"NOT NULL"),
            order,complaint);
        if(rows.size()==1) {
            Map<String,Object> row=rows.get(0);
            String reason=judge?judgeBlock(row.get("created_by"),row.get("sales_user_id"),actor()):resolveBlock(row.get("judged_by"),actor());
            if(reason!=null) return new ServiceException(reason,403);
        }
        return conflict(judge?"本单无待判责的对应售后记录，请刷新核对":"请先由主管判责，已处理事项不重复办结");
    }

    public List<Map<String,Object>> orders(String search) {
        boolean sales=CommercePhotos.permission("mes:sales:work"),judge=CommercePhotos.permission("mes:service:judge");
        if (!sales && !judge) throw denied();
        String term=search==null?"":search.trim();
        if(term.length()>80) throw bad("搜索内容最多 80 字");
        List<Map<String,Object>> rows=db.queryForList("SELECT w.workorder_id AS workorderId,w.serial_no AS serialNo,w.design_no AS designNo,"+
            "f.version,f.flow_status AS flowStatus,sa.sales_user_id AS owner,sh.artwork_id AS artworkId,sp.shipped_quantity AS shippedQuantity,"+
            "DATE_FORMAT(sh.closed_at,'%Y-%m-%dT%H:%i:%sZ') AS shippedAt,cc.confirmed_at AS confirmedAt,cc.confirmed_by AS confirmedBy "+
            "FROM mes_shipping_dispatch sh JOIN pro_workorder w USING(workorder_id) JOIN badge_order_flow f USING(workorder_id) "+
            "LEFT JOIN mes_order_sales sa USING(workorder_id) LEFT JOIN mes_shipping_proof sp USING(workorder_id) "+
            "LEFT JOIN mes_customer_confirmation cc USING(workorder_id) "+
            "WHERE ((? AND sa.sales_user_id=?) OR (? AND EXISTS(SELECT 1 FROM mes_after_sales_case c WHERE c.workorder_id=w.workorder_id))) "+
            "AND (?='' OR LOCATE(?,CAST(w.serial_no AS CHAR))>0 OR LOCATE(?,w.design_no)>0) "+
            "ORDER BY (f.flow_status='SHIPPED') DESC,sh.closed_at DESC,w.workorder_id DESC",sales,actor(),judge,term,term,term);
        for (Map<String,Object> row:rows) {
            long id=((Number)row.get("workorderId")).longValue();
            Object assigned=row.remove("owner");
            boolean owner=sales && sameUser(assigned,actor());
            List<Map<String,Object>> issues=db.queryForList("SELECT id,feedback,photo_id AS photoId,responsibility,decision,result,batch_ref AS batchRef,"+
                "created_by AS createdBy,created_at AS createdAt,judged_at AS judgedAt,judged_by AS judgedBy,resolved_at AS resolvedAt,resolved_by AS resolvedBy,"+
                "CASE WHEN resolved_at IS NOT NULL THEN 'RESOLVED' WHEN judged_at IS NOT NULL THEN 'JUDGED' ELSE 'OPEN' END AS status "+
                "FROM mes_after_sales_case WHERE workorder_id=? ORDER BY id DESC",id);
            boolean pending=issues.stream().anyMatch(i->i.get("resolvedAt")==null);
            String status=pending?"AFTER_SALES":row.get("confirmedAt")!=null?"CLOSED":"SHIPPED".equals(row.get("flowStatus"))?"PENDING":"LEGACY";
            row.put("complaints",issues);
            row.put("customerStatus",status);
            row.put("canConfirm",owner && "PENDING".equals(status) && row.get("shippedQuantity")!=null);
            row.put("canReport",owner);
            row.put("canResolve",resolutionAccess(issues,owner,actor()));
            row.put("canJudge",judgementAccess(issues,judge,actor(),assigned));
            if(CommercePhotos.permission("mes:order:artwork:read")) row.put("artworkUrl","/mes/shipping/customers/"+id+"/artwork");
            row.put("batches",batches(id));
        }
        return rows;
    }

    public OrderArtworkService.Content original(long order) {
        if(!CommercePhotos.permission("mes:order:artwork:read") ||
                !(CommercePhotos.sales(db,order) || (CommercePhotos.permission("mes:service:judge")
                    && db.queryForObject("SELECT COUNT(*) FROM mes_after_sales_case WHERE workorder_id=?",Integer.class,order)>0)))
            throw denied();
        List<Long> ids=db.queryForList("SELECT artwork_id FROM mes_shipping_dispatch WHERE workorder_id=?",Long.class,order);
        if(ids.size()!=1) throw denied();
        return artwork.shippingArtwork(order,ids.get(0),true);
    }

    private List<Map<String,Object>> batches(long order) {
        if (LotPacking.enabled(db,order)) return shippedLots(order);
        List<Map<String,Object>> batches=db.queryForList("SELECT CONCAT('PLATING:',d.dispatch_line_id) AS batchRef,"+
            "CONCAT('电镀 ',h.dispatch_no,' / ',h.supplier_name,' · ',d.sent_quantity,' 件') AS label,"+
            "COALESCE(SUM(i.qualified_quantity),0) AS qualified, GROUP_CONCAT(i.inspection_id ORDER BY i.inspection_id) AS inspections "+
            "FROM mes_plating_dispatch_line d JOIN mes_plating_dispatch h USING(dispatch_id) "+
            "JOIN badge_order_stage s ON s.stage_id=d.stage_id AND s.workorder_id=d.workorder_id AND s.attempt_no=d.stage_attempt_no "+
            "JOIN mes_plating_return_line r USING(dispatch_line_id) JOIN mes_plating_inspection i USING(return_line_id) "+
            "WHERE d.workorder_id=? GROUP BY d.dispatch_line_id,h.dispatch_no,h.supplier_name,d.sent_quantity",order);
        if(!batches.isEmpty()) {
            Map<String,List<Map<String,Object>>> history=new HashMap<>();
            for(Map<String,Object> row:db.queryForList("SELECT CONCAT('PLATING:',d.dispatch_line_id) AS batchRef,i.inspection_id AS id,"+
                "i.quantity,i.qualified_quantity AS qualified,i.replate_quantity AS replate,i.defect_quantity AS defects,i.inspected_at AS inspectedAt "+
                "FROM mes_plating_dispatch_line d JOIN mes_plating_return_line r USING(dispatch_line_id) "+
                "JOIN mes_plating_inspection i USING(return_line_id) WHERE d.workorder_id=? ORDER BY i.inspection_id",order)) {
                history.computeIfAbsent((String)row.remove("batchRef"),k->new ArrayList<>()).add(row);
            }
            for(Map<String,Object> batch:batches) batch.put("inspectionHistory",history.get(batch.get("batchRef")));
        }
        batches.addAll(db.queryForList("SELECT CONCAT('PACK:',b.batch_id) AS batchRef,CONCAT('包装 ',b.batch_no,' · ',SUM(x.quantity),' 件') AS label "+
            "FROM mes_packaging_qc_batch b JOIN mes_box_source x ON x.batch_id=b.batch_id "+
            "JOIN mes_box_revision r ON r.revision_id=x.revision_id AND r.workorder_id=b.workorder_id "+
            "WHERE b.workorder_id=? AND b.photo_pass=1 AND b.quantity_pass=1 AND NOT EXISTS "+
            "(SELECT 1 FROM mes_box_revision newer WHERE newer.workorder_id=r.workorder_id AND newer.box_no=r.box_no "+
            "AND newer.revision_no>r.revision_no) GROUP BY b.batch_id,b.batch_no",order));
        return batches;
    }

    // Follow actual box allocations backwards. A batch number or an equal quantity is not a source link.
    private List<Map<String,Object>> shippedLots(long order) {
        Deque<Long> pending=new ArrayDeque<>(db.queryForList("SELECT DISTINCT m.lot_id FROM mes_packaging_route_lot m "+
            "JOIN mes_packaging_qc_batch b USING(batch_id) JOIN mes_box_source x USING(batch_id) "+
            "JOIN mes_box_revision r ON r.revision_id=x.revision_id AND r.workorder_id=b.workorder_id "+
            "JOIN mes_route_lot l ON l.lot_id=m.lot_id AND l.workorder_id=b.workorder_id AND l.stage_id=b.stage_id "+
            "AND l.attempt_no=b.attempt_no AND l.state='PACKED' AND l.phase='BULK' AND l.sample_round=0 "+
            "WHERE b.workorder_id=? AND x.quantity>0 AND NOT EXISTS (SELECT 1 FROM mes_box_revision newer "+
            "WHERE newer.workorder_id=r.workorder_id AND newer.box_no=r.box_no AND newer.revision_no>r.revision_no) "+
            "ORDER BY m.lot_id",Long.class,order));
        Map<Long,Map<String,Object>> rows=new HashMap<>();
        for(Map<String,Object> row:db.queryForList("SELECT l.lot_id,l.parent_id,l.supplier,l.state,s.workshop_name_snapshot AS stageName,"+
            "q.id,q.quantity,q.quantity-q.rejected AS qualified,q.rejected AS defects,q.created_at AS inspectedAt "+
            "FROM mes_route_lot l JOIN badge_order_stage s ON s.stage_id=l.stage_id AND s.workorder_id=l.workorder_id "+
            "LEFT JOIN mes_quality_check q ON q.id=l.check_id AND q.stage_id=l.stage_id AND q.attempt_no=l.attempt_no "+
            "AND q.origin='LOT' WHERE l.workorder_id=? AND l.phase='BULK' AND l.sample_round=0",order))
            rows.put(((Number)row.get("lot_id")).longValue(),row);
        Map<Long,List<Long>> merged=new HashMap<>();
        db.query("SELECT m.lot_id,m.source_id FROM mes_route_merge m JOIN mes_route_lot l ON l.lot_id=m.lot_id "+
            "WHERE l.workorder_id=? ORDER BY m.lot_id,m.source_id",rs->{
                merged.computeIfAbsent(rs.getLong(1),key->new ArrayList<>()).add(rs.getLong(2));
            },order);
        List<Map<String,Object>> batches=new ArrayList<>();
        while(!pending.isEmpty()) {
            long id=pending.removeFirst();
            Map<String,Object> row=rows.remove(id);
            if(row==null) continue;
            if(row.get("parent_id")!=null) pending.add(((Number)row.get("parent_id")).longValue());
            pending.addAll(merged.getOrDefault(id,Collections.emptyList()));
            String supplier=Objects.toString(row.get("supplier"),"");
            if(row.get("id")==null && supplier.isEmpty() && !"PACKED".equals(row.get("state"))) continue;
            Map<String,Object> item=new LinkedHashMap<>();
            item.put("batchRef","LOT:"+id);
            item.put("label",row.get("stageName")+" · 批次 "+id+(supplier.isEmpty()?"":" · "+supplier));
            if(row.get("id")!=null) {
                Map<String,Object> check=new LinkedHashMap<>();
                for(String key:Arrays.asList("id","quantity","qualified","defects","inspectedAt")) check.put(key,row.get(key));
                item.put("inspectionHistory",Collections.singletonList(check));
            }
            batches.add(item);
        }
        return batches;
    }

    private static String text(Map<String,Object> body,String field,int max,String label) {
        Object value=body.get(field);
        return required(value instanceof String?(String)value:null,max,label);
    }

    public Map<String,Object> act(long order,String action,Long complaint,Map<String,Object> body) {
        boolean judge="COMPLAINT_JUDGED".equals(action);
        if(judge?!CommercePhotos.permission("mes:service:judge"):!CommercePhotos.sales(db,order)) throw denied();
        String op=BadgeOrderFlowService.normalizeOperation(text(body,"operationId",36,"操作编号"));
        long expected=version(body.get("expectedVersion"));
        String requestHash=hash(Arrays.asList(order,action,complaint,new TreeMap<>(body)));
        return flow.shippingTransaction(order,ctx->{
            if(!judge && !CommercePhotos.sales(db,order)) throw denied();
            if(op.equals(ctx.order().getCreateOperationId())) throw conflict("该操作编号已用于建单，请核对操作");
            List<Map<String,Object>> replay=db.queryForList("SELECT request_hash,actor_user_id,result_version,result_flow_status "+
                "FROM badge_order_flow_operation WHERE workorder_id=? AND operation_id=?",order,op);
            if(!replay.isEmpty()) {
                Map<String,Object> row=replay.get(0);
                if(!requestHash.equals(row.get("request_hash")) || !Long.valueOf(actor()).equals(row.get("actor_user_id")))
                    throw conflict("此操作编号已有其他记录，请刷新核对");
                return receipt(order,op,row.get("result_version"),row.get("result_flow_status"));
            }
            String previous=ctx.order().getFlowStatus(), next=previous;
            if(expected!=ctx.order().getVersion() || !Arrays.asList("SHIPPED","CLOSED").contains(previous))
                throw conflict("发货或售后记录已变化，请刷新后核对");
            List<Map<String,Object>> dispatch=db.queryForList("SELECT d.stage_id,d.attempt_no,p.shipped_quantity "+
                "FROM mes_shipping_dispatch d LEFT JOIN mes_shipping_proof p USING(workorder_id) WHERE d.workorder_id=?",order);
            if(dispatch.size()!=1) throw conflict("请先核对真实发货记录");
            Map<String,Object> ship=dispatch.get(0);
            String remark;
            switch(action) {
                case "ORDER_CLOSED":
                    keys(body,"operationId","expectedVersion","received","noQualityIssue");
                    if(!Boolean.TRUE.equals(body.get("received")) || !Boolean.TRUE.equals(body.get("noQualityIssue")))
                        throw bad("请先核实客户已收货且无质量问题");
                    if(!"SHIPPED".equals(previous) || ship.get("shipped_quantity")==null) throw conflict("请核对发货凭证，历史关单不得补造客户确认");
                    if(db.queryForObject("SELECT COUNT(*) FROM mes_after_sales_case WHERE workorder_id=? AND resolved_at IS NULL",Integer.class,order)>0)
                        throw conflict("本单仍有售后未解决，请主管判责并由业务员记录处理结果");
                    db.update("INSERT INTO mes_customer_confirmation(workorder_id,confirmed_by,operation_id) VALUES(?,?,?)",order,actor(),op);
                    next="CLOSED";
                    remark="业务员已核实客户收货且无质量问题";
                    break;
                case "COMPLAINT_CREATED":
                    keys(body,"operationId","expectedVersion","feedback","photoId","batchRef");
                    String feedback=text(body,"feedback",1000,"客户反馈");
                    String ref=body.get("batchRef")==null || "".equals(body.get("batchRef"))?null:text(body,"batchRef",80,"来源批次");
                    if(ref!=null && batches(order).stream().noneMatch(row->ref.equals(row.get("batchRef"))))
                        throw conflict("该批次不属于本单，请重新选择或标为待核");
                    if(body.get("photoId")==null) throw bad("请上传客户反馈的问题照片");
                    long photo=version(body.get("photoId"));
                    evidence.bind(order,((Number)ship.get("stage_id")).longValue(),((Number)ship.get("attempt_no")).intValue(),"COMPLAINT",photo,op);
                    db.update("INSERT INTO mes_after_sales_case(workorder_id,feedback,photo_id,batch_ref,created_by) VALUES(?,?,?,?,?)",order,feedback,photo,ref,actor());
                    remark="新增售后，待主管判责";
                    break;
                case "COMPLAINT_JUDGED":
                    keys(body,"operationId","expectedVersion","responsibility","decision");
                    if(db.update("UPDATE mes_after_sales_case SET responsibility=?,decision=?,judged_by=?,judged_at=NOW() "+
                        "WHERE workorder_id=? AND id=? AND created_by<>? AND judged_at IS NULL AND resolved_at IS NULL "+
                        "AND NOT EXISTS(SELECT 1 FROM mes_order_sales WHERE workorder_id=? AND sales_user_id=?)",
                        text(body,"responsibility",80,"责任工序"),text(body,"decision",500,"判责依据"),actor(),order,complaint,actor(),order,actor())!=1)
                        throw complaintConflict(order,complaint,true);
                    remark="主管已判责，待业务员登记处理结果";
                    break;
                case "COMPLAINT_RESOLVED":
                    keys(body,"operationId","expectedVersion","result");
                    if(db.update("UPDATE mes_after_sales_case SET result=?,resolved_by=?,resolved_at=NOW() "+
                        "WHERE workorder_id=? AND id=? AND judged_at IS NOT NULL AND judged_by<>? AND resolved_at IS NULL",
                        text(body,"result",1000,"处理结果"),actor(),order,complaint,actor())!=1)
                        throw complaintConflict(order,complaint,false);
                    remark="售后处理结果已登记";
                    break;
                default: throw bad("未知售后动作");
            }
            db.update("UPDATE badge_order_flow SET flow_status=?,version=version+1,updated_at=NOW(),"+
                "closed_at=IF(?='ORDER_CLOSED',NOW(),closed_at) WHERE workorder_id=?",next,action,order);
            db.update("INSERT INTO badge_order_flow_event(flow_id,workorder_id,event_type,from_status,to_status,actor_user_id,remark,operation_id,source,created_at) "+
                "VALUES(?,?,?,?,?,?,?,?,'AUTHENTICATED_API',NOW())",ctx.order().getFlowId(),order,action,previous,next,actor(),remark,op);
            db.update("INSERT INTO badge_order_flow_operation(workorder_id,operation_id,actor_user_id,action_name,request_hash,result_version,result_flow_status,created_at) "+
                "VALUES(?,?,?,?,?,?,?,NOW())",order,op,actor(),action,requestHash,expected+1,next);
            return receipt(order,op,expected+1,next);
        });
    }

    private static Map<String,Object> receipt(long order,String op,Object version,Object status) {
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("workorderId",order);
        result.put("operationId",op);
        result.put("flowStatus",status);
        result.put("version",version);
        return result;
    }
}
