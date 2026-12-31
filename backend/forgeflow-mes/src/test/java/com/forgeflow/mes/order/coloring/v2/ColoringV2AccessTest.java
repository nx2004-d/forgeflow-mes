package com.forgeflow.mes.order.coloring.v2;

import com.forgeflow.common.core.domain.entity.SysRole;
import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import java.util.Collections;
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ColoringV2AccessTest {
    @Test public void administratorNeedsNoColoringRoleOrIndividualPermission() {
        LoginUser admin = principal(1L, "supervisor", null, null);
        assertTrue(ColoringV2Service.canQueryColoring(admin));
        assertTrue(ColoringV2Service.canOperateColoring(admin));
    }

    @Test public void ordinaryAccountsStillNeedBothTheOperatorRoleAndExplicitPermission() {
        assertFalse(ColoringV2Service.canOperateColoring(null));
        assertFalse(ColoringV2Service.canOperateColoring(principal(22L, "admin", "admin", "*:*:*")));
        assertFalse(ColoringV2Service.canOperateColoring(principal(23L, "worker", "coloring_operator", "*:*:*")));
        assertFalse(ColoringV2Service.canOperateColoring(principal(24L, "worker", null, "mes:coloring:work")));
        assertTrue(ColoringV2Service.canOperateColoring(principal(25L, "worker", "coloring_operator", "mes:coloring:work")));
    }

    private LoginUser principal(long id, String name, String roleKey, String permission) {
        SysUser user = new SysUser();
        user.setUserId(id);
        user.setUserName(name);
        if (roleKey != null) {
            SysRole role = new SysRole();
            role.setRoleKey(roleKey);
            user.setRoles(Collections.singletonList(role));
        }
        return new LoginUser(id, 1L, user, permission == null ? Collections.emptySet() : Collections.singleton(permission));
    }
}
