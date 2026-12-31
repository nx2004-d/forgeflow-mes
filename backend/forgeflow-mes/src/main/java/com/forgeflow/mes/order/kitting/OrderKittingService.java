package com.forgeflow.mes.order.kitting;

import com.forgeflow.common.exception.ServiceException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.*;

import static com.forgeflow.mes.order.OrderFields.*;

@Service
public class OrderKittingService {
    private final JdbcTemplate db;
    public OrderKittingService(JdbcTemplate db) { this.db = db; }

    // Match a single material and unit. This includes frozen stock and is never an allocation.
    private static final String STOCK = "(SELECT CASE WHEN COUNT(DISTINCT s.item_id)=1"
        + " AND COUNT(s.quantity_onhand)=COUNT(*) THEN CAST(SUM(CAST(s.quantity_onhand AS DECIMAL(14,2))) AS CHAR) END"
        + " FROM wm_material_stock s WHERE s.item_code=k.materialCode AND NULLIF(k.materialCode,'') IS NOT NULL"
        + " AND COALESCE(NULLIF(s.unit_name,''),s.unit_of_measure)=k.unit) AS ledgerQty";
    private static final String BOM = "SELECT CAST(line_id AS CHAR) AS bomLineId,item_name AS material,"
        + "NULLIF(item_code,'') AS materialCode,item_spc AS specification,"
        + "COALESCE(NULLIF(unit_name,''),unit_of_measure) AS unit,CAST(quantity AS CHAR) AS requiredQty"
        + " FROM pro_workorder_bom WHERE workorder_id=?";
    private static final String ITEM = "SELECT CAST(id AS CHAR) AS id,CAST(bom_line_id AS CHAR) AS bomLineId,"
        + "material,material_code AS materialCode,unit_name AS unit,CAST(required_qty AS CHAR) AS requiredQty,"
        + "CAST(confirmed_qty AS CHAR) AS confirmedQty,CAST(actual_cost AS CHAR) AS actualCost,"
        + "CAST(GREATEST(required_qty-confirmed_qty,0) AS CHAR) AS shortage,owner_name AS owner,"
        + "substitution_status AS substitutionStatus,substitute,substitute_code AS substituteCode,"
        + "old_scope AS oldScope,new_scope AS newScope,revision FROM mes_order_kitting WHERE workorder_id=?";

    static boolean readOnly(String status) {
        return "HISTORICAL_UNACTIVATED".equals(status) || "CANCELED".equals(status);
    }

    private boolean order(long orderId, boolean lock) {
        // Follow the flow action lock order when a cancellation can race this write.
        String suffix = lock ? " FOR UPDATE" : "";
        List<String> flows = db.queryForList("SELECT flow_status FROM badge_order_flow WHERE workorder_id=?"
            + suffix, String.class, orderId);
        List<String> orders = db.queryForList("SELECT status FROM pro_workorder WHERE workorder_id=?"
            + suffix, String.class, orderId);
        if (orders.isEmpty()) throw new ServiceException("工单不存在", 404);
        return readOnly(orders.get(0)) || (!flows.isEmpty() && readOnly(flows.get(0)));
    }

    @Transactional(readOnly=true)
    public Map<String,Object> read(long orderId) {
        return detail(orderId, order(orderId, false));
    }

    private Map<String,Object> detail(long orderId, boolean readOnly) {
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("readOnly", readOnly);
        result.put("items", db.queryForList("SELECT k.*," + STOCK + " FROM (" + ITEM + ") k ORDER BY CAST(k.id AS UNSIGNED)", orderId));
        result.put("bom", db.queryForList("SELECT k.*," + STOCK + " FROM (" + BOM + ") k ORDER BY CAST(k.bomLineId AS UNSIGNED)", orderId));
        result.put("events", db.queryForList("SELECT CAST(line_id AS CHAR) AS lineId,revision,action_code AS action,"
            + "evidence,actor_name AS actor,DATE_FORMAT(created_at,'%Y-%m-%dT%H:%i:%sZ') AS createdAt,"
            + "CAST(snapshot_json AS CHAR CHARACTER SET utf8mb4) AS snapshot FROM mes_order_kitting_event"
            + " WHERE workorder_id=? ORDER BY id DESC", orderId));
        return result;
    }

    static String field(Map<String,Object> body, String key, int limit, boolean optional) {
        Object value = body.get(key);
        String text = value instanceof String ? ((String)value).trim() : "";
        if (optional && (value == null || (value instanceof String && text.isEmpty()))) return null;
        if (text.isEmpty() || text.length() > limit || text.indexOf(0) >= 0 || text.codePoints().allMatch(Character::isSpaceChar))
            throw bad("请核对物料、责任人、批次和来源凭证，必填项不能为空或过长");
        return text;
    }

    static BigDecimal amount(Object value, boolean required, boolean cost) {
        if (cost && (value == null || "".equals(value))) return null;
        String text = Objects.toString(value, "");
        if (!text.matches(cost ? "[0-9]{1,12}(\\.[0-9]{1,2})?" : "[0-9]{1,12}(\\.[0-9]{1,4})?"))
            throw bad("请填写非负数，整数最多12位，数量最多4位小数，成本最多2位小数");
        BigDecimal number = new BigDecimal(text);
        if (required && number.signum() == 0) throw bad("需求量必须大于零");
        return number;
    }

    private static ServiceException changed() {
        return new ServiceException("物料或申请已变化，请刷新后核对", 409);
    }

    @Transactional
    public Map<String,Object> save(long orderId, Map<String,Object> body, long actor, String name) {
        String key = field(body,"requestId",64,false);
        if (!key.matches("[A-Za-z0-9_-]{8,64}")) throw bad("请提供有效请求编号");
        String action = field(body,"action",16,false);
        String evidence = field(body,"evidence",500,false);
        String digest = hash(body);
        boolean locked = order(orderId, true);
        List<String> prior = db.queryForList("SELECT request_hash FROM mes_order_kitting_event"
            + " WHERE workorder_id=? AND request_id=? AND actor_id=?", String.class,orderId,key,actor);
        if (!prior.isEmpty()) {
            if (!prior.get(0).equals(digest)) throw changed();
            return detail(orderId, locked);
        }
        if (locked) throw new ServiceException("历史未启用或已取消的工单仅供查看",409);
        long id;
        if ("create".equals(action)) {
            id = create(orderId,body);
        } else {
            id = version(body.get("id"));
            List<Map<String,Object>> current = db.queryForList(ITEM+" AND id=? AND revision=? FOR UPDATE",
                orderId,id,version(body.get("revision")));
            if (current.isEmpty()) throw changed();
            update(action,id,body,current.get(0));
        }
        Map<String,Object> after = db.queryForMap(ITEM+" AND id=?",orderId,id);
        db.update("INSERT INTO mes_order_kitting_event(workorder_id,line_id,revision,action_code,evidence,"
                + "actor_id,actor_name,created_at,request_id,request_hash,snapshot_json)"
                + " VALUES(?,?,?,?,?,?,?,UTC_TIMESTAMP(),?,?,?)",
            orderId,id,after.get("revision"),action,evidence,actor,name,key,digest,json(after));
        return detail(orderId, false);
    }

    private long create(long orderId, Map<String,Object> body) {
        keys(body,"action","requestId","evidence","material","materialCode","unit","owner","requiredQty","bomLineId");
        String material = field(body,"material",255,false);
        String code = field(body,"materialCode",64,true);
        String unit = field(body,"unit",64,false);
        Long bom = body.get("bomLineId") == null ? null : version(body.get("bomLineId"));
        if (bom != null) {
            List<Map<String,Object>> rows = db.queryForList(BOM+" AND line_id=? FOR UPDATE",orderId,bom);
            if (rows.isEmpty() || !material.equals(rows.get(0).get("material"))
                    || !Objects.equals(code,rows.get(0).get("materialCode")) || !unit.equals(rows.get(0).get("unit")))
                throw changed();
        }
        if (!db.queryForList("SELECT id FROM mes_order_kitting WHERE workorder_id=? AND "
                + "(bom_line_id=? OR (bom_line_id IS NULL AND material=? AND material_code <=> ? AND unit_name=?))",
                orderId,bom,material,code,unit).isEmpty())
            throw new ServiceException("该物料已登记，请核对现有需求",409);
        db.update("INSERT INTO mes_order_kitting(workorder_id,bom_line_id,material,material_code,unit_name,"
                + "owner_name,required_qty) VALUES(?,?,?,?,?,?,?)",
            orderId,bom,material,code,unit,field(body,"owner",64,false),amount(body.get("requiredQty"),true,false));
        return db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
    }

    static void checkState(String action, String status) {
        boolean decision = "approve".equals(action) || "reject".equals(action);
        if (decision != "PENDING".equals(status)) throw changed();
    }

    private void update(String action, long id, Map<String,Object> body, Map<String,Object> item) {
        checkState(action, (String)item.get("substitutionStatus"));
        switch (action) {
            case "revise":
                keys(body,"action","requestId","evidence","id","revision","owner","requiredQty");
                db.update("UPDATE mes_order_kitting SET owner_name=?,required_qty=?,revision=revision+1 WHERE id=?",
                    field(body,"owner",64,false),amount(body.get("requiredQty"),true,false),id);
                break;
            case "verify":
                keys(body,"action","requestId","evidence","id","revision","confirmedQty","actualCost");
                db.update("UPDATE mes_order_kitting SET confirmed_qty=?,actual_cost=?,revision=revision+1 WHERE id=?",
                    amount(body.get("confirmedQty"),false,false),amount(body.get("actualCost"),false,true),id);
                break;
            case "apply":
                keys(body,"action","requestId","evidence","id","revision","substitute","substituteCode","oldScope","newScope");
                String substitute = field(body,"substitute",255,false);
                String code = field(body,"substituteCode",64,true);
                if (substitute.equals(item.get("material")) && Objects.equals(code,item.get("materialCode")))
                    throw bad("替代物料与原物料相同，请核对名称及编号");
                db.update("UPDATE mes_order_kitting SET substitution_status='PENDING',substitute=?,"
                        + "substitute_code=?,old_scope=?,new_scope=?,revision=revision+1 WHERE id=?",
                    substitute,code,field(body,"oldScope",255,false),field(body,"newScope",255,false),id);
                break;
            case "approve":
                keys(body,"action","requestId","evidence","id","revision");
                db.update("UPDATE mes_order_kitting SET substitution_status='APPROVED',material=substitute,"
                    + "material_code=substitute_code,confirmed_qty=NULL,actual_cost=NULL,revision=revision+1 WHERE id=?",id);
                break;
            case "reject":
                keys(body,"action","requestId","evidence","id","revision");
                db.update("UPDATE mes_order_kitting SET substitution_status='REJECTED',revision=revision+1 WHERE id=?",id);
                break;
            default: throw bad("不支持的物料操作");
        }
    }
}
