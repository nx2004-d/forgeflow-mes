package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

import static com.forgeflow.mes.order.ExecutionRegistry.number;
import static com.forgeflow.mes.order.OperationsCostVariance.*;
import static com.forgeflow.mes.order.OrderFields.bad;
import static com.forgeflow.mes.order.WorkshopTime.NOW;

/** The admin ledger uses the existing operations transaction and its workorder lock. */
final class OperationsCost {
    static final String SCOPE_FIELDS="CAST(IF(w.quantity_specified=1,w.quantity,NULL) AS CHAR) scopeQty,"+
        "e.revision,e.phase,e.sample_round sampleRound,e.sample_quantity sampleQty,e.artwork_id scopeArtwork";
    private static final String CONFLICT="同一费用操作编号已用于其他内容、账号或工单，请刷新核对原记录";
    private static final List<String> LEGACY_KINDS=Arrays.asList("LABOR","OUTSOURCE","MACHINE","OTHER");
    private static final String LEGACY_SCOPE="LEGACY_UNVERIFIED";
    private final JdbcTemplate db;

    OperationsCost(JdbcTemplate db) { this.db=db; }

    private static ServiceException conflict(String reason) { return new ServiceException(reason,409); }

    static String action(Object raw) {
        if(!Arrays.asList("costBudget","cost","voidCost").contains(raw)) throw bad("请核对费用操作类型");
        return (String)raw;
    }

    static String scopeVersion(long id,Map<String,Object> order) {
        // Routine production events do not change the price basis.
        return OrderFields.hash(Arrays.asList(id,order.get("scopeQty"),order.get("revision"),order.get("phase"),
            order.get("sampleRound"),order.get("sampleQty"),order.get("scopeArtwork")));
    }

    static String scopeForWrite(Map<String,Object> body,String scope,String previousKind) {
        if(scope.equals(body.get("scopeVersion"))) return scope;
        if(!body.containsKey("scopeVersion")) {
            boolean oldAdd="cost".equals(body.get("action")) && !body.containsKey("replacesId") && LEGACY_KINDS.contains(body.get("kind"));
            boolean oldVoid="voidCost".equals(body.get("action")) && LEGACY_KINDS.contains(previousKind);
            // Old clients cannot attest to the current basis. Preserve the expense without certifying it.
            if(oldAdd || oldVoid) return LEGACY_SCOPE;
        }
        throw conflict("缺少有效的工单计费范围或范围已变化，请刷新后按当前版本核实");
    }

    void attach(long id,Map<String,Object> order) {
        String scope=scopeVersion(id,db.queryForMap("SELECT "+SCOPE_FIELDS+" FROM pro_workorder w "+
            "LEFT JOIN mes_order_execution e ON e.workorder_id=w.workorder_id WHERE w.workorder_id=?",id));
        List<Map<String,Object>> costs=db.queryForList("SELECT c.id,c.kind,CAST(c.units AS CHAR) units,"+
            "CAST(c.unit_price AS CHAR) unitPrice,CAST(ROUND(c.units*c.unit_price,2) AS CHAR) amount,"+
            "c.note,c.created_at createdAt,c.created_by actor,c.operation_id operationId,c.void_at voidAt,"+
            "c.void_by voidBy,c.void_reason voidReason,c.void_operation voidOperationId,a.scope_version scopeVersion,"+
            "a.previous_cost_id replacesId,n.id replacedById "+
            "FROM mes_ops_cost c LEFT JOIN mes_ops_cost_operation a ON a.operation_id=c.operation_id "+
            "AND a.workorder_id=c.workorder_id AND a.action_name='cost' "+
            "LEFT JOIN mes_ops_cost_operation r ON r.previous_cost_id=c.id AND r.workorder_id=c.workorder_id "+
            "AND r.action_name='cost' LEFT JOIN mes_ops_cost n ON n.operation_id=r.operation_id AND n.workorder_id=c.workorder_id "+
            "WHERE c.workorder_id=? ORDER BY c.id DESC",id);
        for(Map<String,Object> cost:costs) cost.put("stale",!scope.equals(cost.remove("scopeVersion")));
        List<Map<String,Object>> history=db.queryForList("SELECT b.version,b.operation_id operationId,o.created_by actor,"+
            "o.created_at createdAt,o.note,o.scope_version scopeVersion,o.execution_revision revision,o.phase,o.sample_round sampleRound,"+
            "b.material_amount,b.labor_amount,b.machine_amount,b.outsource_amount,b.scrap_amount,b.rework_amount,b.other_amount "+
            "FROM mes_ops_cost_budget b JOIN mes_ops_cost_operation o ON o.operation_id=b.operation_id "+
            "AND o.workorder_id=b.workorder_id AND o.action_name='costBudget' WHERE b.workorder_id=? ORDER BY b.version DESC",id);
        for(Map<String,Object> version:history) {
            Map<String,String> amounts=new LinkedHashMap<>();
            for(String kind:KINDS) amounts.put(kind,money((BigDecimal)version.remove(kind.toLowerCase(Locale.ROOT)+"_amount")));
            version.put("amounts",amounts);
            version.put("stale",!scope.equals(version.remove("scopeVersion")));
        }
        order.put("costs",costs);
        order.put("costVariance",summarize(order,scope,costs,history));
    }

    static void verifyReceipt(Map<String,Object> receipt,long order,long actor,String action,String hash) {
        if(number(receipt.get("workorder_id"))!=order || number(receipt.get("created_by"))!=actor ||
                !action.equals(receipt.get("action_name")) || !hash.equals(receipt.get("request_hash"))) throw conflict(CONFLICT);
    }

    private boolean replay(Map<String,Object> body,long order,long actor,String action,String op,String hash,String legacyHash) {
        List<Map<String,Object>> receipts=db.queryForList("SELECT workorder_id,created_by,action_name,request_hash "+
            "FROM mes_ops_cost_operation WHERE operation_id=?",op);
        if(!receipts.isEmpty()) {
            verifyReceipt(receipts.get(0),order,actor,action,hash);
            return true;
        }
        // Before this migration only the original ledger had IDs. Never turn an old retry into a second entry.
        List<Map<String,Object>> old=db.queryForList("SELECT id,workorder_id,created_by,operation_id,request_hash,"+
            "void_operation,void_reason,void_by FROM mes_ops_cost WHERE operation_id=? OR void_operation=?",op,op);
        if(old.isEmpty()) return false;
        Map<String,Object> row=old.get(0);
        if(old.size()==1 && order==number(row.get("workorder_id"))) {
            if("cost".equals(action) && op.equals(row.get("operation_id")) && number(row.get("created_by"))==actor
                    && legacyHash.equals(row.get("request_hash"))) return true;
            if("voidCost".equals(action) && op.equals(row.get("void_operation")) && row.get("void_by") instanceof Number
                    && number(row.get("void_by"))==actor
                    && body.size()==5 && number(row.get("id"))==OrderFields.version(body.get("id"))
                    && Objects.equals(row.get("void_reason"),Objects.toString(body.get("note"),"").trim())) return true;
        }
        throw conflict(CONFLICT);
    }

    static BigDecimal decimal(Object raw,boolean units) {
        String value=Objects.toString(raw,"").trim();
        if(!value.matches("[0-9]{1,9}([.][0-9]{1,4})?")) throw bad("数量、单价须为非负数，最多九位整数、四位小数");
        BigDecimal amount=new BigDecimal(value);
        if(units && amount.signum()<=0) throw bad("实际用量须大于零");
        return amount;
    }

    void record(Map<String,Object> body,Map<String,Object> order,long id,long actor,String op,String note,String legacyHash) {
        String action=action(body.get("action"));
        String digest=OrderFields.hash(body);
        if(replay(body,id,actor,action,op,digest,legacyHash)) return;
        boolean budget="costBudget".equals(action), add="cost".equals(action);
        Long previous=null;
        BigDecimal units=null,price=null;
        Map<String,BigDecimal> amounts=null;
        long version=0;
        if(budget) {
            OrderFields.keys(body,"action","orderId","operationId","note","budgetVersion","scopeVersion","amounts");
            version=OrderFields.version(body.get("budgetVersion"));
            if(version!=db.queryForObject("SELECT COALESCE(MAX(version),0) FROM mes_ops_cost_budget WHERE workorder_id=?",
                    Long.class,id)) throw conflict("预估已有新版本，请刷新并核对最新七项金额");
            amounts=amounts(body.get("amounts"));
        } else if(add) {
            OrderFields.keys(body,"action","orderId","operationId","note","kind","units","unitPrice","replacesId","scopeVersion");
            if(!KINDS.contains(body.get("kind")) || "MATERIAL".equals(body.get("kind")))
                throw bad("材料实付请从材料齐套核实，其他费用请选择有效类别");
            units=decimal(body.get("units"),true);
            price=decimal(body.get("unitPrice"),false);
            if(body.containsKey("replacesId")) previous=OrderFields.version(body.get("replacesId"));
        } else {
            OrderFields.keys(body,"action","orderId","operationId","note","id","scopeVersion");
            previous=OrderFields.version(body.get("id"));
        }
        String previousKind=null;
        if(previous!=null) {
            List<String> prior=db.queryForList("SELECT kind FROM mes_ops_cost "+
                "WHERE id=? AND workorder_id=? AND void_at IS NULL FOR UPDATE",String.class,previous,id);
            if(prior.isEmpty()) throw conflict("本单费用已冲销、更正或不存在，请刷新核对");
            previousKind=prior.get(0);
        }
        String scope=scopeForWrite(body,scopeVersion(id,order),previousKind);
        Map<String,Object> basis=LEGACY_SCOPE.equals(scope)?Collections.emptyMap():order;
        try {
            db.update("INSERT INTO mes_ops_cost_operation(operation_id,workorder_id,action_name,request_hash,scope_version,"+
                "execution_revision,phase,sample_round,previous_cost_id,note,created_by,created_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,"+NOW+")",
                op,id,action,digest,scope,basis.get("revision"),basis.get("phase"),basis.get("sampleRound"),previous,note,actor);
        } catch(DuplicateKeyException collision) {
            // Different orders hold different flow locks and can race for the same operation ID.
            throw conflict(CONFLICT);
        }
        if(budget) {
            db.update("INSERT INTO mes_ops_cost_budget(workorder_id,version,operation_id,material_amount,labor_amount,"+
                "machine_amount,outsource_amount,scrap_amount,rework_amount,other_amount) VALUES(?,?,?,?,?,?,?,?,?,?)",
                id,version+1,op,amounts.get("MATERIAL"),amounts.get("LABOR"),amounts.get("MACHINE"),amounts.get("OUTSOURCE"),
                amounts.get("SCRAP"),amounts.get("REWORK"),amounts.get("OTHER"));
            return;
        }
        if(previous!=null && db.update("UPDATE mes_ops_cost SET void_at="+NOW+",void_reason=?,void_by=?,void_operation=? "+
                "WHERE id=? AND workorder_id=? AND void_at IS NULL",note,actor,op,previous,id)!=1)
            throw conflict("本单费用已变化，请刷新并核对原登记");
        if(add) db.update("INSERT INTO mes_ops_cost(workorder_id,kind,units,unit_price,note,created_by,created_at,operation_id,request_hash) "+
            "VALUES(?,?,?,?,?,?,"+NOW+",?,?)",id,body.get("kind"),units,price,note,actor,op,digest);
    }
}
