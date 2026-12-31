package com.forgeflow.mes.printing;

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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class PrintingTaskOrderGroupingTest {
    @Test public void groupsAndPaginatesOrdersWithoutFilteringTheirDetailRows() {
        Queries jdbc = new Queries();
        PrintingTaskService service = new PrintingTaskService(jdbc,null,archive(),null);
        PrintingTaskService.Query query = new PrintingTaskService.Query();
        query.setGroupByOrder(1);
        query.setPersonId(4L);
        query.setSearch("374");
        query.setStatus("DONE");
        query.setType("BULK");
        query.setSort("asc");
        query.setPage(2);
        Map<String,Object> result = service.tasks(query);

        assertTrue(jdbc.count.contains("COUNT(DISTINCT a.workorder_id)"));
        assertTrue(jdbc.count.contains("w.order_date=(SELECT MAX(latest.order_date)"));
        assertTrue(jdbc.count.contains("(w.workorder_id=? AND UPPER(TRIM(w.design_no))=?)"));
        assertTrue(jdbc.count.contains("totals.overall_status=?"));
        assertTrue(jdbc.count.contains("p.person_id=?"));
        assertTrue(jdbc.count.contains("t.production_type=?"));
        assertTrue(jdbc.count.indexOf("THEN 'EXCEPTION'") < jdbc.count.indexOf("THEN 'OPEN'"));
        assertTrue(jdbc.count.contains("ELSE 'DONE' END"));
        assertEquals(Arrays.asList(81L,"981202A01",4L,"%374%","%374%","%374%","%374%","%374%","DONE","BULK"),jdbc.countArgs);
        assertTrue(jdbc.page.contains("GROUP BY w.workorder_id ORDER BY " + PrintingData.ORDER_ACTIVITY_AT + " ASC,w.workorder_id ASC"));
        assertEquals(Arrays.asList(20,20),jdbc.pageArgs.subList(jdbc.pageArgs.size()-2,jdbc.pageArgs.size()));
        assertFalse(jdbc.detail.contains("totals.overall_status=?"));
        assertFalse(jdbc.detail.contains("t.production_type=?"));
        assertFalse(jdbc.detail.contains("p.person_id=?"));
        assertTrue(jdbc.detail.contains(PrintingOpeningArtwork.ORDER_ARTWORK_COUNT + " AS artworkCount"));
        assertEquals(Arrays.asList(81L,93L,81L,93L),jdbc.detailArgs);
        assertEquals(23L,result.get("total"));
        assertEquals(2,result.get("page"));
        List<?> rows = (List<?>) result.get("rows");
        assertEquals(2,rows.size());
        assertEquals(Boolean.TRUE,((Map<?,?>) rows.get(0)).get("hasArtwork"));
        assertEquals(2,((Map<?,?>) rows.get(0)).get("artworkCount"));
        assertEquals(Boolean.FALSE,((Map<?,?>) rows.get(1)).get("hasArtwork"));
    }

    @Test public void keepsUngroupedTaskFilterAndRejectsNonBucketStatusForGroupedCalls() {
        Queries jdbc = new Queries();
        PrintingTaskService service = new PrintingTaskService(jdbc,null,archive(),null);
        PrintingTaskService.Query query = new PrintingTaskService.Query();
        query.setStatus("READY");
        service.tasks(query);
        assertTrue(jdbc.count.contains("COUNT(DISTINCT a.assignment_id)"));
        assertTrue(jdbc.count.contains("t.task_status=?"));
        assertFalse(jdbc.count.contains("totals.overall_status"));
        assertEquals(Collections.singletonList("READY"),jdbc.countArgs);
        query.setGroupByOrder(1);
        assertEquals(Integer.valueOf(400),assertThrows(ServiceException.class,() -> service.tasks(query)).getCode());
    }

    @Test public void multipleDispatchersFilterOrderMembershipBeforePagination() {
        Queries jdbc = new Queries();
        PrintingTaskService service = new PrintingTaskService(jdbc,null,archive(),null);
        PrintingTaskService.Query query = new PrintingTaskService.Query();
        query.setGroupByOrder(1);
        query.setPersonIds("4,2,4");
        query.setPage(2);
        service.tasks(query);

        assertTrue(jdbc.count.contains("p.person_id IN (?,?)"));
        assertTrue(jdbc.page.contains("p.person_id IN (?,?)"));
        assertFalse(jdbc.detail.contains("p.person_id IN"));
        assertEquals(Arrays.asList(81L,"981202A01",4L,2L,"OPEN"),jdbc.countArgs);
        assertEquals(Arrays.asList(81L,"981202A01",4L,2L,"OPEN",20,20),jdbc.pageArgs);

        for (String invalid : Arrays.asList("2,,4", "0,4", "4,9223372036854775808",
                String.join(",",Collections.nCopies(101,"2")))) {
            query.setPersonIds(invalid);
            assertEquals(Integer.valueOf(400),assertThrows(ServiceException.class,() -> service.tasks(query)).getCode());
        }
    }

    @Test public void matchesEitherActivityDateBeforeGroupingAndKeepsDetailRows() {
        Queries jdbc = new Queries();
        PrintingTaskService service = new PrintingTaskService(jdbc,null,archive(),null);
        PrintingTaskService.Query query = new PrintingTaskService.Query();
        query.setGroupByOrder(1);
        query.setActivityDate("2026-11-23");
        query.setPersonIds("4,2");
        query.setStatus("DONE");
        service.tasks(query);

        assertTrue(jdbc.count.contains(PrintingData.ORDER_ACTIVITY_FILTER));
        assertTrue(jdbc.page.contains(PrintingData.ORDER_ACTIVITY_FILTER));
        assertFalse(jdbc.count.contains(PrintingData.LATEST_MAIN_ORDER));
        assertFalse(jdbc.detail.contains(PrintingData.ORDER_ACTIVITY_FILTER));
        assertTrue(jdbc.detail.contains(PrintingData.ORDER_MODIFIED_DAY + " AS orderModifiedOn"));
        assertEquals(Arrays.asList("2026-11-23","2026-11-23",4L,2L,"DONE"),jdbc.countArgs);
        assertEquals(Arrays.asList("2026-11-23","2026-11-23",4L,2L,"DONE",20,0),jdbc.pageArgs);

        query.setActivityDate("2026-02-30");
        assertEquals(Integer.valueOf(400),assertThrows(ServiceException.class,() -> service.tasks(query)).getCode());
    }

    @Test public void aMissingScreenIndexKeepsLiveOrdersButCannotGrantArchiveAccess() {
        Queries jdbc = new Queries();
        PrintingArchiveService unavailable = new PrintingArchiveService(null,null,new MockEnvironment()) {
            @Override Map<Long,String> importedOrderDesigns() {
                throw PrintingData.error(503,"网版目录不可用");
            }
        };
        PrintingTaskService.Query query = new PrintingTaskService.Query();
        query.setGroupByOrder(1);
        Map<String,Object> response = new PrintingTaskService(jdbc,null,unavailable,null).tasks(query);
        assertEquals(true,response.get("archiveUnavailable"));
        assertEquals(2,((List<?>)response.get("rows")).size());
        assertTrue(jdbc.page.contains("totals.printing_stage IS NOT NULL"));
        assertEquals(Collections.singletonList("OPEN"),jdbc.countArgs);
    }

    private PrintingArchiveService archive() {
        return new PrintingArchiveService(null,null,new MockEnvironment()) {
            @Override Map<Long,String> importedOrderDesigns() {
                return Collections.singletonMap(81L,"981202A01");
            }
        };
    }

    private static class Queries extends JdbcTemplate {
        String count, page, detail;
        List<Object> countArgs, pageArgs, detailArgs;

        @Override public <T> T queryForObject(String sql, Class<T> type, Object... args) {
            count = sql;
            countArgs = Arrays.asList(args);
            return type.cast(23L);
        }

        @Override public <T> List<T> queryForList(String sql, Class<T> type, Object... args) {
            page = sql;
            pageArgs = Arrays.asList(args);
            return Arrays.asList(type.cast(81L),type.cast(93L));
        }

        @Override public List<Map<String,Object>> queryForList(String sql, Object... args) {
            detail = sql;
            detailArgs = Arrays.asList(args);
            List<Map<String,Object>> rows = new ArrayList<>();
            for (int value : new int[] {2,0}) {
                Map<String,Object> row = new LinkedHashMap<>();
                row.put("artworkCount",value);
                row.put("latestMainOrder",1);
                rows.add(row);
            }
            return rows;
        }
    }
}
