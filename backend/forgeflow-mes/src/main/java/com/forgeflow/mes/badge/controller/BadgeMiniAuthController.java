package com.forgeflow.mes.badge.controller;

import com.forgeflow.common.annotation.RateLimiter;
import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.enums.LimitType;
import com.forgeflow.mes.badge.domain.BadgeMiniBindRequest;
import com.forgeflow.mes.badge.domain.BadgeMiniLoginRequest;
import com.forgeflow.mes.badge.domain.BadgeMiniPasswordLoginRequest;
import com.forgeflow.mes.badge.service.IBadgeMiniAuthService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/badge/mini/auth")
public class BadgeMiniAuthController
{
    @Autowired
    private IBadgeMiniAuthService authService;

    @PostMapping("/login")
    @RateLimiter(time = 60, count = 30, limitType = LimitType.IP)
    public AjaxResult login(@RequestBody BadgeMiniLoginRequest request)
    {
        return authService.loginByWechatCode(request == null ? null : request.getCode());
    }

    @PostMapping("/bind")
    @RateLimiter(time = 60, count = 10, limitType = LimitType.IP)
    public AjaxResult bind(@RequestBody BadgeMiniBindRequest request)
    {
        return authService.bind(request);
    }

    @PostMapping("/password")
    @RateLimiter(time = 60, count = 10, limitType = LimitType.IP)
    public AjaxResult password(@RequestBody BadgeMiniPasswordLoginRequest request)
    {
        return authService.loginByPassword(request);
    }
}
