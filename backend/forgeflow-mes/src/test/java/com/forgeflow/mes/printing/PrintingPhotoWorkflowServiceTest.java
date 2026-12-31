package com.forgeflow.mes.printing;

import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.order.PrintingOrderPhotoService;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class PrintingPhotoWorkflowServiceTest {
    private final PhotoState jdbc = new PhotoState();
    private boolean orderLocked;
    private PrintingTaskService.Report completed;
    private final PrintingPhotoWorkflowService service = new PrintingPhotoWorkflowService(jdbc,
        new PrintingOrderPhotoService(null, null, null, new DataSourceTransactionManager(), null, null, null) {
            @Override public void requireWorkflowOrder(long order, boolean lock) {
                assertEquals(42L, order);
                orderLocked = lock;
            }
        }, new PrintingTaskService(null, null, null, null) {
            @Override List<Map<String,Object>> photoOrderTasks(long order) {
                return Collections.singletonList(Collections.singletonMap("status", completed == null ? "READY" : "DONE"));
            }
            @Override public int completePhotoTasks(long order, String type, String previousType, Report input) {
                assertEquals(42L, order);
                assertEquals("SAMPLE", type);
                assertNull(previousType);
                completed = input;
                return 1;
            }
        });

    @Before public void signIn() {
        LoginUser user = new LoginUser(18L, 1L, new SysUser(18L), Collections.singleton("mes:printing:work"));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user, null));
    }

    @After public void signOut() { SecurityContextHolder.clearContext(); }

    @Test public void choosesInitialTypeAndRequiresCurrentTypeForChange() {
        Map<String,Object> initial = service.workflow(42);
        assertNull(initial.get("productionType"));
        assertEquals(false, initial.get("hasSavedPhotos"));
        assertEquals("SAMPLE", service.selectType(42, selection("SAMPLE", null)).get("productionType"));
        assertTrue(orderLocked);
        assertEquals("SAMPLE", service.workflow(42).get("productionType"));
        assertEquals(Integer.valueOf(409), assertThrows(ServiceException.class,
            () -> service.selectType(42, selection("BULK", null))).getCode());
        assertEquals("SAMPLE", jdbc.selected);
        assertEquals("BULK", service.selectType(42, selection("BULK", "SAMPLE")).get("productionType"));
        assertEquals("BULK", service.selectType(42, selection("BULK", "SAMPLE")).get("productionType"));
    }

    @Test public void existingTypedPhotoSetsDefaultWithoutChangingExistingPhotos() {
        jdbc.recent = "BULK";
        Map<String,Object> workflow = service.workflow(42);
        assertEquals("BULK", workflow.get("productionType"));
        assertEquals("2026-11-27 14:28:12", workflow.get("latestPhotoAt"));
        assertEquals(true, workflow.get("hasSavedPhotos"));
        assertEquals(Collections.singletonList("BULK"), workflow.get("evidenceTypes"));
        assertNull(jdbc.selected);
        Map<String,Object> switched = service.selectType(42, selection("SAMPLE", "BULK"));
        assertEquals("SAMPLE", switched.get("productionType"));
        assertEquals(true, switched.get("hasSavedPhotos"));
        assertEquals(Collections.singletonList("BULK"), switched.get("evidenceTypes"));
        assertEquals("BULK", jdbc.recent);
    }

    @Test public void legacyPhotoCountsWithoutAnOriginalProductionType() {
        jdbc.legacyPhoto = true;
        Map<String,Object> initial = service.workflow(42);
        assertNull(initial.get("productionType"));
        assertEquals(true, initial.get("hasSavedPhotos"));
        assertEquals(Collections.emptyList(), initial.get("evidenceTypes"));
        assertEquals(true, service.selectType(42, selection("SAMPLE", null)).get("hasSavedPhotos"));
    }

    @Test public void constructsExactDoneReportAndKeepsStillOpenSiblings() {
        PrintingPhotoWorkflowService.Completion input = new PrintingPhotoWorkflowService.Completion();
        input.productionType = "SAMPLE";
        input.operationId = "e92a908c-c8d9-4959-b905-f7006a3ca731";
        input.quantity = 5L;
        PrintingTaskService.Item item = new PrintingTaskService.Item();
        item.id = 90L;
        item.version = 2L;
        input.items = Collections.singletonList(item);
        Map<String,Object> receipt = service.complete(42, input);
        assertEquals(1, receipt.get("count"));
        assertEquals("DONE", receipt.get("overallStatus"));
        assertEquals("DONE", completed.status);
        assertEquals(input.operationId, completed.operationId);
        assertEquals(Long.valueOf(5), completed.quantity);
        assertTrue(input.items == completed.items);
        assertEquals("OPEN", PrintingPhotoWorkflowService.overallStatus(Arrays.asList(
            Collections.singletonMap("status", "DONE"), Collections.singletonMap("status", "READY"))));
        assertEquals("EXCEPTION", PrintingPhotoWorkflowService.overallStatus(Arrays.asList(
            Collections.singletonMap("status", "READY"), Collections.singletonMap("status", "EXCEPTION"))));
    }

    private static PrintingPhotoWorkflowService.TypeSelection selection(String selected, String expected) {
        PrintingPhotoWorkflowService.TypeSelection input = new PrintingPhotoWorkflowService.TypeSelection();
        input.productionType = selected;
        input.expectedProductionType = expected;
        return input;
    }

    private static class PhotoState extends JdbcTemplate {
        String selected, recent;
        boolean legacyPhoto;

        @Override public <T> List<T> queryForList(String sql, Class<T> type, Object... args) {
            String value = sql.contains("FROM mes_print_photo_type_preference") ? selected : recent;
            return value == null ? Collections.emptyList() : Collections.singletonList(type.cast(value));
        }

        @Override public <T> T queryForObject(String sql, Class<T> type, Object... args) {
            boolean exists = recent != null || legacyPhoto;
            if (Boolean.class.equals(type)) {
                assertEquals(Arrays.asList(42L, 42L), Arrays.asList(args));
                assertTrue(sql.contains("p.workorder_id=? OR EXISTS"));
                assertTrue(sql.contains("target.workorder_id=?"));
                return type.cast(Boolean.valueOf(exists));
            }
            return type.cast(exists ? "2026-11-27 14:28:12" : null);
        }

        @Override public int update(String sql, Object... args) {
            assertEquals(18L, args[2]);
            selected = (String) args[1];
            return 1;
        }
    }
}
