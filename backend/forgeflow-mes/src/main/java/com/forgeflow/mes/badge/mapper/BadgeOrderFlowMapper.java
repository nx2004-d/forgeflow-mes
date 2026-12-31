package com.forgeflow.mes.badge.mapper;

import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.badge.domain.BadgeFlowOrder;
import com.forgeflow.mes.badge.domain.BadgeFlowOrder.Stage;
import org.springframework.jdbc.core.BeanPropertyRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;
import java.sql.PreparedStatement;
import java.sql.Statement;
import com.forgeflow.mes.order.BusinessDateRange;
import com.forgeflow.mes.order.OrderListStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** JDBC mapper shares the application's DataSource transaction with existing MyBatis mappers. */
@Repository
public class BadgeOrderFlowMapper {
    public static final String ARTWORK_STAGE_CODE = "FORGEFLOW-N001";
    public static final String MOULD_PHOTO_STAGE_CODE = "FORGEFLOW-N002";
    private final JdbcTemplate jdbc;
    private static final String ORDER_COLUMNS =
        "SELECT f.*, w.workorder_code AS order_no, COALESCE(w.quantity_specified,0) AS quantity_specified, " +
        "q.target_stage_id AS pending_rework_stage_id, r.return_stage_id";
    private static final String ORDER_FROM =
        " FROM badge_order_flow f " +
        "JOIN pro_workorder w ON w.workorder_id=f.workorder_id " +
        "LEFT JOIN mes_order_route r ON r.workorder_id=f.workorder_id AND f.flow_status='ON_HOLD' " +
        "LEFT JOIN mes_route_request q ON q.pending_key=r.workorder_id AND q.kind='REWORK' AND q.stage_id=f.current_stage_id ";
    private static final String SELECT_ORDER = ORDER_COLUMNS + ORDER_FROM;
    private static final String SELECT_BOARD = ORDER_COLUMNS + ", " + OrderListStatus.DUE_IN_DAYS + " AS due_in_days" + ORDER_FROM;
    public BadgeOrderFlowMapper(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public void lockNumberRule() {
        List<Long> ids = jdbc.queryForList(
            "SELECT rule_id FROM sys_auto_code_rule WHERE rule_code='WORKORDER_CODE' ORDER BY rule_id", Long.class);
        if (ids.size() != 1) throw new com.forgeflow.common.exception.ServiceException("WORKORDER_CODE 规则必须存在且唯一");
        // Primary-key locking avoids locking unrelated rules during an unindexed scan.
        List<Long> locked = jdbc.queryForList(
            "SELECT rule_id FROM sys_auto_code_rule WHERE rule_id=? AND rule_code='WORKORDER_CODE' FOR UPDATE",
            Long.class, ids.get(0));
        if (locked.size() != 1) throw new com.forgeflow.common.exception.ServiceException("编号规则已改变，请重试",409);
    }
    public BadgeFlowOrder byOperation(String operation) {
        return first(jdbc.query(SELECT_ORDER + "WHERE f.create_operation_id=?",
            new BeanPropertyRowMapper<>(BadgeFlowOrder.class), operation));
    }
    public BadgeFlowOrder byOrder(Long id) {
        return first(jdbc.query(SELECT_ORDER + "WHERE f.workorder_id=?",
            new BeanPropertyRowMapper<>(BadgeFlowOrder.class), id));
    }
    public List<Stage> stages(Long flowId) {
        return jdbc.query("SELECT * FROM badge_order_stage WHERE flow_id=? AND seq_no>0 ORDER BY seq_no",
            new BeanPropertyRowMapper<>(Stage.class), flowId);
    }
    public List<Map<String, Object>> departments() {
        return jdbc.queryForList("SELECT workshop_id, workshop_code, workshop_name FROM md_workshop WHERE enable_flag='Y' " +
            "AND (workshop_code IN (?,?) OR (COALESCE(attr1,'') NOT IN ('RETIRED_FLOW','ROUTE_ONLY') " +
            "AND workshop_name NOT IN ('待接单','黑白稿','圆模比对','圆模对比'))) " +
            "ORDER BY CASE workshop_code WHEN ? THEN 0 WHEN ? THEN 1 ELSE 2 END, " +
            "CASE WHEN attr3 IS NULL OR attr3<=0 THEN 9223372036854775807 ELSE attr3 END, workshop_id",
            ARTWORK_STAGE_CODE, MOULD_PHOTO_STAGE_CODE, ARTWORK_STAGE_CODE, MOULD_PHOTO_STAGE_CODE);
    }
    public boolean validPlaceholder() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM md_item WHERE item_id=10022 AND item_code='CUSTOM-ORDER' " +
            "AND unit_of_measure='PCS' AND enable_flag='Y'", Integer.class) == 1;
    }
    public boolean codeExists(String code) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM pro_workorder WHERE workorder_code=?", Integer.class, code) != 0;
    }
    public Long insertOrder(String code, String operator) {
        return insertOrder(code,operator,null);
    }
    public Long insertOrder(String code, String operator, Long fixedSerial) {
        Long id = insert("INSERT INTO pro_workorder(workorder_code,workorder_name,order_source,product_id,product_code," +
            "product_name,unit_of_measure,unit_name,quantity,request_date,parent_id,ancestors,status,workorder_type,create_by,create_time,serial_no,serial_origin) " +
            "VALUES (?,?,'ORDER',10022,'CUSTOM-ORDER','Custom Order','PCS','个',0,NULL,0,'0','CONFIRMED','SELF',?,NOW(),?,?)",
            code, "订单 " + code, operator, fixedSerial, fixedSerial==null ? null : "PRODUCTION");
        if (fixedSerial==null) new com.forgeflow.mes.order.OrderSerialSequence(jdbc).assign(id);
        return id;
    }
    public Long matchingSerial(com.forgeflow.mes.order.ExecutionPlan plan) {
        return plan.existing(jdbc);
    }
    public void holdForReview(long flow) {
        jdbc.update("UPDATE badge_order_stage SET stage_status='BLOCKED',handed_off_at=NULL WHERE flow_id=?",flow);
        jdbc.update("UPDATE badge_order_flow SET flow_status='PENDING_REVIEW',current_stage_id=NULL,template_version='explicit-v1' WHERE flow_id=?",flow);
    }
    public String createRequestHash(Long order) {
        return jdbc.queryForObject("SELECT create_request_hash FROM badge_order_flow WHERE workorder_id=?",String.class,order);
    }
    public void setCreateRequestHash(Long order,String hash) {
        jdbc.update("UPDATE badge_order_flow SET create_request_hash=? WHERE workorder_id=?",hash,order);
    }
    public Long insertFlow(Long order, String qr, String operation, Long user) {
        return insert("INSERT INTO badge_order_flow(workorder_id,flow_status,qr_payload,create_operation_id,created_by," +
            "version,created_at,started_at,updated_at) VALUES (?,'ACTIVE',?,?,?,0,NOW(),NOW(),NOW())", order, qr, operation, user);
    }
    public Long insertStage(Long flow, Long order, int seq, Map<String,Object> department) {
        return insert("INSERT INTO badge_order_stage(flow_id,workorder_id,seq_no,workshop_id,workshop_code_snapshot," +
            "workshop_name_snapshot,stage_status,handed_off_at,updated_at) VALUES (?,?,?,?,?,?,?,IF(?=1,NOW(),NULL),NOW())",
            flow, order, seq, department.get("workshop_id"), department.get("workshop_code"),
            department.get("workshop_name"), seq == 1 ? "WAIT_RECEIVE" : "BLOCKED", seq);
    }
    public void setInitialStage(Long flow, Long stage) {
        jdbc.update("UPDATE badge_order_flow SET current_stage_id=? WHERE flow_id=? AND current_stage_id IS NULL", stage, flow);
    }
    public void event(Long flow, Long order, Long stage, String type, String state, String operation, Long actor) {
        jdbc.update("INSERT INTO badge_order_flow_event(flow_id,workorder_id,stage_id,event_type,attempt_no,to_status," +
            "operation_id,actor_user_id,source,created_at) VALUES (?,?,?,?,COALESCE((SELECT attempt_no FROM badge_order_stage WHERE stage_id=?),1),?,?,?,'SYSTEM',NOW())",
            flow, order, stage, type, stage, state, operation, actor);
    }
    public List<Map<String,Object>> timeline(Long order) {
        return jdbc.queryForList("SELECT e.event_id AS eventId,e.event_type AS eventType,e.stage_id AS stageId,s.workshop_name_snapshot AS stageName," +
            "e.attempt_no AS attemptNo,e.from_status AS fromStatus,e.to_status AS toStatus,e.actor_user_id AS actorUserId," +
            "e.actor_workshop_id AS actorWorkshopId,e.remark,e.operation_id AS operationId,e.source,e.created_at AS createdAt FROM badge_order_flow_event e LEFT JOIN badge_order_stage s ON s.stage_id=e.stage_id WHERE e.workorder_id=? ORDER BY e.event_id", order);
    }
    private static final String QUEUE_SCOPE =
        // Explicit orders use a material-, assignee- and lot-filtered queue. Department alone is insufficient.
        " WHERE COALESCE(f.template_version,'')<>'explicit-v1' AND EXISTS (SELECT 1 FROM badge_order_stage s JOIN md_workshop m ON m.workshop_id=s.workshop_id " +
        "WHERE s.flow_id=f.flow_id AND s.seq_no>0 AND s.stage_status IN ('WAIT_RECEIVE','IN_PROGRESS') AND m.enable_flag='Y' " +
        "AND (? OR EXISTS (SELECT 1 FROM badge_user_department d WHERE d.workshop_id=s.workshop_id AND d.user_id=?))) ";

    private static final String CUSTOMER_ORDER_SCOPE = " WHERE NOT EXISTS (SELECT 1 FROM mes_partial_rework_batch b"
        + " WHERE b.workorder_id=f.workorder_id AND b.parent_order_id IS NOT NULL) ";

    public List<BadgeFlowOrder> page(Long user, boolean queue, int offset, int limit) {
        String sql = SELECT_ORDER + (queue ? QUEUE_SCOPE : CUSTOMER_ORDER_SCOPE) + "ORDER BY f.flow_id DESC LIMIT ? OFFSET ?";
        return queue ? jdbc.query(sql, new BeanPropertyRowMapper<>(BadgeFlowOrder.class), SecurityUtils.isAdmin(user), user, limit, offset)
            : jdbc.query(sql, new BeanPropertyRowMapper<>(BadgeFlowOrder.class), limit, offset);
    }
    public long count(Long user, boolean queue) {
        return queue ? jdbc.queryForObject("SELECT COUNT(*) FROM badge_order_flow f" + QUEUE_SCOPE, Long.class, SecurityUtils.isAdmin(user), user)
            : jdbc.queryForObject("SELECT COUNT(*) FROM badge_order_flow f" + CUSTOMER_ORDER_SCOPE, Long.class);
    }
    private String boardFilter(String search, BusinessDateRange range, String displayStatus, List<Object> params) {
        String where=CUSTOMER_ORDER_SCOPE;
        if(!search.isEmpty()) {
            String pattern="%"+search.replace("!","!!").replace("%","!%").replace("_","!_")+"%";
            where+=" AND (CAST(w.serial_no AS CHAR) LIKE ? ESCAPE '!' OR w.workorder_code LIKE ? ESCAPE '!') ";
            params.add(pattern);
            params.add(pattern);
        }
        return where+range.dates("w.order_date",params)+OrderListStatus.filter(displayStatus,params);
    }
    public List<BadgeFlowOrder> boardPage(String search, BusinessDateRange range, String displayStatus, int offset, int limit) {
        List<Object> params=new ArrayList<>();
        String where=boardFilter(search,range,displayStatus,params);
        params.add(limit);
        params.add(offset);
        return jdbc.query(SELECT_BOARD+where+" ORDER BY f.flow_id DESC LIMIT ? OFFSET ?",
            new BeanPropertyRowMapper<>(BadgeFlowOrder.class),params.toArray());
    }
    public long boardCount(String search, BusinessDateRange range, String displayStatus) {
        List<Object> params=new ArrayList<>();
        String where=boardFilter(search,range,displayStatus,params);
        return jdbc.queryForObject("SELECT COUNT(*) FROM badge_order_flow f"
            +" JOIN pro_workorder w ON w.workorder_id=f.workorder_id"+where,Long.class,params.toArray());
    }
    public boolean assigned(Long order, Long user) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM badge_order_stage s JOIN badge_user_department d ON d.workshop_id=s.workshop_id " +
            "JOIN md_workshop m ON m.workshop_id=s.workshop_id JOIN badge_order_flow f ON f.flow_id=s.flow_id "+
            "WHERE s.workorder_id=? AND s.seq_no>0 AND d.user_id=? AND m.enable_flag='Y' AND COALESCE(f.template_version,'')<>'explicit-v1'",
            Integer.class, order, user) > 0;
    }
    public boolean isHistorical(Long id) { return id!=null && jdbc.queryForObject("SELECT COUNT(*) FROM history_order_source WHERE workorder_id=?",Integer.class,id)>0; }
    /** Lock the same flow used by route approval before the legacy editing endpoint checks batch membership. */
    public void requireUnsplitOrderForEdit(Long id) {
        if(id==null) return;
        jdbc.queryForList("SELECT flow_id FROM badge_order_flow WHERE workorder_id=? FOR UPDATE",Long.class,id);
        if(!jdbc.queryForList("SELECT workorder_id FROM mes_partial_rework_batch WHERE workorder_id=?",Long.class,id).isEmpty())
            throw new com.forgeflow.common.exception.ServiceException("部分返工订单及批次请通过原订单管理资料",409);
    }
    public void requireLegacyOrder(Long id) {
        if (isHistorical(id))
            throw new com.forgeflow.common.exception.ServiceException("历史导入订单需使用授权订单接口，旧接口不可访问或修改",409);
        if (id != null && jdbc.queryForObject("SELECT COUNT(*) FROM badge_order_flow WHERE workorder_id=?", Integer.class, id) > 0)
            throw new com.forgeflow.common.exception.ServiceException("该订单使用新流转流程，旧接口不可修改、报工或删除", 409);
    }
    private BadgeFlowOrder first(List<BadgeFlowOrder> rows) { return rows.isEmpty() ? null : rows.get(0); }
    private Long insert(String sql, Object... values) {
        KeyHolder key = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            for (int i=0;i<values.length;i++) ps.setObject(i+1,values[i]);
            return ps;
        }, key);
        return key.getKey().longValue();
    }
}
