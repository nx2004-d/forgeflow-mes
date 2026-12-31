package com.forgeflow.mes.order.coloring.v2;

import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.mes.order.OrderArtworkService;
import org.springframework.http.ContentDisposition;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Dedicated coloring workbench API. Independent namespace so coloring data never mixes
 * with other modules at the routing layer.
 */
@RestController
@RequestMapping("/api/coloring")
@PreAuthorize("isAuthenticated()")
public class ColoringV2Controller {
    private final ColoringV2Service service;

    public ColoringV2Controller(ColoringV2Service service) { this.service = service; }

    @GetMapping("/design-snapshot")
    public ResponseEntity<AjaxResult> designSnapshot() {
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "private, no-store")
            .body(AjaxResult.success(service.designSnapshot()));
    }

    @GetMapping("/jobs")
    public AjaxResult jobs(@RequestParam Map<String,String> filters) { return AjaxResult.success(service.jobs(filters)); }

    @GetMapping("/task-board")
    public AjaxResult taskBoard(@RequestParam Map<String,String> filters) { return AjaxResult.success(service.taskBoard(filters)); }

    @GetMapping("/design-orders/{serialNo}/artworks")
    public AjaxResult designArtworks(@PathVariable long serialNo) { return AjaxResult.success(service.designArtworks(serialNo)); }

    @GetMapping("/design-orders/{serialNo}/artworks/{artworkId}/content")
    public ResponseEntity<FileSystemResource> designArtworkContent(@PathVariable long serialNo, @PathVariable long artworkId,
            @RequestParam(defaultValue="false") boolean thumbnail) {
        return artworkResponse(service.designArtworkContent(serialNo, artworkId, thumbnail));
    }

    @GetMapping("/jobs/{id}")
    public AjaxResult detail(@PathVariable long id) { return AjaxResult.success(service.detail(id)); }

    /** Scan a drawing QR code and create a WAIT_RECEIVE job. */
    @PostMapping("/scan")
    public AjaxResult scan(@RequestBody Map<String,Object> body) {
        String payload = String.valueOf(body.get("payload"));
        String sourceType = body.get("sourceType") == null ? null : String.valueOf(body.get("sourceType"));
        return AjaxResult.success(service.scan(payload, sourceType));
    }

    @PostMapping("/jobs/{id}/receive")
    public AjaxResult receive(@PathVariable long id, @RequestBody Map<String,Object> body) {
        return AjaxResult.success(service.receive(id, body));
    }

    @GetMapping("/jobs/{id}/assignments/receipt/{operationId}")
    public AjaxResult assignmentReceipt(@PathVariable long id, @PathVariable String operationId) {
        return AjaxResult.success(service.assignmentReceipt(id, operationId));
    }

    /** An operation ID can create at most one split. */
    @PostMapping("/jobs/{id}/assignments")
    public AjaxResult assign(@PathVariable long id, @RequestBody Map<String,Object> body) {
        return AjaxResult.success(service.assign(id, body));
    }

    /** Correct a split that was entered with a wrong name or quantity. */
    @PostMapping("/jobs/{id}/assignments/{assignmentId}")
    public AjaxResult updateAssignment(@PathVariable long id, @PathVariable long assignmentId,
            @RequestBody Map<String,Object> body) {
        return AjaxResult.success(service.updateAssignment(id, assignmentId, body));
    }

    /** Void a split that should not exist; the row is kept for traceability. */
    @PostMapping("/jobs/{id}/assignments/{assignmentId}/void")
    public AjaxResult voidAssignment(@PathVariable long id, @PathVariable long assignmentId,
            @RequestBody Map<String,Object> body) {
        return AjaxResult.success(service.voidAssignment(id, assignmentId, body));
    }

    @GetMapping("/jobs/{id}/progress/photos/receipt/{operationId}")
    public AjaxResult progressPhotoReceipt(@PathVariable long id, @PathVariable String operationId) {
        return AjaxResult.success(service.progressPhotoReceipt(id, operationId));
    }

    @GetMapping("/jobs/{id}/inspections/receipt/{operationId}")
    public AjaxResult inspectionReceipt(@PathVariable long id, @PathVariable String operationId) {
        return AjaxResult.success(service.inspectionReceipt(id, operationId));
    }

    @PostMapping("/jobs/{id}/inspections")
    public AjaxResult inspect(@PathVariable long id, @RequestBody Map<String,Object> body) {
        return AjaxResult.success(service.inspect(id, body));
    }

    /** Quality inspection with photo evidence published to the 上色打样样品 stage. */
    @PostMapping(value="/jobs/{id}/inspections", consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public AjaxResult inspectMultipart(@PathVariable long id, @RequestParam Map<String,String> fields,
            @RequestParam(value="photos",required=false) List<MultipartFile> photos) {
        return AjaxResult.success(service.inspect(id, new HashMap<String,Object>(fields), photos));
    }

    /** The production progress nodes of a job, each with its own photos. */
    @GetMapping("/jobs/{id}/progress")
    public AjaxResult progress(@PathVariable long id) { return AjaxResult.success(service.progress(id)); }

    /** Upload a progress photo for one production node (上色过程 / 上色打样过程). */
    @PostMapping(value="/jobs/{id}/progress/photos", consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public AjaxResult uploadProgressPhoto(@PathVariable long id,
            @RequestParam String workshopCode, @RequestParam String operationId,
            @RequestParam("file") MultipartFile file) {
        return AjaxResult.success(service.uploadProgressPhoto(id, workshopCode, operationId, file));
    }

    /** Replace one uploaded photo with a new image. */
    @PostMapping(value="/jobs/{id}/progress/photos/{photoId}/replace", consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public AjaxResult replaceProgressPhoto(@PathVariable long id, @PathVariable long photoId,
            @RequestParam String operationId, @RequestParam("file") MultipartFile file) {
        return AjaxResult.success(service.replaceProgressPhoto(id, photoId, operationId, file));
    }

    /** Remove one uploaded photo; it also disappears from the administrator board. */
    @PostMapping("/jobs/{id}/progress/photos/{photoId}/delete")
    public AjaxResult deleteProgressPhoto(@PathVariable long id, @PathVariable long photoId,
            @RequestBody Map<String,Object> body) {
        return AjaxResult.success(service.deleteProgressPhoto(id, photoId, String.valueOf(body.get("operationId"))));
    }

    /** Mark one production progress node as completed. */
    @PostMapping("/jobs/{id}/progress/complete")
    public AjaxResult completeProgress(@PathVariable long id, @RequestBody Map<String,Object> body) {
        return AjaxResult.success(service.completeProgress(id, String.valueOf(body.get("workshopCode"))));
    }

    /** The content of an uploaded coloring photo. */
    @GetMapping("/photos/{photoId}/content")
    public ResponseEntity<byte[]> photo(@PathVariable long photoId) {
        Map<String,Object> photo = service.photo(photoId);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(String.valueOf(photo.get("mimeType"))));
        headers.setCacheControl("private, no-store");
        headers.set("X-Content-Type-Options","nosniff");
        headers.setContentDisposition(ContentDisposition.builder("inline")
            .filename(String.valueOf(photo.get("originalFilename")), StandardCharsets.UTF_8).build());
        return new ResponseEntity<>((byte[])photo.get("bytes"), headers, HttpStatus.OK);
    }

    @GetMapping("/jobs/{id}/artworks")
    public AjaxResult artworks(@PathVariable long id) { return AjaxResult.success(service.artworks(id)); }

    @GetMapping("/jobs/{id}/artworks/{artworkId}/content")
    public ResponseEntity<FileSystemResource> artworkContent(@PathVariable long id, @PathVariable long artworkId,
            @RequestParam(defaultValue="false") boolean thumbnail) {
        return artworkResponse(service.artworkContent(id, artworkId, thumbnail));
    }

    private ResponseEntity<FileSystemResource> artworkResponse(OrderArtworkService.Content file) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(file.mime));
        headers.setCacheControl("private, no-store");
        headers.set("X-Content-Type-Options","nosniff");
        headers.setContentDisposition(ContentDisposition.builder("inline")
            .filename(file.name, StandardCharsets.UTF_8).build());
        return new ResponseEntity<>(new FileSystemResource(file.path.toFile()), headers, HttpStatus.OK);
    }
    @PostMapping("/jobs/{id}/reports")
    public AjaxResult report(@PathVariable long id, @RequestBody Map<String,Object> body) {
        return AjaxResult.success(service.report(id, body));
    }

    /** Order-level feedback written from the coloring task detail. */
    @GetMapping("/jobs/{id}/feedbacks")
    public AjaxResult feedbacks(@PathVariable long id) { return AjaxResult.success(service.feedbacks(id)); }

    @PostMapping("/jobs/{id}/feedbacks")
    public AjaxResult addFeedback(@PathVariable long id, @RequestBody Map<String,Object> body) {
        return AjaxResult.success(service.addFeedback(id, body));
    }

    /** Customer decision on the sample: bulk confirmation or abandonment with reason. */
    @PostMapping("/jobs/{id}/sample-decision")
    public AjaxResult decideSample(@PathVariable long id, @RequestBody Map<String,Object> body) {
        return AjaxResult.success(service.decideSample(id, body));
    }
}
