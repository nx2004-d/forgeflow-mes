package com.forgeflow.mes.order.batch;

import com.forgeflow.common.core.domain.AjaxResult;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.nio.charset.StandardCharsets;
import java.util.Map;

@RestController
@RequestMapping("/mes/batch-progress")
@PreAuthorize("isAuthenticated()")
public class BatchProgressController {
    private final BatchProgressService service;
    public BatchProgressController(BatchProgressService service){this.service=service;}
    @PostMapping(value="/uploads",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public AjaxResult upload(@RequestParam String operationId,@RequestParam String sourceKind,
            @RequestParam(defaultValue="false") boolean externalProcessingConsent,@RequestParam MultipartFile file,
            @RequestParam(defaultValue="") String candidateSerialNos,@RequestParam(defaultValue="false") boolean knowledgeConsent){return AjaxResult.success(service.upload(operationId,sourceKind,externalProcessingConsent,file,candidateSerialNos,knowledgeConsent));}
    @GetMapping("/uploads/{id}") public AjaxResult detail(@PathVariable String id){return AjaxResult.success(service.detail(id));}
    @GetMapping("/todos") public AjaxResult todos(){return AjaxResult.success(service.todos());}
    @PatchMapping("/items/{id}/identify") public AjaxResult identify(@PathVariable String id,@RequestBody Map<String,Object> body){return AjaxResult.success(service.identify(id,body));}
    @PostMapping("/items/{id}/complete") public AjaxResult complete(@PathVariable String id,@RequestBody Map<String,Object> body){return AjaxResult.success(service.complete(id,body));}
    @PostMapping("/items/{id}/next") public AjaxResult next(@PathVariable String id,@RequestBody Map<String,Object> body){return AjaxResult.success(service.next(id,body));}
    @GetMapping("/operations/{id}") public AjaxResult operation(@PathVariable String id){return AjaxResult.success(service.operation(id));}
    @GetMapping("/evidence/{id}/content") public ResponseEntity<byte[]> evidence(@PathVariable Long id){
        Map<String,Object> content=service.evidenceContent(id);HttpHeaders headers=new HttpHeaders();headers.setContentType(MediaType.parseMediaType(String.valueOf(content.get("mimeType"))));
        headers.setCacheControl("private, no-store");headers.set("X-Content-Type-Options","nosniff");headers.setContentDisposition(ContentDisposition.builder("inline").filename(String.valueOf(content.get("originalFilename")),StandardCharsets.UTF_8).build());
        return new ResponseEntity<>((byte[])content.get("bytes"),headers,HttpStatus.OK);
    }
    @GetMapping("/uploads/{id}/content") public ResponseEntity<FileSystemResource> content(@PathVariable String id){
        Map<String,Object> row=service.content(id);HttpHeaders headers=new HttpHeaders();headers.setContentType(MediaType.parseMediaType(String.valueOf(row.get("mime_type"))));
        headers.setCacheControl("private, no-store");headers.set("X-Content-Type-Options","nosniff");headers.setContentDisposition(ContentDisposition.builder("inline").filename(String.valueOf(row.get("original_name")),StandardCharsets.UTF_8).build());
        return new ResponseEntity<>(new FileSystemResource(service.contentPath(String.valueOf(row.get("storage_key"))).toFile()),headers,HttpStatus.OK);
    }
}
