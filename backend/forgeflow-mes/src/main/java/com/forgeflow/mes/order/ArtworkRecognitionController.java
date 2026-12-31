package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.AjaxResult;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/mes/orders")
@PreAuthorize("isAuthenticated()")
public class ArtworkRecognitionController {
    private final ArtworkRecognitionService recognition;
    public ArtworkRecognitionController(ArtworkRecognitionService recognition) { this.recognition=recognition; }
    @PostMapping(value="/recognize-artwork", consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public AjaxResult recognize(@RequestParam MultipartFile file) { return AjaxResult.success(recognition.recognize(file)); }
}
