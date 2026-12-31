package com.forgeflow.mes.staff;

import com.forgeflow.common.annotation.Log;
import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.enums.BusinessType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
@RequestMapping("/mes/staff/roles")
@PreAuthorize("isAuthenticated()")
public class StaffRoleController {
    private final StaffRoleService roles;
    public StaffRoleController(StaffRoleService roles) { this.roles=roles; }

    @GetMapping
    public AjaxResult list() { return AjaxResult.success(roles.list()); }

    @GetMapping("/new-context")
    public AjaxResult createContext() { return AjaxResult.success(roles.createContext()); }

    @GetMapping("/{id}")
    public AjaxResult detail(@PathVariable Long id) { return AjaxResult.success(roles.detail(id)); }

    @PostMapping("/{id}/preview")
    public AjaxResult preview(@PathVariable Long id,@RequestBody Map<String,Object> request) {
        return AjaxResult.success(roles.preview(id,request));
    }

    @Log(title="角色权限管理",businessType=BusinessType.INSERT)
    @PostMapping
    public AjaxResult create(@RequestBody Map<String,Object> request) {
        return AjaxResult.success(roles.create(request));
    }

    @Log(title="角色权限管理",businessType=BusinessType.UPDATE)
    @PutMapping("/{id}")
    public AjaxResult update(@PathVariable Long id,@RequestBody Map<String,Object> request) {
        return AjaxResult.success(roles.update(id,request));
    }
}
