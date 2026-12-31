package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.AjaxResult;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
@RequestMapping("/mes/workshop")
@PreAuthorize("isAuthenticated()")
public class WorkshopController {
    private final WorkshopQueue queue;
    private final WorkshopOverview overview;
    private final WorkshopShift shift;
    private final WorkshopTrace trace;

    public WorkshopController(WorkshopQueue queue,WorkshopOverview overview,WorkshopShift shift,WorkshopTrace trace) {
        this.queue=queue;this.overview=overview;this.shift=shift;this.trace=trace;
    }

    @GetMapping("/tasks")
    public AjaxResult tasks(@RequestParam(defaultValue="WAIT") String lane,@RequestParam(defaultValue="") String search,
                            @RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="") String dateFrom,
                            @RequestParam(defaultValue="") String dateTo) {
        return AjaxResult.success(queue.tasks(lane,search,page,dateFrom,dateTo));
    }

    @GetMapping("/overview")
    public AjaxResult overview(@RequestParam(defaultValue="ISSUE") String lane,@RequestParam(defaultValue="") String search,
                               @RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="24") int hours,
                               @RequestParam(defaultValue="") String day,@RequestParam(defaultValue="") String department,
                               @RequestParam(defaultValue="") String issueType,@RequestParam(defaultValue="") String issueStage,
                               @RequestParam(defaultValue="") String reworkStatus,@RequestParam(defaultValue="") String dateFrom,
                               @RequestParam(defaultValue="") String dateTo) {
        return AjaxResult.success(overview.view(lane,search,page,hours,day,department,issueType,issueStage,reworkStatus,dateFrom,dateTo));
    }

    @GetMapping("/orders/{id}")
    public AjaxResult order(@PathVariable long id) {return AjaxResult.success(trace.read(id));}

    @GetMapping("/shift/{type}/{id}")
    public AjaxResult candidates(@PathVariable String type,@PathVariable long id) {
        return AjaxResult.success(shift.candidates(type,id));
    }

    @PostMapping("/shift/{type}/{id}")
    public AjaxResult assign(@PathVariable String type,@PathVariable long id,@RequestBody Map<String,Object> body) {
        shift.assign(type,id,body);
        return AjaxResult.success();
    }
}
