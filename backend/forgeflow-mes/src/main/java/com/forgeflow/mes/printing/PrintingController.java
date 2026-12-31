package com.forgeflow.mes.printing;

import com.forgeflow.common.core.domain.AjaxResult;
import java.io.IOException;
import java.util.Collections;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/mes/printing")
public class PrintingController {
    private static final String WORK = "@ss.hasAnyPermi('mes:printing:work,mes:printing:manage')";
    private static final String MANAGE = "@ss.hasPermi('mes:printing:manage')";
    private final PrintingTaskService tasks;
    private final PrintingImportService imports;
    private final PrintingScreenService screens;
    private final PrintingArchiveService archive;
    private final PrintingReferenceService reference;
    private final PrintingDispatchTaskService dispatchTasks;

    public PrintingController(PrintingTaskService tasks, PrintingImportService imports, PrintingScreenService screens,
                              PrintingArchiveService archive, PrintingReferenceService reference,
                              PrintingDispatchTaskService dispatchTasks) {
        this.tasks = tasks;
        this.imports = imports;
        this.screens = screens;
        this.archive = archive;
        this.reference = reference;
        this.dispatchTasks = dispatchTasks;
    }

    @GetMapping("/people")
    @PreAuthorize(WORK)
    public AjaxResult people() { return AjaxResult.success(tasks.people()); }

    @PostMapping("/people")
    @PreAuthorize(MANAGE)
    public AjaxResult savePerson(@RequestBody PrintingTaskService.Person input) {
        tasks.savePerson(input);
        return AjaxResult.success();
    }

    @GetMapping("/tasks")
    @PreAuthorize(WORK)
    public AjaxResult tasks(@ModelAttribute PrintingTaskService.Query query) { return AjaxResult.success(tasks.tasks(query)); }

    @GetMapping("/archive")
    @PreAuthorize(WORK)
    public AjaxResult archive(@RequestParam(required=false) Long personId, @RequestParam(required=false) String personIds,
                              @RequestParam(defaultValue="") String search,
                              @RequestParam(defaultValue="1") int page,
                              @RequestParam(defaultValue="false") boolean unassignedOnly,
                              @RequestParam(required=false) String activityDate) {
        return AjaxResult.success(archive.listForPeople(PrintingData.selectedPersonIds(personId, personIds),
            search, page, unassignedOnly, activityDate));
    }

    @GetMapping("/dispatch-tasks")
    @PreAuthorize(MANAGE)
    public AjaxResult dispatchTaskPreview() { return AjaxResult.success(dispatchTasks.preview()); }

    @PostMapping("/dispatch-tasks")
    @PreAuthorize(MANAGE)
    public AjaxResult createDispatchTasks(@RequestBody PrintingDispatchTaskService.Selection input) {
        return AjaxResult.success(dispatchTasks.apply(input));
    }

    @PostMapping("/report")
    @PreAuthorize(WORK)
    public AjaxResult report(@RequestBody PrintingTaskService.Report input) {
        return AjaxResult.success(Collections.singletonMap("count", tasks.report(input)));
    }

    @GetMapping("/tasks/{id}/history")
    @PreAuthorize(WORK)
    public AjaxResult history(@PathVariable long id) { return AjaxResult.success(tasks.history(id)); }

    @PostMapping("/tasks/{id}/adjust")
    @PreAuthorize(MANAGE)
    public AjaxResult adjust(@PathVariable long id, @RequestBody PrintingTaskService.Adjustment input) {
        tasks.adjust(id, input);
        return AjaxResult.success();
    }

    @GetMapping("/board")
    @PreAuthorize(MANAGE)
    public AjaxResult board(@ModelAttribute PrintingTaskService.Query query) { return AjaxResult.success(tasks.board(query)); }

    @GetMapping("/imports")
    @PreAuthorize(MANAGE)
    public AjaxResult imports() { return AjaxResult.success(imports.imports()); }

    @PostMapping("/import/preview")
    @PreAuthorize(MANAGE)
    public AjaxResult stage(@RequestParam MultipartFile file) throws IOException {
        if (file.isEmpty() || file.getSize() > 10 * 1024 * 1024) throw PrintingData.error(400, "请选择 10 MB 以内的 Excel 或 PDF 文件");
        return AjaxResult.success(imports.stage(file.getOriginalFilename(), file.getBytes()));
    }

    @GetMapping("/import/{batchId}")
    @PreAuthorize(MANAGE)
    public AjaxResult preview(@PathVariable long batchId) { return AjaxResult.success(imports.preview(batchId)); }

    @PostMapping("/import/{batchId}/confirm")
    @PreAuthorize(MANAGE)
    public AjaxResult confirm(@PathVariable long batchId, @RequestBody PrintingImportService.Confirmation input) {
        return AjaxResult.success(imports.confirm(batchId, input));
    }

    @GetMapping("/tasks/{id}/screens")
    @PreAuthorize(WORK)
    public AjaxResult screens(@PathVariable long id) { return AjaxResult.success(screens.list(id)); }

    @GetMapping("/tasks/{id}/screens/{screenId}")
    @PreAuthorize(WORK)
    public ResponseEntity<Resource> taskScreen(@PathVariable long id, @PathVariable long screenId,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "false") boolean original) {
        return screens.preview(id, screenId, page, original);
    }

    @PostMapping("/screens/refresh")
    @PreAuthorize(MANAGE)
    public AjaxResult refresh() { return AjaxResult.success(screens.refresh()); }

    @GetMapping("/screens/candidates")
    @PreAuthorize(MANAGE)
    public AjaxResult screenCandidates(@RequestParam(defaultValue = "") String search, @RequestParam(defaultValue = "1") int page) {
        return AjaxResult.success(screens.candidates(search, page, reference.indexHints(search)));
    }

    @GetMapping("/screens/candidates/{screenId}")
    @PreAuthorize(MANAGE)
    public ResponseEntity<Resource> candidateScreen(@PathVariable long screenId, @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "false") boolean original) {
        return screens.candidatePreview(screenId, page, original);
    }

    @PostMapping("/tasks/{id}/screens/{screenId}")
    @PreAuthorize(MANAGE)
    public AjaxResult link(@PathVariable long id, @PathVariable long screenId) {
        screens.link(id, screenId);
        return AjaxResult.success();
    }
}
