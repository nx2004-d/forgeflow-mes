package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import java.util.*;
import org.junit.After;
import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.util.LinkedMultiValueMap;
import static org.junit.Assert.*;

public class LegacyOrderLookupTest {
    private final List<Map<String,Object>> matches=new ArrayList<>();
    private final JdbcTemplate db=new JdbcTemplate() {
        @Override public List<Map<String,Object>> queryForList(String sql,Object... args) {
            assertTrue(sql.contains("WHERE w.workorder_code=? LIMIT 2"));
            assertArrayEquals(new Object[]{"MO-OLD-123"},args);
            return matches;
        }
        @Override public <T> T queryForObject(String sql,Class<T> type,Object... args) {
            assertArrayEquals(new Object[]{101L},args);
            return type.cast(1);
        }
        @Override public <T> List<T> queryForList(String sql,Class<T> type,Object... args) {
            return Collections.emptyList();
        }
    };
    private final OrderManagementService orders=new OrderManagementService(db,null,new OrderAccess(db,null),null);

    @After public void clear(){SecurityContextHolder.clearContext();}
    private void reject(int code,Runnable action) {
        assertEquals(Integer.valueOf(code),assertThrows(ServiceException.class,action::run).getCode());
    }
    @Test public void onlyReadableOrdersReturnTheIdentifier() {
        matches.add(ExecutionRegistry.map("workorder_id",101L,"workorder_code","MO-OLD-123"));
        OrderManagementMysqlTest.login(7,"badge:progress:board");
        reject(403,()->orders.resolveLegacy("MO-OLD-123"));
        OrderManagementMysqlTest.login(7,"mes:pro:workorder:list");
        assertEquals(Collections.singletonMap("workorderId",101L),orders.resolveLegacy("MO-OLD-123"));
    }
    @Test public void mismatchedAmbiguousOrFlowOrdersCannotUseTheLegacyPath() {
        OrderManagementMysqlTest.login(7,"mes:pro:workorder:query");
        reject(404,()->orders.resolveLegacy("MO-OLD-123"));
        matches.add(ExecutionRegistry.map("workorder_id",101L,"workorder_code","mo-old-123"));
        reject(404,()->orders.resolveLegacy("MO-OLD-123"));
        matches.get(0).put("workorder_code","MO-OLD-123");
        matches.get(0).put("flow_id",101L);
        reject(404,()->orders.resolveLegacy("MO-OLD-123"));
        matches.get(0).remove("flow_id");
        matches.add(ExecutionRegistry.map("workorder_id",102L,"workorder_code","MO-OLD-123"));
        reject(404,()->orders.resolveLegacy("MO-OLD-123"));
    }
    @Test public void rejectEmptyDuplicateOrMixedIdentifiersBeforeLookup() {
        OrderManagementController controller=new OrderManagementController(orders,null,null,null);
        LinkedMultiValueMap<String,String> query=new LinkedMultiValueMap<>();
        reject(400,()->controller.resolveLegacy(query));
        query.add("orderNo"," ");
        reject(400,()->controller.resolveLegacy(query));
        query.set("orderNo","MO-OLD-123");
        query.add("orderNo","MO-OLD-234");
        reject(400,()->controller.resolveLegacy(query));
        query.set("orderNo","MO-OLD-123");
        query.add("serialNo","123");
        reject(400,()->controller.resolveLegacy(query));
    }
}
