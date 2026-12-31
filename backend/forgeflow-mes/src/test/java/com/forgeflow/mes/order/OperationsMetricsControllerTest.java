package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import java.util.Collections;
import org.junit.After;
import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

public class OperationsMetricsControllerTest {
    @After public void clear() {
        SecurityContextHolder.clearContext();
    }

    private void login(long id) {
        LoginUser user = new LoginUser(id, 1L, new SysUser(), Collections.singleton("*:*:*"));
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(user, null, Collections.emptyList()));
    }

    @Test public void wildcardPermissionDoesNotGrantAccessToFactoryTotals() {
        login(42L);
        ServiceException denied = assertThrows(ServiceException.class,
            () -> new OperationsMetricsController(null,null).metrics("", "", 1));
        assertEquals(Integer.valueOf(403), denied.getCode());
    }

    @Test public void invalidDateRangesAndPageFailBeforeAggregation() {
        login(1L);
        JdbcTemplate db = new JdbcTemplate() {
            @Override public <T> T queryForObject(String sql, Class<T> type) {
                return type.cast("2026-12-18 08:30:00");
            }
        };
        OperationsMetricsController controller = new OperationsMetricsController(db,new OperationsInsightService(db));
        assertThrows(ServiceException.class, () -> controller.metrics("2026-12-17", "2026-12-16", 1));
        assertThrows(ServiceException.class, () -> controller.metrics("2025-12-17", "2026-12-18", 1));
        assertThrows(ServiceException.class, () -> controller.metrics("", "2026-12-19", 1));
        assertThrows(ServiceException.class, () -> controller.metrics("", "", 0));
    }
}
