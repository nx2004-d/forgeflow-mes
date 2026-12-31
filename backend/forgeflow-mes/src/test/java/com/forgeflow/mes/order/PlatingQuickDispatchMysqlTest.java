package com.forgeflow.mes.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.core.redis.RedisCache;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.order.quality.QualityChallenge;
import com.forgeflow.mes.order.quality.QualityService;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

/** Each request owns its transaction. Assertions read committed state on a new JDBC connection. */
public class PlatingQuickDispatchMysqlTest {
    private final String operation = UUID.randomUUID().toString();
    private final String batch = "QC-" + operation;
    private final long operator = 820000000L + Integer.toUnsignedLong(UUID.randomUUID().hashCode());
    private JdbcTemplate jdbc;
    private TransactionTemplate tx;
    private PlatingMobileController controller;
    private StageExceptionService exceptions;
    private long order, stamping, plating, stampingShop, platingShop;
    private boolean ready;

    @Before public void setUp() {
        String url = System.getenv("FORGEFLOW_PLATING_TASK_TEST_URL");
        Assume.assumeTrue("Requires disposable loopback MySQL with the clean-install schema", url != null);
        assertTrue("Only a loopback forgeflow_test schema is allowed",
            url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/forgeflow_test\\?.+"));
        DriverManagerDataSource ds = new DriverManagerDataSource(url,
            System.getenv("FORGEFLOW_PLATING_TASK_TEST_USER"), System.getenv("FORGEFLOW_PLATING_TASK_TEST_PASSWORD"));
        DataSourceTransactionManager manager = new DataSourceTransactionManager(ds);
        jdbc = new JdbcTemplate(ds);
        tx = new TransactionTemplate(manager);
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        exceptions = new StageExceptionService(jdbc);
        PlatingMobileService mobile = new PlatingMobileService(jdbc, null, exceptions);
        PlatingService service = new PlatingService(jdbc, manager, null, null, mapper, new CoatingService(jdbc));
        ReflectionTestUtils.setField(service, "stageExceptions", exceptions);
        service.enableMobile(mobile);
        controller = new PlatingMobileController(mobile, new PlatingRequestService(jdbc, mapper, manager), service);
        tx.executeWithoutResult(status -> seedOrder());
        ready = true;
        SysUser user = new SysUser();
        user.setUserId(operator);
        user.setUserName("quick-dispatch-fixture");
        LoginUser login = new LoginUser(operator, 1L, user, Collections.singleton("mes:plating:work"));
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(login, null, Collections.emptyList()));
    }

    private long insert(String sql, Object... args) {
        assertEquals(1, jdbc.update(sql, args));
        return number("SELECT LAST_INSERT_ID()");
    }

    private long number(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }

    private void seedOrder() {
        String code = "QD-" + operation;
        order = insert("INSERT INTO pro_workorder(workorder_code,workorder_name,order_source,product_id,product_code,"
            + "product_name,unit_of_measure,quantity,ancestors,serial_no,plating_requirements,business_order_type)"
            + " VALUES (?,?,'SELF',0,'FIXTURE','Synthetic order','EA',120,'0',?,'金色','大货')",
            code, code, 710000000000L + operator);
        long flow = insert("INSERT INTO badge_order_flow(workorder_id,flow_status,template_version,qr_payload,"
            + "create_operation_id,created_by,version,created_at,updated_at) VALUES (?,'ACTIVE','multi-v1',?,UUID(),?,7,NOW(),NOW())",
            order, code, operator);
        stampingShop = insert("INSERT INTO md_workshop(workshop_code,workshop_name) VALUES ('FORGEFLOW-N005','冲压品检')");
        platingShop = insert("INSERT INTO md_workshop(workshop_code,workshop_name) VALUES ('FORGEFLOW-N008','电镀前')");
        jdbc.update("INSERT INTO badge_user_department(user_id,workshop_id) VALUES (?,?)", operator, platingShop);
        String stage = "INSERT INTO badge_order_stage(workorder_id,flow_id,seq_no,workshop_id,workshop_code_snapshot,"
            + "workshop_name_snapshot,stage_status,updated_at) VALUES (?,?,?,?,?,?,?,NOW())";
        stamping = insert(stage, order, flow, 1, stampingShop, "FORGEFLOW-N005", "冲压品检", "IN_PROGRESS");
        plating = insert(stage, order, flow, 2, platingShop, "FORGEFLOW-N008", "电镀前", "WAIT_RECEIVE");
        jdbc.update("UPDATE badge_order_flow SET current_stage_id=? WHERE flow_id=?", stamping, flow);
        jdbc.update("INSERT INTO mes_stamping_order(workorder_id,iron_quantity) VALUES (?,120)", order);
        jdbc.update("INSERT INTO mes_stamping_batch(workorder_id,stage_id,attempt_no,batch_no,expected_quantity,"
            + "actual_quantity,photo_pass,quantity_pass,reason,shortage_quantity,reviewed_by,next_stage_id)"
            + " VALUES (?,?,1,?,80,80,1,1,'',0,?,?)", order, stamping, batch, operator, plating);
        jdbc.update("INSERT INTO mes_stage_exception_trial(workorder_id) VALUES (?)", order);
        jdbc.update("INSERT INTO mes_quality_policy(workorder_id,start_after,enabled,strict_photos,modes,actor)"
            + " VALUES (?,0,0,0,JSON_OBJECT(),?)", order, operator);
    }

    @After public void cleanUp() {
        SecurityContextHolder.clearContext();
        if (!ready) return;
        tx.executeWithoutResult(status -> {
            jdbc.update("DELETE n FROM mes_stage_exception_native_receipt n JOIN mes_stage_exception_case c"
                + " ON c.case_id=n.case_id WHERE c.workorder_id=?", order);
            jdbc.update("DELETE FROM mes_quality_check WHERE stage_id=?", plating);
            jdbc.update("DELETE e FROM mes_plating_event e JOIN mes_plating_dispatch d"
                + " ON d.dispatch_id=e.dispatch_id WHERE d.operation_id=?", operation);
            jdbc.update("DELETE FROM mes_plating_dispatch_line WHERE workorder_id=?", order);
            jdbc.update("DELETE FROM mes_plating_dispatch WHERE operation_id=?", operation);
            jdbc.update("DELETE FROM mes_plating_operation WHERE operation_id=?", operation);
            jdbc.update("DELETE FROM mes_plating_request WHERE request_id=?", operation);
            for (String table : new String[]{"mes_quality_policy", "mes_stage_exception_case", "mes_stage_exception_trial",
                    "mes_plating_intake", "mes_stamping_batch", "mes_stamping_order", "badge_order_flow_event",
                    "badge_order_stage", "badge_order_flow", "pro_workorder"}) {
                jdbc.update("DELETE FROM " + table + " WHERE workorder_id=?", order);
            }
            jdbc.update("DELETE FROM badge_user_department WHERE user_id=? AND workshop_id=?", operator, platingShop);
            jdbc.update("DELETE FROM md_workshop WHERE workshop_id IN (?,?)", stampingShop, platingShop);
        });
    }

    private PlatingMobileService.QuickDispatch request(long sent) {
        PlatingMobileService.QuickDispatch in = new PlatingMobileService.QuickDispatch();
        in.operationId = operation;
        in.workorderId = order;
        in.stageId = plating;
        in.stageVersion = 7L;
        in.attemptNo = 1;
        in.stageKey = "BEFORE";
        in.sourceBatch = batch;
        in.supplierName = "测试电镀厂";
        in.platingColor = "金色";
        in.batchKind = "BULK";
        in.sentAt = "2026-12-19T09:00";
        in.quantity = 80L;
        in.sentQuantity = sent;
        return in;
    }

    private Map<?,?> send(long sent) {
        AjaxResult result = controller.quickDispatch(operation, request(sent));
        assertEquals(200, result.get("code"));
        Map<?,?> data = (Map<?,?>) result.get("data");
        assertEquals(80L, ((Number) data.get("acceptedQuantity")).longValue());
        assertEquals(sent, ((Number) data.get("sentQuantity")).longValue());
        assertEquals(80L - sent, ((Number) data.get("remainingQuantity")).longValue());
        return data;
    }

    private ServiceException rejected(int code, PlatingMobileService.QuickDispatch in) {
        ServiceException error = assertThrows(ServiceException.class, () -> controller.quickDispatch(operation, in));
        assertEquals(error.getMessage(), Integer.valueOf(code), error.getCode());
        return error;
    }

    private void assertNoReceipt() {
        assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
        assertEquals(7L, number("SELECT version FROM badge_order_flow WHERE workorder_id=?", order));
        assertEquals(1L, number("SELECT COUNT(*) FROM badge_order_stage WHERE stage_id=? AND stage_status='WAIT_RECEIVE'"
            + " AND received_at IS NULL AND received_by IS NULL", plating));
        assertEquals(0L, number("SELECT COUNT(*) FROM badge_order_flow_event WHERE workorder_id=?", order));
        assertEquals(0L, number("SELECT COUNT(*) FROM mes_plating_intake WHERE workorder_id=?", order));
        assertEquals(0L, number("SELECT COUNT(*) FROM mes_plating_dispatch_line WHERE workorder_id=?", order));
        assertEquals(0L, number("SELECT COUNT(*) FROM mes_plating_dispatch WHERE operation_id=?", operation));
        assertEquals(0L, number("SELECT COUNT(*) FROM mes_plating_operation WHERE operation_id=?", operation));
        assertEquals(0L, number("SELECT COUNT(*) FROM mes_plating_request WHERE request_id=?", operation));
    }

    @Test public void sendsOnlyReleasedStampingLotOnceAndChecksDepartmentOnReplay() {
        Map<?,?> first = send(80);
        Map<?,?> replay = send(80);
        long id = ((Number) first.get("dispatchId")).longValue();
        assertEquals(id, ((Number) replay.get("dispatchId")).longValue());
        assertEquals(first.get("dispatchNo"), replay.get("dispatchNo"));
        assertEquals(8L, number("SELECT version FROM badge_order_flow WHERE workorder_id=?", order));
        assertEquals(1L, number("SELECT COUNT(*) FROM badge_order_stage WHERE stage_id=? AND stage_status='IN_PROGRESS'"
            + " AND received_by=? AND received_at IS NOT NULL", plating, operator));
        assertEquals(1L, number("SELECT COUNT(*) FROM badge_order_flow_event WHERE workorder_id=?", order));
        assertEquals(1L, number("SELECT COUNT(*) FROM mes_plating_intake WHERE workorder_id=? AND decision='ACCEPT'"
            + " AND source_batch=? AND quantity=80", order, batch));
        assertEquals(1L, number("SELECT COUNT(*) FROM mes_plating_dispatch_line l JOIN mes_plating_dispatch d"
            + " ON d.dispatch_id=l.dispatch_id WHERE d.dispatch_id=? AND d.dispatch_no=? AND l.workorder_id=?"
            + " AND l.stage_version=8 AND l.source_batch=? AND l.sent_quantity=80", id, first.get("dispatchNo"), order, batch));
        assertEquals(1L, number("SELECT COUNT(*) FROM mes_plating_dispatch_line l JOIN mes_stamping_batch b"
            + " ON b.batch_id=l.source_batch_id WHERE l.workorder_id=? AND l.source_batch_kind='STAMPING_BATCH'"
            + " AND l.outbound_seq=1 AND b.batch_no=?", order, batch));
        // Normal stamping receipts are tracked by the source catalog. Only exception sources
        // require the additional native exception receipt record.
        assertEquals(0L, number("SELECT COUNT(*) FROM mes_stage_exception_native_receipt n JOIN mes_stage_exception_case c"
            + " ON c.case_id=n.case_id WHERE c.workorder_id=? AND n.native_type='PLATING_INPUT' AND c.reference=?", order, batch));
        assertEquals(1L, number("SELECT COUNT(*) FROM mes_plating_request WHERE request_id=?"
            + " AND request_route='mobile/intake-dispatch' AND receipt_json IS NOT NULL", operation));
        assertTrue(PlatingMobileQueries.inputs(jdbc, order).isEmpty());
        rejected(409, request(79));
        jdbc.update("DELETE FROM badge_user_department WHERE user_id=? AND workshop_id=?", operator, platingShop);
        rejected(403, request(80));
    }

    @Test public void acceptsWholeLotAndKeepsUnsentBalanceReadyForDispatch() {
        send(50);
        assertEquals(80L, number("SELECT quantity FROM mes_plating_intake WHERE workorder_id=?", order));
        assertEquals(50L, number("SELECT sent_quantity FROM mes_plating_dispatch_line WHERE workorder_id=?", order));
        List<Map<String,Object>> tasks = PlatingMobileQueries.inputs(jdbc, order);
        assertEquals(1, tasks.size());
        assertEquals("SEND", tasks.get(0).get("lane"));
        assertEquals(batch, tasks.get(0).get("sourceBatch"));
        assertEquals(30L, ((Number) tasks.get(0).get("quantity")).longValue());
    }

    @Test public void omittedColorUsesOrderDefaultAndPersistsSourceIdentity() {
        PlatingMobileService.QuickDispatch in = request(80);
        in.platingColor = null;
        assertEquals(200, controller.quickDispatch(operation, in).get("code"));
        assertEquals("金色", jdbc.queryForObject("SELECT plating_color FROM mes_plating_dispatch_line WHERE workorder_id=?",
            String.class, order));
        assertEquals(1L, number("SELECT COUNT(*) FROM mes_plating_dispatch_line l JOIN mes_stamping_batch b"
            + " ON b.batch_id=l.source_batch_id WHERE l.workorder_id=? AND l.source_batch_kind='STAMPING_BATCH'"
            + " AND l.outbound_seq=1 AND b.batch_no=?", order, batch));
    }

    @Test public void wrongDispatchColorRollsBackIntakeAndLeavesKeyReusable() {
        PlatingMobileService.QuickDispatch in = request(80);
        in.platingColor = "银色";
        assertTrue(rejected(409, in).getMessage().contains("颜色"));
        assertNoReceipt();
        assertEquals(0L, number("SELECT COUNT(*) FROM mes_stage_exception_case WHERE workorder_id=?", order));
        send(80);
    }

    @Test public void staleVersionUnknownBatchAndUnassignedWorkerCannotReceive() {
        PlatingMobileService.QuickDispatch stale = request(80);
        stale.stageVersion = 6L;
        rejected(409, stale);
        PlatingMobileService.QuickDispatch unknown = request(80);
        unknown.sourceBatch = "QC-OTHER";
        rejected(409, unknown);
        jdbc.update("DELETE FROM badge_user_department WHERE user_id=? AND workshop_id=?", operator, platingShop);
        rejected(403, request(80));
        assertNoReceipt();
    }

    @Test public void pendingExceptionMustMatchWholeLotAndCannotBeHandedOff() {
        jdbc.update("INSERT INTO mes_stage_exception_case(workorder_id,kind,source_stage_id,source_attempt_no,"
            + "target_stage_id,target_attempt_no,original_quantity,quantity,original_reference,reference,status,reason,requested_by)"
            + " VALUES (?,'EXCEPTION',?,1,?,1,80,80,?,?,'PENDING','测试补报',?)", order, stamping, plating, batch, batch, operator);
        rejected(409, request(50));
        assertNoReceipt();
        send(80);
        assertEquals(1L, number("SELECT COUNT(*) FROM mes_stage_exception_case WHERE workorder_id=?", order));
        assertEquals(1L, number("SELECT COUNT(*) FROM mes_stage_exception_native_receipt n JOIN mes_stage_exception_case c"
            + " ON c.case_id=n.case_id WHERE c.workorder_id=? AND c.status='PENDING' AND n.native_type='PLATING_INPUT'", order));
        assertEquals(1L, number("SELECT COUNT(*) FROM mes_plating_dispatch_line l JOIN mes_stage_exception_case c"
            + " ON c.case_id=l.source_batch_id WHERE l.workorder_id=? AND l.source_batch_kind='EXCEPTION'"
            + " AND l.outbound_seq=1 AND c.reference=?", order, batch));
        assertEquals(Integer.valueOf(409), assertThrows(ServiceException.class,
            () -> exceptions.assertSpecializedReleaseAllowed(order, plating, 1)).getCode());
    }

    @Test public void qualityChallengeUsesWholeLotAndRetryCreatesOneDispatch() {
        jdbc.update("UPDATE mes_quality_policy SET enabled=1 WHERE workorder_id=?", order);
        RuntimeException required = assertThrows(RuntimeException.class, () -> send(50));
        assertEquals("请完成本次质检", required.getMessage());
        assertNoReceipt();
        QualityChallenge challenge = new QualityChallenge(new RedisCache() {
            private final Map<String,Object> tickets = new HashMap<>();
            @Override public <T> void setCacheObject(String key,T value,Integer timeout,TimeUnit unit) { tickets.put(key,value); }
            @Override @SuppressWarnings("unchecked") public <T> T getCacheObject(String key) { return (T) tickets.get(key); }
        });
        AjaxResult response = ReflectionTestUtils.invokeMethod(challenge, "needed", required);
        assertEquals(460, response.get("code"));
        Map<?,?> prompt = (Map<?,?>) response.get("data");
        assertEquals(batch, prompt.get("batchKey"));
        assertEquals(80L, ((Number) prompt.get("quantity")).longValue());
        Map<String,String> inspection = new HashMap<>();
        inspection.put("operationId", UUID.randomUUID().toString());
        inspection.put("ticket", (String) prompt.get("ticket"));
        inspection.put("rejected", "0");
        QualityService quality = new QualityService(jdbc, null, challenge, null);
        tx.executeWithoutResult(status -> assertEquals(true, quality.submit(inspection, null).get("passed")));
        send(50);
        send(50);
        assertEquals(1L, number("SELECT COUNT(*) FROM mes_quality_check WHERE stage_id=? AND quantity=80", plating));
        assertEquals(1L, number("SELECT COUNT(*) FROM mes_plating_dispatch_line WHERE workorder_id=?", order));
    }
}
