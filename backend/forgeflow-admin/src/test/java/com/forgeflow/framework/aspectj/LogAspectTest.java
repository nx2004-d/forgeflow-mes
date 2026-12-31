package com.forgeflow.framework.aspectj;

import com.forgeflow.common.annotation.Log;
import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.enums.BusinessStatus;
import com.forgeflow.mes.staff.StaffDirectoryController;
import com.forgeflow.system.domain.SysOperLog;
import com.forgeflow.web.controller.system.SysProfileController;
import com.forgeflow.web.controller.system.SysUserController;
import java.util.Collections;
import java.util.Map;
import org.aspectj.lang.JoinPoint;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class LogAspectTest
{
    private final LogAspect aspect = new LogAspect();

    @Test
    public void passwordChangeRecordsOutcomeButNeverArgumentsResponseOrExceptionMessage() throws Exception
    {
        Log audit = SysProfileController.class.getMethod("updatePwd", String.class, String.class).getAnnotation(Log.class);
        Object[] args = {"old-fixture", "new-fixture"};
        assertEquals("IllegalStateException", LogAspect.errorSummary(audit, args, new IllegalStateException("new-fixture")));
        for (boolean ok : new boolean[]{true, false})
        {
            SysOperLog row = new SysOperLog();
            row.setStatus(BusinessStatus.SUCCESS.ordinal());
            row.setRequestMethod("PUT");
            JoinPoint point = mock(JoinPoint.class);
            when(point.getArgs()).thenReturn(args);
            aspect.getControllerMethodDescription(point, audit, row, ok
                    ? AjaxResult.success("new-fixture") : AjaxResult.error("old-fixture"));
            assertEquals(audit.title(), row.getTitle());
            assertEquals(ok ? BusinessStatus.SUCCESS.ordinal() : BusinessStatus.FAIL.ordinal(), row.getStatus().intValue());
            assertNull(row.getOperParam());
            assertNull(row.getJsonResult());
        }
    }

    @Test
    public void staffAccountChangesRecordOnlyOutcomeWithoutEmployeePayload() throws Exception
    {
        Map<String, String> data = Collections.singletonMap("password", "private-fixture");
        for (String name : new String[]{"create", "update", "rename", "resetPassword"})
        {
            boolean create = "create".equals(name);
            Log audit = (create ? StaffDirectoryController.class.getMethod(name, Map.class)
                    : StaffDirectoryController.class.getMethod(name, Long.class, Map.class)).getAnnotation(Log.class);
            assertNotNull(name, audit);
            Object[] args = create ? new Object[]{data} : new Object[]{37L, data};
            JoinPoint point = mock(JoinPoint.class);
            when(point.getArgs()).thenReturn(args);
            SysOperLog row = new SysOperLog();
            row.setRequestMethod("update".equals(name) ? "PUT" : "POST");
            aspect.getControllerMethodDescription(point, audit, row, AjaxResult.error("private-fixture"));
            assertEquals(BusinessStatus.FAIL.ordinal(), row.getStatus().intValue());
            assertNull(row.getOperParam());
            assertNull(row.getJsonResult());
            assertEquals("IllegalArgumentException", LogAspect.errorSummary(audit, args, new IllegalArgumentException("private-fixture")));
        }
    }

    @Test
    public void accountAuditKeepsTargetAndOmitsCredentialFields() throws Exception
    {
        SysUser user = new SysUser();
        user.setUserId(32L);
        user.setUserName("fixture-user");
        user.setPassword("private-value");
        user.setSalt("private-salt");
        user.setEmail("private-address");
        Object[] args = {user};
        JoinPoint point = mock(JoinPoint.class);
        when(point.getArgs()).thenReturn(args);
        for (String name : new String[]{"add", "edit", "resetPwd", "changeStatus"})
        {
            Log audit = SysUserController.class.getMethod(name, SysUser.class).getAnnotation(Log.class);
            SysOperLog row = new SysOperLog();
            row.setRequestMethod("add".equals(name) ? "POST" : "PUT");
            aspect.getControllerMethodDescription(point, audit, row, AjaxResult.success(user));
            for (String value : new String[]{row.getOperParam(), row.getJsonResult()})
            {
                assertTrue(value.contains("fixture-user"));
                assertFalse(value.contains("private-"));
            }
            assertEquals("IllegalStateException", LogAspect.errorSummary(audit, args, new IllegalStateException("private-value")));
        }
    }
}
