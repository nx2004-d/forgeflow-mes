package com.forgeflow.mes.order;

import com.fasterxml.jackson.databind.JsonNode;
import com.forgeflow.common.core.domain.AjaxResult;
import org.springframework.core.io.FileSystemResource;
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

@RestController
@RequestMapping("/mes/packaging-qc")
@PreAuthorize("@ss.hasPermi('mes:packaging-qc:work')")
public class PackagingInspectionController {
    private final PackagingInspectionService service;

    public PackagingInspectionController(PackagingInspectionService service) {
        this.service = service;
    }

    @GetMapping("/orders")
    public AjaxResult orders(@RequestParam(value = "search", defaultValue = "") String search,
                             @RequestParam(required = false) String dateFrom,
                             @RequestParam(required = false) String dateTo) {
        return AjaxResult.success(service.orders(search, BusinessDateRange.parse(dateFrom, dateTo)));
    }

    @PostMapping("/orders/{orderId}/reviews")
    public AjaxResult review(@PathVariable("orderId") long orderId,
                             @RequestBody PackagingInspectionService.ReviewInput input) {
        return AjaxResult.success(service.review(orderId, input));
    }

    @PostMapping("/orders/{orderId}/boxes")
    public AjaxResult box(@PathVariable("orderId") long orderId, @RequestBody JsonNode input) {
        checkAttempt(input);
        if (!input.path("operationId").isTextual())
            throw OrderFields.bad("请按本单合格批次自动装箱，不能指定其他来源");
        PackagingInspectionService.BoxInput box = new PackagingInspectionService.BoxInput();
        box.attemptNo = input.path("attemptNo").intValue();
        box.version = input.path("version").longValue();
        box.operationId = input.path("operationId").textValue();
        return AjaxResult.success(service.box(orderId,box));
    }

    @PostMapping("/orders/{orderId}/final-photo")
    public AjaxResult addFinalPhoto(@PathVariable("orderId") long orderId, @RequestBody JsonNode input) {
        checkAttempt(input);
        JsonNode photo = input.path("photoId");
        if (!photo.isIntegralNumber() || !photo.canConvertToLong()) throw OrderFields.bad("请上传本轮成品照片");
        return AjaxResult.success(service.addFinalPhoto(orderId,input.path("attemptNo").intValue(),
            input.path("version").longValue(),photo.longValue()));
    }

    private static void checkAttempt(JsonNode input) {
        if (input==null || !input.isObject() || input.size()!=3 || !input.path("attemptNo").isIntegralNumber()
            || !input.path("attemptNo").canConvertToInt() || input.path("attemptNo").intValue()<1
            || !input.path("version").isIntegralNumber() || !input.path("version").canConvertToLong()
            || input.path("version").longValue()<0) throw OrderFields.bad("请核对本轮包装、工单版本和操作内容");
    }

    @GetMapping("/orders/{orderId}/photos/{photoId}")
    public ResponseEntity<FileSystemResource> photo(@PathVariable("orderId") long orderId, @PathVariable("photoId") long photoId) {
        OrderArtworkService.Content image = service.photo(orderId, photoId);
        return ResponseEntity.ok()
            .contentType(MediaType.parseMediaType(image.mime))
            .cacheControl(CacheControl.noStore())
            .header("X-Content-Type-Options", "nosniff")
            .body(new FileSystemResource(image.path));
    }
}
