package com.forgeflow.mes.order.quality;

import com.forgeflow.common.core.domain.AjaxResult;
import java.util.Map;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/mes/quality")
@PreAuthorize("isAuthenticated()")
public class QualityController {
    private final QualityService service;
    public QualityController(QualityService service) {this.service=service;}

    @GetMapping("/center")
    public AjaxResult center(@RequestParam(defaultValue="OPEN") String scope,@RequestParam(defaultValue="") String search,
                             @RequestParam(defaultValue="1") int page,@RequestParam(required=false) Long checkId) {
        return AjaxResult.success(service.center(scope,search,page,checkId));
    }
    @PostMapping("/settings")
    public AjaxResult settings(@RequestBody Map<String,Object> body) {
        service.settings(body);
        return AjaxResult.success();
    }
    @PostMapping("/strict")
    public AjaxResult strict(@RequestBody Map<String,Object> body) {
        service.strict(body);
        return AjaxResult.success();
    }
    @PostMapping(value="/checks",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public AjaxResult submit(@RequestParam Map<String,String> body,@RequestParam(value="file",required=false) MultipartFile file) {
        return AjaxResult.success(service.submit(body,file));
    }
    @GetMapping("/checks/{id}/photo")
    public ResponseEntity<byte[]> photo(@PathVariable long id) {
        byte[] data=service.photo(id);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("X-Content-Type-Options","nosniff")
            .contentType((data[0]&255)==0x89?MediaType.IMAGE_PNG:MediaType.IMAGE_JPEG).body(data);
    }
    @GetMapping("/checks/{id}/recheck")
    public AjaxResult recheck(@PathVariable long id) {return AjaxResult.success(service.recheck(id));}
    @GetMapping("/checks/{id}/candidates")
    public AjaxResult candidates(@PathVariable long id) {return AjaxResult.success(service.candidates(id));}
    @GetMapping("/checks/{id}/resume")
    public AjaxResult resume(@PathVariable long id) {return AjaxResult.success(service.resume(id));}
    @PostMapping("/checks/{id}/action")
    public AjaxResult action(@PathVariable long id,@RequestBody Map<String,Object> body) {
        service.action(id,body);
        return AjaxResult.success();
    }
}
