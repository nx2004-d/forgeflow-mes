package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import org.junit.Assume;
import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static org.junit.Assert.*;

public class OperationsControllerMysqlTest {
    private static void login(long id) {
        SysUser user = new SysUser();
        user.setUserId(id);
        user.setUserName("operations-fixture");
        LoginUser principal = new LoginUser(id, 1L, user, Collections.singleton("*:*:*"));
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(principal, null, Collections.emptyList()));
    }

    private static Map<String, Object> request(String action, Object... fields) {
        Map<String, Object> body = new HashMap<>();
        body.put("action", action);
        body.put("operationId", UUID.randomUUID().toString());
        body.put("note", "fixture");
        for (int i = 0; i < fields.length; i += 2) body.put((String) fields[i], fields[i + 1]);
        return body;
    }

    @Test public void maintenanceReservesCapacityUntilVoidedAndCostIsRecordedOnce() {
        String url = System.getenv("FORGEFLOW_PACKAGING_HANDOFF_TEST_URL");
        Assume.assumeTrue("Requires local disposable MySQL", url != null);
        assertTrue(url.matches("jdbc:mysql://127[.]0[.]0[.]1:[0-9]+/forgeflow_test([?].+)?"));
        DriverManagerDataSource source = new DriverManagerDataSource(url,
            System.getenv("FORGEFLOW_PACKAGING_HANDOFF_TEST_USER"), System.getenv("FORGEFLOW_PACKAGING_HANDOFF_TEST_PASSWORD"));
        JdbcTemplate db = new JdbcTemplate(source);
        OperationsController controller = new OperationsController(db,new OrderAccess(db,null),new OperationsInsightService(db));
        TransactionTemplate tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        String code = UUID.randomUUID().toString();
        try {
            tx.execute(status -> {
                status.setRollbackOnly();
                assertEquals("forgeflow_test", db.queryForObject("SELECT DATABASE()", String.class));
                // Shadow only the order fixture. Exercise the actual migrated operations tables, then roll back.
                db.execute("CREATE TEMPORARY TABLE pro_workorder(workorder_id BIGINT PRIMARY KEY,status VARCHAR(32),"
                    + "quantity_specified INT,quantity INT,serial_no VARCHAR(64))");
                db.execute("CREATE TEMPORARY TABLE badge_order_flow(flow_id BIGINT PRIMARY KEY,workorder_id BIGINT,"
                    + "flow_status VARCHAR(32),version BIGINT,template_version VARCHAR(32))");
                db.execute("CREATE TEMPORARY TABLE badge_order_stage(stage_id BIGINT PRIMARY KEY,flow_id BIGINT,"
                    + "workorder_id BIGINT,seq_no INT,attempt_no INT,stage_status VARCHAR(32),workshop_id BIGINT,"
                    + "workshop_code_snapshot VARCHAR(64),workshop_name_snapshot VARCHAR(64),completed_at DATETIME,"
                    + "handed_off_at DATETIME,received_at DATETIME,received_by BIGINT)");
                db.execute("CREATE TEMPORARY TABLE md_workshop(workshop_id BIGINT PRIMARY KEY,enable_flag CHAR(1))");
                db.update("INSERT INTO md_workshop VALUES(401,'Y')");
                long order = ThreadLocalRandom.current().nextLong(800000000000L, 900000000000L);
                db.update("INSERT INTO pro_workorder VALUES(?,'CONFIRMED',1,10,'FIXTURE')", order);
                db.update("INSERT INTO badge_order_flow VALUES(201,?,'ACTIVE',1,'multi-v1')", order);
                db.update("INSERT INTO badge_order_stage VALUES(301,201,?,1,1,'WAIT_RECEIVE',401,'FORGEFLOW-N016','送印',NULL,NULL,NULL,NULL)", order);
                Map<String, Object> machine = request("resource", "code", code, "name", "Fixture", "owner", "Tester", "capacity", 60);
                login(2L);
                assertEquals(Integer.valueOf(403), assertThrows(ServiceException.class, () -> controller.record(machine)).getCode());
                login(1L);
                controller.record(machine);
                controller.record(machine);
                Long resource = db.queryForObject("SELECT id FROM mes_ops_resource WHERE code=?", Long.class, code);
                String day = LocalDate.now(ZoneId.of("Asia/Shanghai")).plusDays(1).toString();
                Map<String, Object> maintenance = request("maintenance", "resourceId", resource, "minutes", 20, "day", day);
                controller.record(maintenance);
                controller.record(maintenance);
                Long booking = db.queryForObject("SELECT id FROM mes_ops_booking WHERE resource_id=? AND workorder_id IS NULL",
                    Long.class, resource);
                Map<String, Object> plan = request("plan", "resourceId", resource, "day", day, "minutes", 41,
                    "stageId", 301, "attempt", 1, "quantity", 10, "orderId", order,"confirmed",true,"expectedVersion",1,"revision",0);
                ServiceException full = assertThrows(ServiceException.class, () -> controller.record(plan));
                assertEquals(Integer.valueOf(409), full.getCode());
                assertTrue(full.getMessage().contains("产能不足"));
                Map<String, Object> cancel = request("voidPlan", "id", booking);
                controller.record(cancel);
                controller.record(cancel);
                controller.record(plan);
                controller.record(plan);
                assertEquals(Integer.valueOf(41), db.queryForObject("SELECT SUM(minutes_used) FROM mes_ops_booking"
                    + " WHERE resource_id=? AND work_day=? AND void_at IS NULL", Integer.class, resource, day));
                assertEquals(Integer.valueOf(2), db.queryForObject("SELECT COUNT(*) FROM mes_ops_booking WHERE resource_id=?",
                    Integer.class, resource));
                // All these requests use the same order and stage. Only the effective, non-void balance counts.
                Map<String,Object> split=request("plan","resourceId",resource,"day",day,"minutes",5,"quantity",6,
                    "stageId",301,"attempt",1,"orderId",order,"confirmed",true,"expectedVersion",1,"revision",0);
                assertEquals(Integer.valueOf(409),assertThrows(ServiceException.class,()->controller.record(split)).getCode());
                Long planned=db.queryForObject("SELECT id FROM mes_ops_booking WHERE operation_id=?",Long.class,plan.get("operationId"));
                db.update("UPDATE mes_ops_booking_scope SET revision=2 WHERE booking_id=?",planned);
                controller.record(split);
                controller.record(split);
                assertEquals(Integer.valueOf(46),db.queryForObject("SELECT SUM(minutes_used) FROM mes_ops_booking "+
                    "WHERE resource_id=? AND work_day=? AND void_at IS NULL",Integer.class,resource,day));
                db.update("UPDATE mes_ops_booking_scope SET revision=NULL WHERE booking_id=?",planned);
                db.update("UPDATE mes_ops_booking SET work_day=DATE_SUB("+WorkshopTime.TODAY+",INTERVAL 1 DAY) WHERE id=?",planned);
                Map<String,Object> balance=new HashMap<>(split);
                balance.put("operationId",UUID.randomUUID().toString());
                balance.put("quantity",5);
                assertEquals(Integer.valueOf(409),assertThrows(ServiceException.class,()->controller.record(balance)).getCode());
                balance.put("quantity",4);
                controller.record(balance);
                controller.record(balance);
                assertEquals(Integer.valueOf(10),db.queryForObject("SELECT SUM(quantity) FROM mes_ops_booking WHERE "+
                    "resource_id=? AND work_day=? AND void_at IS NULL",Integer.class,resource,day));
                Map<String, Object> cost = request("cost", "orderId", order, "kind", "LABOR", "units", "1.25", "unitPrice", "10.02");
                controller.record(cost);
                controller.record(cost);
                cost.put("units", "2");
                assertEquals(Integer.valueOf(409), assertThrows(ServiceException.class, () -> controller.record(cost)).getCode());
                assertEquals("12.53", db.queryForObject("SELECT CAST(ROUND(units*unit_price,2) AS CHAR)"
                    + " FROM mes_ops_cost WHERE operation_id=?", String.class, cost.get("operationId")));
                return null;
            });
            assertEquals(Integer.valueOf(0), db.queryForObject("SELECT COUNT(*) FROM mes_ops_resource WHERE code=?", Integer.class, code));
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
