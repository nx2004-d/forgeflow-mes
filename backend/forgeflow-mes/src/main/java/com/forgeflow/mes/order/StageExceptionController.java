package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.AjaxResult;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping({"/mes/stage-handoffs", "/mes/flow-trial"})
@PreAuthorize("isAuthenticated()")
public class StageExceptionController {
    private final StageExceptionService service;

    public StageExceptionController(StageExceptionService service) {
        this.service = service;
    }

    @GetMapping("/orders/{orderId}")
    public AjaxResult context(@PathVariable long orderId) {
        return AjaxResult.success(service.context(orderId));
    }

    @GetMapping("/plating-orders")
    public AjaxResult platingOrders(@RequestParam(defaultValue="BEFORE") String stageKey,
                                   @RequestParam(defaultValue="") String search,
                                   @RequestParam(defaultValue="1") int pageNum,
                                   @RequestParam(defaultValue="10") int pageSize,
                                   @RequestParam(required=false) String dateFrom,
                                   @RequestParam(required=false) String dateTo) {
        return AjaxResult.success(service.platingOrders(stageKey,search,pageNum,pageSize,dateFrom,dateTo));
    }

    @GetMapping("/workbench-orders")
    public AjaxResult workbenchOrders(@RequestParam String workbench,@RequestParam String search) {
        return AjaxResult.success(service.workbenchOrders(workbench,search));
    }

    @PostMapping("/orders/{orderId}/actions/{action}")
    public AjaxResult action(@PathVariable long orderId, @PathVariable String action,
                             @RequestBody StageExceptionService.Input input) {
        return AjaxResult.success(service.action(orderId, action, input));
    }
}
