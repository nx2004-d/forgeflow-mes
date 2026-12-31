package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.mes.printing.PrintingPhotoWorkflowService;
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

@RestController
@RequestMapping("/mes/printing/orders/{workorderId}/photos")
@PreAuthorize("@ss.hasAnyPermi('mes:printing:work,mes:printing:manage')")
public class PrintingOrderPhotoController {
    private final PrintingOrderPhotoService photos;
    private final PrintingPhotoWorkflowService workflow;

    public PrintingOrderPhotoController(PrintingOrderPhotoService photos, PrintingPhotoWorkflowService workflow) {
        this.photos = photos;
        this.workflow = workflow;
    }

    @GetMapping
    public AjaxResult list(@PathVariable long workorderId) {
        return AjaxResult.success(photos.list(workorderId));
    }

    @GetMapping("/workflow")
    public AjaxResult workflow(@PathVariable long workorderId) {
        return AjaxResult.success(workflow.workflow(workorderId));
    }

    @PostMapping("/workflow")
    public AjaxResult selectType(@PathVariable long workorderId, @RequestBody PrintingPhotoWorkflowService.TypeSelection input) {
        return AjaxResult.success(workflow.selectType(workorderId, input));
    }

    @PostMapping("/complete")
    public AjaxResult complete(@PathVariable long workorderId, @RequestBody PrintingPhotoWorkflowService.Completion input) {
        return AjaxResult.success(workflow.complete(workorderId, input));
    }

    @PostMapping(consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public AjaxResult upload(@PathVariable long workorderId, @RequestParam String operationId, @RequestParam String designNo,
                             @RequestParam(required=false) String remark, @RequestParam MultipartFile file,
                             @RequestParam(required=false) String productionType, @RequestParam(required=false) String designMode,
                             @RequestParam(required=false) String targetOrderIds, @RequestParam(required=false) String captureBatchId) {
        PrintingPhotoMark mark = PrintingPhotoMark.parse(workorderId, productionType, designMode, targetOrderIds, captureBatchId);
        return AjaxResult.success(photos.upload(workorderId,operationId,designNo,remark,file,mark));
    }

    @PostMapping(value="/recognize",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public AjaxResult recognize(@PathVariable long workorderId, @RequestParam MultipartFile file) {
        return AjaxResult.success(photos.recognize(workorderId,file));
    }

    @GetMapping("/targets")
    public AjaxResult targets(@PathVariable long workorderId, @RequestParam String search) {
        return AjaxResult.success(java.util.Collections.singletonMap("rows",photos.targets(workorderId,search)));
    }

    @GetMapping("/{photoId}")
    public ResponseEntity<byte[]> content(@PathVariable long workorderId,@PathVariable long photoId) {
        PrintingOrderPhotoService.Content photo = photos.content(workorderId,photoId);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(photo.mime)).cacheControl(CacheControl.noStore())
            .header("X-Content-Type-Options","nosniff").body(photo.bytes);
    }
}
