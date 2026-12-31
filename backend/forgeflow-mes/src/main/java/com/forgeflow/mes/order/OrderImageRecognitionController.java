package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.AjaxResult;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/mes/orders")
@PreAuthorize("isAuthenticated()")
public class OrderImageRecognitionController {
    private final OrderImageRecognitionService recognition;
    public OrderImageRecognitionController(OrderImageRecognitionService recognition){this.recognition=recognition;}
    @PostMapping(value="/recognize-order-image",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public AjaxResult recognize(@RequestParam MultipartFile file,@RequestParam(defaultValue="false") boolean externalProcessingConsent){return AjaxResult.success(recognition.recognize(file,externalProcessingConsent));}
}
