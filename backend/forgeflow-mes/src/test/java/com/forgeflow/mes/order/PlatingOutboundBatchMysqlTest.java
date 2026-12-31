package com.forgeflow.mes.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.core.domain.entity.SysRole;
import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import org.junit.After;
import org.junit.Assume;
import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Integration checks for persisted plating outbound batch sequences.
 * Runs only against a disposable loopback forgeflow_test database; otherwise JUnit skips it.
 */
public class PlatingOutboundBatchMysqlTest {
    private static final long MANAGER = 820000204L;

    private JdbcTemplate jdbc;
    private PlatingService service;

    @After public void clearLogin() { SecurityContextHolder.clearContext(); }

    @Test public void normalDispatchesPersistIncrementingSequencesAndPreviewNext() {
        inFixture(() -> {
            login(MANAGER, "mes:plating:manage");
            Sample sample = beforeOrder(120, true);
            stampingBatch(sample, "ST-A", 40);
            stampingBatch(sample, "ST-B", 80);

            Map<String,Object> first = service.createDispatch(
                    dispatchInput(sample, flowVersion(sample.flowId), "ST-A", 30));
            Map<String,Object> firstLine = firstLine(first);
            long firstLineId = number(firstLine.get("dispatchLineId"));
            long firstDispatchId = dispatchIdOf(first);
            assertEquals(1L, number(firstLine.get("outboundBatchNo")));
            assertEquals(1L, number(firstLine.get("outboundSeq")));
            assertEquals(Long.valueOf(1L), persistedSeq(firstLineId));

            Map<String,Object> firstDetail = service.detail(firstDispatchId);
            assertEquals(1L, number(firstLine(firstDetail).get("outboundBatchNo")));
            assertEquals(1L, number(firstLine(firstDetail).get("outboundSeq")));
            assertEquals(2L, number(service.dispatchSources("BEFORE", String.valueOf(sample.orderId))
                    .get(0).get("outboundBatchNo")));

            Map<String,Object> second = service.createDispatch(
                    dispatchInput(sample, flowVersion(sample.flowId), "ST-B", 30));
            Map<String,Object> secondLine = firstLine(second);
            long secondLineId = number(secondLine.get("dispatchLineId"));
            assertEquals(2L, number(secondLine.get("outboundBatchNo")));
            assertEquals(2L, number(secondLine.get("outboundSeq")));
            assertEquals(Long.valueOf(2L), persistedSeq(secondLineId));
            assertEquals(3L, number(service.dispatchSources("BEFORE", String.valueOf(sample.orderId))
                    .get(0).get("outboundBatchNo")));

            Sample other = beforeOrder(60, true);
            stampingBatch(other, "ST-X", 40);
            Map<String,Object> independent = service.createDispatch(
                    dispatchInput(other, flowVersion(other.flowId), "ST-X", 20));
            Map<String,Object> independentLine = firstLine(independent);
            assertEquals(1L, number(independentLine.get("outboundBatchNo")));
            assertEquals(1L, number(independentLine.get("outboundSeq")));
            assertEquals(Long.valueOf(1L), persistedSeq(number(independentLine.get("dispatchLineId"))));
        });
    }

    @Test public void remakeLineKeepsNullSequenceAndDoesNotConsumeBatchNumber() {
        inFixture(() -> {
            login(MANAGER, "mes:plating:manage");
            Sample sample = beforeOrder(120, true);
            stampingBatch(sample, "ST-A", 40);
            stampingBatch(sample, "ST-B", 80);

            Map<String,Object> first = service.createDispatch(
                    dispatchInput(sample, flowVersion(sample.flowId), "ST-A", 30));
            long firstDispatchId = dispatchIdOf(first);
            long firstLineId = number(firstLine(first).get("dispatchLineId"));
            service.createDispatch(dispatchInput(sample, flowVersion(sample.flowId), "ST-B", 30));

            PlatingService.ShortageInput shortage = new PlatingService.ShortageInput();
            shortage.operationId = UUID.randomUUID().toString();
            shortage.dispatchLineId = firstLineId;
            shortage.resolutionType = "REMAKE";
            shortage.confirmedNoMoreSupply = Boolean.TRUE;
            shortage.reason = "测试补做";
            Map<String,Object> resolved = service.resolveShortage(firstDispatchId, shortage);
            long childDispatch = number(resolved.get("childDispatchId"));

            Map<String,Object> remakeRow = jdbc.queryForMap(
                    "SELECT is_remake,outbound_seq FROM mes_plating_dispatch_line WHERE dispatch_id=?", childDispatch);
            assertTrue(PlatingService.isSet(remakeRow.get("is_remake")));
            assertNull(remakeRow.get("outbound_seq"));

            Map<String,Object> childDetail = service.detail(childDispatch);
            Map<String,Object> childLine = firstLine(childDetail);
            assertTrue(childLine.get("isRemake") != null);
            assertNull(childLine.get("outboundBatchNo"));
            assertNull(childLine.get("outboundSeq"));

            Map<String,Object> third = service.createDispatch(
                    dispatchInput(sample, flowVersion(sample.flowId), "ST-B", 10));
            Map<String,Object> thirdLine = firstLine(third);
            long thirdLineId = number(thirdLine.get("dispatchLineId"));
            assertEquals(3L, number(thirdLine.get("outboundBatchNo")));
            assertEquals(3L, number(thirdLine.get("outboundSeq")));
            assertEquals(Long.valueOf(3L), persistedSeq(thirdLineId));
            assertEquals(4L, number(service.dispatchSources("BEFORE", String.valueOf(sample.orderId))
                    .get(0).get("outboundBatchNo")));
        });
    }

    @Test public void legacyRowsWithoutSequenceFallBackAndNewDispatchContinues() {
        inFixture(() -> {
            login(MANAGER, "mes:plating:manage");
            Sample sample = beforeOrder(120, false);
            String tag = UUID.randomUUID().toString().substring(0, 8);
            long dispatchOne = insert("INSERT INTO mes_plating_dispatch(dispatch_no,stage_key,supplier_name,sent_at,"
                    + "status,created_by,operation_id) VALUES (?,'BEFORE','旧供应商',NOW(),'SENT',?,UUID())",
                    "LEGACY1-" + tag, MANAGER);
            long lineOne = insert("INSERT INTO mes_plating_dispatch_line(dispatch_id,workorder_id,stage_id,"
                    + "stage_attempt_no,stage_version,sent_quantity,source_batch) VALUES (?,?,?,1,0,12,'LEGACY-BATCH')",
                    dispatchOne, sample.orderId, sample.platingStageId);
            long dispatchTwo = insert("INSERT INTO mes_plating_dispatch(dispatch_no,stage_key,supplier_name,sent_at,"
                    + "status,created_by,operation_id) VALUES (?,'BEFORE','旧供应商',NOW(),'SENT',?,UUID())",
                    "LEGACY2-" + tag, MANAGER);
            long lineTwo = insert("INSERT INTO mes_plating_dispatch_line(dispatch_id,workorder_id,stage_id,"
                    + "stage_attempt_no,stage_version,sent_quantity,source_batch) VALUES (?,?,?,1,0,10,'LEGACY-BATCH')",
                    dispatchTwo, sample.orderId, sample.platingStageId);

            assertNull(persistedSeq(lineOne));
            assertNull(persistedSeq(lineTwo));
            Map<String,Object> legacyOne = service.detail(dispatchOne);
            Map<String,Object> legacyTwo = service.detail(dispatchTwo);
            assertEquals(1L, number(firstLine(legacyOne).get("outboundBatchNo")));
            assertEquals(2L, number(firstLine(legacyTwo).get("outboundBatchNo")));
            assertNull(firstLine(legacyOne).get("outboundSeq"));

            String syntheticBatch = "PL-" + sample.platingStageId + "-1";
            Map<String,Object> sent = service.createDispatch(
                    dispatchInput(sample, flowVersion(sample.flowId), syntheticBatch, 5));
            Map<String,Object> newLine = firstLine(sent);
            long newLineId = number(newLine.get("dispatchLineId"));
            assertEquals(3L, number(newLine.get("outboundBatchNo")));
            assertEquals(3L, number(newLine.get("outboundSeq")));
            assertEquals(Long.valueOf(3L), persistedSeq(newLineId));

            Map<String,Object> legacyReturn = service.addReturns(dispatchTwo, returnInput(firstLine(service.detail(dispatchTwo)), 2));
            assertEquals(2L, number(returnLinesOf(legacyReturn).get(0).get("outboundBatchNo")));
            PlatingService.ReturnInput first = returnInput(newLine, 1);
            Map<String,Object> newReturn = service.addReturns(dispatchIdOf(sent), first);
            assertEquals(number(newReturn.get("returnId")), number(service.addReturns(dispatchIdOf(sent), first).get("returnId")));
            try {
                service.addReturns(dispatchIdOf(sent), returnInput(newLine, 1));
                fail("An old review must fail even when a second partial return still fits");
            } catch (ServiceException stale) {
                assertTrue(stale.getMessage().contains("重新核对"));
            }
            assertEquals(4L, number(firstLine(service.detail(dispatchIdOf(sent))).get("pendingReturnQuantity")));
            assertEquals(3L, number(returnLinesOf(newReturn).get(0).get("outboundBatchNo")));
        });
    }

    @Test public void mobileTimelineShowsPersistedBatchAndDispatchNumber() {
        inFixture(() -> {
            login(MANAGER, "mes:plating:manage");
            Sample sample = beforeOrder(120, true);
            stampingBatch(sample, "ST-A", 40);
            stampingBatch(sample, "ST-B", 80);

            Map<String,Object> first = service.createDispatch(
                    dispatchInput(sample, flowVersion(sample.flowId), "ST-A", 30));
            long firstDispatchId = dispatchIdOf(first);
            long firstLineId = number(firstLine(first).get("dispatchLineId"));
            Map<String,Object> second = service.createDispatch(
                    dispatchInput(sample, flowVersion(sample.flowId), "ST-B", 30));
            long secondDispatchId = dispatchIdOf(second);

            PlatingService.ShortageInput shortage = new PlatingService.ShortageInput();
            shortage.operationId = UUID.randomUUID().toString();
            shortage.dispatchLineId = firstLineId;
            shortage.resolutionType = "REMAKE";
            shortage.confirmedNoMoreSupply = Boolean.TRUE;
            shortage.reason = "测试补做";
            long childDispatch = number(service.resolveShortage(firstDispatchId, shortage).get("childDispatchId"));

            PlatingMobileService mobile = new PlatingMobileService(jdbc, null, null);
            Map<String,Object> detail = mobile.detail(sample.orderId);
            @SuppressWarnings("unchecked")
            List<Map<String,Object>> batches = (List<Map<String,Object>>)detail.get("batches");
            Map<String,Object> firstBatch = batches.stream()
                    .filter(batch -> number(batch.get("dispatchId")) == firstDispatchId).findFirst().orElseThrow(AssertionError::new);
            Map<String,Object> secondBatch = batches.stream()
                    .filter(batch -> number(batch.get("dispatchId")) == secondDispatchId).findFirst().orElseThrow(AssertionError::new);
            Map<String,Object> remakeBatch = batches.stream()
                    .filter(batch -> batch.get("dispatchId") != null && number(batch.get("dispatchId")) == childDispatch)
                    .findFirst().orElseThrow(AssertionError::new);
            assertEquals(1L, number(firstBatch.get("batchNo")));
            assertEquals(2L, number(secondBatch.get("batchNo")));
            assertNull(remakeBatch.get("batchNo"));
            assertTrue(remakeBatch.get("isRemake") != null);
            assertTrue(firstBatch.get("dispatchNo") != null);
            assertTrue(secondBatch.get("dispatchNo") != null);
            assertTrue(remakeBatch.get("dispatchNo") != null);

            @SuppressWarnings("unchecked")
            List<Map<String,Object>> pendingRows = (List<Map<String,Object>>)detail.get("rows");
            assertTrue(pendingRows.stream().anyMatch(row -> row.get("lane") != null
                    && row.get("batchNo") != null && number(row.get("batchNo")) == 3L));
            @SuppressWarnings("unchecked")
            List<Map<String,Object>> records = (List<Map<String,Object>>)detail.get("records");
            assertTrue(records.stream().anyMatch(record -> record.get("batchNo") == null && record.get("isRemake") != null));
            assertTrue(records.stream().allMatch(record -> record.containsKey("dispatchNo")));
            assertTrue(records.stream().anyMatch(record -> "登记外发".equals(record.get("title"))
                    && record.get("dispatchNo") != null));
        });
    }

    private static class Sample {
        long orderId, flowId, stampingStageId, platingStageId, platingWorkshopId;
    }

    private Long persistedSeq(long lineId) {
        return jdbc.queryForObject("SELECT outbound_seq FROM mes_plating_dispatch_line WHERE dispatch_line_id=?",
                Long.class, lineId);
    }

    private PlatingService.ReturnInput returnInput(Map<String,Object> row, long quantity) {
        PlatingService.ReturnLineInput line = new PlatingService.ReturnLineInput();
        line.dispatchLineId = number(row.get("dispatchLineId"));
        line.reviewVersion = (String)row.get("reviewVersion");
        line.quantity = quantity;
        PlatingService.ReturnInput input = new PlatingService.ReturnInput();
        input.operationId = UUID.randomUUID().toString();
        input.receivedAt = "2026-12-11T09:00:00";
        input.lines = Collections.singletonList(line);
        return input;
    }

    private void inFixture(Runnable test) {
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
        new TransactionTemplate(manager).executeWithoutResult(transaction -> {
            transaction.setRollbackOnly();
            test.run();
        });
    }

    private Sample beforeOrder(int quantity, boolean stamping) {
        long platingDept = workshop("FORGEFLOW-N008", "电镀前");
        long stampingDept = workshop("FORGEFLOW-N005", "冲压");
        String tag = UUID.randomUUID().toString().substring(0, 8);
        long serial = 820000000000L + Integer.toUnsignedLong(UUID.randomUUID().hashCode());
        long order = order("OB-" + tag, serial, quantity);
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
        input.supplierName = "测试电镀供应商";
        input.sentAt = "2026-12-10T10:00:00";
        input.lines = Collections.singletonList(line);
        return input;
    }

    private long flowVersion(long flowId) {
        return jdbc.queryForObject("SELECT version FROM badge_order_flow WHERE flow_id=?", Long.class, flowId);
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

    private static void login(long id, String permission) {
        SysRole role = new SysRole();
        role.setRoleKey("plating_manager");
        SysUser user = new SysUser();
        user.setUserId(id);
        user.setUserName("plating-outbound-fixture");
        user.setRoles(Collections.singletonList(role));
        LoginUser principal = new LoginUser(id, 1L, user, Collections.singleton(permission));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, Collections.emptyList()));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String,Object>> dispatchLinesOf(Map<String,Object> result) {
        return (List<Map<String,Object>>)((Map<String,Object>)result.get("dispatch")).get("lines");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String,Object>> returnLinesOf(Map<String,Object> result) {
        return (List<Map<String,Object>>)result.get("lines");
    }

    private static Map<String,Object> firstLine(Map<String,Object> result) {
        List<Map<String,Object>> lines = dispatchLinesOf(result);
        assertEquals(1, lines.size());
        return lines.get(0);
    }

    private static long dispatchIdOf(Map<String,Object> result) {
        return number(((Map<?,?>)result.get("dispatch")).get("dispatchId"));
    }

    private static long number(Object value) {
        return ((Number)value).longValue();
    }
}
