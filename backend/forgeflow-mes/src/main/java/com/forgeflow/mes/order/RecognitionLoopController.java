package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.AjaxResult;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.http.*;
import java.util.Map;

/** Recognition and human evidence review. Never updates production flow. */
@RestController
@RequestMapping("/mes/orders/recognition-loop")
@PreAuthorize("isAuthenticated()")
public class RecognitionLoopController {
    private final RecognitionLoopService service;
    private final RecognitionTaskService tasks;
    public RecognitionLoopController(RecognitionLoopService service,RecognitionTaskService tasks){this.service=service;this.tasks=tasks;}
    @PostMapping(value="/preview",consumes="multipart/form-data")
    public AjaxResult preview(@RequestParam String operationId,@RequestParam MultipartFile file,
        @RequestParam(defaultValue="false") boolean externalProcessingConsent,
        @RequestParam(defaultValue="UNKNOWN") String scene,
        @RequestParam(required=false) Integer roiX,@RequestParam(required=false) Integer roiY,
        @RequestParam(required=false) Integer roiWidth,@RequestParam(required=false) Integer roiHeight,
        @RequestParam(required=false) String originalMediaSha256,@RequestParam(required=false) Long frameTimeMs) {
        return AjaxResult.success(service.preview(operationId,file,externalProcessingConsent,scene,roiX,roiY,roiWidth,roiHeight,originalMediaSha256,frameTimeMs));
    }
    @PostMapping(value="/review",consumes="multipart/form-data")
    public AjaxResult review(@RequestParam String operationId,@RequestParam MultipartFile file,
        @RequestParam String sourceSha256,@RequestParam String expectedReferenceSha256,@RequestParam String expectedAnalysisSha256,@RequestParam Long workorderId,@RequestParam Long artworkId,
        @RequestParam String decision,@RequestParam(defaultValue="") String reason,
        @RequestParam(defaultValue="UNKNOWN") String scene,@RequestParam(required=false) Long frameTimeMs,
        @RequestParam(required=false) Integer roiX,@RequestParam(required=false) Integer roiY,
        @RequestParam(required=false) Integer roiWidth,@RequestParam(required=false) Integer roiHeight,
        @RequestParam(required=false) String originalMediaSha256){
        return AjaxResult.success(service.review(operationId,file,sourceSha256,expectedReferenceSha256,expectedAnalysisSha256,workorderId,artworkId,decision,reason,scene,frameTimeMs,roiX,roiY,roiWidth,roiHeight,originalMediaSha256));
    }
    @GetMapping("/review/{operationId}")
    public AjaxResult receipt(@PathVariable String operationId){return AjaxResult.success(service.receipt(operationId));}
    @GetMapping("/reviews") public AjaxResult reviews(@RequestParam(defaultValue="0") Long afterId,@RequestParam(defaultValue="false") boolean all){return AjaxResult.success(service.reviews(afterId,all));}
    @GetMapping("/reviews/{annotationId}/content") public ResponseEntity<byte[]> reviewContent(@PathVariable Long annotationId){
        Map<String,Object> data=service.reviewContent(annotationId);HttpHeaders headers=new HttpHeaders();headers.setContentType(MediaType.parseMediaType(String.valueOf(data.get("mimeType"))));headers.setCacheControl("private, no-store");headers.set("X-Content-Type-Options","nosniff");return new ResponseEntity<>((byte[])data.get("bytes"),headers,HttpStatus.OK);
    }
    @PostMapping(value="/tasks",consumes="multipart/form-data")
    public AjaxResult saveTask(@RequestParam String operationId,@RequestParam MultipartFile file,@RequestParam String sourceSha256,@RequestParam String expectedAnalysisSha256,
        @RequestParam(defaultValue="UNKNOWN") String scene,@RequestParam(defaultValue="") String reason,
        @RequestParam(required=false) Integer roiX,@RequestParam(required=false) Integer roiY,
        @RequestParam(required=false) Integer roiWidth,@RequestParam(required=false) Integer roiHeight,
        @RequestParam(required=false) String originalMediaSha256,@RequestParam(required=false) Long frameTimeMs){
        return AjaxResult.success(tasks.create(operationId,file,sourceSha256,expectedAnalysisSha256,scene,reason,roiX,roiY,roiWidth,roiHeight,originalMediaSha256,frameTimeMs));
    }
    @GetMapping("/tasks") public AjaxResult tasks(@RequestParam(defaultValue="false") boolean all){return AjaxResult.success(tasks.list(all));}
    @PostMapping("/tasks/{taskId}/resolve") public AjaxResult resolve(@PathVariable String taskId,@RequestBody Map<String,Object> body){return AjaxResult.success(tasks.resolve(taskId,body));}
    @GetMapping("/tasks/{taskId}/content") public ResponseEntity<byte[]> content(@PathVariable String taskId){
        Map<String,Object> data=tasks.content(taskId);HttpHeaders headers=new HttpHeaders();headers.setContentType(MediaType.parseMediaType(String.valueOf(data.get("mimeType"))));headers.setCacheControl("private, no-store");headers.set("X-Content-Type-Options","nosniff");return new ResponseEntity<>((byte[])data.get("bytes"),headers,HttpStatus.OK);
    }
}
