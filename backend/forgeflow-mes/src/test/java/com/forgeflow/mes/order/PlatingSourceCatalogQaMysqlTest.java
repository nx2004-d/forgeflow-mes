package com.forgeflow.mes.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.common.core.domain.entity.SysRole;
import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import org.junit.After;
import org.junit.Assume;
import org.junit.Test;
import org.junit.function.ThrowingRunnable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * QA boundary checks for the system-managed plating dispatch source catalog.
 * Runs only against a disposable loopback forgeflow_test database; otherwise JUnit skips it.
 */
public class PlatingSourceCatalogQaMysqlTest {
    private static final long MANAGER = 820000104L;
    private static final long SUPERVISOR = 820000105L;
    private static final long WORKER = 820000106L;

    private JdbcTemplate jdbc;
    private PlatingService service;

    @After public void clearLogin() { SecurityContextHolder.clearContext(); }

    /** The mobile workbench path needs a supervisor (manage + plating_manager role) to see the order. */
    @Test public void mobileEnabledSupervisorMustPhysicallyCheckBeforeDispatch() {
        inFixture(true, () -> {
            Sample sample = beforeOrder(120, true);
            stampingBatch(sample, "ST-A", 40);
            stampingBatch(sample, "ST-B", 80);

            assertEquals("请先完成实物核对或等待主管放行", failure(() ->
                    service.createDispatch(dispatchInput(sample, flowVersion(sample.flowId), "ST-A", 30))));
            assertEquals(Integer.valueOf(0), jdbc.queryForObject(
                    "SELECT COUNT(*) FROM mes_plating_dispatch_line WHERE workorder_id=?", Integer.class, sample.orderId));

            jdbc.update("INSERT INTO mes_plating_intake(workorder_id,stage_id,attempt_no,source_batch,quantity,decision,"
                    + "reason,actor_id,operation_id) VALUES (?,?,1,'ST-A',40,'ACCEPT','',?,UUID())",
                    sample.orderId, sample.platingStageId, SUPERVISOR);
            Map<String,Object> sent = service.createDispatch(dispatchInput(sample, flowVersion(sample.flowId), "ST-A", 30));
            long lineId = number(firstLine(sent).get("dispatchLineId"));
            assertEquals("STAMPING_BATCH", jdbc.queryForObject(
                    "SELECT source_batch_kind FROM mes_plating_dispatch_line WHERE dispatch_line_id=?", String.class, lineId));
            assertEquals(Integer.valueOf(1), jdbc.queryForObject(
                    "SELECT COUNT(*) FROM mes_plating_dispatch_line WHERE workorder_id=? AND source_batch='ST-A'",
                    Integer.class, sample.orderId));
        });
    }

    /** Two orders in one picker call must never share or cross-match each other's batches. */
    @Test public void candidateBatchesNeverLeakAcrossOrders() {
        inFixture(false, () -> {
            loginManager();
            Sample first = beforeOrder(60, true);
            Sample second = beforeOrder(60, true);
            long firstBatch = stampingBatch(first, "ST-A", 40);
            long secondBatch = stampingBatch(second, "ST-X", 40);

            List<Map<String,Object>> items = service.dispatchSources("BEFORE",
                    first.orderId + "," + second.orderId);
            assertEquals(2, items.size());
            assertEquals(first.orderId, number(items.get(0).get("workorderId")));
            assertEquals(second.orderId, number(items.get(1).get("workorderId")));
            assertEquals(1, sourcesOf(items.get(0)).size());
            assertEquals(1, sourcesOf(items.get(1)).size());
            assertEquals("ST-A", sourcesOf(items.get(0)).get(0).get("sourceBatch"));
            assertEquals("ST-X", sourcesOf(items.get(1)).get(0).get("sourceBatch"));
            assertEquals(firstBatch, number(sourcesOf(items.get(0)).get(0).get("sourceId")));
            assertEquals(secondBatch, number(sourcesOf(items.get(1)).get(0).get("sourceId")));

            assertEquals("来源批次不在本订单当前可用批次内，请刷新重选", failure(() ->
                    service.createDispatch(dispatchInput(first, flowVersion(first.flowId), "ST-X", 10))));
            assertEquals(Integer.valueOf(0), jdbc.queryForObject(
                    "SELECT COUNT(*) FROM mes_plating_dispatch_line WHERE workorder_id=?", Integer.class, first.orderId));

            service.createDispatch(dispatchInput(first, flowVersion(first.flowId), "ST-A", 10));
            Map<String,Object> firstAfter = service.dispatchSources("BEFORE", String.valueOf(first.orderId)).get(0);
            Map<String,Object> secondAfter = service.dispatchSources("BEFORE", String.valueOf(second.orderId)).get(0);
            assertEquals(30L, number(sourceOf(firstAfter, "ST-A").get("remainingQuantity")));
            assertEquals(40L, number(sourceOf(secondAfter, "ST-X").get("remainingQuantity")));
            assertEquals(40L, number(sourceOf(secondAfter, "ST-X").get("batchQuantity")));
        });
    }

    /** The remaining quantity of a source is capped by the stage capacity, not only by the batch size. */
    @Test public void sourceRemainingNeverExceedsStageCapacity() {
        inFixture(false, () -> {
            loginManager();
            Sample wide = beforeOrder(60, true);
            stampingBatch(wide, "ST-A", 40);
            stampingBatch(wide, "ST-B", 80);

            Map<String,Object> item = service.dispatchSources("BEFORE", String.valueOf(wide.orderId)).get(0);
            assertEquals(60L, number(item.get("stageCapacityQuantity")));
            assertEquals(40L, number(sourceOf(item, "ST-A").get("remainingQuantity")));
            assertEquals(60L, number(sourceOf(item, "ST-B").get("remainingQuantity")));
            assertEquals(80L, number(sourceOf(item, "ST-B").get("batchQuantity")));

            Sample narrow = beforeOrder(100, true);
            stampingBatch(narrow, "ST-A", 40);
            stampingBatch(narrow, "ST-B", 40);
            assertEquals("外发数量超过该来源批次剩余可外发数量", failure(() ->
                    service.createDispatch(dispatchInput(narrow, flowVersion(narrow.flowId), "ST-A", 41))));
        });
    }

    /** Even when no StageExceptionService bean is wired, an exception source can only be consumed once. */
    @Test public void exceptionSourceIsConsumedOnceWithoutNativeReceiptBean() {
        inFixture(false, () -> {
            loginManager();
            Sample sample = beforeOrder(25, false);
            jdbc.update("INSERT INTO mes_stage_exception_trial(workorder_id) VALUES (?)", sample.orderId);
            long caseId = insert("INSERT INTO mes_stage_exception_case(workorder_id,kind,source_stage_id,source_attempt_no,"
                    + "target_stage_id,target_attempt_no,original_quantity,quantity,original_reference,reference,status,"
                    + "reason,requested_by,reviewed_at) VALUES (?,'EXCEPTION',?,1,?,1,25,25,'BOX-1','BOX-1','APPROVED',"
                    + "'异常实收',?,'2026-12-10 09:00:00')",
                    sample.orderId, sample.stampingStageId, sample.platingStageId, MANAGER);

            assertEquals("异常实收需按原凭证和实收件数登记一次外发", failure(() ->
                    service.createDispatch(dispatchInput(sample, flowVersion(sample.flowId), "BOX-1", 24))));

            Map<String,Object> sent = service.createDispatch(dispatchInput(sample, flowVersion(sample.flowId), "BOX-1", 25));
            long lineId = number(firstLine(sent).get("dispatchLineId"));
            assertEquals("EXCEPTION", jdbc.queryForObject(
                    "SELECT source_batch_kind FROM mes_plating_dispatch_line WHERE dispatch_line_id=?", String.class, lineId));
            assertEquals(caseId, number(jdbc.queryForObject(
                    "SELECT source_batch_id FROM mes_plating_dispatch_line WHERE dispatch_line_id=?", Long.class, lineId)));

            assertEquals(Integer.valueOf(409), code(() ->
                    service.createDispatch(dispatchInput(sample, flowVersion(sample.flowId), "BOX-1", 25))));
            Map<String,Object> after = service.dispatchSources("BEFORE", String.valueOf(sample.orderId)).get(0);
            assertEquals(Boolean.FALSE, after.get("eligible"));
            assertTrue(sourcesOf(after).isEmpty());
            assertEquals(Integer.valueOf(1), jdbc.queryForObject(
                    "SELECT COUNT(*) FROM mes_plating_dispatch_line WHERE workorder_id=?", Integer.class, sample.orderId));
        });
    }

    /** Blank, duplicated and out-of-range ids are rejected or collapsed without stray candidate rows. */
    @Test public void workorderIdsAreTrimmedDedupedAndBounded() {
        inFixture(false, () -> {
            loginManager();
            Sample sample = beforeOrder(60, true);
            stampingBatch(sample, "ST-A", 40);

            List<Map<String,Object>> items = service.dispatchSources(" BEFORE ",
                    " " + sample.orderId + " , " + sample.orderId + " ");
            assertEquals(1, items.size());
            assertEquals("BEFORE", items.get(0).get("stageKey"));
            assertEquals(Boolean.TRUE, items.get(0).get("eligible"));

            for (String invalid : new String[]{null, "", "   ", "1,", ",1", "-1", "0", "1,,2", "1.5", " 1 2 "}) {
                assertEquals("workorderIds=" + invalid, Integer.valueOf(400), code(() ->
                        service.dispatchSources("BEFORE", invalid)));
            }
            Sample both = twoPhaseOrder(60);
            assertEquals("AFTER", service.dispatchSources(" AFTER ", String.valueOf(both.orderId))
                    .get(0).get("stageKey"));
            assertEquals(Integer.valueOf(400), code(() -> service.dispatchSources("ALL", String.valueOf(sample.orderId))));
            assertEquals(Integer.valueOf(400), code(() -> service.dispatchSources("MIDDLE", String.valueOf(sample.orderId))));
        });
    }

    /** Each ineligible order keeps its own reason instead of disappearing from the response. */
    @Test public void ineligibleOrdersReportTheirOwnReason() {
        inFixture(false, () -> {
            loginManager();
            Sample sample = beforeOrder(60, true);
            stampingBatch(sample, "ST-A", 40);
            jdbc.update("UPDATE pro_workorder SET status='CANCELED' WHERE workorder_id=?", sample.orderId);

            Sample noRequirement = beforeOrder(60, true);
            jdbc.update("UPDATE pro_workorder SET plating_requirements='' WHERE workorder_id=?", noRequirement.orderId);

            Sample noSerial = beforeOrder(60, true);
            jdbc.update("UPDATE pro_workorder SET serial_no=NULL WHERE workorder_id=?", noSerial.orderId);

            Sample child = beforeOrder(60, true);
            jdbc.update("UPDATE pro_workorder SET parent_id=? WHERE workorder_id=?", sample.orderId, child.orderId);

            List<Map<String,Object>> items = service.dispatchSources("BEFORE",
                    sample.orderId + "," + noRequirement.orderId + "," + noSerial.orderId + "," + child.orderId);
            assertEquals(4, items.size());
            assertEquals("订单已取消或完工", items.get(0).get("reason"));
            assertEquals("订单未填写电镀要求", items.get(1).get("reason"));
            assertEquals("订单尚未分配流水号", items.get(2).get("reason"));
            assertEquals("订单不在当前电镀工序", items.get(3).get("reason"));
            for (Map<String,Object> item : items) {
                assertEquals(Boolean.FALSE, item.get("eligible"));
                assertTrue(sourcesOf(item).isEmpty());
            }
        });
    }

    /** Stamping batches on an already-sent order stay inside the per-batch remaining quantity. */
    @Test public void repeatedDispatchesAccumulateAgainstTheSameSource() {
        inFixture(false, () -> {
            loginManager();
            Sample sample = beforeOrder(100, true);
            stampingBatch(sample, "ST-A", 40);
            stampingBatch(sample, "ST-B", 40);

            service.createDispatch(dispatchInput(sample, flowVersion(sample.flowId), "  ST-A  ", 15));
            Map<String,Object> item = service.dispatchSources("BEFORE", String.valueOf(sample.orderId)).get(0);
            assertEquals(80L, number(item.get("stageCapacityQuantity")));
            assertEquals(65L, number(item.get("remainingQuantity")));
            assertEquals(25L, number(sourceOf(item, "ST-A").get("remainingQuantity")));
            assertEquals(2L, number(item.get("outboundBatchNo")));

            service.createDispatch(dispatchInput(sample, flowVersion(sample.flowId), "ST-A", 25));
            Map<String,Object> after = service.dispatchSources("BEFORE", String.valueOf(sample.orderId)).get(0);
            assertEquals(1, sourcesOf(after).size());
            assertEquals("ST-B", sourcesOf(after).get(0).get("sourceBatch"));
            assertEquals(40L, number(after.get("remainingQuantity")));
            assertEquals(3L, number(after.get("outboundBatchNo")));

            assertEquals("来源批次不在本订单当前可用批次内，请刷新重选", failure(() ->
                    service.createDispatch(dispatchInput(sample, flowVersion(sample.flowId), "ST-A", 1))));
            assertEquals("请选择来源批次", failure(() ->
                    service.createDispatch(dispatchInput(sample, flowVersion(sample.flowId), "   ", 1))));
            assertEquals("请选择来源批次", failure(() ->
                    service.createDispatch(dispatchInput(sample, flowVersion(sample.flowId), null, 1))));

            service.createDispatch(dispatchInput(sample, flowVersion(sample.flowId), "ST-B", 40));
            Map<String,Object> exhausted = service.dispatchSources("BEFORE", String.valueOf(sample.orderId)).get(0);
            assertEquals("当前没有可外发的来源批次（冲压未放行或已外发完）", exhausted.get("reason"));
            assertEquals(Boolean.FALSE, exhausted.get("eligible"));
            assertTrue(sourcesOf(exhausted).isEmpty());
            assertEquals(4L, number(exhausted.get("outboundBatchNo")));
            assertEquals(Integer.valueOf(3), jdbc.queryForObject(
                    "SELECT COUNT(DISTINCT dispatch_id) FROM mes_plating_dispatch_line WHERE workorder_id=?",
                    Integer.class, sample.orderId));
        });
    }

    @Test public void departmentBlockedOrderHidesRequirementsAndStageTotals() {
        inFixture(false, () -> {
            loginPerm(WORKER, "mes:plating:work", Collections.emptyList());
            Sample sample = beforeOrder(60, true);
            stampingBatch(sample, "ST-A", 40);

            Map<String,Object> item = service.dispatchSources("BEFORE", String.valueOf(sample.orderId)).get(0);
            assertEquals(Boolean.FALSE, item.get("eligible"));
            assertEquals("订单不在当前可查看的电镀工序", item.get("reason"));
            assertTrue(sourcesOf(item).isEmpty());
            assertEquals(sample.orderId, number(item.get("workorderId")));
            assertEquals(4, item.size());
            assertEquals(item, service.dispatchSources("AFTER", String.valueOf(sample.orderId)).get(0));

            jdbc.update("INSERT INTO badge_user_department(user_id,workshop_id) VALUES (?,?)",
                    WORKER, sample.platingWorkshopId);
            Map<String,Object> allowed = service.dispatchSources("BEFORE", String.valueOf(sample.orderId)).get(0);
            assertEquals(Boolean.TRUE, allowed.get("eligible"));
            assertEquals(1, sourcesOf(allowed).size());
            assertEquals(40L, number(allowed.get("stageCapacityQuantity")));
            assertEquals(40L, number(allowed.get("remainingQuantity")));
            assertEquals(1L, number(allowed.get("outboundBatchNo")));
        });
    }

    /** Mobile order history must answer before any dispatch exists, with uniform record keys. */
    @Test public void mobileHistoryWorksBeforeAnyDispatchExists() {
        inFixture(false, () -> {
            Sample sample = beforeOrder(60, true);
            stampingBatch(sample, "ST-A", 40);
            jdbc.update("INSERT INTO mes_plating_intake(workorder_id,stage_id,attempt_no,source_batch,quantity,decision,"
                    + "reason,actor_id,operation_id) VALUES (?,?,1,'ST-A',40,'ACCEPT','',?,UUID())",
                    sample.orderId, sample.platingStageId, MANAGER);

            PlatingMobileService mobile = new PlatingMobileService(jdbc, null, null);
            Map<String,Object> detail = mobile.detail(sample.orderId);

            @SuppressWarnings("unchecked")
            List<Map<String,Object>> batches = (List<Map<String,Object>>)detail.get("batches");
            assertTrue(batches.stream().allMatch(batch -> batch.get("dispatchId") == null));
            assertTrue(batches.stream().anyMatch(batch -> batch.get("batchNo") != null
                    && number(batch.get("batchNo")) == 1L));

            @SuppressWarnings("unchecked")
            List<Map<String,Object>> records = (List<Map<String,Object>>)detail.get("records");
            assertEquals(1, records.size());
            assertTrue(records.stream().allMatch(record -> record.containsKey("dispatchNo")
                    && record.containsKey("batchNo") && record.containsKey("isRemake")));
            assertNull(records.get(0).get("dispatchNo"));
            assertNull(records.get(0).get("batchNo"));
        });
    }

    /** A flow whose AFTER stage follows an N008 stage keeps the pre-existing catalog behaviour. */
    @Test public void afterStageFollowingBeforeStageIsNotADispatchCandidate() {
        inFixture(false, () -> {
            loginManager();
            Sample sample = twoPhaseOrder(60);
            Map<String,Object> after = service.dispatchSources("AFTER", String.valueOf(sample.orderId)).get(0);
            assertEquals(Boolean.FALSE, after.get("eligible"));
            assertTrue(sourcesOf(after).isEmpty());
            assertNotNull(after.get("reason"));
        });
    }

    // ---------------------------------------------------------------- fixtures

    private static class Sample {
        long orderId, flowId, stampingStageId, platingStageId, platingWorkshopId;
    }

    private Sample beforeOrder(int quantity, boolean stamping) {
        long platingDept = workshop("FORGEFLOW-N008", "电镀前");
        long stampingDept = workshop("FORGEFLOW-N005", "冲压");
        String tag = UUID.randomUUID().toString().substring(0, 8);
        long serial = 820000000000L + Integer.toUnsignedLong(UUID.randomUUID().hashCode());
        long order = order("QA-" + tag, serial, quantity);
        long flow = flow(order);
        long stampingStage = stage(order, flow, 1, stampingDept, "FORGEFLOW-N005", "冲压", "DONE");
        long platingStage = stage(order, flow, 2, platingDept, "FORGEFLOW-N008", "电镀前", "IN_PROGRESS");
        jdbc.update("UPDATE badge_order_flow SET current_stage_id=? WHERE flow_id=?", platingStage, flow);
        if (stamping) jdbc.update("INSERT INTO mes_stamping_order(workorder_id,iron_quantity) VALUES (?,?)", order, quantity);
        Sample sample = new Sample();
        sample.orderId = order;
        sample.flowId = flow;
        sample.stampingStageId = stampingStage;
        sample.platingStageId = platingStage;
        sample.platingWorkshopId = platingDept;
        return sample;
    }

    private Sample twoPhaseOrder(int quantity) {
        Sample sample = beforeOrder(quantity, true);
        long afterDept = workshop("FORGEFLOW-N009", "电镀后");
        long afterStage = stage(sample.orderId, sample.flowId, 3, afterDept, "FORGEFLOW-N009", "电镀后", "IN_PROGRESS");
        jdbc.update("UPDATE badge_order_stage SET stage_status='DONE' WHERE stage_id=?", sample.platingStageId);
        jdbc.update("UPDATE badge_order_flow SET current_stage_id=?,version=version+1 WHERE flow_id=?",
                afterStage, sample.flowId);
        return sample;
    }

    private long stampingBatch(Sample sample, String batchNo, int quantity) {
        return insert("INSERT INTO mes_stamping_batch(workorder_id,stage_id,attempt_no,batch_no,expected_quantity,"
                + "actual_quantity,photo_pass,quantity_pass,reason,shortage_quantity,reviewed_by,reviewed_at,next_stage_id)"
                + " VALUES (?,?,1,?,?,?,1,1,'',0,?,'2026-12-10 08:00:00',?)",
                sample.orderId, sample.stampingStageId, batchNo, quantity, quantity, MANAGER, sample.platingStageId);
    }

    private PlatingService.DispatchInput dispatchInput(Sample sample, long stageVersion, String sourceBatch, long quantity) {
        PlatingService.DispatchLineInput line = new PlatingService.DispatchLineInput();
        line.workorderId = sample.orderId;
        line.stageId = sample.platingStageId;
        line.stageVersion = stageVersion;
        line.attemptNo = 1;
        line.quantity = quantity;
        line.sourceBatch = sourceBatch;
        line.platingColor = "金色";
        line.batchKind = "BULK";
        PlatingService.DispatchInput input = new PlatingService.DispatchInput();
        input.operationId = UUID.randomUUID().toString();
        input.stageKey = "BEFORE";
        input.supplierName = "QA 电镀供应商";
        input.sentAt = "2026-12-10T10:00:00";
        input.lines = Collections.singletonList(line);
        return input;
    }

    private long flowVersion(long flowId) {
        return jdbc.queryForObject("SELECT version FROM badge_order_flow WHERE flow_id=?", Long.class, flowId);
    }

    private void inFixture(boolean mobile, Runnable test) {
        String url = System.getenv("FORGEFLOW_PLATING_TASK_TEST_URL");
        Assume.assumeTrue("Requires disposable loopback MySQL with the clean-install schema", url != null);
        assertTrue("Only a loopback forgeflow_test schema is allowed",
                url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/forgeflow_test\\?.+"));
        DriverManagerDataSource dataSource = new DriverManagerDataSource(url,
                System.getenv("FORGEFLOW_PLATING_TASK_TEST_USER"), System.getenv("FORGEFLOW_PLATING_TASK_TEST_PASSWORD"));
        DataSourceTransactionManager manager = new DataSourceTransactionManager(dataSource);
        jdbc = new JdbcTemplate(dataSource);
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        service = new PlatingService(jdbc, manager, null, null, mapper, new CoatingService(jdbc));
        if (mobile) service.enableMobile(new PlatingMobileService(jdbc, null, null));
        new TransactionTemplate(manager).executeWithoutResult(transaction -> {
            transaction.setRollbackOnly();
            loginSupervisor();
            test.run();
        });
    }

    private static void loginSupervisor() {
        SysRole role = new SysRole();
        role.setRoleKey("plating_manager");
        login(SUPERVISOR, Collections.singletonList(role));
    }

    private static void loginManager() {
        login(MANAGER, Collections.emptyList());
    }

    private static void login(long id, List<SysRole> roles) {
        loginPerm(id, "mes:plating:manage", roles);
    }

    private static void loginPerm(long id, String permission, List<SysRole> roles) {
        SysUser user = new SysUser();
        user.setUserId(id);
        user.setUserName("plating-source-qa");
        user.setRoles(new ArrayList<>(roles));
        LoginUser principal = new LoginUser(id, 1L, user, Collections.singleton(permission));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, Collections.emptyList()));
    }

    private String failure(ThrowingRunnable call) {
        ServiceException error = assertThrows(ServiceException.class, call);
        return error.getMessage();
    }

    private Integer code(ThrowingRunnable call) {
        return assertThrows(ServiceException.class, call).getCode();
    }

    private long order(String code, long serial, long quantity) {
        return insert("INSERT INTO pro_workorder(workorder_code,workorder_name,order_source,product_id,product_code,product_name,"
                + "unit_of_measure,quantity,ancestors,serial_no,design_no,plating_requirements)"
                + " VALUES (?,?,'SELF',0,'FIXTURE','Synthetic order','EA',?,'0',?,CONCAT('DESIGN-',?),'金色')",
                code, code, quantity, serial, code);
    }

    private long flow(long order) {
        return insert("INSERT INTO badge_order_flow(workorder_id,flow_status,qr_payload,create_operation_id,created_by,created_at,updated_at)"
                + " VALUES (?,'ACTIVE','FIXTURE',UUID(),1,NOW(),NOW())", order);
    }

    private long stage(long order, long flow, int sequence, long workshop, String code, String name, String status) {
        return insert("INSERT INTO badge_order_stage(workorder_id,flow_id,seq_no,workshop_id,workshop_code_snapshot,"
                + "workshop_name_snapshot,stage_status,updated_at) VALUES (?,?,?,?,?,?,?,NOW())",
                order, flow, sequence, workshop, code, name, status);
    }

    private long workshop(String code, String name) {
        List<Long> existing = jdbc.queryForList("SELECT workshop_id FROM md_workshop WHERE workshop_code=?", Long.class, code);
        if (!existing.isEmpty()) return existing.get(0);
        return insert("INSERT INTO md_workshop(workshop_code,workshop_name) VALUES (?,?)", code, name);
    }

    private long insert(String sql, Object... args) {
        assertEquals(1, jdbc.update(sql, args));
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String,Object>> sourcesOf(Map<String,Object> item) {
        return (List<Map<String,Object>>)item.get("sources");
    }

    private static Map<String,Object> sourceOf(Map<String,Object> item, String sourceBatch) {
        return sourcesOf(item).stream().filter(source -> sourceBatch.equals(source.get("sourceBatch")))
                .findFirst().orElseThrow(AssertionError::new);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String,Object>> dispatchLinesOf(Map<String,Object> result) {
        return (List<Map<String,Object>>)((Map<String,Object>)result.get("dispatch")).get("lines");
    }

    private static Map<String,Object> firstLine(Map<String,Object> result) {
        List<Map<String,Object>> lines = dispatchLinesOf(result);
        assertEquals(1, lines.size());
        return lines.get(0);
    }

    private static long number(Object value) {
        return ((Number)value).longValue();
    }
}
