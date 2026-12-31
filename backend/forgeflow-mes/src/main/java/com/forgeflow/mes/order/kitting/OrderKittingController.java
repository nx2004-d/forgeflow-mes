package com.forgeflow.mes.order.kitting;

import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
@RequestMapping("/mes/operations/kitting")
@PreAuthorize("isAuthenticated()")
public class OrderKittingController {
    private final OrderKittingService service;

    public OrderKittingController(OrderKittingService service) {
        this.service = service;
    }

    static long admin(Long id) {
        if (!SecurityUtils.isAdmin(id)) throw new ServiceException("仅超级管理员可管理物料", 403);
        return id;
    }

    @GetMapping("/{orderId}")
    public AjaxResult read(@PathVariable("orderId") long orderId) {
        admin(SecurityUtils.getUserId());
        return AjaxResult.success(service.read(orderId));
    }

    @PostMapping("/{orderId}")
    public AjaxResult save(@PathVariable("orderId") long orderId, @RequestBody Map<String,Object> body) {
        long actor = admin(SecurityUtils.getUserId());
        return AjaxResult.success(service.save(orderId, body, actor, SecurityUtils.getUsername()));
    }
}
