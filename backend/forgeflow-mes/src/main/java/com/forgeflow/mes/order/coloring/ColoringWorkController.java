package com.forgeflow.mes.order.coloring;

import com.forgeflow.common.core.domain.AjaxResult;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.nio.charset.StandardCharsets;
import java.util.*;

@RestController
@RequestMapping("/mes/coloring")
@PreAuthorize("isAuthenticated()")
public class ColoringWorkController {
    private final ColoringWorkService service;
    public ColoringWorkController(ColoringWorkService service){this.service=service;}
    @GetMapping("/batches") public AjaxResult batches(@RequestParam Map<String,String> filters){return AjaxResult.success(service.batches(filters));}
    @GetMapping("/batches/{id}") public AjaxResult detail(@PathVariable long id){return AjaxResult.success(service.detail(id));}
    @PostMapping("/batches/{id}/receive") public AjaxResult receive(@PathVariable long id,@RequestBody Map<String,Object> body){return AjaxResult.success(service.receive(id,body));}
    @PostMapping("/batches/{id}/inspect") public AjaxResult inspect(@PathVariable long id,@RequestBody Map<String,Object> body){return AjaxResult.success(service.inspect(id,body));}
    @PostMapping(value="/batches/{id}/inspect", consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public AjaxResult inspectMultipart(@PathVariable long id, @RequestParam Map<String,String> fields,
            @RequestParam(value="photos",required=false) List<MultipartFile> photos) {
        return AjaxResult.success(service.inspect(id, new HashMap<String,Object>(fields), photos));
    }
    @PostMapping(value="/batches/{id}/reports", consumes=MediaType.APPLICATION_JSON_VALUE)
    public AjaxResult confirmReport(@PathVariable long id, @RequestBody Map<String,Object> body) {
        String operationId = String.valueOf(body.remove("operationId"));
        return AjaxResult.success(service.report(id, operationId, body, Collections.emptyList()));
    }
    @PostMapping(value="/batches/{id}/reports",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public AjaxResult report(@PathVariable long id, @RequestParam String operationId,
            @RequestParam Map<String,String> fields, @RequestParam(value="photos",required=false) List<MultipartFile> photos) {
        return AjaxResult.success(service.report(id, operationId, new HashMap<String,Object>(fields), photos));
    }
    @GetMapping("/photos/{photoId}/content") public ResponseEntity<byte[]> photo(@PathVariable long photoId){Map<String,Object>x=service.photo(photoId);HttpHeaders h=new HttpHeaders();h.setContentType(MediaType.parseMediaType(String.valueOf(x.get("mimeType"))));h.setCacheControl("private, no-store");h.set("X-Content-Type-Options","nosniff");h.setContentDisposition(ContentDisposition.builder("inline").filename(String.valueOf(x.get("originalFilename")),StandardCharsets.UTF_8).build());return new ResponseEntity<>((byte[])x.get("bytes"),h,HttpStatus.OK);}
}
