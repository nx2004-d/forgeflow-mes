package com.forgeflow.framework.web.service;

import java.util.HashSet;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import com.forgeflow.common.constant.UserConstants;
import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.system.service.ISysMenuService;
import com.forgeflow.system.service.ISysRoleService;

/**
 * 用户权限处理
 * 
 * @author ForgeFlow contributors
 */
@Component
public class SysPermissionService
{
    // 登录和工位刷新均只向业务层提供已启用的角色。管理页仍可查看停用的角色关联。
    public static boolean retainActiveRoles(SysUser user)
    {
        if (user.getRoles() != null)
        {
            user.setRoles(user.getRoles().stream()
                .filter(role -> role != null && UserConstants.NORMAL.equals(role.getStatus()))
                .collect(Collectors.toList()));
        }
        return user.isAdmin() || (user.getRoles() != null && !user.getRoles().isEmpty());
    }

    @Autowired
    private ISysRoleService roleService;

    @Autowired
    private ISysMenuService menuService;

    /**
     * 获取角色数据权限
     * 
     * @param user 用户信息
     * @return 角色权限信息
     */
    public Set<String> getRolePermission(SysUser user)
    {
        Set<String> roles = new HashSet<String>();
        // 管理员拥有所有权限
        if (user.isAdmin())
        {
            roles.add("admin");
        }
        else
        {
            roles.addAll(roleService.selectRolePermissionByUserId(user.getUserId()));
        }
        return roles;
    }

    /**
     * 获取菜单数据权限
     * 
     * @param user 用户信息
     * @return 菜单权限信息
     */
    public Set<String> getMenuPermission(SysUser user)
    {
        Set<String> perms = new HashSet<String>();
        // 管理员拥有所有权限
        if (user.isAdmin())
        {
            perms.add("*:*:*");
        }
        else
        {
            perms.addAll(menuService.selectMenuPermsByUserId(user.getUserId()));
        }
        return perms;
    }
}
