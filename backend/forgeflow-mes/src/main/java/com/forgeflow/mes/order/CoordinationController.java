package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.AjaxResult;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
@RequestMapping("/mes/coordination")
@PreAuthorize("isAuthenticated()")
public class CoordinationController {
    private final CoordinationRead read;
    private final CoordinationService service;
    public CoordinationController(CoordinationRead read,CoordinationService service){this.read=read;this.service=service;}

    @GetMapping("/summary")
    public AjaxResult summary(){return AjaxResult.success(read.summary());}

    @GetMapping("/orders/{id}")
    public AjaxResult order(@PathVariable long id){return AjaxResult.success(read.order(id));}

    @GetMapping("/cases")
    public AjaxResult list(@RequestParam(defaultValue="ALL") String status,@RequestParam(defaultValue="") String search,
                           @RequestParam(defaultValue="1") int page){
        return AjaxResult.success(read.list(status,search,page));
    }

    @GetMapping("/cases/{id}")
    public AjaxResult detail(@PathVariable long id){return AjaxResult.success(read.detail(id));}

    @PostMapping("/cases")
    public AjaxResult create(@RequestBody Map<String,Object> body){return AjaxResult.success(service.create(body));}

    @PostMapping("/cases/{id}/{action}")
    public AjaxResult act(@PathVariable long id,@PathVariable String action,@RequestBody Map<String,Object> body){
        return AjaxResult.success(service.act(id,action,body));
    }
}
