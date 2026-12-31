package com.forgeflow.mes.order;

import com.forgeflow.mes.JdbcJson;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import static com.forgeflow.mes.order.OrderFields.*;

/** Reads the approved production definition. Legacy orders never acquire a guessed route or confirmation. */
final class ExecutionRegistry {
    static final ObjectMapper JSON=new ObjectMapper();
    final JdbcTemplate db;
    final OrderAccess access;
    ExecutionRegistry(JdbcTemplate db,OrderAccess access){this.db=db;this.access=access;}
    static long actor(){return SecurityUtils.getUserId();}
    static long number(Object id){return ((Number)id).longValue();}
    static ServiceException conflict(String msg){return new ServiceException(msg,409);}
    @SuppressWarnings("unchecked")
    static <T> T parse(Object value,Class<T> type){
        try { return JSON.readValue(JdbcJson.text(value),type); }
        catch (Exception e) { throw new IllegalStateException("订单版本记录无法读取",e); }
    }
    static Map<String,Object> map(Object... pairs) {
        Map<String,Object> r=new LinkedHashMap<>();
        for(int i=0;i<pairs.length;i+=2) r.put(pairs[i].toString(),pairs[i+1]);
        return r;
    }
    List<Map<String,Object>> people(String role,Long id) {
        boolean sales="sales".equals(role);
        String sql="SELECT DISTINCT u.user_id AS userId,u.nick_name AS name FROM sys_user u "+
            "JOIN sys_user_role ur ON ur.user_id=u.user_id JOIN sys_role r ON r.role_id=ur.role_id "+
            "JOIN sys_role_menu rm ON rm.role_id=r.role_id JOIN sys_menu m ON m.menu_id=rm.menu_id "+
            "WHERE u.del_flag='0' AND u.status='0' AND r.status='0' AND r.del_flag='0' AND m.status='0' AND m.perms=? "+
            (sales?"":"AND EXISTS(SELECT 1 FROM badge_user_department d JOIN md_workshop w ON w.workshop_id=d.workshop_id "+
                "WHERE d.user_id=u.user_id AND w.workshop_code='FORGEFLOW-N002' AND w.enable_flag='Y') ")+
            (id==null?"":"AND u.user_id=? ")+"ORDER BY u.nick_name,u.user_id";
        String perm=sales?"mes:sales:work":"mes:mould:intake";
        return id==null?db.queryForList(sql,perm):db.queryForList(sql,perm,id);
    }
    ExecutionPlan prepare(Map<String,Object> input) {
        ExecutionPlan plan=new ExecutionPlan(input);
        if(plan.spec.get("salesUserId")!=null && people("sales",(Long)plan.spec.get("salesUserId")).size()!=1)
            plan.issues.add("业务员账号或权限已变化，请重新选择");
        if(plan.on("blank") && plan.spec.get("mouldUserId")!=null && people("mould",(Long)plan.spec.get("mouldUserId")).size()!=1)
            plan.issues.add("刻模人员未启用或未分配至刻模岗位，请重新选择");
        List<String> codes=plan.codes();
        if(!codes.isEmpty()) {
            List<Map<String,Object>> enabled=db.queryForList(
                "SELECT workshop_id,workshop_code,workshop_name FROM md_workshop WHERE enable_flag='Y' AND workshop_code LIKE 'FORGEFLOW-N%'");
            for(String code:codes) {
                Map<String,Object> station=null;
                for(Map<String,Object> row:enabled) if(code.equals(row.get("workshop_code"))) {
                    if(station!=null) {station=null; break;}
                    station=row;
                }
                if(station==null) {
                    plan.issues.add("工序 "+code+" 未启用或重复，请主管核对部门");
                    plan.stations.clear();plan.route.clear(); break;
                }
                if("FORGEFLOW-N026".equals(code)) station.put("workshop_name","上色品检");
                plan.stations.add(station);
                plan.route.add(map("code",code,"name",station.get("workshop_name")));
            }
        }
        return plan;
    }
    Map<String,Object> preview(ExecutionPlan p){
        return map("issues",p.issues,"route",p.route,"phase",p.phase());
    }
    void initial(long id,ExecutionPlan p) {
        db.update("INSERT INTO mes_order_execution(workorder_id,phase,sample_round,state,spec_json,issues_json,source,"+
            "content_hash,mould_user_id,mould_count,sample_quantity,confirmation,opened_by) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)",
            id,p.phase(),p.on("sample")?1:0,p.issues.isEmpty()?"WAIT_ARTWORK":"PENDING",json(p.spec),json(p.issues),p.source,p.contentHash(),
            p.spec.get("mouldUserId"),safeCount(p,"mouldCount"),safeCount(p,"sampleQuantity"),
            p.on("sample") && p.issues.isEmpty()?p.text("confirmation"):null,actor());
        if(p.spec.containsKey("searchId")) {
            if(p.reorder!=null && db.queryForObject("SELECT COUNT(*) FROM mes_artwork_search "+
                "WHERE search_id=? AND actor=? AND JSON_CONTAINS(candidates_json,JSON_OBJECT('workorderId',?), '$.candidates')",
                Integer.class,p.text("searchId"),actor(),p.reorder)!=1)
                throw conflict("请选择本次核对过的候选原单，或重新搜索历史照片");
            int changed=db.update("UPDATE mes_artwork_search SET new_order_id=?,source_order_id=?,decided_at=NOW() "+
                "WHERE search_id=? AND actor=? AND new_order_id IS NULL",id,p.reorder,p.text("searchId"),actor());
            if(changed!=1) throw conflict("客户照片候选已使用或不属于本人，请重新核对");
        }
        if(p.spec.get("salesUserId")!=null && people("sales",(Long)p.spec.get("salesUserId")).size()==1)
            assign(id,(Long)p.spec.get("salesUserId"));
        if(p.issues.isEmpty()) route(id,p,p.on("sample"),true);
    }
    static Object safeCount(ExecutionPlan p,String key) {
        Object n=p.spec.get(key);
        return n!=null && number(n)<=Integer.MAX_VALUE?n:null;
    }
    void assign(long id,long owner) {
        db.update("INSERT INTO mes_order_sales(workorder_id,sales_user_id,assigned_by) VALUES(?,?,?) "+
            "ON DUPLICATE KEY UPDATE sales_user_id=?,assigned_by=?,assigned_at=NOW()",id,owner,actor(),owner,actor());
    }
    void route(long id,ExecutionPlan p,boolean producingSample,boolean changesBlank) {
        db.update("INSERT INTO mes_order_route(workorder_id,craft,material,needs_print,reuse_mould,source) VALUES(?,?,?,?,0,?) "+
            "ON DUPLICATE KEY UPDATE craft=VALUES(craft),material=VALUES(material),needs_print=VALUES(needs_print)",
            id,p.text("craft"),p.text("material"),p.on("print"),p.source);
        if(changesBlank && p.on("blank") && !p.text("material").endsWith("合金")) {
            db.update("INSERT INTO mes_stamping_order(workorder_id,iron_quantity,material_group) VALUES(?,?,?) "+
                "ON DUPLICATE KEY UPDATE iron_quantity=VALUES(iron_quantity),material_group=VALUES(material_group)",id,
                producingSample?p.spec.get("sampleQuantity"):p.sheet.get("quantity"),"铁".equals(p.text("material"))?"IRON":"OTHER");
        }
    }
    void checkEdit(Map<String,Object> row) {
        if(!access.has("mes:pro:workorder:add") || (number(row.get("opened_by"))!=actor() && !access.has("mes:pro:workorder:edit")))
            throw new ServiceException("请由本单开单员或有权编辑的开单员操作",403);
    }
    List<Map<String,Object>> affectedLots(long id,int first) {
        return db.queryForList("SELECT l.lot_id lotId,l.quantity,l.state,s.workshop_name_snapshot name,"+
            "l.paused_at pausedAt,EXISTS(SELECT 1 FROM mes_route_issue i WHERE i.lot_id=l.lot_id AND i.status='OPEN') unresolved "+
            "FROM mes_route_lot l JOIN badge_order_stage s ON s.stage_id=l.stage_id AND s.attempt_no=l.attempt_no "+
            "JOIN mes_order_execution e ON e.workorder_id=l.workorder_id "+
            "WHERE l.workorder_id=? AND l.quantity>0 AND s.seq_no>=? AND l.state NOT IN ('LOSS','ISOLATED') "+
            "AND (l.phase=e.phase OR l.phase='BULK') ORDER BY l.lot_id",id,first);
    }

    void detail(long id,Map<String,Object> result) {
        if (!access.has("mes:pro:workorder:add") && !access.has("mes:order:approve")) return;
        List<Map<String,Object>> rows=db.queryForList("SELECT e.*,f.version,f.flow_status,s.sales_user_id "+
            "FROM badge_order_flow f LEFT JOIN mes_order_execution e USING(workorder_id) LEFT JOIN mes_order_sales s USING(workorder_id) "+
            "WHERE f.workorder_id=?",id);
        if(rows.isEmpty()) return;
        Map<String,Object> row=rows.get(0);
        boolean canAssign=access.has("mes:pro:workorder:add") && (row.get("sales_user_id")==null || access.has("mes:order:approve"));
        result.put("canAssign",canAssign);result.put("version",row.get("version"));result.put("salesUserId",row.get("sales_user_id"));
        if(row.get("workorder_id")==null) return;
        Map<String,Object> e=parse(row.get("spec_json"),Map.class);
        e.put("revision",row.get("revision"));e.put("phase",row.get("phase"));e.put("state",row.get("state"));
        e.put("sampleRound",row.get("sample_round"));e.put("artworkId",row.get("artwork_id"));
        e.put("version",row.get("version"));e.put("salesUserId",row.get("sales_user_id"));
        e.put("issues",parse(row.get("issues_json"),List.class));
        e.put("route",db.queryForList("SELECT workshop_code_snapshot AS code,workshop_name_snapshot AS name,"+
            "stage_id AS stageId,attempt_no AS attemptNo,stage_status AS status FROM badge_order_stage "+
            "WHERE workorder_id=? AND seq_no>0 ORDER BY seq_no",id));
        e.put("canAssign",canAssign);
        e.put("canEdit",access.has("mes:pro:workorder:add") && (actor()==number(row.get("opened_by"))||access.has("mes:pro:workorder:edit")));
        e.put("canApprove",access.has("mes:order:approve"));
        List<Map<String,Object>> versions=db.queryForList("SELECT revision,artwork_id AS artworkId,created_by AS createdBy,"+
            "created_at AS createdAt,snapshot_json AS snapshot,route_json AS route FROM mes_execution_version WHERE workorder_id=? ORDER BY revision DESC",id);
        for(Map<String,Object> v:versions) {
            v.put("snapshot",parse(v.get("snapshot"),Map.class));v.put("route",parse(v.get("route"),List.class));
        }
        e.put("history",versions);
        List<Map<String,Object>> changes=db.queryForList("SELECT change_id AS changeId,first_seq AS firstSeq,status,revision,reason,decision,requested_by AS requestedBy,"+
            "requested_at AS requestedAt,decided_by AS decidedBy,decided_at AS decidedAt,draft_json AS draft "+
            "FROM mes_execution_change WHERE workorder_id=? ORDER BY change_id DESC",id);
        for(Map<String,Object> change:changes) {
            change.put("draft",parse(change.get("draft"),Map.class));
            if("PENDING".equals(change.get("status"))) {
                e.put("pendingChange",change);
                if(Boolean.TRUE.equals(e.get("canApprove")))
                    e.put("affectedLots",affectedLots(id,(int)number(change.get("firstSeq"))));
            }
        }
        e.put("changes",changes);
        result.put("execution",e);
    }
}
