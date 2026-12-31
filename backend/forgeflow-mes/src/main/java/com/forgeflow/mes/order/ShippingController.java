package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.AjaxResult;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/mes/shipping")
public class ShippingController {
    private final ShippingService shipping;

    private final CommercePhotos photos;
    private final CustomerService customers;

    public ShippingController(ShippingService shipping,CommercePhotos photos,CustomerService customers) {
        this.shipping = shipping;
        this.photos = photos;
        this.customers = customers;
    }

    @PostMapping("/orders/{orderId}/ship")
    @PreAuthorize("@ss.hasPermi('mes:shipping:work')")
    public AjaxResult ship(@PathVariable long orderId,@RequestBody ShippingService.CloseInput input) {
        return AjaxResult.success(shipping.ship(orderId,input));
    }

    @PostMapping("/orders/{orderId}/photos")
    @PreAuthorize("@ss.hasAnyPermi('mes:shipping:work,mes:packaging-qc:work,mes:sales:work')")
    public AjaxResult upload(@PathVariable long orderId,@RequestParam long expectedVersion,@RequestParam String operationId,
                             @RequestParam String purpose,@RequestParam MultipartFile file) {
        return AjaxResult.success(photos.upload(orderId,expectedVersion,operationId,purpose,file));
    }

    @GetMapping("/orders/{orderId}/photos/{photoId}")
    @PreAuthorize("@ss.hasAnyPermi('mes:shipping:work,mes:packaging-qc:work,mes:sales:work,mes:service:judge')")
    public ResponseEntity<byte[]> content(@PathVariable long orderId,@PathVariable long photoId) {
        return photos.content(orderId,photoId);
    }

    @GetMapping("/customers")
    @PreAuthorize("@ss.hasAnyPermi('mes:sales:work,mes:service:judge')")
    public AjaxResult customers(@RequestParam(defaultValue="") String search) {
        return AjaxResult.success(customers.orders(search));
    }

    @PostMapping("/customers/{id}/confirm")
    @PreAuthorize("@ss.hasPermi('mes:sales:work')")
    public AjaxResult confirm(@PathVariable long id,@RequestBody Map<String,Object> body) {
        return AjaxResult.success(customers.act(id,"ORDER_CLOSED",null,body));
    }

    @GetMapping("/customers/{id}/artwork")
    @PreAuthorize("@ss.hasPermi('mes:order:artwork:read') and @ss.hasAnyPermi('mes:sales:work,mes:service:judge')")
    public ResponseEntity<FileSystemResource> original(@PathVariable long id) {
        return imageResult(customers.original(id));
    }

    @PostMapping("/customers/{id}/complaints")
    @PreAuthorize("@ss.hasPermi('mes:sales:work')")
    public AjaxResult complain(@PathVariable long id,@RequestBody Map<String,Object> body) {
        return AjaxResult.success(customers.act(id,"COMPLAINT_CREATED",null,body));
    }

    @PostMapping("/customers/{id}/complaints/{caseId}/judge")
    @PreAuthorize("@ss.hasPermi('mes:service:judge')")
    public AjaxResult judge(@PathVariable long id,@PathVariable long caseId,@RequestBody Map<String,Object> body) {
        return AjaxResult.success(customers.act(id,"COMPLAINT_JUDGED",caseId,body));
    }

    @PostMapping("/customers/{id}/complaints/{caseId}/resolve")
    @PreAuthorize("@ss.hasPermi('mes:sales:work')")
    public AjaxResult resolve(@PathVariable long id,@PathVariable long caseId,@RequestBody Map<String,Object> body) {
        return AjaxResult.success(customers.act(id,"COMPLAINT_RESOLVED",caseId,body));
    }

    @GetMapping("/orders")
    @PreAuthorize("@ss.hasPermi('mes:shipping:work')")
    public AjaxResult orders(@RequestParam(value = "search", defaultValue = "") String search,
                             @RequestParam(value = "status", defaultValue = "PENDING") String status,
                             @RequestParam(required = false) String dateFrom,
                             @RequestParam(required = false) String dateTo) {
        return AjaxResult.success(shipping.orders(search, status, BusinessDateRange.parse(dateFrom, dateTo)));
    }

    @GetMapping("/orders/{orderId}/artworks/{artworkId}")
    @PreAuthorize("@ss.hasPermi('mes:shipping:work')")
    public ResponseEntity<FileSystemResource> artwork(@PathVariable("orderId") long orderId,
                                                       @PathVariable("artworkId") long artworkId,
                                                       @RequestParam(value = "thumbnail", defaultValue = "false") boolean thumbnail) {
        return imageResult(shipping.image(orderId, artworkId, thumbnail));
    }

    private ResponseEntity<FileSystemResource> imageResult(OrderArtworkService.Content image) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(image.mime));
        headers.setCacheControl("private, no-store");
        headers.set("X-Content-Type-Options", "nosniff");
        headers.setContentDisposition(ContentDisposition.inline().filename(image.name, StandardCharsets.UTF_8).build());
        return ResponseEntity.ok().headers(headers).body(new FileSystemResource(image.path.toFile()));
    }

    @PostMapping("/orders/{orderId}/close")
    @PreAuthorize("@ss.hasPermi('mes:shipping:work')")
    public AjaxResult close(@PathVariable("orderId") long orderId, @RequestBody ShippingService.CloseInput input) {
        return AjaxResult.success(shipping.close(orderId, input));
    }

    @PostMapping("/orders/{orderId}/payment-reminder")
    @PreAuthorize("@ss.hasPermi('mes:shipping:work')")
    public AjaxResult remind(@PathVariable("orderId") long orderId, @RequestBody ShippingService.ReminderInput input) {
        return AjaxResult.success(shipping.paymentReminder(orderId, input));
    }

    @GetMapping("/reminders")
    @PreAuthorize("@ss.hasPermi('mes:shipping:manage')")
    public AjaxResult reminders() {
        return AjaxResult.success(shipping.reminders());
    }

    @GetMapping("/reminders/latest")
    @PreAuthorize("@ss.hasPermi('mes:shipping:manage')")
    public AjaxResult latestReminder() {
        return AjaxResult.success(shipping.latestReminderId());
    }
}
