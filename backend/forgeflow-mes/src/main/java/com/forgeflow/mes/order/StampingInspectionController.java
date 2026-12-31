package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.AjaxResult;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.Map;

@RestController
@RequestMapping("/mes/stamping")
@PreAuthorize("@ss.hasPermi('mes:stamping:work')")
public class StampingInspectionController {
    private final StampingInspectionService service;

    public StampingInspectionController(StampingInspectionService service) {
        this.service = service;
    }

    @GetMapping("/orders")
    public AjaxResult orders(@RequestParam(value = "search", defaultValue = "") String search,
                             @RequestParam(required = false) String dateFrom,
                             @RequestParam(required = false) String dateTo) {
        return AjaxResult.success(service.orders(search, BusinessDateRange.parse(dateFrom, dateTo)));
    }

    @PostMapping("/orders/{orderId}/reviews")
    public AjaxResult review(@PathVariable("orderId") long orderId, @RequestBody StampingInspectionService.ReviewInput input) {
        return AjaxResult.success(service.review(orderId, input));
    }

    @GetMapping("/orders/{orderId}/inspection-photos")
    public AjaxResult inspectionPhotos(@PathVariable("orderId") long orderId,
                                      @RequestParam("attemptNo") int attemptNo, @RequestParam("batchNo") String batchNo) {
        return AjaxResult.success(service.inspectionPhotos(orderId, attemptNo, batchNo));
    }

    @PostMapping(value = "/orders/{orderId}/inspection-photos", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public AjaxResult uploadInspectionPhoto(@PathVariable("orderId") long orderId, @RequestParam("attemptNo") int attemptNo,
                                          @RequestParam("batchNo") String batchNo,
                                          @RequestParam("operationId") String operationId,
                                          @RequestParam("file") MultipartFile file) {
        return AjaxResult.success(service.uploadInspectionPhoto(orderId, attemptNo, batchNo, operationId, file));
    }

    @GetMapping("/orders/{orderId}/inspection-photos/{photoId}")
    public ResponseEntity<byte[]> inspectionPhoto(@PathVariable("orderId") long orderId, @PathVariable("photoId") long photoId) {
        return imageResponse(service.inspectionPhoto(orderId, photoId));
    }

    @PostMapping("/orders/{orderId}/mould-receipt")
    public AjaxResult receiveMould(@PathVariable("orderId") long orderId,
                                 @RequestBody StampingInspectionService.MouldReceiptInput input) {
        return AjaxResult.success(service.receiveMould(orderId, input));
    }

    @GetMapping("/orders/{orderId}/photos/{photoId}")
    public ResponseEntity<byte[]> photo(@PathVariable("orderId") long orderId, @PathVariable("photoId") long photoId) {
        return imageResponse(service.photo(orderId, photoId));
    }

    private static ResponseEntity<byte[]> imageResponse(Map<String, Object> photo) {
        byte[] bytes = (byte[]) photo.get("bytes");
        return ResponseEntity.ok()
            .contentType(MediaType.parseMediaType((String) photo.get("mimeType")))
            .contentLength(bytes.length)
            .cacheControl(CacheControl.noStore())
            .header("X-Content-Type-Options", "nosniff")
            .body(bytes);
    }
}
