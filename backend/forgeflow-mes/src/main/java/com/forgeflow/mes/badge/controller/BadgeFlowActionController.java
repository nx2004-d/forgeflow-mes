package com.forgeflow.mes.badge.controller;

import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.mes.badge.domain.BadgeFlowActionRequest;
import com.forgeflow.mes.badge.service.BadgeFlowActionService;
import com.forgeflow.mes.badge.service.BadgeFlowActionService.Action;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import javax.validation.Valid;

@RestController
@RequestMapping("/badge/flow")
public class BadgeFlowActionController {
    private final BadgeFlowActionService service;
    public BadgeFlowActionController(BadgeFlowActionService service) { this.service=service; }
    @GetMapping("/resolve")
    @PreAuthorize("isAuthenticated()")
    public AjaxResult resolve(@RequestParam String orderNo) { return AjaxResult.success(service.resolve(orderNo)); }
    @GetMapping("/orders/{id}/allowed-actions")
    @PreAuthorize("isAuthenticated()")
    public AjaxResult allowed(@PathVariable Long id) { return AjaxResult.success(service.view(id)); }

    @PostMapping("/stages/{id}/receive-start")
    @PreAuthorize("@ss.hasAnyPermi('badge:flow:receive,mes:printing:work,mes:printing:manage')")
    public AjaxResult receive(@PathVariable Long id,@Valid @RequestBody BadgeFlowActionRequest request) {
        return AjaxResult.success(service.stageAction(id,Action.RECEIVE_START,request));
    }

    @PostMapping("/stages/{id}/complete")
    @PreAuthorize("@ss.hasAnyPermi('badge:flow:complete,mes:printing:work,mes:printing:manage')")
    public AjaxResult complete(@PathVariable Long id,@Valid @RequestBody BadgeFlowActionRequest request) {
        return AjaxResult.success(service.stageAction(id,Action.COMPLETE,request));
    }

    @PostMapping("/stages/{id}/request-rework")
    @PreAuthorize("@ss.hasPermi('badge:flow:rework:request')")
    public AjaxResult requestRework(@PathVariable Long id,@Valid @RequestBody BadgeFlowActionRequest request) {
        return AjaxResult.success(service.stageAction(id,Action.REQUEST_REWORK,request));
    }

    @PostMapping("/orders/{id}/resolve-rework")
    @PreAuthorize("@ss.hasPermi('badge:flow:rework:approve')")
    public AjaxResult resolveRework(@PathVariable Long id,@Valid @RequestBody BadgeFlowActionRequest request) {
        return AjaxResult.success(service.orderAction(id,Action.RESOLVE_REWORK,request));
    }

    @PostMapping("/orders/{id}/close")
    @PreAuthorize("@ss.hasPermi('badge:flow:close')")
    public AjaxResult close(@PathVariable Long id,@Valid @RequestBody BadgeFlowActionRequest request) {
        return AjaxResult.success(service.orderAction(id,Action.CLOSE,request));
    }

    @PostMapping("/orders/{id}/cancel")
    @PreAuthorize("@ss.hasPermi('badge:flow:override')")
    public AjaxResult cancel(@PathVariable Long id,@Valid @RequestBody BadgeFlowActionRequest request) {
        return AjaxResult.success(service.orderAction(id,Action.CANCEL,request));
    }
}
