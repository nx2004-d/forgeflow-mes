package com.forgeflow.mes.badge.controller;

import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.badge.domain.BadgeFlowCreateRequest;
import com.forgeflow.mes.badge.service.BadgeOrderFlowService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import javax.validation.Valid;
import java.util.Set;

@RestController
@RequestMapping("/badge/flow")
public class BadgeOrderFlowController {
    private final BadgeOrderFlowService service;
    public BadgeOrderFlowController(BadgeOrderFlowService service) { this.service=service; }

    @PostMapping("/orders")
    @PreAuthorize("@ss.hasPermi('mes:pro:workorder:add')")
    public AjaxResult create(@Valid @RequestBody BadgeFlowCreateRequest request) {
        throw new com.forgeflow.common.exception.ServiceException("请使用开单页核对生产流水号、图稿及工序后建单",409);
    }
    @GetMapping("/orders/{id}")
    @PreAuthorize("isAuthenticated()")
    public AjaxResult detail(@PathVariable Long id) {
        requireRead(id);
        return AjaxResult.success(service.detail(id));
    }
    @GetMapping("/orders/{id}/timeline")
    @PreAuthorize("isAuthenticated()")
    public AjaxResult timeline(@PathVariable Long id) { requireRead(id); return AjaxResult.success(service.timeline(id)); }

    @GetMapping("/orders")
    @PreAuthorize("@ss.hasPermi('mes:pro:workorder:list')")
    public AjaxResult list(@RequestParam(defaultValue="1") int pageNum,@RequestParam(defaultValue="20") int pageSize) {
        return AjaxResult.success(service.page(SecurityUtils.getUserId(),false,pageNum,pageSize));
    }
    @GetMapping("/board")
    @PreAuthorize("@ss.hasPermi('badge:progress:board')")
    public AjaxResult board(@RequestParam(defaultValue="1") int pageNum,@RequestParam(defaultValue="20") int pageSize,
                           @RequestParam(required=false) String search,
                           @RequestParam(required=false) String dateFrom,@RequestParam(required=false) String dateTo,
                           @RequestParam(required=false) String displayStatus) {
        return AjaxResult.success(service.board(search,dateFrom,dateTo,displayStatus,pageNum,pageSize));
    }
    @GetMapping("/my/queue")
    @PreAuthorize("isAuthenticated()")
    public AjaxResult queue(@RequestParam(defaultValue="1") int pageNum,@RequestParam(defaultValue="20") int pageSize) {
        // Board access alone never widens the department queue.
        return AjaxResult.success(service.page(SecurityUtils.getUserId(),true,pageNum,pageSize));
    }
    private void requireRead(Long id) {
        if(SecurityUtils.isAdmin(SecurityUtils.getUserId())) return;
        Set<String> p=SecurityUtils.getLoginUser().getPermissions();
        if(p!=null && (p.contains("*:*:*") || p.contains("mes:pro:workorder:query") || p.contains("badge:progress:board"))) return;
        if(!service.assigned(id,SecurityUtils.getUserId())) throw new ServiceException("无权查看该订单",403);
    }
}
