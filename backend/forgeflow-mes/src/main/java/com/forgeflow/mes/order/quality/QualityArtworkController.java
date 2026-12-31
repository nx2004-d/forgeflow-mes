package com.forgeflow.mes.order.quality;

import com.forgeflow.common.core.domain.AjaxResult;
import java.util.Map;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/mes/quality/artwork")
@PreAuthorize("isAuthenticated()")
public class QualityArtworkController {
    private final QualityArtworkService service;
    public QualityArtworkController(QualityArtworkService service) {this.service=service;}

    @GetMapping
    public AjaxResult lookup(@RequestParam String query) {return AjaxResult.success(service.lookup(query));}
    @PostMapping
    public AjaxResult save(@RequestBody Map<String,Object> body) {return AjaxResult.success(service.save(body));}
    @PostMapping("/original")
    public ResponseEntity<byte[]> original(@RequestBody Map<String,Object> body) {
        byte[] bytes=service.original(body);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate()).header("X-Content-Type-Options","nosniff")
            .contentType((bytes[0]&255)==0x89?MediaType.IMAGE_PNG:MediaType.IMAGE_JPEG).body(bytes);
    }
}
