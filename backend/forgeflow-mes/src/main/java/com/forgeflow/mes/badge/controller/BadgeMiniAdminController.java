package com.forgeflow.mes.badge.controller;

import com.forgeflow.common.annotation.Log;
import com.forgeflow.common.core.controller.BaseController;
import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.enums.BusinessType;
import com.forgeflow.mes.badge.service.IBadgeMiniAuthService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/badge/admin/mini")
public class BadgeMiniAdminController extends BaseController
{
    @Autowired
    private IBadgeMiniAuthService authService;

    @PreAuthorize("@ss.hasPermi('system:user:query')")
    @GetMapping("/binding/{userId}")
    public AjaxResult binding(@PathVariable Long userId)
    {
        return AjaxResult.success(authService.getBindingStatus(userId));
    }

    @PreAuthorize("@ss.hasPermi('system:user:edit')")
    @Log(title = "小程序账号绑定", businessType = BusinessType.GRANT)
    @PostMapping("/binding-code/{userId}")
    public AjaxResult generateBindingCode(@PathVariable Long userId)
    {
        return AjaxResult.success("绑定码已生成", authService.generateBindingCode(userId, getUsername()));
    }

    @PreAuthorize("@ss.hasPermi('system:user:edit')")
    @Log(title = "小程序账号解绑", businessType = BusinessType.UPDATE)
    @DeleteMapping("/binding/{userId}")
    public AjaxResult unbind(@PathVariable Long userId)
    {
        authService.unbind(userId, getUsername());
        return AjaxResult.success("微信绑定已解除");
    }
}
