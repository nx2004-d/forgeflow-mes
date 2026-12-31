package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.AjaxResult;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.util.Map;
import java.util.List;

@RestController
@RequestMapping("/mes/plating")
public class PlatingController {
    private static final String WORK="@ss.hasAnyPermi('mes:plating:work,mes:plating:manage')";
    private static final String MANAGE="@ss.hasPermi('mes:plating:manage')";
    private static final String PARTICIPATE="@ss.hasAnyPermi('mes:plating:work,mes:plating:manage,badge:flow:receive')";
    private static final String REQUEST_KEY="Idempotency-Key";
    private final PlatingService service;
    private final PlatingScanService scans;
    private final PlatingRequestService requests;

    public PlatingController(PlatingService service, PlatingScanService scans, PlatingRequestService requests) {
        this.service=service;
        this.scans=scans;
        this.requests=requests;
    }

    @GetMapping("/scan") @PreAuthorize(PARTICIPATE)
    public AjaxResult scan(@RequestParam(required=false) String stageKey, @RequestParam String lane,
                           @RequestParam String batch, @RequestParam(required=false) String color) {
        return AjaxResult.success(scans.lookup(stageKey,lane,batch,color));
    }

    @GetMapping("/coloring-receipts") @PreAuthorize("@ss.hasPermi('badge:flow:receive')")
    public AjaxResult coloringReceipts() {
        return AjaxResult.success(service.coloringReceipts());
    }

    @GetMapping("/assigned-receipts") @PreAuthorize("@ss.hasPermi('badge:flow:receive')")
    public AjaxResult assignedReceipts() {
        return AjaxResult.success(service.assignedReceipts());
    }

    @GetMapping("/scope") @PreAuthorize(PARTICIPATE)
    public AjaxResult scope() {
        return AjaxResult.success(service.scope());
    }

    @GetMapping("/tasks") @PreAuthorize(PARTICIPATE)
    public AjaxResult tasks(@RequestParam(defaultValue="ALL") String stageKey,
                           @RequestParam(defaultValue="") String search,
                           @RequestParam(defaultValue="1") int pageNum,
                           @RequestParam(defaultValue="10") int pageSize,
                           @RequestParam(required=false) String dateFrom,
                           @RequestParam(required=false) String dateTo) {
        return AjaxResult.success(service.tasks(stageKey,search,pageNum,pageSize,BusinessDateRange.parse(dateFrom,dateTo)));
    }

    @PostMapping("/scan-review") @PreAuthorize(PARTICIPATE)
    public AjaxResult fileScanReview(@RequestHeader(value=REQUEST_KEY,required=false) String key,
                                     @RequestBody PlatingScanService.ReviewInput in) {
        return AjaxResult.success(requests.execute(key,in.operationId,"scan-review",in,()->scans.fileReview(in)));
    }

    @GetMapping("/scan-review") @PreAuthorize(MANAGE)
    public AjaxResult scanReviews(@RequestParam(defaultValue="BEFORE") String stageKey,
                                  @RequestParam(defaultValue="1") int pageNum,@RequestParam(defaultValue="20") int pageSize) {
        return AjaxResult.success(scans.reviews(stageKey,pageNum,pageSize));
    }

    @GetMapping("/workbench") @PreAuthorize("@ss.hasAnyPermi('mes:plating:work,mes:plating:manage,badge:flow:receive')")
    public AjaxResult workbench(@RequestParam(defaultValue="BEFORE") String stageKey,@RequestParam(defaultValue="ALL") String lane,
                                @RequestParam(defaultValue="") String search,@RequestParam(defaultValue="1") int pageNum,
                                @RequestParam(defaultValue="20") int pageSize,@RequestParam(required=false) String dateFrom,
                                @RequestParam(required=false) String dateTo) {
        return AjaxResult.success(service.workbench(stageKey,lane,search,pageNum,pageSize,
            BusinessDateRange.parse(dateFrom,dateTo)));
    }
    @GetMapping("/eligible-orders") @PreAuthorize(WORK)
    public AjaxResult eligible(@RequestParam(defaultValue="BEFORE") String stageKey,@RequestParam(defaultValue="") String search,
                               @RequestParam(defaultValue="1") int pageNum,@RequestParam(defaultValue="20") int pageSize){return AjaxResult.success(service.eligible(stageKey,search,pageNum,pageSize));}
    @GetMapping("/eligible-orders/{serialNo}/artworks") @PreAuthorize(WORK)
    public AjaxResult artworks(@PathVariable String serialNo) {
        return AjaxResult.success(service.eligibleArtworkList(serialNo));
    }
    @GetMapping("/eligible-orders/{serialNo}/artwork") @PreAuthorize(WORK)
    public ResponseEntity<FileSystemResource> artwork(@PathVariable String serialNo,@RequestParam(defaultValue="false") boolean full,@RequestParam(required=false) Long artworkId){
        OrderArtworkService.Content c=artworkId==null?service.eligibleArtwork(serialNo,full):service.eligibleArtwork(serialNo,artworkId,full);return ResponseEntity.ok().contentType(MediaType.parseMediaType(c.mime)).cacheControl(CacheControl.noStore()).header("X-Content-Type-Options","nosniff").body(new FileSystemResource(c.path));
    }
    @GetMapping("/dispatch-sources") @PreAuthorize(WORK)
    public AjaxResult dispatchSources(@RequestParam(defaultValue="BEFORE") String stageKey,@RequestParam String workorderIds){
        return AjaxResult.success(service.dispatchSources(stageKey,workorderIds));}
    @PostMapping("/dispatches") @PreAuthorize(WORK)
    public AjaxResult createDispatch(@RequestHeader(value=REQUEST_KEY,required=false) String key,@RequestBody PlatingService.DispatchInput in){
        return AjaxResult.success(requests.execute(key,in.operationId,"dispatches",in,()->service.authorizeDispatchInput(in),()->service.createDispatch(in)));}
    @GetMapping("/dispatches/{id}") @PreAuthorize(WORK)
    public AjaxResult detail(@PathVariable long id){return AjaxResult.success(service.detail(id));}
    @PostMapping("/dispatches/{id}/returns") @PreAuthorize(WORK)
    public AjaxResult returns(@PathVariable long id,@RequestHeader(value=REQUEST_KEY,required=false) String key,@RequestBody PlatingService.ReturnInput in){
        return AjaxResult.success(requests.execute(key,in.operationId,"dispatches/"+id+"/returns",in,()->service.authorizeDispatch(id),()->service.addReturns(id,in)));}
    @PostMapping("/returns/{id}/inspect") @PreAuthorize(MANAGE)
    public AjaxResult inspect(@PathVariable long id,@RequestHeader(value=REQUEST_KEY,required=false) String key,@RequestBody PlatingService.InspectionInput in){
        return AjaxResult.success(requests.execute(key,in.operationId,"returns/"+id+"/inspect",in,()->service.inspect(id,in)));}
    @PostMapping("/returns/{id}/replate-dispatches") @PreAuthorize(MANAGE)
    public AjaxResult createReplateDispatch(@PathVariable long id,@RequestHeader(value=REQUEST_KEY,required=false) String key,@RequestBody PlatingService.ReplateDispatchInput in){
        return AjaxResult.success(requests.execute(key,in.operationId,"returns/"+id+"/replate-dispatches",in,()->service.createReplateDispatch(id,in)));}
    @PostMapping("/returns/{id}/handoffs") @PreAuthorize(WORK)
    public AjaxResult handoff(@PathVariable long id,@RequestHeader(value=REQUEST_KEY,required=false) String key,@RequestBody PlatingService.HandoffInput in){
        return AjaxResult.success(requests.execute(key,in.operationId,"returns/"+id+"/handoffs",in,()->service.authorizeReturn(id),()->service.createHandoff(id,in)));}
    @PostMapping("/handoffs/{id}/confirm") @PreAuthorize(PARTICIPATE)
    public AjaxResult confirm(@PathVariable long id,@RequestHeader(value=REQUEST_KEY,required=false) String key,@RequestBody PlatingService.ConfirmHandoffInput in){
        return AjaxResult.success(requests.execute(key,in.operationId,"handoffs/"+id+"/confirm",in,()->service.authorizeHandoffReceipt(id,in.adminOverride),()->service.confirmHandoff(id,in)));}
    @PostMapping("/handoff-lines/{id}/review") @PreAuthorize(MANAGE)
    public AjaxResult reviewHandoff(@PathVariable long id,@RequestHeader(value=REQUEST_KEY,required=false) String key,@RequestBody PlatingService.HandoffReviewInput in){
        return AjaxResult.success(requests.execute(key,in.operationId,"handoff-lines/"+id+"/review",in,()->service.recordHandoffReview(id,in)));}
    @PostMapping("/stages/{id}/route-confirmation") @PreAuthorize(MANAGE)
    public AjaxResult confirmRoute(@PathVariable long id,@RequestHeader(value=REQUEST_KEY,required=false) String key,@RequestBody PlatingService.RouteConfirmationInput in){
        return AjaxResult.success(requests.execute(key,in.operationId,"stages/"+id+"/route-confirmation",in,()->service.confirmRoute(id,in)));}
    @PostMapping("/dispatches/{id}/shortage-resolution") @PreAuthorize(MANAGE)
    public AjaxResult shortage(@PathVariable long id,@RequestHeader(value=REQUEST_KEY,required=false) String key,@RequestBody PlatingService.ShortageInput in){
        return AjaxResult.success(requests.execute(key,in.operationId,"dispatches/"+id+"/shortage-resolution",in,()->service.resolveShortage(id,in)));}
    @PostMapping("/inspections/{id}/exception-decision") @PreAuthorize(MANAGE)
    public AjaxResult exceptionDecision(@PathVariable long id,@RequestHeader(value=REQUEST_KEY,required=false) String key,@RequestBody PlatingService.ExceptionDecisionInput in){
        return AjaxResult.success(requests.execute(key,in.operationId,"inspections/"+id+"/exception-decision",in,()->service.recordExceptionDecision(id,in)));}
    @PostMapping("/corrections") @PreAuthorize(MANAGE)
    public AjaxResult correction(@RequestHeader(value=REQUEST_KEY,required=false) String key,@RequestBody PlatingService.CorrectionInput in){
        return AjaxResult.success(requests.execute(key,in.operationId,"corrections",in,()->service.requestCorrection(in)));}
    @PostMapping("/corrections/{id}/confirm") @PreAuthorize(PARTICIPATE)
    public AjaxResult confirmCorrection(@PathVariable long id,@RequestHeader(value=REQUEST_KEY,required=false) String key,@RequestBody PlatingService.CorrectionConfirmation in){
        return AjaxResult.success(requests.execute(key,in.operationId,"corrections/"+id+"/confirm",in,()->service.authorizeCorrectionReceipt(id),()->service.confirmCorrection(id,in)));}
    @PostMapping(value="/returns/{id}/photos",consumes=MediaType.MULTIPART_FORM_DATA_VALUE) @PreAuthorize(MANAGE)
    public AjaxResult photo(@PathVariable long id,@RequestParam String operationId,@RequestParam("file") List<MultipartFile> files,
                            @RequestParam(required=false) Long returnLineId) {
        return AjaxResult.success(service.uploadPhotos(id,operationId,files,returnLineId));
    }
    @GetMapping("/returns/{id}/photos/{photoId}/content") @PreAuthorize(WORK)
    public ResponseEntity<byte[]> photoContent(@PathVariable long id, @PathVariable long photoId,
                                               @RequestParam(defaultValue="false") boolean thumbnail) {
        Map<String,Object> file = service.photoContent(id,photoId);
        byte[] bytes = (byte[])file.get("bytes");
        if (thumbnail) return PhotoPreviewThumbnail.response(bytes);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(String.valueOf(file.get("mimeType"))))
            .cacheControl(CacheControl.noStore()).header("X-Content-Type-Options","nosniff")
            .header(HttpHeaders.CONTENT_LENGTH,String.valueOf(bytes.length)).body(bytes);
    }
}
