package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.AjaxResult;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
@RequestMapping("/mes/orders")
@PreAuthorize("isAuthenticated()")
public class OrderExecutionController {
    private final OrderExecutionService service;

    private final ArtworkCandidates candidates;
    public OrderExecutionController(OrderExecutionService service,ArtworkCandidates candidates) {
        this.service=service;this.candidates=candidates;
    }
    @PostMapping(value="/execution/candidates",consumes="multipart/form-data")
    public AjaxResult candidates(@RequestParam String operationId,@RequestPart org.springframework.web.multipart.MultipartFile file) {
        return AjaxResult.success(candidates.candidates(operationId,file));
    }
    @GetMapping("/execution/options")
    public AjaxResult options() {return AjaxResult.success(service.options());}
    @PostMapping("/execution/preview")
    public AjaxResult preview(@RequestBody Map<String,Object> input) {return AjaxResult.success(service.preview(input));}
    @GetMapping("/{id}/execution")
    public AjaxResult detail(@PathVariable long id) {return AjaxResult.success(service.detail(id));}
    @PostMapping("/{id}/execution/{action:bind|assign|change|approve|reject|cancel}")
    public AjaxResult act(@PathVariable long id,@PathVariable String action,@RequestBody Map<String,Object> input) {
        return AjaxResult.success(service.act(id,action,input));
    }
}
