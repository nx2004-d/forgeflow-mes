package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.AjaxResult;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.nio.charset.StandardCharsets;
import java.util.Map;

@RestController
@RequestMapping("/mes/orders")
@PreAuthorize("isAuthenticated()")
public class OrderManagementController {
    private final OrderManagementService service;
    private final OrderArtworkService artwork;
    private final GlobalProgressImageService globalProgressImage;
    private final ProgressImagePreviewService progressImagePreview;
    public OrderManagementController(OrderManagementService service,OrderArtworkService artwork,GlobalProgressImageService globalProgressImage,ProgressImagePreviewService progressImagePreview){this.service=service;this.artwork=artwork;this.globalProgressImage=globalProgressImage;this.progressImagePreview=progressImagePreview;}
    @GetMapping public AjaxResult list(@RequestParam Map<String,String> query){return AjaxResult.success(service.page(query));}
    @PostMapping public AjaxResult create(@RequestBody Map<String,Object> body){
        if("EXCEL".equals(body.get("source")) && (ExecutionPlan.absent(body.get("batchId")) || ExecutionPlan.absent(body.get("rowNo"))))
            throw OrderFields.bad("请先留存工作簿，再按批次和原始行号提交");
        return AjaxResult.success(service.intake(body));
    }
    @PostMapping(value="/intake/batches",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public AjaxResult uploadWorkbook(@RequestParam String name,@RequestParam String sheet,@RequestParam String sha256,
                                     @RequestParam int part,@RequestParam int parts,@RequestPart MultipartFile file) {
        return AjaxResult.success(artwork.intakeWorkbook(name,sheet,sha256,part,parts,file));
    }
    @GetMapping("/intake/batches/{batchId}/original")
    public ResponseEntity<InputStreamResource> intakeOriginal(@PathVariable long batchId) {
        HttpHeaders headers=new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"));
        headers.setCacheControl("private, no-store");
        headers.set("X-Content-Type-Options","nosniff");
        headers.setContentDisposition(ContentDisposition.builder("attachment").filename("intake-"+batchId+".xlsx").build());
        return new ResponseEntity<>(new InputStreamResource(artwork.intakeOriginal(batchId)),headers,HttpStatus.OK);
    }
    @PostMapping("/intake/parse-errors")
    public AjaxResult intakeError(@RequestBody Map<String,Object> body){return AjaxResult.success(service.intakeError(body));}
    @GetMapping("/intake/receipts")
    public AjaxResult intakeReceipts(@RequestParam Map<String,String> query){return AjaxResult.success(service.intakeReceipts(query));}
    @GetMapping("/resolve") public AjaxResult resolve(@RequestParam String serialNo){return AjaxResult.success(service.resolve(serialNo));}
    @GetMapping("/resolve-legacy")
    public AjaxResult resolveLegacy(@RequestParam MultiValueMap<String,String> query) {
        if(query.size()!=1 || !query.containsKey("orderNo") || query.get("orderNo").size()!=1)
            throw OrderFields.bad("请提供一个完整的工单编号");
        return AjaxResult.success(service.resolveLegacy(query.getFirst("orderNo")));
    }
    @PostMapping(value="/progress-image",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public AjaxResult progressImage(@RequestParam String operationId,@RequestParam MultipartFile file){return AjaxResult.success(globalProgressImage.process(operationId,file));}
    @PostMapping(value="/progress-image/preview",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public AjaxResult previewProgressImage(@RequestParam String operationId,@RequestParam MultipartFile file,@RequestParam(defaultValue="ALL") String searchScope){return AjaxResult.success(progressImagePreview.preview(operationId,file,searchScope));}
    @GetMapping("/progress-image/operations/{operationId}")
    public AjaxResult progressImageOperation(@PathVariable String operationId){return AjaxResult.success(progressImagePreview.operation(operationId));}
    @GetMapping("/{id}/progress-image/references")
    public AjaxResult progressImageReferences(@PathVariable Long id){return AjaxResult.success(progressImagePreview.archiveReferences(id));}
    @GetMapping("/{id}/progress-image/reference/{assetId}")
    public ResponseEntity<FileSystemResource> progressImageReference(@PathVariable Long id,@PathVariable String assetId){
        HttpHeaders headers=new HttpHeaders();headers.setContentType(MediaType.IMAGE_JPEG);
        headers.setCacheControl("private, no-store");headers.set("X-Content-Type-Options","nosniff");
        return new ResponseEntity<>(new FileSystemResource(progressImagePreview.archiveReference(id,assetId).toFile()),headers,HttpStatus.OK);
    }
    @GetMapping("/{id}") public AjaxResult detail(@PathVariable Long id){return AjaxResult.success(service.detail(id));}
    @GetMapping("/{id}/reorder-draft") public AjaxResult reorderDraft(@PathVariable Long id){return AjaxResult.success(service.reorderDraft(id));}
    @PatchMapping("/{id}") public AjaxResult update(@PathVariable Long id,@RequestBody Map<String,Object> body){return AjaxResult.success(service.update(id,body));}
    @GetMapping("/{id}/production-sheet") public AjaxResult print(@PathVariable Long id){return AjaxResult.success(service.productionSheet(id));}
    @GetMapping("/{id}/finance") public AjaxResult finance(@PathVariable Long id){return AjaxResult.success(service.finance(id));}
    @PatchMapping("/{id}/finance") public AjaxResult finance(@PathVariable Long id,@RequestBody Map<String,Object> body){return AjaxResult.success(service.updateFinance(id,body));}
    @GetMapping("/{id}/artworks") public AjaxResult artworks(@PathVariable Long id){return AjaxResult.success(artwork.list(id));}
    @PostMapping(value="/{id}/artworks",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public AjaxResult upload(@PathVariable Long id,@RequestParam String operationId,@RequestParam(required=false) String caption,@RequestParam MultipartFile file){return AjaxResult.success(artwork.upload(id,operationId,caption,file));}
    @DeleteMapping("/{id}/artworks/{fileId}") public AjaxResult remove(@PathVariable Long id,@PathVariable Long fileId,@RequestBody Map<String,Object> body){OrderFields.keys(body,"operationId");artwork.remove(id,fileId,(String)body.get("operationId"));return AjaxResult.success();}
    @GetMapping("/{id}/artworks/{fileId}/content")
    public ResponseEntity<FileSystemResource> content(@PathVariable Long id,@PathVariable Long fileId,@RequestParam(defaultValue="false") boolean download,@RequestParam(defaultValue="false") boolean thumbnail){
        OrderArtworkService.Content c=artwork.content(id,fileId,download,thumbnail);
        HttpHeaders headers=new HttpHeaders();headers.setContentType(MediaType.parseMediaType(c.mime));
        headers.setCacheControl("private, no-store");headers.set("X-Content-Type-Options","nosniff");
        headers.setContentDisposition(ContentDisposition.builder(download?"attachment":"inline").filename(c.name,StandardCharsets.UTF_8).build());
        return new ResponseEntity<>(new FileSystemResource(c.path.toFile()),headers,HttpStatus.OK);
    }
}
