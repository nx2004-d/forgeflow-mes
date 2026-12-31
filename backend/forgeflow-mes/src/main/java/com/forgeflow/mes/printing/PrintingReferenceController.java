package com.forgeflow.mes.printing;

import com.forgeflow.common.core.domain.AjaxResult;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/mes/printing/reference")
@PreAuthorize("@ss.hasAnyPermi('mes:printing:work,mes:printing:manage')")
public class PrintingReferenceController {
    private final PrintingReferenceService reference;

    public PrintingReferenceController(PrintingReferenceService reference) { this.reference = reference; }

    @GetMapping
    public AjaxResult list(@RequestParam(required = false) Long personId, @RequestParam(defaultValue = "") String search,
            @RequestParam(defaultValue = "1") int page) {
        return AjaxResult.success(reference.list(personId, search, page));
    }

    @GetMapping("/{id}/screens/{screenId}")
    public ResponseEntity<Resource> preview(@PathVariable int id, @PathVariable long screenId,
            @RequestParam(defaultValue = "1") int page) {
        return reference.preview(id, screenId, page);
    }
}
