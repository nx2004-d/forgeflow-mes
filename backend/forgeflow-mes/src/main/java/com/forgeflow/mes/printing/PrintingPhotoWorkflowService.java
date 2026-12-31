package com.forgeflow.mes.printing;

import static com.forgeflow.mes.printing.PrintingData.error;

import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.order.PrintingOrderPhotoService;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PrintingPhotoWorkflowService {
    private final JdbcTemplate jdbc;
    private final PrintingOrderPhotoService photos;
    private final PrintingTaskService tasks;

    public PrintingPhotoWorkflowService(JdbcTemplate jdbc, PrintingOrderPhotoService photos, PrintingTaskService tasks) {
        this.jdbc = jdbc;
        this.photos = photos;
        this.tasks = tasks;
    }

    public static class TypeSelection {
        public String productionType, expectedProductionType;
    }

    public static class Completion {
        public String operationId, productionType, previousProductionType;
        public Long quantity;
        public List<PrintingTaskService.Item> items;
    }

    @Transactional(readOnly = true)
    public Map<String,Object> workflow(long orderId) {
        photos.requireWorkflowOrder(orderId, false);
        return view(orderId);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String,Object> selectType(long orderId, TypeSelection input) {
        if (input == null) throw error(400, "请选择样品或大货");
        String selected = requireType(input.productionType);
        String expected = input.expectedProductionType == null ? null : requireType(input.expectedProductionType);
        photos.requireWorkflowOrder(orderId, true);
        String actual = currentType(jdbc, orderId);
        if (!Objects.equals(expected, actual) && !selected.equals(actual)) {
            throw error(409, "生产类型已变化，请刷新后重新确认");
        }
        jdbc.update("INSERT INTO mes_print_photo_type_preference(workorder_id,production_type,updated_by) VALUES(?,?,?)"
            + " ON DUPLICATE KEY UPDATE updated_by=IF(production_type<>VALUES(production_type),VALUES(updated_by),updated_by),"
            + " production_type=VALUES(production_type)", orderId, selected, SecurityUtils.getUserId());
        return view(orderId);
    }

    public Map<String,Object> complete(long orderId, Completion input) {
        if (input == null) throw error(400, "请先选择报工任务");
        String selected = requireType(input.productionType);
        String previous = input.previousProductionType == null ? null : requireType(input.previousProductionType);
        if (selected.equals(previous)) throw error(400, "请核对更改前后的生产类型");
        photos.requireWorkflowOrder(orderId, false);
        PrintingTaskService.Report report = new PrintingTaskService.Report();
        report.operationId = input.operationId;
        report.items = input.items;
        report.quantity = input.quantity;
        report.status = "DONE";
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("count", tasks.completePhotoTasks(orderId, selected, previous, report));
        result.put("overallStatus", overallStatus(tasks.photoOrderTasks(orderId)));
        return result;
    }

    private Map<String,Object> view(long orderId) {
        List<Map<String,Object>> rows = tasks.photoOrderTasks(orderId);
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("productionType", currentType(jdbc, orderId));
        result.put("latestPhotoAt", jdbc.queryForObject("SELECT " + PrintingPhotoFacts.LATEST_PHOTO_AT
            + " FROM pro_workorder w WHERE w.workorder_id=?", String.class, orderId));
        result.put("hasSavedPhotos", PrintingPhotoFacts.hasSavedPhotos(jdbc, orderId));
        result.put("evidenceTypes", jdbc.queryForList("SELECT DISTINCT d.production_type" + PrintingPhotoFacts.TYPED_PHOTOS
            + " AND d.production_type IN ('SAMPLE','BULK') ORDER BY d.production_type", String.class, orderId, orderId));
        result.put("tasks", rows);
        result.put("reclassifiableTaskId", PrintingTaskService.reclassifiableTaskId(rows));
        result.put("overallStatus", overallStatus(rows));
        return result;
    }

    static String currentType(JdbcTemplate jdbc, long orderId) {
        List<String> stored = jdbc.queryForList("SELECT production_type FROM mes_print_photo_type_preference WHERE workorder_id=?",
            String.class, orderId);
        if (!stored.isEmpty()) return stored.get(0);
        List<String> recent = jdbc.queryForList("SELECT d.production_type" + PrintingPhotoFacts.TYPED_PHOTOS
            + " AND d.production_type IN ('SAMPLE','BULK') ORDER BY p.created_at DESC,p.photo_id DESC LIMIT 1",
            String.class, orderId, orderId);
        return recent.isEmpty() ? null : recent.get(0);
    }

    private static String requireType(String type) {
        if (!"SAMPLE".equals(type) && !"BULK".equals(type)) throw error(400, "请选择样品或大货");
        return type;
    }

    static String overallStatus(List<Map<String,Object>> tasks) {
        if (tasks.isEmpty()) return "UNASSIGNED";
        if (tasks.stream().anyMatch(task -> "EXCEPTION".equals(task.get("status")))) return "EXCEPTION";
        return tasks.stream().allMatch(task -> "DONE".equals(task.get("status")) || "SKIPPED".equals(task.get("status")))
            ? "DONE" : "OPEN";
    }
}
