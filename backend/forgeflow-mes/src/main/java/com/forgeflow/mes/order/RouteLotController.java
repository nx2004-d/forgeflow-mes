package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.AjaxResult;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.multipart.MultipartFile;
import java.util.Map;

@RestController
@RequestMapping("/mes/routes")
@PreAuthorize("isAuthenticated()")
public class RouteLotController {
    private final RouteLotService service;
    public RouteLotController(RouteLotService service) {this.service=service;}
    @GetMapping("/lots")
    public AjaxResult list(@RequestParam(defaultValue="") String search,
                           @RequestParam(required=false) String orderNo) {
        return AjaxResult.success(service.list(search,orderNo));
    }
    @GetMapping("/orders/{id}/lots")
    public AjaxResult detail(@PathVariable long id) {return AjaxResult.success(service.detail(id));}
    @PostMapping("/orders/{id}/lots")
    public AjaxResult post(@PathVariable long id,@RequestBody Map<String,Object> input) {return AjaxResult.success(service.act(id,input));}
    @GetMapping("/orders/{id}/lots/receipts/{op}")
    public AjaxResult receipt(@PathVariable long id,@PathVariable String op) {return AjaxResult.success(service.receipt(id,op));}
    @PostMapping("/orders/{id}/lots/photos")
    public AjaxResult photo(@PathVariable long id,@RequestParam Map<String,String> fields,@RequestPart MultipartFile file) {
        return AjaxResult.success(service.upload(id,fields,file));
    }
    @GetMapping("/orders/{id}/lots/photos/{photo}")
    public ResponseEntity<byte[]> photo(@PathVariable long id,@PathVariable long photo) {return service.photo(id,photo);}
    @GetMapping("/orders/{id}/lots/artwork")
    public ResponseEntity<byte[]> artwork(@PathVariable long id,@RequestParam(defaultValue="false") boolean thumbnail) {
        return service.art(id,thumbnail);
    }
}
