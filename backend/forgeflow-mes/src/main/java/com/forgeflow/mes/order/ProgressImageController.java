package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.AjaxResult;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/mes/orders")
@PreAuthorize("isAuthenticated()")
public class ProgressImageController {
    private final ProgressImageService service;
    public ProgressImageController(ProgressImageService service) { this.service=service; }
    @PostMapping(value="/{id}/progress-image",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public AjaxResult compare(@PathVariable Long id,@RequestParam String operationId,@RequestParam MultipartFile file) {
        return AjaxResult.success(service.compare(id,operationId,file));
    }
}
