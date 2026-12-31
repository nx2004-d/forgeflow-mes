package com.forgeflow.mes.badge.service;

import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.framework.web.service.SysPermissionService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Resolves the features available to the current mini program account.
 */
@Service
public class BadgeMiniAccessService
{
    public static final String MANAGER_PERMISSION = "badge:progress:board";
    public static final String REPORT_ANY_DEPARTMENT_PERMISSION = "badge:progress:report:any";
    public static final String FEEDBACK_DELETE_PERMISSION = "mes:pro:feedback:remove";
    private static final String ALL_PERMISSION = "*:*:*";

    @Autowired
    private SysPermissionService permissionService;

    public boolean isManager(LoginUser loginUser)
    {
        return hasPermission(loginUser, MANAGER_PERMISSION);
    }

    public boolean hasPermission(LoginUser loginUser, String permission)
    {
        if (loginUser == null || loginUser.getUser() == null || permission == null)
        {
            return false;
        }
        if (loginUser.getUser().isAdmin())
        {
            return true;
        }
        Set<String> permissions = loginUser.getPermissions();
        return permissions != null
                && (permissions.contains(ALL_PERMISSION) || permissions.contains(permission));
    }

    public boolean canReportAnyDepartment(LoginUser loginUser)
    {
        return hasPermission(loginUser, REPORT_ANY_DEPARTMENT_PERMISSION);
    }

    public Map<String, Object> buildAccessPayload(LoginUser loginUser, boolean hasAssignedDepartment)
    {
        Set<String> roleKeys = permissionService.getRolePermission(loginUser.getUser());
        boolean manager = isManager(loginUser);
        boolean canReportAnyDepartment = canReportAnyDepartment(loginUser);
        boolean coloringOperator = BadgeFlowActionService.canOperateColoring(loginUser);
        String managerLevel = managerLevel(loginUser, roleKeys);

        Map<String, Object> access = new LinkedHashMap<String, Object>();
        access.put("manager", manager);
        access.put("managerLevel", managerLevel);
        access.put("roleLabel", roleLabel(managerLevel));
        access.put("canViewAlerts", com.forgeflow.mes.order.WorkshopAlertService.canView(loginUser));
        access.put("canUseLots", com.forgeflow.mes.order.RouteLotRules.canUse(loginUser));
        access.put("canReport", canReportAnyDepartment || hasAssignedDepartment);
        access.put("canReportAnyDepartment", canReportAnyDepartment);
        access.put("canDeleteFeedback", hasPermission(loginUser, FEEDBACK_DELETE_PERMISSION));
        access.put("coloringQuery", coloringOperator);
        access.put("coloringOperate", coloringOperator);
        access.put("roles", roleKeys == null
                ? new ArrayList<String>()
                : new ArrayList<String>(roleKeys));
        return access;
    }

    private String managerLevel(LoginUser loginUser, Set<String> roleKeys)
    {
        if (loginUser.getUser().isAdmin())
        {
            return "ADMIN";
        }
        if (roleKeys != null
                && (roleKeys.contains("department_manager") || roleKeys.contains("dept_manager")))
        {
            return "DEPARTMENT_MANAGER";
        }
        return isManager(loginUser) ? "PRODUCTION_MANAGER" : "EMPLOYEE";
    }

    private String roleLabel(String managerLevel)
    {
        if ("ADMIN".equals(managerLevel))
        {
            return "超级管理员";
        }
        if ("DEPARTMENT_MANAGER".equals(managerLevel))
        {
            return "部门负责人";
        }
        if ("PRODUCTION_MANAGER".equals(managerLevel))
        {
            return "生产管理员";
        }
        return "生产员工";
    }
}
