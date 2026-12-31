package com.forgeflow.mes.order.routing;

import com.forgeflow.common.core.domain.AjaxResult;
import java.util.Map;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/mes/routes")
@PreAuthorize("isAuthenticated()")
public class RouteController {
    private final RoutePlanService plans;
    private final RouteWorkService work;

    public RouteController(RoutePlanService plans,RouteWorkService work) {
        this.plans=plans;
        this.work=work;
    }

    @GetMapping("/config")
    public AjaxResult config() { return AjaxResult.success(plans.config()); }

    @GetMapping("/department-rework")
    public AjaxResult returns() { return AjaxResult.success(work.departmentReturns()); }

    @PostMapping("/department-rework/{id}")
    public AjaxResult review(@PathVariable Long id,@RequestBody Map<String,Object> body) {
        return AjaxResult.success(work.reviewReturn(id,body));
    }

    @GetMapping("/rework-workbench")
    public AjaxResult reworkWorkbench(@RequestParam(required=false) Long requestId,
                                      @RequestParam(defaultValue="ALL") String status,
                                      @RequestParam(defaultValue="") String search,
                                      @RequestParam(defaultValue="false") boolean mine,
                                      @RequestParam(defaultValue="1") int pageNum,
                                      @RequestParam(defaultValue="25") int pageSize) {
        return AjaxResult.success(work.reworkWorkbench(requestId,status,search,mine,pageNum,pageSize));
    }

    @GetMapping("/rework-workbench/counts")
    public AjaxResult reworkCounts() { return AjaxResult.success(work.reworkWorkbenchCounts()); }

    @PostMapping("/rework-workbench/{id}")
    public AjaxResult reviewWorkbench(@PathVariable Long id,@RequestBody Map<String,Object> body) {
        return AjaxResult.success(work.reviewWorkbench(id,body));
    }

    @PostMapping("/templates")
    public AjaxResult templates(@RequestBody Map<String,Object> body) { return AjaxResult.success(plans.configure(body,false)); }

    @PostMapping("/presets")
    public AjaxResult presets(@RequestBody Map<String,Object> body) { return AjaxResult.success(plans.configure(body,true)); }

    @GetMapping("/orders")
    public AjaxResult orders(@RequestParam(defaultValue="mine") String scope,@RequestParam(defaultValue="") String search,
                             @RequestParam(required=false) String dateFrom,@RequestParam(required=false) String dateTo) {
        return AjaxResult.success(work.queue(scope,search,dateFrom,dateTo));
    }

    @GetMapping("/orders/{id}")
    public AjaxResult detail(@PathVariable Long id) { return AjaxResult.success(work.detail(id)); }

    @GetMapping("/partial-summary/{id}")
    public AjaxResult partialSummary(@PathVariable Long id) { return AjaxResult.success(work.partialSummary(id)); }

    @PostMapping("/orders/{id}/action")
    public AjaxResult act(@PathVariable Long id,@RequestBody Map<String,Object> body) {
        return AjaxResult.success(work.act(id,body));
    }
}
