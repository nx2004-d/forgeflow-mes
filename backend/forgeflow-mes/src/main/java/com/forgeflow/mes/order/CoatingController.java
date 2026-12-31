package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.exception.ServiceException;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/mes/coating")
@PreAuthorize("@ss.hasAnyPermi('badge:flow:receive,mes:plating:work,mes:plating:manage,mes:coating:review,mes:coating:reconcile')")
public class CoatingController {
    private final CoatingService service;
    private final PlatingRequestService requests;
    public CoatingController(CoatingService service,PlatingRequestService requests) {
        this.service=service; this.requests=requests;
    }
    @GetMapping("/workbench")
    public AjaxResult workbench(@RequestParam(defaultValue="") String search,@RequestParam(defaultValue="1") int pageNum,
                                @RequestParam(defaultValue="20") int pageSize,@RequestParam(defaultValue="false") boolean pendingMakeup,
                                @RequestParam(defaultValue="false") boolean arrivalOnly,
                                @RequestParam(defaultValue="false") boolean pendingProof) {
        return AjaxResult.success(service.workbench(search,pageNum,pageSize,pendingMakeup,arrivalOnly,pendingProof));
    }
    @GetMapping("/lookup")
    public AjaxResult lookup(@RequestParam String code,@RequestParam(defaultValue="false") boolean arrivalOnly) {
        return AjaxResult.success(service.lookup(code,arrivalOnly));
    }
    @GetMapping("/reminders")
    public AjaxResult reminders() {return AjaxResult.success(service.reminders());}
    @GetMapping("/lots/{id}")
    public AjaxResult lot(@PathVariable long id,@RequestParam(defaultValue="false") boolean arrivalOnly) {
        return AjaxResult.success(arrivalOnly?service.arrivalLot(id):service.lot(id));
    }

    @GetMapping("/lots/{id}/proof-photos/{photoId}/content")
    public ResponseEntity<byte[]> proofPhoto(@PathVariable long id,@PathVariable long photoId) {
        Map<String,Object> photo=service.proofPhoto(id,photoId);
        HttpHeaders headers=new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(String.valueOf(photo.get("mimeType"))));
        headers.setCacheControl("private, no-store");
        headers.set("X-Content-Type-Options","nosniff");
        headers.setContentDisposition(ContentDisposition.builder("inline")
                .filename(String.valueOf(photo.get("originalFilename")),StandardCharsets.UTF_8).build());
        return new ResponseEntity<>((byte[])photo.get("bytes"),headers,HttpStatus.OK);
    }

    @PostMapping(value="/lots/{id}/proof",consumes=MediaType.APPLICATION_JSON_VALUE)
    public AjaxResult replayProof(@PathVariable long id,@RequestHeader(value="Idempotency-Key",required=false) String key,
                                  @RequestBody CoatingService.Input in) {
        return AjaxResult.success(requests.execute(key,in.operationId,proofRoute(id),in,()->service.authorize(id,"proof"),
                ()->service.proof(id,in,Collections.emptyList())));
    }

    @PostMapping(value="/lots/{id}/proof",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public AjaxResult proof(@PathVariable long id,@RequestHeader(value="Idempotency-Key",required=false) String key,
                            @RequestParam String operationId,@RequestParam Long quantity,@RequestParam String evidenceType,
                            @RequestParam String basis,@RequestParam(required=false) String actualAt,
                            @RequestParam(required=false) String evidenceSource,@RequestParam(required=false) String evidenceRef,
                            @RequestParam(required=false) String location,
                            @RequestParam(value="files",required=false) List<MultipartFile> files) {
        service.authorize(id,"proof");
        if (files==null || files.isEmpty()) throw new ServiceException("请先拍照或上传本批镀层凭证照片",400);
        if (files.size()>5 || files.stream().mapToLong(MultipartFile::getSize).sum()>18*1024*1024)
            throw new ServiceException("最多上传 5 张照片，合计不超过 18 MB",400);
        List<StagePhotoService.PreparedPhoto> photos=new ArrayList<>();
        List<List<String>> photoSignatures=new ArrayList<>();
        for (MultipartFile file : files) {
            StagePhotoService.PreparedPhoto photo=StagePhotoService.prepare(file);
            photos.add(photo);
            photoSignatures.add(Arrays.asList(photo.name,photo.sha));
        }
        CoatingService.Input in=new CoatingService.Input();
        in.operationId=operationId; in.quantity=quantity; in.evidenceType=evidenceType; in.basis=basis;
        in.actualAt=actualAt; in.evidenceSource=evidenceSource; in.evidenceRef=evidenceRef; in.location=location;
        return AjaxResult.success(requests.execute(key,operationId,proofRoute(id),Arrays.asList(in,photoSignatures),
                ()->service.authorize(id,"proof"),()->service.proof(id,in,photos),true));
    }

    private static String proofRoute(long id) {return "coating/"+id+"/proof";}

    @PostMapping("/routes/{id}")
    @PreAuthorize("@ss.hasPermi('mes:plating:manage')")
    public AjaxResult route(@PathVariable long id,@RequestHeader(value="Idempotency-Key",required=false) String key,@RequestBody CoatingService.Input in) {
        return AjaxResult.success(requests.execute(key,in.operationId,"coating/routes/"+id,in,()->service.route(id,in)));
    }
    @PostMapping("/lots/{id}/{action:receive|makeup|review|report|forward|exception-receive|reconcile}")
    public AjaxResult write(@PathVariable long id,@PathVariable String action,@RequestHeader(value="Idempotency-Key",required=false) String key,
                            @RequestBody CoatingService.Input in) {
        return AjaxResult.success(requests.execute(key,in.operationId,"coating/"+id+"/"+action,in,()->service.authorize(id,action),()-> {
            switch(action) {
                case "receive": return service.receive(id,in);
                case "exception-receive": return service.exceptionReceive(id,in);
                case "reconcile": return service.reconcileArrival(id,in);
                case "makeup": return service.makeup(id,in);
                case "review": return service.review(id,in);
                default: return service.movement(id,in,"forward".equals(action));
            }
        }));
    }
}
