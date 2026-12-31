package com.forgeflow.mes.order.execution;

import com.forgeflow.common.core.domain.AjaxResult;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
@RequestMapping("/mes/samples")
public class SampleController {
    private final SampleService samples;
    public SampleController(SampleService samples) { this.samples=samples; }

    @GetMapping
    @PreAuthorize("@ss.hasAnyPermi('mes:sales:work,mes:pro:workorder:add')")
    public AjaxResult list(@RequestParam(value="search",defaultValue="") String search) {
        return AjaxResult.success(samples.list(search));
    }

    @GetMapping("/{id}/photos/{photoId}")
    @PreAuthorize("@ss.hasAnyPermi('mes:sales:work,mes:pro:workorder:add')")
    public ResponseEntity<byte[]> photo(@PathVariable("id") long id,@PathVariable("photoId") long photoId) {
        return samples.photo(id,photoId);
    }

    @PostMapping("/{id}/decision")
    @PreAuthorize("@ss.hasPermi('mes:sales:work')")
    public AjaxResult decision(@PathVariable("id") long id,@RequestBody Map<String,Object> body) {
        return AjaxResult.success(samples.act(id,body,false));
    }

    @PostMapping("/{id}/release")
    @PreAuthorize("@ss.hasPermi('mes:pro:workorder:add')")
    public AjaxResult release(@PathVariable("id") long id,@RequestBody Map<String,Object> body) {
        return AjaxResult.success(samples.act(id,body,true));
    }
}
