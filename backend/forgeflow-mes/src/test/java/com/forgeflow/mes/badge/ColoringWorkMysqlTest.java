package com.forgeflow.mes.badge;

import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.entity.SysRole;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.badge.domain.BadgeFlowActionRequest;
import com.forgeflow.mes.badge.domain.BadgeFlowOrder;
import com.forgeflow.mes.badge.domain.BadgeFlowOrder.Stage;
import com.forgeflow.mes.badge.service.BadgeFlowActionService;
import com.forgeflow.mes.badge.service.BadgeFlowActionService.Action;
import com.forgeflow.mes.badge.service.BadgeOrderFlowService;
import com.forgeflow.mes.order.OrderFields;
import com.forgeflow.mes.order.batch.BatchEvidenceStore;
import com.forgeflow.mes.order.coloring.ColoringWorkService;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Collections;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.Assert.*;

/** Exercises the coloring workbench and main flow on the disposable loopback schema. */
public class ColoringWorkMysqlTest {
    private AnnotationConfigApplicationContext context;
    private JdbcTemplate jdbc;
    private BadgeOrderFlowService orders;
    private BadgeFlowActionService flow;
    private ColoringWorkService coloring;

    @Before public void open() {
        String evidence = System.getenv("FORGEFLOW_COLORING_TEST_EVIDENCE_DIR");
        Assume.assumeTrue("Requires disposable flow MySQL and private coloring evidence directory",
            System.getenv("FORGEFLOW_FLOW_TEST_URL") != null && evidence != null && !evidence.isEmpty());
        context = new AnnotationConfigApplicationContext(BadgeFlowActionsMysqlTest.Config.class);
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource(
            "coloringIntegrationEvidence", Collections.singletonMap("forgeflow.batch.evidence-dir", evidence)));
        jdbc = context.getBean(JdbcTemplate.class);
        orders = context.getBean(BadgeOrderFlowService.class);
        flow = context.getBean(BadgeFlowActionService.class);
        coloring = new ColoringWorkService(jdbc, flow, new BatchEvidenceStore(context.getEnvironment()));
        login(1L, "admin", "*:*:*");
    }

    private void login(long id, String account, String permission) {
        login(id, account, permission, "mes:coloring:work".equals(permission) ? "coloring_operator" : null);
    }

    private void login(long id, String account, String permission, String roleKey) {
        SysUser user = new SysUser();
        user.setUserId(id);
        user.setUserName(account);
        if (roleKey != null) {
            SysRole role = new SysRole();
            role.setRoleKey(roleKey);
            user.setRoles(Collections.singletonList(role));
        }
        LoginUser principal = new LoginUser(id, 1L, user, Collections.singleton(permission));
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(principal, null, Collections.emptyList()));
    }

    @After public void close() {
        SecurityContextHolder.clearContext();
        if (context != null) context.close();
    }

    @Test public void platingShortageAndImageReportAdvanceOnlyAfterRework() throws Exception {
        verifyFlow("电镀回厂品检", "包装前终检", 100, 98, 95, false);
    }

    @Test public void administratorCanProcessImitationEnamelFromBlankReturnToGrinding() throws Exception {
        verifyFlow("外发打胚回厂", "磨石", 60, 60, 60, true);
    }

    @Test public void batchesPageAfterFilteringAndClampOutOfRangePages() {
        BadgeFlowOrder order = createIncoming("电镀回厂品检", "包装前终检", 100);
        long base = batchFor(order.getWorkorderId());
        String marker = "PAGE-" + uuid();
        for (int i = 1; i <= 25; i++) {
            jdbc.update("INSERT INTO mes_coloring_batch(workorder_id,stage_id,source_type,source_record_id,"
                + "order_no,design_no,batch_no,production_type,source_name,handoff_qty,handoff_date,status) "
                + "SELECT workorder_id,stage_id,source_type,?,order_no,?,?,production_type,source_name,handoff_qty,handoff_date,? "
                + "FROM mes_coloring_batch WHERE batch_id=?", uuid(), marker, String.valueOf(i), i == 1 ? "DONE" : "WAIT_RECEIVE", base);
        }
        Map<String,String> filters = new LinkedHashMap<>();
        filters.put("search", marker);
        filters.put("status", "待收料");
        Map<String,Object> first = coloring.batches(filters);
        assertEquals(24L, first.get("total"));
        assertEquals(1, first.get("pageNum"));
        assertEquals(10, first.get("pageSize"));
        List<?> firstRows = (List<?>) first.get("rows");
        assertEquals(10, firstRows.size());
        assertEquals("2", ((Map<?,?>) firstRows.get(0)).get("batchNo"));
        assertEquals("11", ((Map<?,?>) firstRows.get(9)).get("batchNo"));

        filters.put("pageNum", "99");
        Map<String,Object> last = coloring.batches(filters);
        assertEquals(3, last.get("pageNum"));
        List<?> lastRows = (List<?>) last.get("rows");
        assertEquals(4, lastRows.size());
        assertEquals("22", ((Map<?,?>) lastRows.get(0)).get("batchNo"));
        assertTrue(((List<?>) last.get("sources")).contains("电镀回厂品检"));

        filters.put("pageSize", "500");
        assertEquals(100, coloring.batches(filters).get("pageSize"));
        filters.put("source", "无匹配来料来源");
        Map<String,Object> empty = coloring.batches(filters);
        assertEquals(0L, empty.get("total"));
        assertEquals(1, empty.get("pageNum"));
        assertEquals(Collections.emptyList(), empty.get("rows"));
    }

    private BadgeFlowOrder createIncoming(String sourceName, String nextName, int sent) {
        BadgeFlowOrder order = orders.create(uuid(), 1L, "coloring-integration");
        long orderId = order.getWorkorderId();
        Stage source = order.getStages().get(1);
        Stage paint = order.getStages().get(2);
        Stage next = order.getStages().get(3);
        name(source, sourceName);
        name(paint, "上色");
        name(next, nextName);
        flow.stageAction(order.getCurrentStageId(), Action.RECEIVE_START, request(0));
        flow.stageAction(order.getCurrentStageId(), Action.COMPLETE, request(1));
        flow.stageAction(source.getStageId(), Action.RECEIVE_START, request(2));
        BadgeFlowActionRequest upstream = request(3);
        upstream.setHandoffQuantity(sent);
        assertEquals(flow.stageAction(source.getStageId(), Action.COMPLETE, upstream),
            flow.stageAction(source.getStageId(), Action.COMPLETE, upstream));
        // Current handoffs no longer create V1 batches. Exercise a pre-existing legacy batch.
        jdbc.update("INSERT INTO mes_coloring_batch(workorder_id,stage_id,source_type,source_record_id,"
            + "order_no,batch_no,production_type,source_name,handoff_qty,handoff_date,destination_name) "
            + "VALUES (?,?,'FLOW',?,?,'1','BULK',?,?,CURDATE(),?)",
            orderId, paint.getStageId(), uuid(), order.getOrderNo(), sourceName, sent, nextName);
        return orders.detail(orderId);
    }

    private long batchFor(long orderId) {
        return jdbc.queryForObject("SELECT batch_id FROM mes_coloring_batch WHERE workorder_id=?", Long.class, orderId);
    }

    private void verifyFlow(String sourceName, String nextName, int sent, int received, int passed, boolean asAdmin) throws Exception {
        BadgeFlowOrder order = createIncoming(sourceName, nextName, sent);
        long orderId = order.getWorkorderId();
        Stage paint = order.getStages().get(2);
        Stage next = order.getStages().get(3);
        long batch = batchFor(orderId);
        Map<String,Object> inbound = coloring.detail(batch);
        assertEquals(sent, inbound.get("handoffQty"));
        assertEquals(sourceName, inbound.get("sourceName"));
        assertEquals(nextName, inbound.get("destinationName"));
        assertEquals("WAIT_RECEIVE", inbound.get("status"));
        assertNull(inbound.get("receivedAt"));
        assertNull(inbound.get("completedAt"));
        assertEquals(true, inbound.get("canOperate"));

        login(702002L, "coloring-permission-without-role", "mes:coloring:work", null);
        assertEquals(Integer.valueOf(403), assertThrows(ServiceException.class,
            () -> flow.stageAction(paint.getStageId(), Action.RECEIVE_START, request(4))).getCode());
        assertEquals(Integer.valueOf(403), assertThrows(ServiceException.class,
            () -> coloring.receive(batch, body("receivedQty", received))).getCode());

        if (asAdmin) login(1L, "admin", "*:*:*");
        else login(702001L, "ss", "mes:coloring:work");
        assertEquals(true, coloring.detail(batch).get("canOperate"));
        MockMultipartFile photo = photo();
        assertThrows(ServiceException.class, () -> coloring.inspect(batch, body("passedQty", received)));
        coloring.receive(batch, body("receivedQty", received, "exceptionReason", sent == received ? "" : "缺数"));
        Map<String,Object> receivedBatch = coloring.detail(batch);
        assertEquals(received, receivedBatch.get("receivedQty"));
        assertEquals("WAIT_INSPECT", receivedBatch.get("status"));
        String receivedAt = jdbc.queryForObject("SELECT DATE_FORMAT(created_at, '%Y-%m-%d %H:%i') "
            + "FROM mes_coloring_action WHERE batch_id=? AND action_type='RECEIVE'", String.class, batch);
        assertEquals(receivedAt, receivedBatch.get("receivedAt"));
        assertNull(receivedBatch.get("completedAt"));

        int rework = received - passed;
        Map<String,Object> quantities = body("passedQty", passed, "rejectedQty", rework, "reworkQty", rework,
            "reason", rework == 0 ? "" : "漏色");
        assertThrows(ServiceException.class, () -> coloring.inspect(batch, body("passedQty", received + 1)));
        assertThrows(ServiceException.class, () -> coloring.report(batch, uuid(),
            body("inspectionId", 1), Collections.singletonList(photo)));

        // The administrator must still use the current version and supply evidence at inspection.
        if (asAdmin) assertEquals(Integer.valueOf(409), assertThrows(ServiceException.class,
            () -> flow.stageAction(paint.getStageId(), Action.COMPLETE, request(4))).getCode());
        assertEquals(Integer.valueOf(400), assertThrows(ServiceException.class,
            () -> coloring.inspect(batch, quantities, Collections.emptyList())).getCode());

        Map<String,Object> inspected = coloring.inspect(batch, quantities);
        long inspectionId = id(inspected);
        assertEquals("WAIT_REPORT", coloring.detail(batch).get("status"));
        assertThrows(ServiceException.class, () -> coloring.report(batch, uuid(),
            body("inspectionId", Long.MAX_VALUE), Collections.emptyList()));

        String operation = uuid();
        Map<String,Object> firstReport = coloring.report(batch, operation,
            body("inspectionId", inspectionId), Collections.singletonList(photo));
        assertEquals(rework == 0, firstReport.get("flowAdvanced"));
        assertEquals(firstReport, coloring.report(batch, operation,
            body("inspectionId", inspectionId), Collections.singletonList(photo)));
        assertThrows(ServiceException.class, () -> coloring.report(batch, uuid(),
            body("inspectionId", inspectionId), Collections.singletonList(photo)));
        long photoId = jdbc.queryForObject("SELECT photo_id FROM mes_coloring_photo WHERE report_action_id=?",
            Long.class, firstReport.get("id"));
        assertArrayEquals(photo.getBytes(), (byte[]) coloring.photo(photoId).get("bytes"));

        if (rework > 0) {
            assertEquals(paint.getStageId(), orders.detail(orderId).getCurrentStageId());
            assertEquals(rework, coloring.detail(batch).get("reworkQty"));
            assertNull(coloring.detail(batch).get("completedAt"));
            assertThrows(ServiceException.class, () -> coloring.inspect(batch,
                body("reworkSourceId", inspectionId, "passedQty", rework + 1)));
            Map<String,Object> reinspection = coloring.inspect(batch,
                body("reworkSourceId", inspectionId, "passedQty", rework));
            long reinspectionId = id(reinspection);
            Map<String,Object> finalReport = coloring.report(batch, uuid(),
                body("inspectionId", reinspectionId), Collections.singletonList(photo));
            assertEquals(true, finalReport.get("flowAdvanced"));
        }
        assertEquals(next.getStageId(), orders.detail(orderId).getCurrentStageId());
        assertEquals("WAIT_RECEIVE", orders.detail(orderId).getCurrentStage().getStageStatus());
        Map<String,Object> finished = coloring.detail(batch);
        assertEquals("DONE", finished.get("status"));
        Map<?,?> listed = (Map<?,?>) ((List<?>) coloring.batches(Collections.singletonMap("search", order.getOrderNo()))
            .get("rows")).get(0);
        String completedAt = jdbc.queryForObject("SELECT DATE_FORMAT(created_at, '%Y-%m-%d %H:%i') "
            + "FROM badge_order_flow_operation WHERE workorder_id=? AND action_name='COLORING_REPORT_DONE'", String.class, orderId);
        assertEquals(receivedAt, listed.get("receivedAt"));
        assertEquals(completedAt, listed.get("completedAt"));
        assertEquals(completedAt, finished.get("completedAt"));
        assertEquals(received, finished.get("qualifiedQty"));
        assertEquals(0, finished.get("pendingQty"));
        assertEquals(rework == 0 ? 1 : 2, jdbc.queryForObject(
            "SELECT COUNT(*) FROM mes_coloring_action WHERE batch_id=? AND action_type='REPORT'", Integer.class, batch).intValue());
        assertEquals(0, jdbc.queryForObject(
            "SELECT COUNT(*) FROM mes_coloring_action WHERE batch_id=? AND action_type='HANDOFF'", Integer.class, batch).intValue());
    }

    @Test public void defectLinesKeepIndependentReworkBalances() throws Exception {
        BadgeFlowOrder order = createIncoming("电镀回厂品检", "包装前终检", 100);
        long batch = batchFor(order.getWorkorderId());
        login(702001L, "ss", "mes:coloring:work");
        coloring.receive(batch, body("receivedQty", 100));
        List<org.springframework.web.multipart.MultipartFile> photos = Collections.singletonList(photo());
        String both = OrderFields.json(Arrays.asList(defect("漏色", 3, 3, "其中一件也有溢色"), defect("色差", 2, 1, "")));
        assertEquals(Integer.valueOf(400), assertThrows(ServiceException.class, () -> coloring.inspect(batch,
            body("passedQty", 95, "defectDetails", OrderFields.json(Collections.singletonList(defect("漏色", 3, 4, "")))))).getCode());
        assertThrows(ServiceException.class, () -> coloring.inspect(batch, body("passedQty", 96, "defectDetails", both)));
        Map<String,Object> firstBody = body("passedQty", 95, "defectDetails", both);
        Map<String,Object> first = coloring.inspect(batch, firstBody);
        assertEquals(first, coloring.inspect(batch, firstBody));
        Map<String,Object> conflict = new LinkedHashMap<>(firstBody);
        conflict.put("defectDetails", both.replace("色差", "起泡"));
        assertEquals(Integer.valueOf(409), assertThrows(ServiceException.class,
            () -> coloring.inspect(batch, conflict)).getCode());
        long firstId = id(first);
        Map<String,Object> detail = coloring.detail(batch);
        assertEquals(4, detail.get("reworkQty"));
        assertEquals(false, coloring.report(batch, uuid(), body("inspectionId", firstId), photos).get("flowAdvanced"));
        Map<String,String> filters = new LinkedHashMap<>();
        filters.put("search", order.getOrderNo());
        filters.put("status", "待返工");
        Map<String,Object> reworkPage = coloring.batches(filters);
        assertEquals(1L, reworkPage.get("total"));
        assertEquals(4, ((Map<?,?>) ((List<?>) reworkPage.get("rows")).get(0)).get("reworkQty"));
        filters.put("status", "待报工");
        assertEquals(0L, coloring.batches(filters).get("total"));
        Map<?,?> firstHistory = (Map<?,?>) ((List<?>) coloring.detail(batch).get("inspections")).get(0);
        assertEquals(5, firstHistory.get("rejectedQty"));
        List<?> lines = (List<?>) firstHistory.get("defectDetails");
        assertEquals("漏色", ((Map<?,?>) lines.get(0)).get("reason"));
        assertEquals("其中一件也有溢色", ((Map<?,?>) lines.get(0)).get("remark"));
        assertEquals("色差", ((Map<?,?>) lines.get(1)).get("reason"));

        List<?> sources = (List<?>) coloring.detail(batch).get("reworkSources");
        Object leakage = ((Map<?,?>) sources.get(0)).get("defectId");
        Object color = ((Map<?,?>) sources.get(1)).get("defectId");
        assertThrows(ServiceException.class, () -> coloring.inspect(batch,
            body("passedQty", 2, "reworkDefectId", color, "defectDetails", "[]")));
        String repeat = OrderFields.json(Collections.singletonList(defect("溢色", 1, 1, "")));
        Map<String,Object> reinspect1 = coloring.inspect(batch,
            body("passedQty", 2, "reworkDefectId", leakage, "defectDetails", repeat));
        assertEquals(false, coloring.report(batch, uuid(), body("inspectionId", id(reinspect1)), photos).get("flowAdvanced"));
        detail = coloring.detail(batch);
        assertEquals(2, detail.get("reworkQty"));
        List<?> remaining = (List<?>) detail.get("reworkSources");
        assertEquals(color, ((Map<?,?>) remaining.get(0)).get("defectId"));
        Map<?,?> newCause = (Map<?,?>) remaining.get(1);
        assertEquals("溢色", newCause.get("reason"));
        Map<String,Object> reinspect2 = coloring.inspect(batch,
            body("passedQty", 1, "reworkDefectId", color, "defectDetails", "[]"));
        assertEquals(false, coloring.report(batch, uuid(), body("inspectionId", id(reinspect2)), photos).get("flowAdvanced"));
        Map<String,Object> reinspect3 = coloring.inspect(batch,
            body("passedQty", 1, "reworkDefectId", newCause.get("defectId"), "defectDetails", "[]"));
        assertEquals(true, coloring.report(batch, uuid(), body("inspectionId", id(reinspect3)), photos).get("flowAdvanced"));
        assertEquals(99, coloring.detail(batch).get("qualifiedQty"));
        assertEquals("包装前终检", orders.detail(order.getWorkorderId()).getCurrentStage().getWorkshopNameSnapshot());
    }

    private static Map<String,Object> defect(String reason, int rejected, int rework, String remark) {
        Map<String,Object> defect = new LinkedHashMap<>();
        defect.put("reason", reason);
        defect.put("rejectedQty", rejected);
        defect.put("reworkQty", rework);
        defect.put("remark", remark);
        return defect;
    }

    private void name(Stage stage, String name) {
        jdbc.update("UPDATE badge_order_stage SET workshop_name_snapshot=? WHERE stage_id=?", name, stage.getStageId());
    }

    private static MockMultipartFile photo() throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(3, 3, BufferedImage.TYPE_INT_RGB), "png", output);
        return new MockMultipartFile("photos", "finished.png", "image/png", output.toByteArray());
    }

    private static BadgeFlowActionRequest request(long version) {
        BadgeFlowActionRequest request = new BadgeFlowActionRequest();
        request.setExpectedVersion(version);
        request.setOperationId(uuid());
        return request;
    }

    private static Map<String,Object> body(Object... pairs) {
        Map<String,Object> body = new LinkedHashMap<>();
        body.put("operationId", uuid());
        for (int i = 0; i < pairs.length; i += 2) body.put((String) pairs[i], pairs[i + 1]);
        return body;
    }

    private static long id(Map<String,Object> result) { return ((Number) result.get("id")).longValue(); }

    private static String uuid() { return UUID.randomUUID().toString(); }
}
