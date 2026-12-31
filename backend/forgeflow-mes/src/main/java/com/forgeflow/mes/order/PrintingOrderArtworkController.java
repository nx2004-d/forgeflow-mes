package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.mes.printing.PrintingArchiveService;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/mes/printing/orders/{workorderId}/artwork")
@PreAuthorize("@ss.hasAnyPermi('mes:printing:work,mes:printing:manage')")
public class PrintingOrderArtworkController {
    private final PrintingArchiveService archive;
    private final OrderArtworkService artwork;

    public PrintingOrderArtworkController(PrintingArchiveService archive, OrderArtworkService artwork) {
        this.archive = archive;
        this.artwork = artwork;
    }

    @GetMapping("/count")
    public AjaxResult count(@PathVariable long workorderId) {
        if (!archive.canViewOrderArtwork(workorderId)) throw outsidePrinting();
        return AjaxResult.success(artwork.printingArtworkCount(workorderId));
    }

    @GetMapping
    public ResponseEntity<FileSystemResource> content(@PathVariable long workorderId,
                                                       @RequestParam(defaultValue="false") boolean full,
                                                       @RequestParam(defaultValue="1") int index) {
        if (!archive.canViewOrderArtwork(workorderId)) throw outsidePrinting();
        OrderArtworkService.Content image = artwork.printingOpeningArtwork(workorderId, full, index);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(image.mime)).cacheControl(CacheControl.noStore())
            .header("X-Content-Type-Options", "nosniff").body(new FileSystemResource(image.path.toFile()));
    }

    private static ServiceException outsidePrinting() {
        return new ServiceException("该订单不在可查看的印刷列表中",404);
    }
}
