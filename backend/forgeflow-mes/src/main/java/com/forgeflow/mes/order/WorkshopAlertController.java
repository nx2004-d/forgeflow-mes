package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.AjaxResult;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/mes/workshop/alerts")
@PreAuthorize("isAuthenticated()")
public class WorkshopAlertController {
    private final WorkshopAlertService service;
    public WorkshopAlertController(WorkshopAlertService service) {this.service=service;}

    @GetMapping
    public AjaxResult list(@RequestParam Map<String,String> query) {
        return AjaxResult.success(service.list(query));
    }

    @PostMapping("/policy")
    public AjaxResult policy(@RequestBody Map<String,Object> input) {
        return AjaxResult.success(service.policy(input));
    }

    @PostMapping("/orders/{id}/{action:deadline|pause|resume}")
    public AjaxResult change(@PathVariable long id,@PathVariable String action,@RequestBody Map<String,Object> input) {
        return AjaxResult.success(service.alter(id,action.toUpperCase(Locale.ROOT),input));
    }
}
