package com.forgeflow.mes.badge;

import com.forgeflow.common.core.domain.entity.SysRole;
import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.mes.badge.service.BadgeFlowActionService;
import org.junit.Test;

import java.util.Collections;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ColoringPermissionTest {
    @Test public void administratorCanQueryAndOperateWithoutColoringRoleOrPermission() {
        LoginUser admin = login(1L, false, "*:*:*");
        admin.setPermissions(Collections.emptySet());
        admin.getUser().setUserName("renamed");
        assertTrue(BadgeFlowActionService.canQueryColoring(admin));
        assertTrue(BadgeFlowActionService.canOperateColoring(admin));
    }

    @Test public void usernameAndWildcardDoNotMakeAnEmployeeAdministrator() {
        LoginUser employee = login(702004L, false, "*:*:*");
        assertFalse(BadgeFlowActionService.canOperateColoring(employee));
        employee.getUser().setUserName("admin");
        assertFalse(BadgeFlowActionService.canOperateColoring(employee));
        assertFalse(BadgeFlowActionService.canOperateColoring(null));
    }

    @Test public void coloringOperatorNeedsRoleAndPermission() {
        LoginUser operator = login(702001L, true, "mes:coloring:work");
        assertTrue(BadgeFlowActionService.canQueryColoring(operator));
        assertTrue(BadgeFlowActionService.canOperateColoring(operator));

        assertFalse(BadgeFlowActionService.canQueryColoring(login(702002L, false, "mes:coloring:work")));
        assertFalse(BadgeFlowActionService.canOperateColoring(login(702002L, false, "mes:coloring:work")));
        assertFalse(BadgeFlowActionService.canQueryColoring(login(702003L, true, "mes:other:work")));
        assertFalse(BadgeFlowActionService.canOperateColoring(login(702003L, true, "mes:other:work")));
    }

    private LoginUser login(long id, boolean coloringRole, String permission) {
        SysUser user = new SysUser();
        user.setUserId(id);
        user.setUserName(id == 1L ? "admin" : "employee-" + id);
        if (coloringRole) {
            SysRole role = new SysRole();
            role.setRoleKey("coloring_operator");
            user.setRoles(Collections.singletonList(role));
        }
        return new LoginUser(id, 1L, user, Collections.singleton(permission));
    }
}
