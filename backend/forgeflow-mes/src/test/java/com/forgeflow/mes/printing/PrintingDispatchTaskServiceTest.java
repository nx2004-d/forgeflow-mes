package com.forgeflow.mes.printing;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.common.exception.ServiceException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;

public class PrintingDispatchTaskServiceTest {
    @Test public void productionTypeUsesExplicitPrintingInstructions() {
        assertEquals(Collections.singletonList("SAMPLE"), PrintingDispatchTaskService.productionTypes("上色 印刷 打样"));
        assertEquals(Arrays.asList("SAMPLE", "BULK"), PrintingDispatchTaskService.productionTypes("印刷打样", "丝印大货"));
        assertEquals(Collections.singletonList("BULK"), PrintingDispatchTaskService.productionTypes("不打样直接大货-丙印"));
        assertEquals(Collections.emptyList(), PrintingDispatchTaskService.productionTypes("铸造打样，印刷", null));
        assertEquals(Collections.emptyList(), PrintingDispatchTaskService.productionTypes("印刷打样", "印刷不打样"));
        assertEquals(Collections.emptyList(), PrintingDispatchTaskService.productionTypes("印刷样品待确认"));
        assertEquals(Collections.emptyList(), PrintingDispatchTaskService.productionTypes("印刷大货？"));
        assertEquals(Collections.emptyList(), PrintingDispatchTaskService.productionTypes("电镀直接大货，印刷"));
        assertEquals(Collections.emptyList(), PrintingDispatchTaskService.productionTypes("印刷大货已完成"));
        assertEquals(Collections.emptyList(), PrintingDispatchTaskService.productionTypes("无需印刷大货"));
        assertEquals(Collections.emptyList(), PrintingDispatchTaskService.productionTypes("印刷样品，不打样"));
        assertEquals(Collections.emptyList(), PrintingDispatchTaskService.productionTypes("印刷样品，不用做样品"));
        assertEquals(Collections.emptyList(), PrintingDispatchTaskService.productionTypes("大货印刷，无需做大货"));
        assertEquals(Collections.emptyList(), PrintingDispatchTaskService.productionTypes("印刷样品，订单已取消"));
        assertEquals(Collections.emptyList(), PrintingDispatchTaskService.productionTypes("印刷大货", "取消本单"));
        assertEquals(Collections.emptyList(), PrintingDispatchTaskService.productionTypes("大货印刷，取消大货"));
        assertEquals(Collections.emptyList(), PrintingDispatchTaskService.productionTypes("大货印刷取消大货"));
        assertEquals(Collections.emptyList(), PrintingDispatchTaskService.productionTypes("UV印刷样品","样品已取消"));
        assertEquals(Collections.emptyList(), PrintingDispatchTaskService.productionTypes("丝印打样，印刷大货","不打样"));
        assertEquals(Collections.emptyList(), PrintingDispatchTaskService.productionTypes("胶印大货，待确认是否印刷"));
        assertEquals(Collections.singletonList("BULK"), PrintingDispatchTaskService.productionTypes("胶印大货，不打样"));
    }

    @Test public void previewKeepsTheExactOrderAndSeparatesUnknownTypesFromOwnershipConflicts() {
        Orders db = new Orders();
        Map<String, Object> alias = dispatch("乙代", false, "MATCHED", Collections.singletonList("戊"), 65L);
        Map<String, Object> explicit = dispatch("丁", true, "MATCHED", Collections.singletonList("丙"), 66L);
        Map<String, Object> multiple = dispatch("丙", false, "MULTIPLE", Collections.emptyList(), 67L, 68L);
        Map<String, Object> unknown = dispatch("丁", false, "MATCHED", Collections.emptyList(), 69L);
        Map<String, Object> conflict = dispatch("丙", false, "MATCHED", Collections.singletonList("丁"), 70L);
        Map<String, Object> absent = dispatch("", false, "UNMATCHED", Collections.emptyList(), 71L);
        PrintingDispatchTaskService service = service(db, alias, explicit, multiple, unknown, conflict, absent);

        List<?> rows = (List<?>) service.preview().get("rows");
        assertEquals(6, rows.size());
        Map<?, ?> operatorB = (Map<?, ?>) rows.get(0);
        assertEquals(65L, operatorB.get("workorderId"));
        assertEquals("780065", operatorB.get("serialNo"));
        assertEquals("戊", operatorB.get("personName"));
        assertEquals(5L, operatorB.get("personId"));
        assertEquals("CONFIRM", operatorB.get("status"));
        assertEquals(Collections.emptyList(), operatorB.get("productionTypes"));
        Map<?, ?> operatorC = (Map<?, ?>) rows.get(1);
        assertEquals("丁", operatorC.get("personName"));
        assertEquals("READY", operatorC.get("status"));
        assertEquals(Collections.singletonList("SAMPLE"), operatorC.get("productionTypes"));
        for (int i = 2; i < rows.size(); i++) {
            assertEquals("OWNER_CONFLICT", ((Map<?, ?>) rows.get(i)).get("status"));
            assertNull(((Map<?, ?>) rows.get(i)).get("personId"));
        }
        assertTrue(db.createdTypes.isEmpty());
    }

    @Test public void ambiguousOrderRequiresAnExplicitTypeAndReplayingTheRequestDoesNotAddTasks() {
        Orders db = new Orders();
        PrintingDispatchTaskService service = service(db, dispatch("戊", false, "MATCHED", Collections.emptyList(), 65L));
        PrintingDispatchTaskService.Selection selection = previewSelection(service);
        try {
            service.apply(selection);
            fail("Expected an explicit production type");
        } catch (ServiceException ex) {
            assertEquals("请先确认样品或大货", ex.getMessage());
        }
        assertTrue(db.createdTypes.isEmpty());

        selection.productionType = "BULK";
        Map<String, Object> result = service.apply(selection);
        assertEquals(100L, result.get("assignmentId"));
        assertEquals(1, result.get("createdCount"));
        assertEquals(Collections.singletonList("BULK"), db.createdTypes);
        assertEquals(0, service.apply(selection).get("createdCount"));
        assertEquals(Collections.singletonList("BULK"), db.createdTypes);
        assertEquals(0, ((List<?>) service.preview().get("rows")).size());
    }

    @Test public void anExistingTaskCannotMakeAFileSharedByTwoExactOrdersLookUnique() {
        Orders db = new Orders();
        Map<String, Object> eligible = dispatch("丙", false, "MATCHED", Collections.emptyList(), 65L);
        Map<String, Object> other = dispatch("丙", true, "MATCHED", Collections.emptyList(), 66L);
        List<Map<String, Object>> open = Collections.singletonList(eligible);
        List<Map<String, Object>> full = Arrays.asList(eligible, other);
        PrintingDispatchTaskService service = service(db, open, full);

        List<?> rows = (List<?>) service.preview().get("rows");
        assertEquals(1, rows.size());
        assertEquals("OWNER_CONFLICT", ((Map<?, ?>) rows.get(0)).get("status"));
    }

    @Test public void explicitOrderCannotBeChangedToTheOtherType() {
        Orders db = new Orders();
        PrintingDispatchTaskService service = service(db, dispatch("丁", true, "MATCHED", Collections.emptyList(), 66L));
        PrintingDispatchTaskService.Selection selection = previewSelection(service);
        selection.productionType = "BULK";
        try {
            service.apply(selection);
            fail("Expected a production type conflict");
        } catch (ServiceException ex) {
            assertEquals("生产类型与订单资料不一致，请刷新后核对", ex.getMessage());
        }
        assertTrue(db.createdTypes.isEmpty());

        selection.productionType = null;
        assertEquals(1, service.apply(selection).get("createdCount"));
        assertEquals(Collections.singletonList("SAMPLE"), db.createdTypes);
    }

    @Test public void stalePersonTypeOrVersionRequiresAnotherPreviewBeforeAnyInsert() {
        for (String changed : Arrays.asList("person", "type", "version", "missing")) {
            Orders db = new Orders();
            PrintingDispatchTaskService service = service(db, dispatch("丁", true, "MATCHED", Collections.emptyList(), 66L));
            PrintingDispatchTaskService.Selection pending = previewSelection(service);
            if ("person".equals(changed)) db.personId = 24;
            if ("type".equals(changed)) db.requirements = "印刷大货";
            if ("version".equals(changed)) db.version++;
            if ("missing".equals(changed)) pending.productionTypes = null;
            try {
                service.apply(pending);
                fail("stale preview: " + changed);
            } catch (ServiceException ex) {
                assertEquals(Integer.valueOf(409), ex.getCode());
            }
            assertEquals(0, db.assignments);
            assertTrue(db.createdTypes.isEmpty());
            PrintingDispatchTaskService.Selection refreshed = previewSelection(service);
            assertEquals(1, service.apply(refreshed).get("createdCount"));
            assertEquals(0, service.apply(refreshed).get("createdCount"));
            assertEquals(1, db.assignments);
            assertEquals(Collections.singletonList("type".equals(changed) ? "BULK" : "SAMPLE"), db.createdTypes);
        }
    }

    @Test public void cancellationAcrossClausesRequiresAnExplicitDecision() {
        Orders db = new Orders();
        db.requirements = "印刷样品，不打样";
        PrintingDispatchTaskService service = service(db, dispatch("丁", true, "MATCHED", Collections.emptyList(), 66L));
        PrintingDispatchTaskService.Selection selection = previewSelection(service);
        assertTrue(selection.productionTypes.isEmpty());
        try {
            service.apply(selection);
            fail("without decision");
        } catch (ServiceException ex) {
            assertEquals("请先确认样品或大货", ex.getMessage());
        }
        assertEquals(0, db.assignments);
        selection.productionType = "BULK";
        assertEquals(1, service.apply(selection).get("createdCount"));
        assertEquals(Collections.singletonList("BULK"), db.createdTypes);
    }

    @SuppressWarnings("unchecked")
    private static PrintingDispatchTaskService.Selection previewSelection(PrintingDispatchTaskService service) {
        Map<?, ?> row = (Map<?, ?>) ((List<?>) service.preview().get("rows")).get(0);
        PrintingDispatchTaskService.Selection selection = new PrintingDispatchTaskService.Selection();
        selection.workorderId = (Long) row.get("workorderId");
        selection.dataVersion = (Long) row.get("dataVersion");
        selection.personId = (Long) row.get("personId");
        selection.productionTypes = (List<String>) row.get("productionTypes");
        return selection;
    }

    @SafeVarargs
    private static PrintingDispatchTaskService service(Orders db, Map<String, Object>... dispatch) {
        List<Map<String, Object>> rows = Arrays.asList(dispatch);
        return service(db, rows, rows);
    }

    private static PrintingDispatchTaskService service(Orders db, List<Map<String, Object>> eligible,
                                                       List<Map<String, Object>> full) {
        PrintingArchiveService archive = new PrintingArchiveService(db, new ObjectMapper(), new MockEnvironment()) {
            @Override Map<String, Object> dispatchSources(int page, boolean unassignedOnly) {
                List<Map<String, Object>> rows = !unassignedOnly ? full : db.createdTypes.isEmpty() ? eligible : Collections.emptyList();
                return row("rows", rows, "pageSize", 25, "total", rows.size());
            }
        };
        PrintingTaskService tasks = new PrintingTaskService(db, null, archive, null) {
            @Override Map<String, Object> task(long id) { return Collections.emptyMap(); }

            @Override void event(Map<String, Object> task, String kind, String from, String to, long quantity,
                                 Object started, Object completed, String remark) {
                assertEquals("READY", to);
                assertEquals(0, quantity);
            }

            @Override void refreshOrder(long orderId) { }
        };
        return new PrintingDispatchTaskService(db, archive, tasks);
    }

    private static Map<String, Object> dispatch(String owner, boolean confirmed, String status, List<String> others, Long... ids) {
        List<Map<String, Object>> orders = new ArrayList<>();
        for (Long id : ids) orders.add(row("workorderId", id));
        return row("personName", owner, "personKnown", confirmed, "status", status, "otherPeople", others, "orders", orders,
            "designNo", "781203N02", "sourceNames", Collections.singletonList("DEMO661123-1-" + owner + ".ai"));
    }

    private static class Orders extends JdbcTemplate {
        final List<String> createdTypes = new ArrayList<>();
        long version = 0, personId = 4;
        int assignments;
        String requirements = "上色 印刷 打样";

        @Override public List<Map<String, Object>> queryForList(String sql) {
            assertTrue(sql.contains("FROM mes_print_person WHERE active=1"));
            return Arrays.asList(row("person_id", 5L, "person_name", "戊", "aliases", "乙代"),
                row("person_id", 3L, "person_name", "丙"), row("person_id", personId, "person_name", "丁"));
        }

        @Override public List<Map<String, Object>> queryForList(String sql, Object... args) {
            if (sql.contains("FROM pro_workorder w")) {
                List<Map<String, Object>> result = new ArrayList<>();
                for (Object arg : args) {
                    Long id = (Long) arg;
                    result.add(row("workorderId", id, "serialNo", String.valueOf(780000 + id), "designNo", "781203N02",
                        "dataVersion", version, "processRequirements", id == 66 ? requirements : "上色 印刷"));
                }
                return result;
            }
            assertTrue(sql.contains("FROM mes_print_assignment a"));
            if (createdTypes.isEmpty()) return Collections.emptyList();
            return Collections.singletonList(row("assignmentId", 100L, "hasTasks", true));
        }

        @Override public <T> T queryForObject(String sql, Class<T> type, Object... args) {
            return type.cast(sql.startsWith("SELECT assignment_id") ? 100L : 200L);
        }

        @Override public int update(String sql, Object... args) {
            if (sql.startsWith("INSERT INTO mes_print_assignment")) {
                assignments++;
                assertTrue(sql.endsWith("VALUES(?,?,?,?,NULL)"));
                assertEquals("781203N02", args[2]);
            } else {
                assertTrue(sql.startsWith("INSERT INTO mes_print_task"));
                assertTrue(sql.endsWith("VALUES(?,'','','',?,'READY')"));
                createdTypes.add((String) args[1]);
            }
            return 1;
        }
    }

    private static Map<String, Object> row(Object... values) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int i = 0; i < values.length; i += 2) result.put((String) values[i], values[i + 1]);
        return result;
    }
}
