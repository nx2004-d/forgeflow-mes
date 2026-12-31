package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.AjaxResult;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.nio.charset.StandardCharsets;
import java.util.Map;

@RestController
@RequestMapping("/mes/orders/{orderId}/stage-photos")
@PreAuthorize("isAuthenticated()")
public class StagePhotoController {
    private final StagePhotoService photos;
    public StagePhotoController(StagePhotoService photos){this.photos=photos;}
    @GetMapping public AjaxResult list(@PathVariable Long orderId){return AjaxResult.success(photos.list(orderId));}
    @PostMapping(consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public AjaxResult upload(@PathVariable Long orderId,@RequestParam Long stageId,@RequestParam Integer attemptNo,@RequestParam String operationId,@RequestParam(required=false) Long expectedVersion,@RequestParam MultipartFile file){return AjaxResult.success(photos.upload(orderId,stageId,attemptNo,operationId,expectedVersion,file));}
    @GetMapping("/{photoId}/content")
    public ResponseEntity<byte[]> content(@PathVariable Long orderId,@PathVariable Long photoId){
        Map<String,Object> content=photos.content(orderId,photoId);HttpHeaders headers=new HttpHeaders();headers.setContentType(MediaType.parseMediaType(String.valueOf(content.get("mimeType"))));headers.setCacheControl("private, no-store");headers.set("X-Content-Type-Options","nosniff");headers.setContentDisposition(ContentDisposition.builder("inline").filename(String.valueOf(content.get("originalFilename")),StandardCharsets.UTF_8).build());return new ResponseEntity<>((byte[])content.get("bytes"),headers,HttpStatus.OK);
    }
}
