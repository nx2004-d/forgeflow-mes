package com.forgeflow.mes.order.coloring.v2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.common.core.domain.entity.SysRole;
import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.badge.BadgeFlowActionsMysqlTest;
import com.forgeflow.mes.badge.mapper.BadgeOrderFlowMapper;
import com.forgeflow.mes.badge.service.BadgeFlowActionService;
import com.forgeflow.mes.badge.service.BadgeOrderFlowService;
import com.forgeflow.mes.order.OrderAccess;
import com.forgeflow.mes.order.OrderArtworkService;
import com.forgeflow.mes.order.StageExceptionService;
import com.forgeflow.mes.order.batch.BatchEvidenceStore;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeoutException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Covers the intake hand-over between the plating stage and the coloring workbench:
 * a work order that the plating stage already handed over must be scannable, the
 * coloring job must not be created twice, and the printing stage must wait for its
 * own receipt after the coloring report.
 */
public class ColoringV2IntakeMysqlTest {
    private static final String COLORING = "FORGEFLOW-N011";
    private static final String SAMPLE_PROCESS = "FORGEFLOW-N013";
    private static final String SAMPLE = "FORGEFLOW-N014";
    private static final String PRINTING = "FORGEFLOW-N015";
    private static final long COLOR_OPERATOR = 880101L;
    private static final long PLATING_APPROVER = 880102L;
    private static final long COLORING_APPROVER = 880103L;
    private static final long PRINTING_RECEIVER = 880104L;

    private AnnotationConfigApplicationContext context;
    private JdbcTemplate jdbc;
    private BadgeOrderFlowService orders;
    private ColoringV2Service coloring;

    @Before public void open() {
        String evidence = System.getenv("FORGEFLOW_COLORING_TEST_EVIDENCE_DIR");
        Assume.assumeTrue("Requires disposable flow MySQL and private coloring evidence directory",
            System.getenv("FORGEFLOW_FLOW_TEST_URL") != null && evidence != null && !evidence.isEmpty());
        context = new AnnotationConfigApplicationContext(LocalConfig.class);
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource(
            "coloringV2Evidence", Collections.singletonMap("forgeflow.batch.evidence-dir", evidence)));
        jdbc = context.getBean(JdbcTemplate.class);
        orders = context.getBean(BadgeOrderFlowService.class);
        coloring = new ColoringV2Service(jdbc, context.getBean(BadgeFlowActionService.class),
            context.getBeanProvider(QrPayloadParser.class),
            new BatchEvidenceStore(context.getEnvironment()), stagePhotos(),
            new ObjectMapper(),
            new OrderArtworkService(jdbc, new OrderAccess(jdbc, context.getBean(BadgeOrderFlowMapper.class)),
                context.getBean(org.springframework.transaction.PlatformTransactionManager.class),
                context.getEnvironment()));
        login();
    }

    /** The flow test context plus the default QR parser the coloring workbench needs. */
    @org.springframework.context.annotation.Configuration
    @org.springframework.context.annotation.Import({BadgeFlowActionsMysqlTest.Config.class, DefaultQrPayloadParser.class})
    static class LocalConfig { }

    /** The progress photo service is optional for these cases. */
    private ObjectProvider<com.forgeflow.mes.order.StagePhotoService> stagePhotos() {
        return new ObjectProvider<com.forgeflow.mes.order.StagePhotoService>() {
            @Override public com.forgeflow.mes.order.StagePhotoService getObject() { return null; }
            @Override public com.forgeflow.mes.order.StagePhotoService getObject(Object... args) { return null; }
            @Override public com.forgeflow.mes.order.StagePhotoService getIfAvailable() { return null; }
            @Override public com.forgeflow.mes.order.StagePhotoService getIfUnique() { return null; }
        };
    }

    private void login() {
        loginColoring(COLOR_OPERATOR);
    }

    private void loginColoring(long id) {
        SysUser user = new SysUser();
        user.setUserId(id);
        user.setUserName("coloring-v2-test");
        SysRole role = new SysRole();
        role.setRoleKey("coloring_operator");
        user.setRoles(Collections.singletonList(role));
        LoginUser principal = new LoginUser(id, 1L, user,
            new java.util.HashSet<>(Arrays.asList("mes:coloring:work")));
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(principal, null, Collections.emptyList()));
    }

    @After public void close() {
        SecurityContextHolder.clearContext();
        if (context != null) context.close();
    }

    /**
     * The plating stage already handed the work order over, so the coloring stage is
     * IN_PROGRESS. Scanning must create a job that is ready for the split and must
     * use the quantity the plating stage really handed over.
     */
    @Test public void platingHandoverCreatesAReadyToAssignJobWithTheHandedOverQuantity() {
        Fixture fixture = fixtureAtColoring("IN_PROGRESS");
        handOver(fixture, 45);

        Map<String,Object> scanned = coloring.scan(fixture.orderNo, null);

        @SuppressWarnings("unchecked")
        Map<String,Object> job = (Map<String,Object>) scanned.get("job");
        assertEquals("WAIT_ASSIGN", job.get("status"));
        assertEquals(45, ((Number)job.get("quantity")).intValue());
        assertEquals(45, ((Number)job.get("received_qty")).intValue());
        assertEquals(1, countJobs(fixture.coloringStageId));
        long jobId = ((Number)scanned.get("id")).longValue();
        coloring.assign(jobId, body("a", "上色甲", 30));
        @SuppressWarnings("unchecked")
        List<Map<String,Object>> rows = (List<Map<String,Object>>)coloring.taskBoard(
            Collections.singletonMap("search", fixture.orderNo)).get("rows");
        Map<String,Object> card = rows.stream().filter(row -> "PRODUCTION".equals(row.get("kind")))
            .findFirst().orElseThrow(AssertionError::new);
        assertEquals(50, ((Number)card.get("orderQuantity")).intValue());
        assertEquals(45, ((Number)card.get("receivedQty")).intValue());
        assertEquals(30, ((Number)card.get("assignedQty")).intValue());
        assertEquals(15, ((Number)card.get("remainingQty")).intValue());
    }

    /** A second scan of the same order must reuse the job instead of creating another one. */
    @Test public void scanningTwiceDoesNotCreateASecondJob() {
        Fixture fixture = fixtureAtColoring("IN_PROGRESS");
        handOver(fixture, 45);

        coloring.scan(fixture.orderNo, null);
        Map<String,Object> again = coloring.scan(fixture.orderNo, null);

        assertEquals(Boolean.TRUE, again.get("duplicate"));
        assertEquals(1, countJobs(fixture.coloringStageId));
    }

    /**
     * A stage that still waits for its receipt keeps the normal two step intake: the
     * job waits for the receipt and the received quantity stays empty until it is
     * actually counted.
     */
    @Test public void aWaitingStageKeepsTheReceiptStepAndAnEmptyReceivedQuantity() {
        Fixture fixture = fixtureAtColoring("WAIT_RECEIVE");

        Map<String,Object> scanned = coloring.scan(fixture.orderNo, null);

        @SuppressWarnings("unchecked")
        Map<String,Object> job = (Map<String,Object>) scanned.get("job");
        assertEquals("WAIT_RECEIVE", job.get("status"));
        assertNull(job.get("received_qty"));
    }

    @Test public void theBoardUsesTheColoringArrivalBeforeAndAfterAnOrderIsScanned() {
        Fixture fixture = fixtureAtColoring("WAIT_RECEIVE");
        // The arrival falls on the final selected factory day.
        jdbc.update("UPDATE badge_order_stage SET handed_off_at=TIMESTAMPADD(SECOND,"
            + "TIMESTAMPDIFF(SECOND,DATE_ADD(UTC_TIMESTAMP(),INTERVAL 8 HOUR),NOW()),CAST(? AS DATETIME))"
            + " WHERE stage_id=?","2026-12-24 23:59:59",fixture.coloringStageId);
        loginColoring(1L);
        Map<String,String> filters = new java.util.LinkedHashMap<>();
        filters.put("search", fixture.orderNo);
        filters.put("dateFrom", "2026-12-22");
        filters.put("dateTo", "2026-12-23");
        assertEquals(0L,coloring.taskBoard(filters).get("total"));
        filters.put("dateTo", "2026-12-24");
        assertOnlyBoardKind(filters, "INTAKE");

        coloring.scan(fixture.orderNo, null);
        assertOnlyBoardKind(filters, "PRODUCTION");
        filters.put("dateTo", "2026-12-23");
        assertEquals(0L,coloring.taskBoard(filters).get("total"));
        filters.remove("dateFrom");
        filters.remove("dateTo");
        assertOnlyBoardKind(filters, "PRODUCTION");
    }

    private void assertOnlyBoardKind(Map<String,String> filters, String expectedKind) {
        Map<String,Object> result = coloring.taskBoard(filters);
        assertEquals(1L,result.get("total"));
        List<?> rows=(List<?>)result.get("rows");
        assertEquals(1,rows.size());
        assertEquals(expectedKind,((Map<?,?>)rows.get(0)).get("kind"));
    }

    /** A coating route order used to be rejected; the coloring workbench now accepts it. */
    @Test public void aCoatingRouteOrderCanBeScanned() {
        Fixture fixture = fixtureAtColoring("WAIT_RECEIVE");
        jdbc.update("INSERT INTO mes_coat_route(source_stage_id,target_stage_id,check_mode,allow_split,actor_id,basis,arrival_only) "
            + "VALUES (?,?,'REQUIRED',0,1,'test-coat-route',1)", fixture.platingStageId, fixture.coloringStageId);

        Map<String,Object> scanned = coloring.scan(fixture.orderNo, null);

        @SuppressWarnings("unchecked")
        Map<String,Object> job = (Map<String,Object>) scanned.get("job");
        assertEquals("WAIT_RECEIVE", job.get("status"));
        assertEquals(1, countJobs(fixture.coloringStageId));
    }

    /**
     * After the coloring report the printing stage waits for its own receipt. The
     * coloring stage must not decide for the printing department when it starts.
     */
    @Test public void theReportLeavesThePrintingStageWaitingForItsReceipt() {
        Fixture fixture = fixtureAtColoring("IN_PROGRESS");
        handOver(fixture, 45);

        Map<String,Object> scanned = coloring.scan(fixture.orderNo, null);
        long jobId = ((Number)scanned.get("id")).longValue();
        coloring.assign(jobId, body("a", "上色甲", 45));
        coloring.completeProgress(jobId, COLORING);
        coloring.completeProgress(jobId, SAMPLE_PROCESS);
        Map<String,Object> request = inspectionBody(jobId);
        request.put("reviewVersion",coloring.detail(jobId).get("reviewVersion"));
        Map<String,Object> inspection = coloring.inspect(jobId, request);
        long inspectionId = ((Number)inspection.get("id")).longValue();
        Map<String,Object> reportBody = report("r", inspectionId);
        reportBody.put("reviewVersion",request.get("reviewVersion"));
        assertEquals(Integer.valueOf(409),assertThrows(ServiceException.class,()->coloring.report(jobId,reportBody)).getCode());
        reportBody.put("reviewVersion",coloring.detail(jobId).get("reviewVersion"));
        Map<String,Object> confirmation = coloring.report(jobId, reportBody);

        assertEquals("WAIT_RECEIVE", stageStatus(fixture.printingStageId));
        assertEquals("DONE", stageStatus(fixture.coloringStageId));
        assertEquals("DONE", jobStatus(jobId));
        assertEquals(45, ((Number)confirmation.get("quantity")).intValue());
        Map<?,?> flow = (Map<?,?>)confirmation.get("flow");
        assertEquals(fixture.printingStageId, ((Number)flow.get("currentStageId")).longValue());
        assertEquals("WAIT_RECEIVE", flow.get("nextStageStatus"));
        Map<?,?> next = (Map<?,?>)coloring.detail(jobId).get("nextStage");
        assertEquals(PRINTING, next.get("workshopCode"));
        assertEquals(flow.get("nextStageName"), next.get("workshopName"));
        assertEquals("WAIT_RECEIVE", next.get("status"));
        Map<String,Object> replay = coloring.report(jobId, reportBody);
        assertEquals(Boolean.TRUE, replay.get("flowAdvanced"));
        assertEquals(flow.get("nextStageName"), ((Map<?,?>)replay.get("flow")).get("nextStageName"));
        assertEquals(45, ((Number)replay.get("quantity")).intValue());
    }

    @Test public void coloringQualityKeepsEachInspectionPortionLinkedToItsAssignment() {
        Fixture fixture = fixtureAtColoring("IN_PROGRESS");
        handOver(fixture, 45);
        long jobId = ((Number)coloring.scan(fixture.orderNo, null).get("id")).longValue();
        coloring.assign(jobId, body("a", "上色甲", 45));
        jdbc.update("UPDATE badge_order_flow SET template_version='multi-v1' WHERE workorder_id=?", fixture.orderId);
        jdbc.update("INSERT INTO mes_quality_policy(workorder_id,start_after,enabled,strict_photos,modes,actor)"
                + " VALUES (?,0,1,0,JSON_OBJECT(),?)", fixture.orderId, COLOR_OPERATOR);
        for (String node : Arrays.asList(COLORING, SAMPLE_PROCESS)) {
            RuntimeException error = assertThrows(RuntimeException.class, () -> coloring.completeProgress(jobId, node));
            assertEquals("请完成本次质检", error.getMessage());
            Map<?,?> data = (Map<?,?>)ReflectionTestUtils.getField(error, "data");
            assertEquals(node, data.get("code"));
            assertEquals(50, data.get("quantity"));
            jdbc.update("UPDATE mes_quality_policy SET enabled=0 WHERE workorder_id=?", fixture.orderId);
            coloring.completeProgress(jobId, node);
            jdbc.update("UPDATE mes_quality_policy SET enabled=1 WHERE workorder_id=?", fixture.orderId);
        }
        Map<String,Object> first = inspectionBody(jobId, 20);
        first.put("reviewVersion",coloring.detail(jobId).get("reviewVersion"));
        long inspection = ((Number)coloring.inspect(jobId, first).get("id")).longValue();
        coloring.inspect(jobId, first);
        Map<String,Object> stale = inspectionBody(jobId, 20);
        stale.put("reviewVersion",first.get("reviewVersion"));
        assertEquals(Integer.valueOf(409),assertThrows(ServiceException.class,()->coloring.inspect(jobId,stale)).getCode());
        coloring.inspect(jobId, inspectionBody(jobId, 25));
        String prefix = "ASSIGN-" + firstAssignmentId(jobId) + "-";
        assertEquals(Arrays.asList(prefix + "0:20", prefix + inspection + ":25"),
            jdbc.queryForList("SELECT CONCAT(batch_key,':',quantity) FROM mes_quality_check"
                + " WHERE stage_id=? AND origin='NATIVE' AND status='PASS' ORDER BY id", String.class, fixture.sampleStageId));
    }

    @Test public void administratorCanConfirmExceptionalIntakeWithoutAColoringRoleButMustMatchQuantity() {
        withFormalHandoffs(handoffs -> {
            Fixture fixture = fixtureAtColoring("WAIT_RECEIVE");
            authorizeHandoff(fixture);
            long jobId = ((Number)coloring.scan(fixture.orderNo, null).get("id")).longValue();
            receiveException(handoffs, fixture, 18);
            Map<String,Object> receive = new java.util.LinkedHashMap<>();
            receive.put("operationId", operationId());
            receive.put("receivedQty", 18);
            loginColoring(880105L);
            assertEquals(Integer.valueOf(403), assertThrows(ServiceException.class, () -> coloring.receive(jobId, receive)).getCode());

            SysUser admin = new SysUser();
            admin.setUserId(1L);
            admin.setUserName("admin");
            LoginUser principal = new LoginUser(1L, 1L, admin, Collections.singleton("*:*:*"));
            SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, Collections.emptyList()));
            assertEquals(Boolean.TRUE, coloring.detail(jobId).get("canOperate"));
            receive.put("receivedQty", 19);
            assertEquals(Integer.valueOf(409), assertThrows(ServiceException.class, () -> coloring.receive(jobId, receive)).getCode());
            receive.put("receivedQty", 18);
            coloring.receive(jobId, receive);
            assertEquals("WAIT_ASSIGN", jobStatus(jobId));
            assertEquals(18, ((Number)coloring.detail(jobId).get("received_qty")).intValue());
        });
    }

    @Test public void exceptionalReceiptOpensColoringAtActualQuantityButReportWaitsForTheUpstreamApproval() {
        withFormalHandoffs(handoffs -> {
            Fixture fixture = fixtureAtColoring("WAIT_RECEIVE");
            authorizeHandoff(fixture);
            long jobId = ((Number)coloring.scan(fixture.orderNo, null).get("id")).longValue();
            assertEquals("WAIT_RECEIVE", jobStatus(jobId));

            long versionBeforeReceipt = flowVersion(fixture.orderId);
            long receiptId = receiveException(handoffs, fixture, 18);
            assertEquals("IN_PROGRESS", stageStatus(fixture.coloringStageId));
            long receiptVersion = flowVersion(fixture.orderId);
            assertTrue(receiptVersion >= versionBeforeReceipt);
            assertEquals(18, ((Number)coloring.detail(jobId).get("quantity")).intValue());

            Map<String,Object> receive = new java.util.LinkedHashMap<>();
            receive.put("operationId", operationId());
            receive.put("receivedQty", 50);
            assertEquals(Integer.valueOf(409), assertThrows(ServiceException.class, () -> coloring.receive(jobId, receive)).getCode());
            receive.put("receivedQty", 18);
            coloring.receive(jobId, receive);
            assertEquals(Boolean.TRUE, coloring.receive(jobId, receive).get("duplicate"));
            assertEquals(receiptVersion, flowVersion(fixture.orderId));
            assertEquals("WAIT_ASSIGN", jobStatus(jobId));
            assertEquals(18, ((Number)coloring.detail(jobId).get("received_qty")).intValue());
            coloring.assign(jobId, body("a", "上色甲", 18));
            coloring.completeProgress(jobId, COLORING);
            coloring.completeProgress(jobId, SAMPLE_PROCESS);
            long inspectionId = ((Number)coloring.inspect(jobId, inspectionBody(jobId, 18)).get("id")).longValue();

            Map<String,Object> report = report("r", inspectionId);
            ServiceException pending = assertThrows(ServiceException.class, () -> coloring.report(jobId, report));
            assertEquals(Integer.valueOf(409), pending.getCode());
            assertTrue(pending.getMessage().contains("待确认") && pending.getMessage().contains("补报审批"));
            assertEquals("WAIT_REPORT", jobStatus(jobId));
            assertEquals("BLOCKED", stageStatus(fixture.printingStageId));
            assertEquals(Integer.valueOf(0), jdbc.queryForObject(
                "SELECT COUNT(*) FROM mes_coloring_report WHERE job_id=?", Integer.class, jobId));

            approveException(handoffs, fixture, receiptId);
            coloring.report(jobId, report);
            assertEquals("DONE", jobStatus(jobId));
            assertEquals("WAIT_RECEIVE", stageStatus(fixture.printingStageId));
            assertEquals(Integer.valueOf(18), jdbc.queryForObject(
                "SELECT quantity FROM mes_coloring_report WHERE job_id=?", Integer.class, jobId));
        });
    }

    @Test public void earlyReceiptStartsColoringWithoutPlannedCountAndPreservesLegacyNativeQuantity() {
        withFormalHandoffs(handoffs -> {
            Fixture fixture = fixtureAtColoring("BLOCKED");
            authorizeHandoff(fixture);
            jdbc.update("UPDATE badge_order_flow SET current_stage_id=? WHERE workorder_id=?", fixture.platingStageId, fixture.orderId);
            jdbc.update("UPDATE badge_order_stage SET stage_status='IN_PROGRESS' WHERE stage_id=?", fixture.platingStageId);
            handOver(fixture, 31);

            receiveException(handoffs, fixture, 7);
            List<Map<String,Object>> scans = scanTogether(fixture.orderNo);
            Map<String,Object> first = scans.get(0);
            long jobId = ((Number)first.get("id")).longValue();
            assertEquals(first.get("id"), scans.get(1).get("id"));
            assertTrue(!first.get("duplicate").equals(scans.get(1).get("duplicate")));
            assertEquals("WAIT_ASSIGN", jobStatus(jobId));
            assertEquals(38, ((Number)coloring.detail(jobId).get("received_qty")).intValue());
            assertEquals(fixture.coloringStageId, jdbc.queryForObject(
                "SELECT current_stage_id FROM badge_order_flow WHERE workorder_id=?", Long.class, fixture.orderId).longValue());
            assertEquals("IN_PROGRESS", stageStatus(fixture.platingStageId));
            assertEquals(Boolean.TRUE, coloring.scan(fixture.orderNo, null).get("duplicate"));
            assertEquals(1, countJobs(fixture.coloringStageId));
        });
    }

    private List<Map<String,Object>> scanTogether(String orderNo) {
        ExecutorService workers = Executors.newFixedThreadPool(2);
        CyclicBarrier bothReady = new CyclicBarrier(2);
        Callable<Map<String,Object>> scan = () -> {
            login();
            try {
                bothReady.await(10, TimeUnit.SECONDS);
                return coloring.scan(orderNo, null);
            } finally {
                SecurityContextHolder.clearContext();
            }
        };
        try {
            Future<Map<String,Object>> first = workers.submit(scan);
            Future<Map<String,Object>> second = workers.submit(scan);
            return Arrays.asList(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS));
        } catch (Exception failure) {
            throw new AssertionError("Concurrent scan did not converge on one coloring job", failure);
        } finally {
            workers.shutdownNow();
        }
    }

    @Test public void coloringSubstagesKeepIndependentReceiptsAndCannotReleasePendingWork() {
        withFormalHandoffs(handoffs -> {
            Fixture fixture = fixtureAtColoring("WAIT_RECEIVE");
            authorizeHandoff(fixture);
            long baseReceipt = receiveException(handoffs, fixture, 18);
            long jobId = ((Number)coloring.scan(fixture.orderNo, null).get("id")).longValue();
            coloring.assign(jobId, body("a", "上色甲", 18));
            coloring.completeProgress(jobId, COLORING);
            assertEquals(Integer.valueOf(409), assertThrows(ServiceException.class, () ->
                receiveException(handoffs, fixture, fixture.sampleProcessStageId, 11)).getCode());
            approveException(handoffs, fixture, baseReceipt);

            long sampleProcessReceipt = receiveException(handoffs, fixture, fixture.sampleProcessStageId, 11);
            assertEquals("IN_PROGRESS", stageStatus(fixture.sampleProcessStageId));
            assertEquals(fixture.coloringStageId, currentStage(fixture.orderId));
            assertEquals(11, coloring.detail(jobId).get("sampleProcessReceiptQuantity"));
            coloring.completeProgress(jobId, SAMPLE_PROCESS);
            assertEquals(Integer.valueOf(409), assertThrows(ServiceException.class, () ->
                coloring.inspect(jobId, inspectionBody(jobId, 11))).getCode());
            assertEquals(Integer.valueOf(409), assertThrows(ServiceException.class, () ->
                receiveException(handoffs, fixture, fixture.sampleStageId, 16)).getCode());
            approveColoringException(handoffs, fixture, fixture.coloringStageId, sampleProcessReceipt);

            long sampleReceipt = receiveException(handoffs, fixture, fixture.sampleStageId, 16);
            assertEquals("IN_PROGRESS", stageStatus(fixture.sampleStageId));
            assertEquals(fixture.coloringStageId, currentStage(fixture.orderId));
            assertEquals(16, coloring.detail(jobId).get("sampleReceiptQuantity"));
            assertEquals(18, ((Number)coloring.detail(jobId).get("received_qty")).intValue());
            assertEquals(Integer.valueOf(409), assertThrows(ServiceException.class, () ->
                coloring.inspect(jobId, inspectionBody(jobId, 17))).getCode());
            long inspectionId = ((Number)coloring.inspect(jobId, inspectionBody(jobId, 16)).get("id")).longValue();
            Map<String,Object> report = report("r", inspectionId);
            assertEquals(Integer.valueOf(409), assertThrows(ServiceException.class, () -> coloring.report(jobId, report)).getCode());
            assertEquals("BLOCKED", stageStatus(fixture.printingStageId));
            approveColoringException(handoffs, fixture, fixture.sampleProcessStageId, sampleReceipt);
            coloring.report(jobId, report);
            assertEquals("DONE", stageStatus(fixture.coloringStageId));
            assertEquals("DONE", stageStatus(fixture.sampleProcessStageId));
            assertEquals("DONE", stageStatus(fixture.sampleStageId));
            assertEquals("WAIT_RECEIVE", stageStatus(fixture.printingStageId));
            assertEquals(Integer.valueOf(16), jdbc.queryForObject(
                "SELECT quantity FROM mes_coloring_report WHERE job_id=?", Integer.class, jobId));
            assertEquals(1, countJobs(fixture.coloringStageId));
        });
    }

    @Test public void lateColoringReportPreservesPrintingThatAlreadyReceivedAnException() {
        withFormalHandoffs(handoffs -> {
            Fixture fixture = fixtureAtColoring("IN_PROGRESS");
            authorizeHandoff(fixture);
            handOver(fixture, 45);
            long jobId = ((Number)coloring.scan(fixture.orderNo, null).get("id")).longValue();
            coloring.assign(jobId, body("a", "上色甲", 45));
            coloring.completeProgress(jobId, COLORING);
            coloring.completeProgress(jobId, SAMPLE_PROCESS);
            long inspectionId = ((Number)coloring.inspect(jobId, inspectionBody(jobId)).get("id")).longValue();

            loginPrintingReceiver();
            long printingReceipt;
            try {
                printingReceipt = receiveException(handoffs, fixture, fixture.printingStageId, 40);
            } finally {
                login();
            }
            assertEquals(fixture.coloringStageId, currentStage(fixture.orderId));
            assertEquals("IN_PROGRESS", stageStatus(fixture.printingStageId));
            Map<String,Object> printingStart = printingStart(fixture.printingStageId);
            assertEquals(PRINTING_RECEIVER, ((Number)printingStart.get("received_by")).longValue());
            assertEquals(Integer.valueOf(409), assertThrows(ServiceException.class, () ->
                approveColoringException(handoffs, fixture, fixture.sampleStageId, printingReceipt)).getCode());

            coloring.report(jobId, report("r", inspectionId));
            assertEquals("DONE", stageStatus(fixture.sampleStageId));
            assertEquals(fixture.printingStageId, currentStage(fixture.orderId));
            assertEquals("IN_PROGRESS", stageStatus(fixture.printingStageId));
            assertEquals(printingStart, printingStart(fixture.printingStageId));
            assertEquals(Integer.valueOf(0), jdbc.queryForObject(
                "SELECT COUNT(*) FROM badge_order_flow_event WHERE stage_id=? AND event_type='HANDOFF_READY'",
                Integer.class, fixture.printingStageId));
            assertEquals(Integer.valueOf(409), assertThrows(ServiceException.class, () ->
                handoffs.assertSpecializedReleaseAllowed(fixture.orderId, fixture.printingStageId, 1)).getCode());
            approveColoringException(handoffs, fixture, fixture.sampleStageId, printingReceipt);
            handoffs.assertSpecializedReleaseAllowed(fixture.orderId, fixture.printingStageId, 1);
            assertEquals(printingStart, printingStart(fixture.printingStageId));
        });
    }

    private void withFormalHandoffs(java.util.function.Consumer<StageExceptionService> scenario) {
        StageExceptionService handoffs = new StageExceptionService(jdbc);
        ReflectionTestUtils.setField(coloring, "stageExceptions", handoffs);
        String original = jdbc.queryForObject(
            "SELECT config_value FROM sys_config WHERE config_key='forgeflow.flow.stageHandoffs.enabled'", String.class);
        try {
            jdbc.update("UPDATE sys_config SET config_value='true' WHERE config_key='forgeflow.flow.stageHandoffs.enabled'");
            scenario.accept(handoffs);
        } finally {
            jdbc.update("UPDATE sys_config SET config_value=? WHERE config_key='forgeflow.flow.stageHandoffs.enabled'", original);
        }
    }

    private void authorizeHandoff(Fixture fixture) {
        jdbc.update("INSERT INTO mes_plating_route_confirmation(stage_id,next_stage_id,actor_id,note)"
            + " VALUES (?,?,1,'disposable N011 handoff test')", fixture.platingStageId, fixture.coloringStageId);
        jdbc.update("INSERT IGNORE INTO badge_user_department(user_id,workshop_id)"
            + " SELECT ?,workshop_id FROM badge_order_stage WHERE stage_id IN (?,?,?)",
            COLOR_OPERATOR, fixture.coloringStageId, fixture.sampleProcessStageId, fixture.sampleStageId);
        jdbc.update("INSERT IGNORE INTO badge_user_department(user_id,workshop_id)"
            + " SELECT ?,workshop_id FROM badge_order_stage WHERE stage_id IN (?,?,?)",
            COLORING_APPROVER, fixture.coloringStageId, fixture.sampleProcessStageId, fixture.sampleStageId);
        jdbc.update("INSERT IGNORE INTO badge_user_department(user_id,workshop_id)"
            + " SELECT ?,workshop_id FROM badge_order_stage WHERE stage_id=?", PLATING_APPROVER, fixture.platingStageId);
        jdbc.update("INSERT IGNORE INTO badge_user_department(user_id,workshop_id)"
            + " SELECT ?,workshop_id FROM badge_order_stage WHERE stage_id=?", PRINTING_RECEIVER, fixture.printingStageId);
    }

    private long receiveException(StageExceptionService handoffs, Fixture fixture, int quantity) {
        return receiveException(handoffs, fixture, fixture.coloringStageId, quantity);
    }

    private long receiveException(StageExceptionService handoffs, Fixture fixture, long targetStageId, int quantity) {
        StageExceptionService.Input receipt = new StageExceptionService.Input();
        receipt.operationId = operationId();
        receipt.stageId = targetStageId;
        receipt.attemptNo = 1;
        receipt.quantity = (long) quantity;
        receipt.reference = "COLORING-" + targetStageId + "-" + quantity;
        receipt.reason = "隔离测试实际收货";
        List<?> receipts = (List<?>)handoffAction(handoffs, fixture.orderId, "exception-receive", receipt).get("exceptionReceipts");
        return receipts.stream().map(Map.class::cast).filter(row -> receipt.reference.equals(row.get("reference")))
            .mapToLong(row -> ((Number)row.get("receiptId")).longValue()).findFirst().getAsLong();
    }

    private void approveException(StageExceptionService handoffs, Fixture fixture, long receiptId) {
        SysUser user = new SysUser();
        user.setUserId(PLATING_APPROVER);
        user.setUserName("plating-approval-test");
        LoginUser principal = new LoginUser(PLATING_APPROVER, 1L, user, Collections.singleton("badge:flow:complete"));
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(principal, null, Collections.emptyList()));
        approveException(handoffs, fixture, fixture.platingStageId, receiptId);
    }

    private void approveColoringException(StageExceptionService handoffs, Fixture fixture, long sourceStageId, long receiptId) {
        loginColoring(COLORING_APPROVER);
        approveException(handoffs, fixture, sourceStageId, receiptId);
    }

    private void approveException(StageExceptionService handoffs, Fixture fixture, long sourceStageId, long receiptId) {
        StageExceptionService.Input approve = new StageExceptionService.Input();
        approve.operationId = operationId();
        approve.stageId = sourceStageId;
        approve.receiptId = receiptId;
        approve.accepted = true;
        try {
            handoffAction(handoffs, fixture.orderId, "approve-exception", approve);
        } finally {
            login();
        }
    }

    private Map<String,Object> handoffAction(StageExceptionService handoffs, long orderId, String action,
                                              StageExceptionService.Input input) {
        return new TransactionTemplate(context.getBean(PlatformTransactionManager.class))
            .execute(transaction -> handoffs.action(orderId, action, input));
    }

    private long flowVersion(long orderId) {
        return jdbc.queryForObject("SELECT version FROM badge_order_flow WHERE workorder_id=?", Long.class, orderId);
    }

    private long currentStage(long orderId) {
        return jdbc.queryForObject("SELECT current_stage_id FROM badge_order_flow WHERE workorder_id=?", Long.class, orderId);
    }

    private Map<String,Object> printingStart(long stageId) {
        return jdbc.queryForMap("SELECT handed_off_at,received_at,received_by FROM badge_order_stage WHERE stage_id=?", stageId);
    }

    private void loginPrintingReceiver() {
        SysUser user = new SysUser();
        user.setUserId(PRINTING_RECEIVER);
        user.setUserName("printing-receiver-test");
        LoginUser principal = new LoginUser(PRINTING_RECEIVER, 1L, user, Collections.singleton("mes:printing:work"));
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(principal, null, Collections.emptyList()));
    }

    @Test public void assignmentRetryKeepsOneSplitUntilUserExplicitlyAddsAnother() throws Exception {
        Fixture fixture = fixtureAtColoring("IN_PROGRESS");
        handOver(fixture, 45);
        long jobId = ((Number) coloring.scan(fixture.orderNo,null).get("id")).longValue();
        Map<String,Object> first = body("a","上色甲",20);
        first.put("expectedAssigned", 0);
        first.put("expectedReceived", 45);
        String operation = (String)first.get("operationId");
        assertEquals(false, coloring.assignmentReceipt(jobId, operation).get("found"));
        Map<String,Object> result = coloring.assign(jobId, first);
        assertEquals(result.get("id"), coloring.assign(jobId,first).get("id"));
        Map<String,Object> receipt = receiptAfterCommit(jobId, () -> coloring.assignmentReceipt(jobId, operation));
        assertEquals(true, receipt.get("found"));
        assertEquals(false, receipt.get("voided"));
        assertEquals(result.get("id"), receipt.get("id"));
        assertEquals(20, receipt.get("quantity"));
        assertEquals("上色甲", receipt.get("workerName"));
        Map<String,Object> stale = body("stale", "上色乙", 15);
        stale.put("expectedAssigned", 0);
        assertEquals(Integer.valueOf(409), assertThrows(ServiceException.class, () -> coloring.assign(jobId, stale)).getCode());
        stale.put("expectedAssigned", 20);
        stale.put("expectedReceived", 50);
        assertEquals(Integer.valueOf(409), assertThrows(ServiceException.class, () -> coloring.assign(jobId, stale)).getCode());
        assertEquals(false, coloring.assignmentReceipt(jobId, (String)stale.get("operationId")).get("found"));
        try {
            loginPrintingReceiver();
            assertEquals(Integer.valueOf(403), assertThrows(ServiceException.class,
                () -> coloring.assignmentReceipt(jobId, operation)).getCode());
            loginColoring(COLORING_APPROVER);
            assertEquals(Integer.valueOf(404), assertThrows(ServiceException.class,
                () -> coloring.assignmentReceipt(jobId, operation)).getCode());
        } finally {
            login();
        }
        assertEquals(result.get("id"), coloring.assign(jobId, first).get("id"));
        first.put("quantity", 21);
        assertEquals(Integer.valueOf(409), assertThrows(ServiceException.class, () -> coloring.assign(jobId, first)).getCode());
        assertEquals(Integer.valueOf(20), jdbc.queryForObject("SELECT SUM(quantity) FROM mes_coloring_assignment WHERE job_id=?",Integer.class,jobId));
        coloring.assign(jobId, body("b","上色甲",20));
        assertEquals(Integer.valueOf(40), jdbc.queryForObject("SELECT SUM(quantity) FROM mes_coloring_assignment WHERE job_id=?",Integer.class,jobId));
    }

    @Test public void concurrentAssignmentsRequireRecheckingTheUpdatedSplit() throws Exception {
        Fixture fixture = fixtureAtColoring("IN_PROGRESS");
        handOver(fixture, 45);
        long jobId = ((Number)coloring.scan(fixture.orderNo, null).get("id")).longValue();
        TransactionTemplate tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        ExecutorService workers = Executors.newFixedThreadPool(2);
        CyclicBarrier ready = new CyclicBarrier(2);
        Callable<Integer> assign = () -> {
            int actor = ready.await(15, TimeUnit.SECONDS);
            loginColoring(actor == 0 ? COLOR_OPERATOR : COLORING_APPROVER);
            try {
                Map<String,Object> form = body("split", actor == 0 ? "上色甲" : "上色乙", 20);
                form.put("expectedAssigned", 0);
                form.put("expectedReceived", 45);
                tx.execute(status -> coloring.assign(jobId, form));
                return 200;
            } catch (ServiceException ex) {
                return ex.getCode();
            } finally {
                SecurityContextHolder.clearContext();
            }
        };
        try {
            Future<Integer> first = workers.submit(assign), second = workers.submit(assign);
            List<Integer> outcomes = Arrays.asList(first.get(30, TimeUnit.SECONDS), second.get(30, TimeUnit.SECONDS));
            Collections.sort(outcomes);
            assertEquals(Arrays.asList(200, 409), outcomes);
            assertEquals(Integer.valueOf(20), jdbc.queryForObject(
                "SELECT SUM(quantity) FROM mes_coloring_assignment WHERE job_id=?", Integer.class, jobId));
        } finally {
            workers.shutdownNow();
        }
    }

    // A lookup must not report a missing receipt while a writer still holds the job lock.
    private Map<String,Object> receiptAfterCommit(long jobId, java.util.function.Supplier<Map<String,Object>> read)
            throws Exception {
        TransactionTemplate tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        ExecutorService lookup = Executors.newSingleThreadExecutor();
        CountDownLatch started = new CountDownLatch(1);
        try {
            Future<Map<String,Object>> result = tx.execute(status -> {
                jdbc.queryForObject("SELECT job_id FROM mes_coloring_job WHERE job_id=? FOR UPDATE", Long.class, jobId);
                Future<Map<String,Object>> task = lookup.submit(() -> {
                    login();
                    try {
                        return tx.execute(other -> { started.countDown(); return read.get(); });
                    } finally {
                        SecurityContextHolder.clearContext();
                    }
                });
                try {
                    assertTrue(started.await(10, TimeUnit.SECONDS));
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(ex);
                }
                assertThrows(TimeoutException.class, () -> task.get(300, TimeUnit.MILLISECONDS));
                return task;
            });
            return result.get(10, TimeUnit.SECONDS);
        } finally {
            lookup.shutdownNow();
        }
    }

    @Test public void inspectionReceiptReportsStoredCountsAndRejectsAChangedRetry() throws Exception {
        Fixture fixture = fixtureAtColoring("IN_PROGRESS");
        handOver(fixture, 45);
        long jobId = ((Number) coloring.scan(fixture.orderNo,null).get("id")).longValue();
        coloring.assign(jobId,body("a","上色甲",45));
        coloring.completeProgress(jobId,COLORING);
        coloring.completeProgress(jobId,SAMPLE_PROCESS);
        Map<String,Object> first = inspectionBody(jobId,10);
        String operation = (String) first.get("operationId");
        assertEquals(Integer.valueOf(404),assertThrows(ServiceException.class, () -> coloring.inspectionReceipt(jobId,operation)).getCode());
        org.springframework.web.multipart.MultipartFile photo = testPhoto(12);
        Map<String,Object> result = coloring.inspect(jobId,first,Collections.singletonList(photo));
        Map<String,Object> replay = coloring.inspect(jobId,first,Collections.singletonList(photo));
        assertEquals(result.get("id"),replay.get("id"));
        assertEquals(10L,replay.get("passedQty"));
        assertEquals(replay,receiptAfterCommit(jobId, () -> coloring.inspectionReceipt(jobId,operation)));
        assertEquals(Integer.valueOf(404),assertThrows(ServiceException.class, () -> coloring.inspectionReceipt(jobId+1,operation)).getCode());
        Map<String,Object> changed = inspectionBody(jobId,20);
        changed.put("operationId",operation);
        assertEquals(Integer.valueOf(409),assertThrows(ServiceException.class, () -> coloring.inspect(jobId,changed,Collections.singletonList(photo))).getCode());
        assertEquals(Integer.valueOf(409),assertThrows(ServiceException.class, () -> coloring.inspect(jobId,first)).getCode());
        assertEquals(Integer.valueOf(409),assertThrows(ServiceException.class, () -> coloring.inspect(jobId,first,Collections.singletonList(testPhoto(33)))).getCode());
        loginColoring(COLORING_APPROVER);
        assertEquals(Integer.valueOf(404),assertThrows(ServiceException.class, () -> coloring.inspectionReceipt(jobId,operation)).getCode());
        assertEquals(Integer.valueOf(409),assertThrows(ServiceException.class, () -> coloring.inspect(jobId,first,Collections.singletonList(photo))).getCode());
        assertEquals(Integer.valueOf(10),jdbc.queryForObject("SELECT SUM(passed_qty) FROM mes_coloring_inspection WHERE job_id=?",Integer.class,jobId));
        assertEquals(Integer.valueOf(1),jdbc.queryForObject("SELECT COUNT(*) FROM mes_coloring_inspection WHERE job_id=?",Integer.class,jobId));
    }

    @Test public void lostUploadAndReplacementResponsesDoNotDuplicatePhotos() throws Exception {
        Fixture fixture = fixtureAtColoring("IN_PROGRESS");
        handOver(fixture, 45);
        long jobId = ((Number) coloring.scan(fixture.orderNo,null).get("id")).longValue();
        coloring.assign(jobId, body("a","上色甲",45));
        String op = operationId();
        org.springframework.web.multipart.MultipartFile image = testPhoto(16);
        assertEquals(Integer.valueOf(404), assertThrows(ServiceException.class, () -> coloring.progressPhotoReceipt(jobId,op)).getCode());
        long photoId = ((Number)coloring.uploadProgressPhoto(jobId,COLORING,op,image).get("photoId")).longValue();
        assertEquals(photoId,coloring.uploadProgressPhoto(jobId,COLORING,op,image).get("photoId"));
        assertEquals(photoId,receiptAfterCommit(jobId, () -> coloring.progressPhotoReceipt(jobId,op)).get("photoId"));
        assertEquals(Integer.valueOf(409), assertThrows(ServiceException.class,
            () -> coloring.uploadProgressPhoto(jobId,COLORING,op,testPhoto(22))).getCode());
        assertEquals(Integer.valueOf(409), assertThrows(ServiceException.class,
            () -> coloring.uploadProgressPhoto(jobId,SAMPLE_PROCESS,op,image)).getCode());
        long next = ((Number)coloring.uploadProgressPhoto(jobId,COLORING,operationId(),image).get("photoId")).longValue();
        String replace = operationId();
        long changed = ((Number)coloring.replaceProgressPhoto(jobId,photoId,replace,testPhoto(23)).get("photoId")).longValue();
        assertEquals(changed,coloring.replaceProgressPhoto(jobId,photoId,replace,testPhoto(23)).get("photoId"));
        assertEquals(photoId,coloring.progressPhotoReceipt(jobId,replace).get("replacedPhotoId"));
        assertEquals(true,coloring.progressPhotoReceipt(jobId,op).get("removed"));
        assertEquals(Integer.valueOf(409),assertThrows(ServiceException.class,
            () -> coloring.replaceProgressPhoto(jobId,next,replace,testPhoto(23))).getCode());
        loginColoring(COLORING_APPROVER);
        assertEquals(Integer.valueOf(404),assertThrows(ServiceException.class, () -> coloring.progressPhotoReceipt(jobId,op)).getCode());
        assertEquals(Integer.valueOf(2), jdbc.queryForObject("SELECT COUNT(*) FROM mes_coloring_progress_photo WHERE job_id=? AND removed_at IS NULL",Integer.class,jobId));
    }

    private org.springframework.mock.web.MockMultipartFile testPhoto(int color) throws Exception {
        java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(64,64,java.awt.image.BufferedImage.TYPE_INT_RGB);
        image.setRGB(0,0,color);
        java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(image,"png",output);
        return new org.springframework.mock.web.MockMultipartFile("photos","sample.png","image/png",output.toByteArray());
    }

    // ---------- helpers ----------

    private Map<String,Object> body(String operation, String worker, int quantity) {
        Map<String,Object> map = new java.util.LinkedHashMap<>();
        map.put("operationId", operationId());
        map.put("workerName", worker);
        map.put("quantity", quantity);
        return map;
    }

    private Map<String,Object> report(String operation, long inspectionId) {
        Map<String,Object> map = new java.util.LinkedHashMap<>();
        map.put("operationId", operationId());
        map.put("inspectionId", inspectionId);
        return map;
    }

    /** The quality inspection is entered per person, one item per split row. */
    private Map<String,Object> inspectionBody(long jobId) {
        return inspectionBody(jobId, 45);
    }

    private Map<String,Object> inspectionBody(long jobId, int passedQty) {
        Map<String,Object> item = new java.util.LinkedHashMap<>();
        item.put("assignmentId", firstAssignmentId(jobId));
        item.put("passedQty", passedQty);
        item.put("rejectedQty", 0);
        item.put("reworkQty", 0);
        Map<String,Object> map = new java.util.LinkedHashMap<>();
        map.put("operationId", operationId());
        map.put("items", Collections.singletonList(item));
        return map;
    }

    private long firstAssignmentId(long jobId) {
        return jdbc.queryForObject("SELECT assignment_id FROM mes_coloring_assignment WHERE job_id=? ORDER BY assignment_id LIMIT 1",
            Long.class, jobId);
    }

    private String jobStatus(long jobId) {
        return jdbc.queryForObject("SELECT status FROM mes_coloring_job WHERE job_id=?", String.class, jobId);
    }

    private String stageStatus(long stageId) {
        return jdbc.queryForObject("SELECT stage_status FROM badge_order_stage WHERE stage_id=?", String.class, stageId);
    }

    private int countJobs(long stageId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM mes_coloring_job WHERE stage_id=?", Integer.class, stageId);
    }

    /** Record the hand-over the plating stage performed towards the coloring stage. */
    private void handOver(Fixture fixture, int quantity) {
        long dispatchId = dispatchId();
        long returnId = returnId(dispatchId);
        long returnLineId = returnLineId(dispatchId, returnId, fixture);
        long inspectionId = inspectionId(returnLineId, quantity);
        jdbc.update("INSERT INTO mes_plating_handoff(dispatch_id,return_id,handoff_at,next_stage_id,next_stage_name,"
            + "next_receiver_id,status,created_by,operation_id,confirmed_at) VALUES (?,?,NOW(),?,'上色',1,'CONFIRMED',1,?,NOW())",
            dispatchId, returnId, fixture.coloringStageId, UUID.randomUUID().toString());
        long handoffId = jdbc.queryForObject("SELECT MAX(handoff_id) FROM mes_plating_handoff", Long.class);
        jdbc.update("INSERT INTO mes_plating_handoff_line(handoff_id,inspection_id,quantity,received_quantity,"
            + "receiver_remark,received_by,received_at) VALUES (?,?,?,?,'test hand-over',1,NOW())",
            handoffId, inspectionId, quantity, quantity);
    }

    /** queryForList is used on purpose: a missing row must not raise, and the two
     *  argument queryForObject overload throws on an empty result. */
    private long dispatchId() {
        List<Long> found = jdbc.queryForList(
            "SELECT dispatch_id FROM mes_plating_dispatch ORDER BY dispatch_id LIMIT 1", Long.class);
        if (!found.isEmpty()) return found.get(0);
        jdbc.update("INSERT INTO mes_plating_dispatch(dispatch_no,stage_key,supplier_name,sent_at,status,created_by,operation_id) "
            + "VALUES (?, 'AFTER', '测试供应商', NOW(), 'RETURNED', 1, ?)",
            "TEST-D-" + UUID.randomUUID().toString().substring(0, 8), UUID.randomUUID().toString());
        return jdbc.queryForObject("SELECT dispatch_id FROM mes_plating_dispatch ORDER BY dispatch_id LIMIT 1", Long.class);
    }

    private long returnId(long dispatchId) {
        List<Long> found = jdbc.queryForList(
            "SELECT return_id FROM mes_plating_return ORDER BY return_id LIMIT 1", Long.class);
        if (!found.isEmpty()) return found.get(0);
        jdbc.update("INSERT INTO mes_plating_return(dispatch_id,received_at,created_by,operation_id) "
            + "VALUES (?,NOW(),1,?)", dispatchId, UUID.randomUUID().toString());
        return jdbc.queryForObject("SELECT return_id FROM mes_plating_return ORDER BY return_id LIMIT 1", Long.class);
    }

    private long returnLineId(long dispatchId, long returnId, Fixture fixture) {
        jdbc.update("INSERT INTO mes_plating_dispatch_line(dispatch_id,workorder_id,stage_id,stage_attempt_no,"
            + "stage_version,sent_quantity,source_batch) VALUES (?,?,?,1,0,50,'test-batch')",
            dispatchId, fixture.orderId, fixture.platingStageId);
        long dispatchLineId = jdbc.queryForObject(
            "SELECT MAX(dispatch_line_id) FROM mes_plating_dispatch_line", Long.class);
        jdbc.update("INSERT INTO mes_plating_return_line(return_id,dispatch_line_id,quantity) VALUES (?,?,50)",
            returnId, dispatchLineId);
        return jdbc.queryForObject("SELECT MAX(return_line_id) FROM mes_plating_return_line", Long.class);
    }

    private long inspectionId(long returnLineId, int quantity) {
        jdbc.update("INSERT INTO mes_plating_inspection(return_line_id,quantity,qualified_quantity,replate_quantity,"
            + "defect_quantity,remark,inspected_at,created_by,operation_id) VALUES (?,?,?,0,0,'test inspection',NOW(),1,?)",
            returnLineId, quantity, quantity, UUID.randomUUID().toString());
        return jdbc.queryForObject("SELECT MAX(inspection_id) FROM mes_plating_inspection", Long.class);
    }

    /**
     * Build a work order that sits on the coloring stage with the given status and
     * a complete stage list around it.
     */
    private Fixture fixtureAtColoring(String coloringStatus) {
        com.forgeflow.mes.badge.domain.BadgeFlowOrder order = orders.create(UUID.randomUUID().toString(), 1L, "coloring-v2-intake");
        long orderId = order.getWorkorderId();
        // The order carries 50 pieces while the plating stage hands over 45, so the
        // test can prove that the hand-over count wins over the order quantity.
        jdbc.update("UPDATE pro_workorder SET quantity=50 WHERE workorder_id=?", orderId);
        List<com.forgeflow.mes.badge.domain.BadgeFlowOrder.Stage> stages = order.getStages();
        long platingStageId = stageId(stages, "FORGEFLOW-N009");
        long coloringStageId = stageId(stages, COLORING);
        long printingStageId = stageId(stages, PRINTING);
        // Everything before the coloring stage is done, the coloring stage itself
        // carries the status the plating stage left behind.
        jdbc.update("UPDATE badge_order_stage SET stage_status='DONE' WHERE flow_id=? AND seq_no<?",
            order.getFlowId(), stageSeq(stages, COLORING));
        jdbc.update("UPDATE badge_order_stage SET stage_status=? WHERE stage_id=?", coloringStatus, coloringStageId);
        jdbc.update("UPDATE badge_order_flow SET current_stage_id=? WHERE flow_id=?", coloringStageId, order.getFlowId());
        String orderNo = jdbc.queryForObject("SELECT workorder_code FROM pro_workorder WHERE workorder_id=?", String.class, orderId);
        return new Fixture(orderId, orderNo, platingStageId, coloringStageId,
            stageId(stages, SAMPLE_PROCESS), stageId(stages, SAMPLE), printingStageId);
    }

    private long stageId(List<com.forgeflow.mes.badge.domain.BadgeFlowOrder.Stage> stages, String code) {
        for (com.forgeflow.mes.badge.domain.BadgeFlowOrder.Stage stage : stages)
            if (code.equals(stage.getWorkshopCodeSnapshot())) return stage.getStageId();
        throw new IllegalStateException("missing stage " + code);
    }

    private int stageSeq(List<com.forgeflow.mes.badge.domain.BadgeFlowOrder.Stage> stages, String code) {
        for (com.forgeflow.mes.badge.domain.BadgeFlowOrder.Stage stage : stages)
            if (code.equals(stage.getWorkshopCodeSnapshot())) return stage.getSeqNo();
        throw new IllegalStateException("missing stage " + code);
    }

    /** Every write needs its own operation id; the idempotency guard rejects a
     *  second task that reuses the id of another job. */
    private static String operationId() {
        return UUID.randomUUID().toString();
    }

    private static final class Fixture {
        final long orderId;
        final String orderNo;
        final long platingStageId;
        final long coloringStageId;
        final long sampleProcessStageId;
        final long sampleStageId;
        final long printingStageId;
        Fixture(long orderId, String orderNo, long platingStageId, long coloringStageId,
                long sampleProcessStageId, long sampleStageId, long printingStageId) {
            this.orderId = orderId;
            this.orderNo = orderNo;
            this.platingStageId = platingStageId;
            this.coloringStageId = coloringStageId;
            this.sampleProcessStageId = sampleProcessStageId;
            this.sampleStageId = sampleStageId;
            this.printingStageId = printingStageId;
        }
    }
}
