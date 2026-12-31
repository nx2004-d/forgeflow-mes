package com.forgeflow.mes.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.common.core.domain.entity.SysRole;
import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import org.junit.After;
import org.junit.Assume;
import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Integration checks for the system-managed plating dispatch source catalog.
 * Runs only against a disposable loopback forgeflow_test database; otherwise JUnit skips it.
 */
public class PlatingSourceDispatchMysqlTest {
    private static final long MANAGER = 820000004L;
    private static final long WORKER = 820000003L;

    private JdbcTemplate jdbc;
    private PlatingService service;

    @After public void clearLogin() { SecurityContextHolder.clearContext(); }

    @Test public void catalogListsStampingBatchesAndDispatchStoresKindAndId() {
        inFixture(false, () -> {
            login(MANAGER, "mes:plating:manage");
            Sample sample = beforeOrder(120, true);
            long batchA = stampingBatch(sample, "ST-A", 40);
            long batchB = stampingBatch(sample, "ST-B", 80);

            Map<String,Object> item = service.dispatchSources("BEFORE", String.valueOf(sample.orderId)).get(0);
            assertEquals(Boolean.TRUE, item.get("eligible"));
            assertEquals("", item.get("reason"));
            assertEquals(sample.orderId, number(item.get("workorderId")));
            assertEquals(sample.platingStageId, number(item.get("stageId")));
            assertEquals(1L, number(item.get("attemptNo")));
            assertEquals("BEFORE", item.get("stageKey"));
            assertEquals("金色", item.get("platingRequirements"));
            assertEquals(120L, number(item.get("stageCapacityQuantity")));
            assertEquals(0L, number(item.get("sentQuantity")));
            assertEquals(120L, number(item.get("remainingQuantity")));
            assertEquals(1L, number(item.get("outboundBatchNo")));
            assertEquals(2, sourcesOf(item).size());
            Map<String,Object> sourceA = sourceOf(item, "ST-A");
            assertEquals("STAMPING_BATCH", sourceA.get("sourceKind"));
            assertEquals(batchA, number(sourceA.get("sourceId")));
            assertEquals(40L, number(sourceA.get("batchQuantity")));
            assertEquals(40L, number(sourceA.get("remainingQuantity")));
            assertEquals(Boolean.FALSE, sourceA.get("provisional"));
            assertEquals(true, sourceA.get("releasedAt") != null);

            Map<String,Object> sent = service.createDispatch(dispatchInput(sample, flowVersion(sample.flowId), "  ST-A  ", 30));
            Map<String,Object> line = firstLine(sent);
            long lineId = number(line.get("dispatchLineId"));
            assertEquals("ST-A", line.get("sourceBatch"));
            assertEquals(1L, number(line.get("outboundBatchNo")));
            Map<String,Object> stored = jdbc.queryForMap(
                    "SELECT source_batch,source_batch_kind,source_batch_id FROM mes_plating_dispatch_line WHERE dispatch_line_id=?", lineId);
            assertEquals("ST-A", stored.get("source_batch"));
            assertEquals("STAMPING_BATCH", stored.get("source_batch_kind"));
            assertEquals(batchA, number(stored.get("source_batch_id")));

            Map<String,Object> afterFirst = service.dispatchSources("BEFORE", String.valueOf(sample.orderId)).get(0);
            assertEquals(30L, number(afterFirst.get("sentQuantity")));
            assertEquals(90L, number(afterFirst.get("remainingQuantity")));
            assertEquals(2L, number(afterFirst.get("outboundBatchNo")));
            assertEquals(10L, number(sourceOf(afterFirst, "ST-A").get("remainingQuantity")));
            assertEquals(80L, number(sourceOf(afterFirst, "ST-B").get("remainingQuantity")));

            long version = flowVersion(sample.flowId);
            ServiceException over = assertThrows(ServiceException.class,
                    () -> service.createDispatch(dispatchInput(sample, version, "ST-A", 11)));
            assertEquals(Integer.valueOf(409), over.getCode());
            assertEquals("外发数量超过该来源批次剩余可外发数量", over.getMessage());

            Map<String,Object> second = service.createDispatch(dispatchInput(sample, version, "ST-A", 10));
            assertEquals(2L, number(firstLine(second).get("outboundBatchNo")));
            Map<String,Object> afterSecond = service.dispatchSources("BEFORE", String.valueOf(sample.orderId)).get(0);
            assertTrue(sourcesOf(afterSecond).stream().noneMatch(source -> "ST-A".equals(source.get("sourceBatch"))));

            ServiceException exhausted = assertThrows(ServiceException.class, () -> service.createDispatch(
                    dispatchInput(sample, flowVersion(sample.flowId), "ST-A", 1)));
            assertEquals(Integer.valueOf(409), exhausted.getCode());
            assertEquals("来源批次不在本订单当前可用批次内，请刷新重选", exhausted.getMessage());
            assertEquals(Integer.valueOf(2), jdbc.queryForObject("SELECT COUNT(*) FROM mes_plating_dispatch_line WHERE workorder_id=?",
                    Integer.class, sample.orderId));
            Map<String,Object> remaining = service.dispatchSources("BEFORE", String.valueOf(sample.orderId)).get(0);
            assertEquals(batchB, number(sourceOf(remaining, "ST-B").get("sourceId")));
            assertEquals(Integer.valueOf(0), jdbc.queryForObject(
                    "SELECT COUNT(*) FROM mes_plating_dispatch_line WHERE workorder_id=? AND source_batch='ST-B'",
                    Integer.class, sample.orderId));
        });
    }

    @Test public void rejectsEmptyAndArbitrarySourceBatchWithMobileDisabled() {
        rejectsArbitrarySourceBatch(false);
    }

    @Test public void rejectsEmptyAndArbitrarySourceBatchWithMobileEnabledAndKeepsExtraValidation() {
        rejectsArbitrarySourceBatch(true);
    }

    private void rejectsArbitrarySourceBatch(boolean mobile) {
        inFixture(mobile, () -> {
            login(MANAGER, "mes:plating:manage");
            Sample sample = beforeOrder(120, true);
            stampingBatch(sample, "ST-A", 40);
            stampingBatch(sample, "ST-B", 80);
            long version = flowVersion(sample.flowId);

            for (String arbitrary : new String[]{"1", "2", "NOT-A-SOURCE", "st-a"}) {
                ServiceException rejection = assertThrows(ServiceException.class,
                        () -> service.createDispatch(dispatchInput(sample, version, arbitrary, 10)));
                assertEquals(Integer.valueOf(409), rejection.getCode());
                assertEquals("来源批次不在本订单当前可用批次内，请刷新重选", rejection.getMessage());
            }
            for (String blank : new String[]{"", "   ", null}) {
                ServiceException rejection = assertThrows(ServiceException.class,
                        () -> service.createDispatch(dispatchInput(sample, version, blank, 10)));
                assertEquals(Integer.valueOf(400), rejection.getCode());
                assertEquals("请选择来源批次", rejection.getMessage());
            }
            assertEquals(Integer.valueOf(0), jdbc.queryForObject("SELECT COUNT(*) FROM mes_plating_dispatch_line WHERE workorder_id=?",
                    Integer.class, sample.orderId));

            if (mobile) {
                ServiceException blocked = assertThrows(ServiceException.class,
                        () -> service.createDispatch(dispatchInput(sample, version, "ST-A", 30)));
                assertEquals(Integer.valueOf(409), blocked.getCode());
                assertEquals("请先完成实物核对或等待主管放行", blocked.getMessage());
                jdbc.update("INSERT INTO mes_plating_intake(workorder_id,stage_id,attempt_no,source_batch,quantity,decision,"
                        + "reason,actor_id,operation_id) VALUES (?,?,1,'ST-A',40,'ACCEPT','',?,UUID())",
                        sample.orderId, sample.platingStageId, MANAGER);
                Map<String,Object> sent = service.createDispatch(dispatchInput(sample, version, "ST-A", 30));
                assertEquals("STAMPING_BATCH",
                        jdbc.queryForObject("SELECT source_batch_kind FROM mes_plating_dispatch_line WHERE dispatch_line_id=?",
                                String.class, number(firstLine(sent).get("dispatchLineId"))));
                return;
            }
            Map<String,Object> sent = service.createDispatch(dispatchInput(sample, version, "ST-A", 30));
            assertEquals(1L, number(firstLine(sent).get("outboundBatchNo")));
        });
    }

    @Test public void syntheticSourceWorksBeforeWithoutStampingAndAfter() {
        inFixture(false, () -> {
            login(MANAGER, "mes:plating:manage");
            Sample before = beforeOrder(30, false);
            Map<String,Object> item = service.dispatchSources("BEFORE", String.valueOf(before.orderId)).get(0);
            assertEquals(Boolean.TRUE, item.get("eligible"));
            assertEquals(1, sourcesOf(item).size());
            Map<String,Object> source = sourcesOf(item).get(0);
            String expectedBatch = "PL-" + before.platingStageId + "-1";
            assertEquals(expectedBatch, source.get("sourceBatch"));
            assertEquals("SYNTHETIC", source.get("sourceKind"));
            assertNull(source.get("sourceId"));
            assertEquals(30L, number(source.get("batchQuantity")));
            assertEquals(30L, number(source.get("remainingQuantity")));
            assertEquals(Boolean.FALSE, source.get("provisional"));
            assertNull(source.get("releasedAt"));

            Map<String,Object> sent = service.createDispatch(dispatchInput(before, flowVersion(before.flowId), expectedBatch, 30));
            long lineId = number(firstLine(sent).get("dispatchLineId"));
            Map<String,Object> stored = jdbc.queryForMap(
                    "SELECT source_batch,source_batch_kind,source_batch_id FROM mes_plating_dispatch_line WHERE dispatch_line_id=?", lineId);
            assertEquals(expectedBatch, stored.get("source_batch"));
            assertEquals("SYNTHETIC", stored.get("source_batch_kind"));
            assertNull(stored.get("source_batch_id"));

            Sample after = afterOrder(30);
            Map<String,Object> afterItem = service.dispatchSources("AFTER", String.valueOf(after.orderId)).get(0);
            assertEquals(Boolean.TRUE, afterItem.get("eligible"));
            assertEquals("AFTER", afterItem.get("stageKey"));
            Map<String,Object> afterSource = sourcesOf(afterItem).get(0);
            String afterBatch = "PL-" + after.platingStageId + "-1";
            assertEquals(afterBatch, afterSource.get("sourceBatch"));
            assertEquals("SYNTHETIC", afterSource.get("sourceKind"));
            assertNull(afterSource.get("sourceId"));
            Map<String,Object> afterSent = service.createDispatch(dispatchInput(after, flowVersion(after.flowId), afterBatch, 30));
            long afterLine = number(firstLine(afterSent).get("dispatchLineId"));
            assertEquals("SYNTHETIC", jdbc.queryForObject(
                    "SELECT source_batch_kind FROM mes_plating_dispatch_line WHERE dispatch_line_id=?", String.class, afterLine));
            assertNull(jdbc.queryForObject(
                    "SELECT source_batch_id FROM mes_plating_dispatch_line WHERE dispatch_line_id=?", Long.class, afterLine));
        });
    }

    @Test public void exceptionReceiptStillRecordsNativeReceiptOnlyForExceptionSource() {
        inFixture(false, () -> {
            login(MANAGER, "mes:plating:manage");
            Sample sample = beforeOrder(25, false);
            jdbc.update("INSERT INTO mes_stage_exception_trial(workorder_id) VALUES (?)", sample.orderId);
            long caseId = insert("INSERT INTO mes_stage_exception_case(workorder_id,kind,source_stage_id,source_attempt_no,"
                    + "target_stage_id,target_attempt_no,original_quantity,quantity,original_reference,reference,status,"
                    + "reason,requested_by,reviewed_at) VALUES (?,'EXCEPTION',?,1,?,1,25,25,'BOX-1','BOX-1','APPROVED',"
                    + "'异常实收',?,'2026-12-10 09:00:00')",
                    sample.orderId, sample.stampingStageId, sample.platingStageId, MANAGER);
            List<Object[]> receipts = attachExceptionSpy(25L);

            Map<String,Object> item = service.dispatchSources("BEFORE", String.valueOf(sample.orderId)).get(0);
            assertEquals(Boolean.TRUE, item.get("eligible"));
            assertEquals(1, sourcesOf(item).size());
            Map<String,Object> source = sourcesOf(item).get(0);
            assertEquals("BOX-1", source.get("sourceBatch"));
            assertEquals("EXCEPTION", source.get("sourceKind"));
            assertEquals(caseId, number(source.get("sourceId")));
            assertEquals(25L, number(source.get("batchQuantity")));
            assertEquals(25L, number(source.get("remainingQuantity")));
            assertEquals(Boolean.TRUE, source.get("provisional"));
            assertNull(source.get("releasedAt"));

            long version = flowVersion(sample.flowId);
            ServiceException mismatch = assertThrows(ServiceException.class,
                    () -> service.createDispatch(dispatchInput(sample, version, "BOX-1", 20)));
            assertEquals(Integer.valueOf(409), mismatch.getCode());
            assertEquals("异常实收需按原凭证和实收件数登记一次外发", mismatch.getMessage());

            Map<String,Object> sent = service.createDispatch(dispatchInput(sample, version, "BOX-1", 25));
            long lineId = number(firstLine(sent).get("dispatchLineId"));
            assertEquals(1, receipts.size());
            Object[] call = receipts.get(0);
            assertEquals(sample.orderId, ((Number)call[0]).longValue());
            assertEquals(sample.stampingStageId, ((Number)call[1]).longValue());
            assertEquals(sample.platingStageId, ((Number)call[2]).longValue());
            assertEquals(25L, ((Number)call[3]).longValue());
            assertEquals("BOX-1", call[4]);
            assertEquals("PLATING_INPUT", call[5]);
            assertEquals(lineId, ((Number)call[6]).longValue());
            Map<String,Object> stored = jdbc.queryForMap(
                    "SELECT source_batch_kind,source_batch_id FROM mes_plating_dispatch_line WHERE dispatch_line_id=?", lineId);
            assertEquals("EXCEPTION", stored.get("source_batch_kind"));
            assertEquals(caseId, number(stored.get("source_batch_id")));
        });
    }

    @Test public void stampingSourcesNeverRecordSpecializedReceipt() {
        inFixture(false, () -> {
            login(MANAGER, "mes:plating:manage");
            Sample sample = beforeOrder(120, true);
            stampingBatch(sample, "ST-A", 40);
            stampingBatch(sample, "ST-B", 80);
            List<Object[]> receipts = attachExceptionSpy(0L);
            service.createDispatch(dispatchInput(sample, flowVersion(sample.flowId), "ST-A", 30));
            assertTrue(receipts.isEmpty());
        });
    }

    @Test public void legacyRowsWithNullKindAndIdStayReadableAndReturnable() {
        inFixture(false, () -> {
            login(MANAGER, "mes:plating:manage");
            Sample sample = beforeOrder(120, false);
            long dispatchId = insert("INSERT INTO mes_plating_dispatch(dispatch_no,stage_key,supplier_name,sent_at,status,"
                    + "created_by,operation_id) VALUES (?,'BEFORE','旧供应商',NOW(),'RETURNING',?,UUID())",
                    "LEGACY-" + UUID.randomUUID().toString().substring(0, 8), MANAGER);
            long lineId = insert("INSERT INTO mes_plating_dispatch_line(dispatch_id,workorder_id,stage_id,stage_attempt_no,"
                    + "stage_version,sent_quantity,source_batch) VALUES (?,?,?,1,0,12,'LEGACY-BATCH')",
                    dispatchId, sample.orderId, sample.platingStageId);

            Map<String,Object> detail = service.detail(dispatchId);
            List<Map<String,Object>> lines = dispatchLinesOf(detail);
            assertEquals(1, lines.size());
            assertEquals("LEGACY-BATCH", lines.get(0).get("sourceBatch"));
            assertEquals(1L, number(lines.get(0).get("outboundBatchNo")));
            Map<String,Object> stored = jdbc.queryForMap(
                    "SELECT source_batch,source_batch_kind,source_batch_id FROM mes_plating_dispatch_line WHERE dispatch_line_id=?", lineId);
            assertEquals("LEGACY-BATCH", stored.get("source_batch"));
            assertNull(stored.get("source_batch_kind"));
            assertNull(stored.get("source_batch_id"));

            PlatingService.ReturnLineInput returnLine = new PlatingService.ReturnLineInput();
            returnLine.reviewVersion = (String) lines.get(0).get("reviewVersion");
            returnLine.dispatchLineId = lineId;
            returnLine.quantity = 5L;
            PlatingService.ReturnInput returns = new PlatingService.ReturnInput();
            returns.operationId = UUID.randomUUID().toString();
            returns.receivedAt = "2026-12-11T09:00:00";
            returns.lines = Collections.singletonList(returnLine);
            Map<String,Object> received = service.addReturns(dispatchId, returns);
            List<Map<String,Object>> returnLines = returnLinesOf(received);
            assertEquals(1, returnLines.size());
            assertEquals("LEGACY-BATCH", returnLines.get(0).get("sourceBatch"));
            assertEquals(1L, number(returnLines.get(0).get("outboundBatchNo")));

            Map<String,Object> item = service.dispatchSources("BEFORE", String.valueOf(sample.orderId)).get(0);
            assertEquals(Boolean.TRUE, item.get("eligible"));
            assertEquals("SYNTHETIC", sourcesOf(item).get(0).get("sourceKind"));
        });
    }

    @Test public void dispatchOperationIsIdempotent() {
        inFixture(false, () -> {
            login(MANAGER, "mes:plating:manage");
            Sample sample = beforeOrder(120, true);
            stampingBatch(sample, "ST-A", 40);
            stampingBatch(sample, "ST-B", 80);
            PlatingService.DispatchInput input = dispatchInput(sample, flowVersion(sample.flowId), "ST-A", 30);
            Map<String,Object> first = service.createDispatch(input);
            Map<String,Object> replay = service.createDispatch(input);
            long dispatchId = number(((Map<?,?>)first.get("dispatch")).get("dispatchId"));
            assertEquals(dispatchId, number(((Map<?,?>)replay.get("dispatch")).get("dispatchId")));
            assertEquals(Integer.valueOf(1), jdbc.queryForObject("SELECT COUNT(*) FROM mes_plating_dispatch_line WHERE workorder_id=?",
                    Integer.class, sample.orderId));

            PlatingService.DispatchInput changed = dispatchInput(sample, flowVersion(sample.flowId), "ST-B", 30);
            changed.operationId = input.operationId;
            ServiceException conflict = assertThrows(ServiceException.class, () -> service.createDispatch(changed));
            assertEquals(Integer.valueOf(409), conflict.getCode());
            assertEquals(Integer.valueOf(1), jdbc.queryForObject("SELECT COUNT(*) FROM mes_plating_dispatch_line WHERE workorder_id=?",
                    Integer.class, sample.orderId));
        });
    }

    @Test public void dispatchSourcesValidatesInputAndScopesWorkAccountsByDepartment() {
        inFixture(false, () -> {
            login(MANAGER, "mes:plating:manage");
            Sample sample = beforeOrder(120, true);
            stampingBatch(sample, "ST-A", 40);
            stampingBatch(sample, "ST-B", 80);

            assertEquals(Integer.valueOf(400), assertThrows(ServiceException.class,
                    () -> service.dispatchSources("MIDDLE", String.valueOf(sample.orderId))).getCode());
            for (String invalid : new String[]{"", "abc", "0", "1,,2"}) {
                assertEquals(Integer.valueOf(400), assertThrows(ServiceException.class,
                        () -> service.dispatchSources("BEFORE", invalid)).getCode());
            }
            StringBuilder many = new StringBuilder();
            for (int i = 0; i < 51; i++) {
                if (i > 0) many.append(',');
                many.append(900000 + i);
            }
            assertEquals(Integer.valueOf(400), assertThrows(ServiceException.class,
                    () -> service.dispatchSources("BEFORE", many.toString())).getCode());
            assertEquals("BEFORE", service.dispatchSources(null, String.valueOf(sample.orderId)).get(0).get("stageKey"));

            Map<String,Object> missing = service.dispatchSources("BEFORE", "999999999999").get(0);
            assertEquals(Boolean.FALSE, missing.get("eligible"));
            assertEquals("订单不在当前可查看的电镀工序", missing.get("reason"));
            assertEquals(4, missing.size());
            assertTrue(sourcesOf(missing).isEmpty());

            login(WORKER, "mes:plating:work");
            Map<String,Object> blocked = service.dispatchSources("BEFORE", String.valueOf(sample.orderId)).get(0);
            assertEquals(Boolean.FALSE, blocked.get("eligible"));
            assertEquals(missing.get("reason"), blocked.get("reason"));
            assertEquals(missing.keySet(), blocked.keySet());
            assertEquals(sample.orderId, blocked.get("workorderId"));
            assertTrue(sourcesOf(blocked).isEmpty());
            jdbc.update("INSERT INTO badge_user_department(user_id,workshop_id) VALUES (?,?)",
                    WORKER, sample.platingWorkshopId);
            Map<String,Object> allowed = service.dispatchSources("BEFORE", String.valueOf(sample.orderId)).get(0);
            assertEquals(Boolean.TRUE, allowed.get("eligible"));
            assertEquals(2, sourcesOf(allowed).size());

            login(WORKER, "badge:flow:receive");
            assertEquals(Integer.valueOf(403), assertThrows(ServiceException.class,
                    () -> service.dispatchSources("BEFORE", String.valueOf(sample.orderId))).getCode());
        });
    }

    private List<Object[]> attachExceptionSpy(long provisional) {
        List<Object[]> receipts = new ArrayList<>();
        StageExceptionService spy = new StageExceptionService(jdbc) {
            @Override public long provisionalQuantity(long id, long stageId, int attempt, String reference) {
                return provisional;
            }
            @Override public void recordSpecializedReceipt(long id, long sourceId, long targetId, long quantity,
                                                          String reference, String nativeType, long nativeId, long actorId) {
                receipts.add(new Object[]{id, sourceId, targetId, quantity, reference, nativeType, nativeId, actorId});
            }
        };
        ReflectionTestUtils.setField(service, "stageExceptions", spy);
        return receipts;
    }

    private static class Sample {
        long orderId, flowId, stampingStageId, platingStageId, platingWorkshopId;
    }

    private Sample beforeOrder(int quantity, boolean stamping) {
        long platingDept = workshop("FORGEFLOW-N008", "电镀前");
        long stampingDept = workshop("FORGEFLOW-N005", "冲压");
        String tag = UUID.randomUUID().toString().substring(0, 8);
        long serial = 800000000000L + Integer.toUnsignedLong(UUID.randomUUID().hashCode());
        long order = order("SRC-" + tag, serial, quantity);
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

    private Sample afterOrder(int quantity) {
        long platingDept = workshop("FORGEFLOW-N009", "电镀后");
        String tag = UUID.randomUUID().toString().substring(0, 8);
        long serial = 810000000000L + Integer.toUnsignedLong(UUID.randomUUID().hashCode());
        long order = order("AFTER-" + tag, serial, quantity);
        long flow = flow(order);
        long platingStage = stage(order, flow, 1, platingDept, "FORGEFLOW-N009", "电镀后", "IN_PROGRESS");
        jdbc.update("UPDATE badge_order_flow SET current_stage_id=? WHERE flow_id=?", platingStage, flow);
        Sample sample = new Sample();
        sample.orderId = order;
        sample.flowId = flow;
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
        input.stageKey = sample.stampingStageId == 0 ? "AFTER" : "BEFORE";
        input.supplierName = "测试电镀供应商";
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
            test.run();
        });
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
        // The mobile workbench only reveals non-department tasks to a supervisor: manage + plating_manager role.
        SysRole role = new SysRole();
        role.setRoleKey("plating_manager");
        SysUser user = new SysUser();
        user.setUserId(id);
        user.setUserName("plating-source-fixture");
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

    @SuppressWarnings("unchecked")
    private static List<Map<String,Object>> sourcesOf(Map<String,Object> item) {
        return (List<Map<String,Object>>)item.get("sources");
    }

    private static Map<String,Object> sourceOf(Map<String,Object> item, String sourceBatch) {
        return sourcesOf(item).stream().filter(source -> sourceBatch.equals(source.get("sourceBatch")))
                .findFirst().orElseThrow(AssertionError::new);
    }

    private static long number(Object value) {
        return ((Number)value).longValue();
    }
}
