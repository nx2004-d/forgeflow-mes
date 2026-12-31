package com.forgeflow.web.controller.system;

import com.forgeflow.common.constant.UserConstants;
import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.mes.staff.StaffDirectoryService;
import com.forgeflow.system.service.ISysUserService;
import org.junit.Test;
import org.mockito.InOrder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.*;

public class SysUserCreationTest {
    @Test
    public void legacyCreationLocksBeforeReadingAccountUniqueness() throws Exception {
        SysUserController controller = new SysUserController();
        StaffDirectoryService staff = mock(StaffDirectoryService.class);
        ISysUserService users = mock(ISysUserService.class);
        ReflectionTestUtils.setField(controller, "staffDirectory", staff);
        ReflectionTestUtils.setField(controller, "userService", users);
        SysUser user = new SysUser();
        user.setUserName("test_duplicate");
        when(users.checkUserNameUnique(user.getUserName())).thenReturn(UserConstants.NOT_UNIQUE);

        assertTrue(SysUserController.class.getMethod("add", SysUser.class).isAnnotationPresent(Transactional.class));
        assertTrue(controller.add(user).get("msg").toString().contains("登录账号已存在"));
        InOrder calls = inOrder(staff, users);
        calls.verify(staff).writeLock();
        calls.verify(users).checkUserNameUnique(user.getUserName());
        verifyNoMoreInteractions(staff, users);
    }
}
