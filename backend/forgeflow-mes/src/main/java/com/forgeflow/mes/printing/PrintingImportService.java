package com.forgeflow.mes.printing;

import static com.forgeflow.mes.printing.PrintingData.*;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.printing.PrintingAllocationParser.Row;
import com.forgeflow.mes.printing.PrintingImportDrafts.Draft;
import java.io.IOException;
import java.sql.Date;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PrintingImportService {
    private static final String ORDERS = "SELECT w.workorder_id AS workorderId,w.workorder_code AS orderNo,"
        + "CAST(w.serial_no AS CHAR) AS serialNo,w.design_no AS designNo,w.status AS orderStatus,f.flow_status AS flowStatus"
        + " FROM pro_workorder w LEFT JOIN badge_order_flow f ON f.workorder_id=w.workorder_id WHERE w.parent_id=0 AND "
        + com.forgeflow.mes.order.ExecutionGuard.LEGACY_FLOW+" AND ";
    private static final List<String> CLASSIFICATIONS = Arrays.asList("NEW", "UPDATE", "DUPLICATE", "UNMATCHED", "REVIEW", "APPLIED");
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final PrintingAllocationParser parser;
    private final PrintingTaskService tasks;
    private final PrintingScreenService screens;
    private final PrintingImportDrafts drafts;

    public PrintingImportService(JdbcTemplate jdbc, ObjectMapper json, PrintingAllocationParser parser, PrintingTaskService tasks,
                                 PrintingScreenService screens, PrintingImportDrafts drafts) {
        this.jdbc = jdbc;
        this.json = json;
        this.parser = parser;
        this.tasks = tasks;
        this.screens = screens;
        this.drafts = drafts;
    }

    public static class Resolution {
        public Long rowId, workorderId, personId, relatedWorkorderId, targetQty;
        public String sourceDate, batch, productVersion, part, position, type;
        public List<String> colors;
        public Boolean activate, directBulk;
    }

    public static class Confirmation {
        public List<Resolution> resolutions;
    }

    private static class Match {
        List<Map<String, Object>> candidates, relatedCandidates;
        Long workorderId, relatedWorkorderId, personId;
        String classification, reason;
        void set(String classification, String reason) { this.classification = classification; this.reason = reason; }
        boolean safe() { return "NEW".equals(classification) || "UPDATE".equals(classification) || "DUPLICATE".equals(classification); }
    }

    @Transactional(readOnly = true)
    public Map<String, Object> stage(String filename, byte[] bytes) {
        String name = required(filename, 255, "文件名");
        name = name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1);
        String hash = sha256(bytes);
        List<Long> existing = jdbc.queryForList("SELECT import_id FROM mes_print_import WHERE file_hash=?", Long.class, hash);
        if (!existing.isEmpty()) return preview(existing.get(0));
        final List<Row> rows;
        try { rows = parser.parse(name, bytes); }
        catch (IOException ex) { throw error(400, ex.getMessage()); }
        long draftId = drafts.save(name, hash, SecurityUtils.getUserId(), rows);
        return draftPreview(draftId, drafts.load(draftId));
    }

    @Transactional(readOnly = true)
    public Map<String, Object> preview(long batchId) {
        if (batchId < 0) return draftPreview(batchId, drafts.load(batchId));
        List<String> filenames = jdbc.queryForList("SELECT filename FROM mes_print_import WHERE import_id=?", String.class, batchId);
        if (filenames.isEmpty()) throw error(404, "导入批次不存在");
        List<Map<String, Object>> rows = new ArrayList<>();
        Map<String, Integer> summary = new LinkedHashMap<>();
        for (String classification : CLASSIFICATIONS) summary.put(classification, 0);
        Map<String, Long> people = peopleByName();
        for (Map<String, Object> record : rows(batchId, false)) {
            Row row = read((String) record.get("source_json"));
            Match match = lookup(row, people);
            String classification = (String) record.get("classification");
            summary.compute(classification, (key, count) -> count + 1);
            Map<String, Object> view = view(row, match, id(record, "row_id"), classification, (String) record.get("reason"));
            view.put("assignmentId", record.get("assignment_id"));
            rows.add(view);
        }
        return result(batchId, filenames.get(0), rows, summary);
    }

    private Map<String, Object> draftPreview(long draftId, Draft draft) {
        List<Map<String, Object>> rows = new ArrayList<>();
        Map<String, Integer> summary = new LinkedHashMap<>();
        for (String classification : CLASSIFICATIONS) summary.put(classification, 0);
        Map<String, Long> people = peopleByName();
        for (Row row : draft.rows) {
            Match match = match(row, people);
            summary.compute(match.classification, (key, count) -> count + 1);
            rows.add(view(row, match, -1L - rows.size(), match.classification, match.reason));
        }
        return result(draftId, draft.filename, rows, summary);
    }

    private Map<String, Object> view(Row row, Match match, long id, String classification, String reason) {
        @SuppressWarnings("unchecked") Map<String, Object> view = json.convertValue(row, LinkedHashMap.class);
        view.put("id", id); view.put("classification", classification); view.put("reason", reason);
        view.put("workorderId", match.workorderId); view.put("relatedWorkorderId", match.relatedWorkorderId); view.put("personId", match.personId);
        view.put("candidates", match.candidates); view.put("relatedCandidates", match.relatedCandidates);
        return view;
    }

    private Map<String, Object> result(long batchId, String name, List<Map<String, Object>> rows, Map<String, Integer> summary) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("batchId", batchId); result.put("filename", name); result.put("summary", summary); result.put("rows", rows);
        return result;
    }

    private long persist(Draft draft) {
        int inserted = jdbc.update("INSERT IGNORE INTO mes_print_import(file_hash,filename,created_by) VALUES(?,?,?)", draft.hash, draft.filename, draft.createdBy);
        long batchId = jdbc.queryForObject("SELECT import_id FROM mes_print_import WHERE file_hash=?", Long.class, draft.hash);
        if (inserted > 0) {
            Map<String, Long> people = peopleByName();
            List<Object[]> inserts = new ArrayList<>();
            for (Row row : draft.rows) {
                Match match = match(row, people);
                inserts.add(new Object[] {batchId, write(row), match.classification, match.reason});
            }
            jdbc.batchUpdate("INSERT INTO mes_print_import_row(import_id,source_json,classification,reason) VALUES(?,?,?,?)", inserts);
        }
        return batchId;
    }

    public List<Map<String, Object>> imports() {
        return jdbc.queryForList("SELECT b.import_id AS batchId,b.filename,b.created_at AS createdAt,COUNT(r.row_id) AS `rows`,"
            + "COUNT(IF(r.classification='APPLIED',1,NULL)) AS applied,COUNT(IF(r.classification IN ('REVIEW','UNMATCHED'),1,NULL)) AS pending"
            + " FROM mes_print_import b LEFT JOIN mes_print_import_row r ON b.import_id=r.import_id"
            + " GROUP BY b.import_id,b.filename,b.created_at ORDER BY b.import_id DESC LIMIT 100");
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String, Object> confirm(long batchId, Confirmation input) {
        boolean fromDraft = batchId < 0;
        if (fromDraft) batchId = persist(drafts.load(batchId));
        if (jdbc.queryForList("SELECT import_id FROM mes_print_import WHERE import_id=? FOR UPDATE", Long.class, batchId).isEmpty()) {
            throw error(404, "导入批次不存在");
        }
        List<Map<String, Object>> records = rows(batchId, true);
        Map<Long, Resolution> resolutions = new HashMap<>();
        if (input.resolutions != null) for (Resolution resolution : input.resolutions) {
            if (resolution == null || resolution.rowId == null) throw error(400, "复核行编号无效");
            long rowId = resolution.rowId;
            if (fromDraft) {
                if (rowId >= 0 || rowId < -records.size()) throw error(400, "复核行不属于当前草稿");
                rowId = id(records.get((int) (-rowId - 1)), "row_id");
            }
            if (resolutions.putIfAbsent(rowId, resolution) != null) {
                throw error(400, "复核行编号无效或重复");
            }
        }
        TreeSet<Long> orders = new TreeSet<>();
        Map<String, Long> people = peopleByName();
        Map<Long, Row> prepared = new LinkedHashMap<>();
        Map<Long, Match> matches = new HashMap<>();
        for (Map<String, Object> record : records) {
            long rowId = id(record, "row_id");
            if ("APPLIED".equals(record.get("classification"))) continue;
            Row row = read((String) record.get("source_json"));
            Resolution resolution = resolutions.get(rowId);
            Match match = match(row, people);
            if (resolution != null || match.safe()) {
                if (resolution != null) {
                    applyOverrides(row, match, resolution);
                    if (match.workorderId == null || match.personId == null || date(row.sourceDate) == null || row.colors.isEmpty()
                        || (row.relatedDesignNo != null && match.relatedWorkorderId == null)) {
                        throw error(400, "请补齐第 " + rowId + " 条的订单、派送人员、完整日期、色号及适用的续订关系");
                    }
                }
                orders.add(match.workorderId);
                if (match.relatedWorkorderId != null) orders.add(match.relatedWorkorderId);
                prepared.put(rowId, row); matches.put(rowId, match);
            } else {
                jdbc.update("UPDATE mes_print_import_row SET classification=?,reason=? WHERE row_id=?", match.classification, match.reason, rowId);
            }
        }
        if (!records.stream().map(record -> id(record, "row_id")).collect(Collectors.toSet()).containsAll(resolutions.keySet())) {
            throw error(400, "复核行不属于当前导入批次");
        }
        tasks.lockOrders(new ArrayList<>(orders));
        for (Map.Entry<Long, Row> entry : prepared.entrySet()) {
            long rowId = entry.getKey();
            Row row = entry.getValue();
            Resolution resolution = resolutions.get(rowId);
            Match match = matches.get(rowId);
            if (resolution == null) {
                classify(row, match);
                if (!match.safe()) {
                    jdbc.update("UPDATE mes_print_import_row SET classification=?,reason=? WHERE row_id=?", match.classification, match.reason, rowId);
                    continue;
                }
            }
            long assignmentId = apply(row, match, resolution);
            jdbc.update("UPDATE mes_print_import_row SET classification='APPLIED',reason=?,assignment_id=?,resolved_by=?,resolved_at=NOW() WHERE row_id=?",
                resolution == null ? match.classification : "人工复核", assignmentId, SecurityUtils.getUserId(), rowId);
        }
        return preview(batchId);
    }

    private Match lookup(Row row, Map<String, Long> people) {
        Match match = new Match();
        match.candidates = candidates(row.designNo);
        match.relatedCandidates = candidates(row.relatedDesignNo);
        if (match.candidates.size() == 1) match.workorderId = id(match.candidates.get(0), "workorderId");
        if (match.relatedCandidates.size() == 1) match.relatedWorkorderId = id(match.relatedCandidates.get(0), "workorderId");
        match.personId = people.get(row.transferTo == null ? row.personName : row.transferTo);
        return match;
    }

    private Match match(Row row, Map<String, Long> people) {
        Match match = lookup(row, people);
        classify(row, match);
        return match;
    }

    private void classify(Row row, Match match) {
        List<String> reasons = new ArrayList<>();
        if (row.reviewReason != null && !row.reviewReason.isEmpty()) reasons.add(row.reviewReason);
        if (match.workorderId == null) reasons.add(match.candidates.isEmpty() ? "未找到准确图号对应的订单" : "同图号有多个订单，请核对流水号");
        if (match.workorderId != null && held(match.candidates.get(0))) reasons.add("主订单已结束或暂停，请核对历史生产状态");
        if (match.personId == null) reasons.add("派送人员待确认");
        if (date(row.sourceDate) == null) reasons.add("源日期缺少年份或待核对");
        if (row.colors.isEmpty()) reasons.add("缺少明确色号");
        if (row.relatedDesignNo != null && (match.relatedWorkorderId == null || Objects.equals(match.workorderId, match.relatedWorkorderId))) {
            reasons.add("续订关联订单待确认");
        }
        if (!reasons.isEmpty()) {
            String reason = String.join(" / ", reasons);
            match.set(match.candidates.isEmpty() ? "UNMATCHED" : "REVIEW", reason.substring(0, Math.min(512, reason.length())));
            return;
        }
        String key = key(row, match.workorderId);
        List<Map<String, Object>> assignments = jdbc.queryForList("SELECT assignment_id,person_id,notes,related_workorder_id FROM mes_print_assignment WHERE record_key=?", key);
        if (!assignments.isEmpty()) {
            Map<String, Object> old = assignments.get(0);
            if (id(old, "person_id") != match.personId || !Objects.equals(old.get("related_workorder_id"), match.relatedWorkorderId)) {
                match.set("REVIEW", "已有派送人员或续订关系发生变化，请核实后转交或调整"); return;
            }
            int added = 0;
            for (String color : row.colors) for (String type : types(row)) {
                Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM mes_print_task WHERE assignment_id=? AND color_key=? AND production_type=?",
                    Integer.class, old.get("assignment_id"), colorKey(color), type);
                if (count == 0) added++;
            }
            if (added == 0 && (clean(row.notes).isEmpty() || Arrays.asList(((String) old.get("notes")).split("\\n")).contains(clean(row.notes)))) {
                match.set("DUPLICATE", "重复的派送、批次及色号");
            } else if (row.directBulk || isAdditional(row.type) || row.transferTo != null) {
                match.set("REVIEW", "已有任务及特殊要求有变化，请核对批次和历史报工");
            } else match.set("UPDATE", "新增色号或补充备注，已有报工保持原状态");
            return;
        }
        Integer related = jdbc.queryForObject("SELECT COUNT(*) FROM mes_print_assignment WHERE workorder_id=?", Integer.class, match.workorderId);
        if (related > 0 && clean(row.batch).isEmpty() && !isAdditional(row.type)) {
            match.set("REVIEW", "同订单已有派送记录，请确认本次是新增批次、重新派送或重复记录");
        } else match.set("NEW", "匹配到唯一主订单，初始为待确认");
    }

    private void applyOverrides(Row row, Match match, Resolution resolution) {
        if (resolution.workorderId != null) match.workorderId = resolution.workorderId;
        if (resolution.relatedWorkorderId != null) match.relatedWorkorderId = resolution.relatedWorkorderId;
        if (resolution.personId != null) match.personId = resolution.personId;
        if (resolution.sourceDate != null) row.sourceDate = confirmedDate(resolution.sourceDate, "派送日期").toString();
        row.batch = override(resolution.batch, row.batch, 80, "批次");
        row.productVersion = override(resolution.productVersion, row.productVersion, 64, "产品版本");
        row.part = override(resolution.part, row.part, 96, "部件");
        row.position = override(resolution.position, row.position, 128, "印刷位置");
        if (resolution.type != null) row.type = field(resolution.type, 16, "生产类型");
        if (row.type != null && !row.type.isEmpty() && !TYPES.contains(row.type)) throw error(400, "无效的印刷类型");
        if (resolution.directBulk != null) row.directBulk = resolution.directBulk;
        if (resolution.colors != null) row.colors = resolution.colors;
    }

    private long apply(Row row, Match match, Resolution resolution) {
        LocalDate date = confirmedDate(row.sourceDate, "派送日期");
        Map<String, Object> order = order(match.workorderId);
        if (match.relatedWorkorderId != null) {
            if (match.relatedWorkorderId.equals(match.workorderId)) throw error(400, "续订关联须指向另一张订单");
            order(match.relatedWorkorderId);
        }
        tasks.activePerson(match.personId);
        String design = (String) order.get("designNo");
        if (design == null || design.trim().isEmpty()) design = (String) order.get("orderNo");
        String key = key(row, match.workorderId);
        String notes = field(row.notes, 2000, "生产备注");
        if (row.colors.isEmpty() || row.colors.size() > 40) throw error(400, "一条派送记录须有 1 至 40 个色号");
        Map<String, String> colors = new LinkedHashMap<>();
        for (String raw : row.colors) colors.putIfAbsent(colorKey(required(raw, 128, "色号")), raw.trim());
        if (colors.containsKey("")) throw error(400, "色号不能只包含潘通前缀");
        List<String> types = types(row);
        Long target = resolution == null ? null : resolution.targetQty;
        if (target != null && (target < 1 || target > 1000000000 || types.stream().filter(type -> !(row.directBulk && "SAMPLE".equals(type))).count() > 1)) {
            throw error(400, "请先选择一个生产类型再设置有效目标数量");
        }
        boolean activate = resolution != null && Boolean.TRUE.equals(resolution.activate);
        if (activate && canceled(order)) throw error(409, "已取消的主订单不能启用印刷任务");
        jdbc.update("INSERT INTO mes_print_assignment(record_key,workorder_id,related_workorder_id,design_no,person_id,source_date,batch,product_version,part,print_position,notes)"
            + " VALUES(?,?,?,?,?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE record_key=record_key", key, match.workorderId, match.relatedWorkorderId,
            design, match.personId, Date.valueOf(date), clean(row.batch), clean(row.productVersion), clean(row.part), clean(row.position), notes);
        Map<String, Object> assignment = jdbc.queryForMap("SELECT assignment_id,person_id,notes,related_workorder_id FROM mes_print_assignment WHERE record_key=? FOR UPDATE", key);
        long assignmentId = id(assignment, "assignment_id");
        if (id(assignment, "person_id") != match.personId) {
            if (resolution == null) throw error(409, "派送人员在预览后有变化，请重新复核");
            List<Long> existing = jdbc.queryForList("SELECT task_id FROM mes_print_task WHERE assignment_id=? ORDER BY task_id", Long.class, assignmentId);
            if (!existing.isEmpty()) {
                PrintingTaskService.Adjustment adjustment = new PrintingTaskService.Adjustment();
                adjustment.personId = match.personId;
                adjustment.version = id(tasks.task(existing.get(0)), "version");
                tasks.adjust(existing.get(0), adjustment);
            }
        }
        if (resolution != null && match.relatedWorkorderId != null && !Objects.equals(assignment.get("related_workorder_id"), match.relatedWorkorderId)) {
            jdbc.update("UPDATE mes_print_assignment SET related_workorder_id=? WHERE assignment_id=?", match.relatedWorkorderId, assignmentId);
        }
        String previous = (String) assignment.get("notes");
        if (!notes.isEmpty() && !Arrays.asList(previous.split("\\n")).contains(notes)) {
            String combined = previous.isEmpty() ? notes : previous + "\n" + notes;
            if (combined.length() <= 2000) jdbc.update("UPDATE mes_print_assignment SET notes=? WHERE assignment_id=?", combined, assignmentId);
        }
        for (Map.Entry<String, String> color : colors.entrySet()) for (String type : types) {
            boolean skipSample = row.directBulk && "SAMPLE".equals(type);
            String status = skipSample ? "SKIPPED" : activate ? "READY" : "CONFIRM";
            List<Long> existing = jdbc.queryForList("SELECT task_id FROM mes_print_task WHERE assignment_id=? AND color_key=? AND production_type=?",
                Long.class, assignmentId, color.getKey(), type);
            if (!existing.isEmpty()) {
                Map<String, Object> task = tasks.task(existing.get(0));
                if (resolution != null && "CONFIRM".equals(task.get("status")) && !"CONFIRM".equals(status)) {
                    jdbc.update("UPDATE mes_print_task SET task_status=?,target_qty=COALESCE(?,target_qty),row_version=row_version+1 WHERE task_id=?",
                        status, skipSample ? null : target, existing.get(0));
                    tasks.event(task, "IMPORT_REVIEW", "CONFIRM", status, 0, null, null, "分配表复核");
                }
                continue;
            }
            jdbc.update("INSERT INTO mes_print_task(assignment_id,color_raw,color_display,color_key,production_type,task_status,target_qty) VALUES(?,?,?,?,?,?,?)",
                assignmentId, color.getValue(), colorDisplay(color.getValue()), color.getKey(), type, status, skipSample ? null : target);
            long taskId = jdbc.queryForObject("SELECT task_id FROM mes_print_task WHERE assignment_id=? AND color_key=? AND production_type=?",
                Long.class, assignmentId, color.getKey(), type);
            tasks.event(tasks.task(taskId), "IMPORT", null, status, 0, null, null, skipSample ? "源记录要求不打样" : "分配表确认导入");
            screens.autoLink(taskId, design, color.getKey());
        }
        tasks.refreshOrder(match.workorderId);
        return assignmentId;
    }

    private static boolean isAdditional(String type) { return "REPRINT".equals(type) || "REWORK".equals(type); }

    private static List<String> types(Row row) {
        if (row.directBulk && !isAdditional(row.type)) return Arrays.asList("SAMPLE", "BULK");
        return clean(row.type).isEmpty() ? Arrays.asList("SAMPLE", "BULK") : Collections.singletonList(row.type);
    }

    private String key(Row row, long orderId) {
        return sha256(write(Arrays.asList(orderId, row.sourceDate, clean(row.batch), clean(row.productVersion), clean(row.part),
            clean(row.position), isAdditional(row.type) ? row.type : "PRINT")));
    }

    private List<Map<String, Object>> candidates(String designNo) {
        if (designNo == null || designNo.isEmpty()) return Collections.emptyList();
        return jdbc.queryForList(ORDERS + "w.design_no=? ORDER BY w.serial_no DESC,w.workorder_id DESC LIMIT 50", designNo);
    }

    private Map<String, Object> order(long workorderId) {
        List<Map<String, Object>> rows = jdbc.queryForList(ORDERS + "w.workorder_id=?", workorderId);
        if (rows.isEmpty()) throw error(400, "请选择存在的主订单 ID");
        return rows.get(0);
    }

    private static boolean held(Map<String, Object> order) {
        return canceled(order) || Arrays.asList("CLOSED", "ON_HOLD", "WAIT_CLOSE").contains(order.get("flowStatus"))
            || "FINISHED".equals(order.get("orderStatus"));
    }

    private static boolean canceled(Map<String, Object> order) {
        return "CANCELED".equals(order.get("orderStatus")) || "CANCELED".equals(order.get("flowStatus"));
    }

    private Map<String, Long> peopleByName() {
        Map<String, Long> names = new HashMap<>();
        for (Map<String, Object> row : jdbc.queryForList("SELECT person_id,person_name,aliases FROM mes_print_person WHERE active=1")) {
            for (String name : PrintingTaskService.names((String) row.get("person_name"), (String) row.get("aliases"))) {
                names.merge(name, id(row, "person_id"), (old, current) -> old.equals(current) ? old : -1L);
            }
        }
        names.values().removeIf(id -> id < 0);
        return names;
    }

    private List<Map<String, Object>> rows(long batchId, boolean lock) {
        return jdbc.queryForList("SELECT row_id,source_json,classification,reason,assignment_id FROM mes_print_import_row WHERE import_id=? ORDER BY row_id"
            + (lock ? " FOR UPDATE" : ""), batchId);
    }

    private String write(Object value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException ex) { throw new IllegalStateException("无法保存分配记录", ex); }
    }

    private Row read(String serialized) {
        try { return json.readValue(serialized, Row.class); }
        catch (IOException ex) { throw new IllegalStateException("无法读取分配记录", ex); }
    }

    private static String clean(String value) { return value == null ? "" : value.trim(); }
    private static String override(String value, String fallback, int limit, String label) { return field(value == null ? fallback : value, limit, label); }
}
