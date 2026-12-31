package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.AjaxResult;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
@RequestMapping("/mes/plating/mobile")
@ConditionalOnProperty(name = "forgeflow.plating.mobile-enabled", havingValue = "true")
@PreAuthorize("@ss.hasAnyPermi('mes:plating:work,mes:plating:manage')")
public class PlatingMobileController {
    private final PlatingMobileService mobile;
    private final PlatingRequestService requests;
    private final PlatingService plating;

    public PlatingMobileController(PlatingMobileService mobile, PlatingRequestService requests, PlatingService plating) {
        this.mobile = mobile;
        this.requests = requests;
        this.plating = plating;
    }

    @GetMapping("/tasks")
    public AjaxResult tasks(@RequestParam(defaultValue = "") String search,
                            @RequestParam(defaultValue = "ALL") String lane,
                            @RequestParam(defaultValue = "1") int pageNum,
                            @RequestParam(defaultValue = "20") int pageSize) {
        return AjaxResult.success(mobile.tasks(search, lane, pageNum, pageSize));
    }

    @GetMapping("/orders/{id}")
    public AjaxResult detail(@PathVariable long id) {
        return AjaxResult.success(mobile.detail(id));
    }

    @GetMapping("/orders/{id}/artworks")
    public AjaxResult artworks(@PathVariable long id) {
        return AjaxResult.success(mobile.artworkList(id));
    }

    @GetMapping("/orders/{id}/artwork")
    public ResponseEntity<FileSystemResource> artwork(@PathVariable long id,
                                                      @RequestParam(defaultValue = "false") boolean full, @RequestParam(required=false) Long artworkId) {
        OrderArtworkService.Content file = artworkId == null ? mobile.artwork(id, full) : mobile.artwork(id, artworkId, full);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("X-Content-Type-Options","nosniff")
            .contentType(MediaType.parseMediaType(file.mime)).body(new FileSystemResource(file.path));
    }

    @PostMapping("/intake")
    public AjaxResult intake(@RequestHeader(value = "Idempotency-Key", required = false) String key,
                              @RequestBody PlatingMobileService.Intake in) {
        mobile.authorizeIntake(in);
        return AjaxResult.success(requests.execute(key, in.operationId, "mobile/intake", in,
            () -> mobile.authorizeIntake(in), () -> mobile.intake(in)));
    }

    @PostMapping("/intake-dispatch")
    public AjaxResult quickDispatch(@RequestHeader(value = "Idempotency-Key", required = false) String key,
                                    @RequestBody PlatingMobileService.QuickDispatch in) {
        PlatingMobileService.Intake intake = in.intake();
        mobile.authorizeIntake(intake);
        // The request lock, whole-batch receipt, quality gate and dispatch share one transaction.
        return AjaxResult.success(requests.execute(key, in.operationId, "mobile/intake-dispatch", in,
            () -> mobile.authorizeIntake(intake), () -> {
                Map<String,Object> received = mobile.intake(intake);
                long version = ((Number) received.get("stageVersion")).longValue();
                Map<String,Object> result = plating.createDispatch(in.dispatch(version));
                Map<?,?> header = (Map<?,?>) result.get("dispatch");
                return PlatingMobileService.map("dispatchId", header.get("dispatchId"), "dispatchNo", header.get("dispatchNo"),
                    "acceptedQuantity", intake.quantity, "sentQuantity", in.sentQuantity,
                    "remainingQuantity", intake.quantity - in.sentQuantity, "sourceBatch", intake.sourceBatch,
                    "lane", in.sentQuantity.equals(intake.quantity) ? "RETURN" : "SEND");
            }));
    }
}
