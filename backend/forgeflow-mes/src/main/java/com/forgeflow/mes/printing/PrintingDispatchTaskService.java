package com.forgeflow.mes.printing;

import static com.forgeflow.mes.printing.PrintingData.error;
import static com.forgeflow.mes.printing.PrintingData.field;
import static com.forgeflow.mes.printing.PrintingData.id;
import static com.forgeflow.mes.printing.PrintingData.sha256;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PrintingDispatchTaskService {
    private static final String SAMPLE = "SAMPLE";
    private static final String BULK = "BULK";
    private static final String SAMPLE_WORD = "(?:打样|样品)";
    private static final String BULK_WORD = "(?:大货|量产)";
    private static final String NEGATIVE = PrintIntent.PREFIX;
    private static final Pattern CANCELED_ORDER = Pattern.compile("(?:(?:本单|此单|订单|整单|工单)\\s*)?(?:已\\s*)?取消(?:\\s*(?:本单|此单|订单|整单|工单))?");
    private static final Pattern SAMPLE_MENTION = Pattern.compile(SAMPLE_WORD);
    private static final Pattern BULK_MENTION = Pattern.compile(BULK_WORD);
    private static final String CANCELED = "\\s*(?:已取消|取消|不用做|无需做|不做|不要)";
    private static final Pattern NO_SAMPLE = Pattern.compile(NEGATIVE + SAMPLE_WORD + "|" + SAMPLE_WORD + CANCELED);
    private static final Pattern NO_BULK = Pattern.compile(NEGATIVE + BULK_WORD + "|" + BULK_WORD + CANCELED);
    private static final Pattern DIRECT_BULK = Pattern.compile("直接\\s*(?:做|印刷|生产)?\\s*" + BULK_WORD);
    private static final Pattern STANDALONE_DIRECT_BULK = Pattern.compile("^\\s*(?:" + NEGATIVE + SAMPLE_WORD + "\\s*)?"
        + DIRECT_BULK.pattern() + "(?:\\s*[-－—]\\s*[^-－—]+)?\\s*$");
    private static final Pattern NON_INSTRUCTION = Pattern.compile("(?:已完成|已印|已做|已打样|待确认|未确认|待定|是否|取消|[?？])");
    private static final String ORDER = "SELECT w.workorder_id AS workorderId,CAST(w.serial_no AS CHAR) AS serialNo,"
        + "w.data_version AS dataVersion,"
        + "COALESCE(UPPER(TRIM(w.design_no)),'') AS designNo,w.status AS orderStatus,f.flow_status AS flowStatus,"
        + "w.process_requirements AS processRequirements,w.production_instructions AS productionInstructions,w.remark"
        + " FROM pro_workorder w LEFT JOIN badge_order_flow f ON f.workorder_id=w.workorder_id"
        + " WHERE w.parent_id=0 AND "+com.forgeflow.mes.order.ExecutionGuard.LEGACY_FLOW+" AND w.workorder_id ";
    private final JdbcTemplate jdbc;
    private final PrintingArchiveService archive;
    private final PrintingTaskService tasks;

    public PrintingDispatchTaskService(JdbcTemplate jdbc, PrintingArchiveService archive, PrintingTaskService tasks) {
        this.jdbc = jdbc;
        this.archive = archive;
        this.tasks = tasks;
    }

    public static class Selection {
        public Long workorderId;
        public Long dataVersion;
        public Long personId;
        public List<String> productionTypes;
        public String productionType;
    }

    private static class Candidate {
        final Set<String> listed = new LinkedHashSet<>();
        final Set<String> confirmed = new LinkedHashSet<>();
        boolean multipleOrders;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> preview() {
        Map<Long, Candidate> candidates = candidates(null);
        List<Map<String, Object>> result = new ArrayList<>();
        if (!candidates.isEmpty()) {
            Map<String, Map<Long, String>> people = activePeople(false);
            for (Map<String, Object> order : jdbc.queryForList(ORDER + "IN (" + marks(candidates.size())
                    + ") ORDER BY w.serial_no,w.workorder_id", candidates.keySet().toArray())) {
                if (held(order)) continue;
                result.add(view(order, candidates.get(id(order, "workorderId")), people));
            }
        }
        return Collections.singletonMap("rows", result);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String, Object> apply(Selection input) {
        if (input == null || input.workorderId == null || input.workorderId <= 0) throw error(400, "请选择印刷订单");
        long workorderId = input.workorderId;
        String chosen = field(input.productionType, 16, "生产类型").toUpperCase(Locale.ROOT);
        if (!chosen.isEmpty() && !SAMPLE.equals(chosen) && !BULK.equals(chosen)) throw error(400, "请选择样品或大货");
        List<Map<String, Object>> orders = jdbc.queryForList(ORDER + "=? FOR UPDATE", workorderId);
        if (orders.isEmpty()) throw error(404, "印刷订单不存在");

        List<Map<String, Object>> existing = jdbc.queryForList("SELECT a.assignment_id AS assignmentId,a.person_id AS personId,"
            + "EXISTS(SELECT 1 FROM mes_print_task t WHERE t.assignment_id=a.assignment_id) AS hasTasks"
            + " FROM mes_print_assignment a WHERE a.workorder_id=? ORDER BY a.assignment_id", workorderId);
        for (Map<String, Object> assignment : existing) {
            if (truthy(assignment.get("hasTasks"))) return receipt(id(assignment, "assignmentId"), 0);
        }
        Map<String, Object> order = orders.get(0);
        if (held(order)) throw error(409, "订单当前状态不能建立印刷任务");
        Candidate candidate = candidates(workorderId).get(workorderId);
        if (candidate == null) throw error(409, "未找到对应的印刷派送记录，请刷新后核对");
        Map<String, Object> row = view(order, candidate, activePeople(true));
        if ("OWNER_CONFLICT".equals(row.get("status"))) throw error(409, (String) row.get("reason"));

        List<String> productionTypes = productionTypes(order);
        if (input.personId == null || input.personId != id(row, "personId")
                || input.dataVersion == null || input.dataVersion != id(row, "dataVersion")
                || !productionTypes.equals(input.productionTypes)) {
            throw error(409, "旧单资料、派送人员或生产类型已变化，请刷新后重新核对");
        }
        if (productionTypes.isEmpty()) {
            if (chosen.isEmpty()) throw error(400, "请先确认样品或大货");
            productionTypes = Collections.singletonList(chosen);
        } else if (!chosen.isEmpty() && !productionTypes.equals(Collections.singletonList(chosen))) {
            throw error(409, "生产类型与订单资料不一致，请刷新后核对");
        }
        long personId = id(row, "personId");
        long assignmentId;
        if (existing.isEmpty()) {
            String recordKey = sha256("archive-dispatch:" + workorderId);
            jdbc.update("INSERT INTO mes_print_assignment(record_key,workorder_id,design_no,person_id,source_date)"
                + " VALUES(?,?,?,?,NULL)", recordKey, workorderId, order.get("designNo"), personId);
            assignmentId = jdbc.queryForObject("SELECT assignment_id FROM mes_print_assignment WHERE record_key=?",
                Long.class, recordKey);
        } else {
            if (existing.size() != 1 || id(existing.get(0), "personId") != personId) {
                throw error(409, "已有多条派送记录或人员已变化，请先核对");
            }
            assignmentId = id(existing.get(0), "assignmentId");
        }
        for (String type : productionTypes) {
            jdbc.update("INSERT INTO mes_print_task(assignment_id,color_raw,color_display,color_key,production_type,task_status)"
                + " VALUES(?,'','','',?,'READY')", assignmentId, type);
            long taskId = jdbc.queryForObject("SELECT task_id FROM mes_print_task WHERE assignment_id=? AND color_key=''"
                + " AND production_type=?", Long.class, assignmentId, type);
            tasks.event(tasks.task(taskId), "IMPORT", null, "READY", 0, null, null,
                chosen.isEmpty() ? "按订单资料建立印刷任务" : "管理员确认印刷生产类型");
        }
        tasks.refreshOrder(workorderId);
        return receipt(assignmentId, productionTypes.size());
    }

    private static Map<String, Object> receipt(long assignmentId, int createdCount) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("assignmentId", assignmentId);
        result.put("createdCount", createdCount);
        return result;
    }

    private Map<Long, Candidate> candidates(Long orderId) {
        Map<Long, Candidate> result = new LinkedHashMap<>();
        for (Map<String, Object> row : archiveRows(true)) {
            String owner = ownerKey((String) row.get("personName"));
            if (owner.isEmpty()) continue;
            List<Map<String, Object>> matched = rows(row, "orders");
            for (Map<String, Object> order : matched) {
                long workorderId = id(order, "workorderId");
                if (orderId != null && workorderId != orderId) continue;
                Candidate candidate = result.computeIfAbsent(workorderId, key -> new Candidate());
                candidate.listed.add(owner);
                if (matched.size() == 1 && truthy(row.get("personKnown"))) {
                    candidate.confirmed.add(owner);
                } else {
                    candidate.listed.addAll(ownerKeys(row.get("otherPeople")));
                    candidate.multipleOrders |= matched.size() > 1;
                }
            }
        }
        if (result.values().stream().anyMatch(candidate -> candidate.confirmed.isEmpty() && !candidate.multipleOrders)) {
            markSharedSources(result, archiveRows(false));
        }
        return result;
    }

    private List<Map<String, Object>> archiveRows(boolean unassignedOnly) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (int page = 1; ; page++) {
            Map<String, Object> data = archive.dispatchSources(page, unassignedOnly);
            result.addAll(rows(data, "rows"));
            if ((long) page * id(data, "pageSize") >= id(data, "total")) return result;
        }
    }

    private void markSharedSources(Map<Long, Candidate> candidates, List<Map<String, Object>> archiveRows) {
        Map<String, Set<Long>> sourceOrders = new LinkedHashMap<>();
        for (Map<String, Object> row : archiveRows) {
            String owner = ownerKey((String) row.get("personName"));
            if (owner.isEmpty()) continue;
            for (Map<String, Object> order : rows(row, "orders")) {
                long orderId = id(order, "workorderId");
                Candidate candidate = candidates.get(orderId);
                if (candidate != null && rows(row, "orders").size() > 1) candidate.multipleOrders = true;
                for (String source : strings(row.get("sourceNames"))) {
                    String key = row.get("designNo") + "\n" + owner + "\n" + source;
                    sourceOrders.computeIfAbsent(key, ignored -> new LinkedHashSet<>()).add(orderId);
                }
            }
        }
        Map<Long, String> pinned = archive.importedOrderDesigns();
        for (Set<Long> matched : sourceOrders.values()) {
            if (matched.size() <= 1) continue;
            for (Long orderId : matched) {
                Candidate candidate = candidates.get(orderId);
                if (candidate != null && !pinned.containsKey(orderId)) candidate.multipleOrders = true;
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(Map<String, Object> data, String key) {
        return (List<Map<String, Object>>) data.get(key);
    }

    private static List<String> ownerKeys(Object owners) {
        List<String> names = new ArrayList<>();
        for (String owner : strings(owners)) {
            String name = ownerKey(owner);
            if (!name.isEmpty()) names.add(name);
        }
        return names;
    }

    @SuppressWarnings("unchecked")
    private static List<String> strings(Object values) {
        return values instanceof List ? (List<String>) values : Collections.emptyList();
    }

    private Map<String, Map<Long, String>> activePeople(boolean lock) {
        // On apply, keep the alias matches stable through the assignment and task writes.
        Map<String, Map<Long, String>> people = new LinkedHashMap<>();
        for (Map<String, Object> row : jdbc.queryForList("SELECT person_id,person_name,aliases FROM mes_print_person WHERE active=1"
                + (lock ? " FOR SHARE" : ""))) {
            String name = (String) row.get("person_name");
            for (String alias : PrintingTaskService.names(name, (String) row.get("aliases"))) {
                people.computeIfAbsent(ownerKey(alias), key -> new LinkedHashMap<>()).put(id(row, "person_id"), name);
            }
        }
        return people;
    }

    private static Map<String, Object> view(Map<String, Object> order, Candidate candidate, Map<String, Map<Long, String>> people) {
        Set<String> names = candidate.confirmed.isEmpty() ? candidate.listed : candidate.confirmed;
        Map<Long, String> owners = new LinkedHashMap<>();
        boolean unknownOwner = false;
        for (String name : names) {
            Map<Long, String> matches = people.get(name);
            if (matches == null) unknownOwner = true;
            else owners.putAll(matches);
        }
        String status;
        String reason;
        Long personId = null;
        String personName = String.join("、", names);
        List<String> types = Collections.emptyList();
        if (candidate.confirmed.isEmpty() && candidate.multipleOrders) {
            status = "OWNER_CONFLICT";
            reason = "图号对应多个订单，请先核对流水号";
        } else if (unknownOwner || owners.size() != 1) {
            status = "OWNER_CONFLICT";
            reason = unknownOwner ? "有派送人员未配置或已停用，请先核对" : "有多个派送人员，请先核对";
        } else {
            Map.Entry<Long, String> owner = owners.entrySet().iterator().next();
            personId = owner.getKey();
            personName = owner.getValue();
            types = productionTypes(order);
            status = types.isEmpty() ? "CONFIRM" : "READY";
            reason = types.isEmpty() ? "请核对原单及取消说明，确认仍需印刷后选择样品或大货" : "订单资料已注明生产类型";
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("workorderId", order.get("workorderId"));
        result.put("dataVersion", order.get("dataVersion"));
        result.put("serialNo", order.get("serialNo"));
        result.put("designNo", order.get("designNo"));
        result.put("personId", personId);
        result.put("personName", personName);
        result.put("productionTypes", types);
        result.put("status", status);
        result.put("reason", reason);
        return result;
    }

    private static List<String> productionTypes(Map<String, Object> order) {
        return productionTypes((String) order.get("processRequirements"), (String) order.get("productionInstructions"),
            (String) order.get("remark"));
    }

    static List<String> productionTypes(String... fields) {
        PrintIntent intent = PrintIntent.classify(fields);
        if (intent == PrintIntent.EXCLUDED || intent == PrintIntent.REVIEW) return Collections.emptyList();
        boolean sample = false, bulk = false, noSample = false, noBulk = false;
        for (String source : fields) {
            if (source == null) continue;
            for (String clause : source.split("[，,；;。！!\\r\\n]")) {
                if (CANCELED_ORDER.matcher(clause.trim()).matches()) return Collections.emptyList();
                noSample |= NO_SAMPLE.matcher(clause).find();
                noBulk |= NO_BULK.matcher(clause).find();
                boolean printing = PrintIntent.MENTION.matcher(clause).find();
                boolean directBulk = (printing ? DIRECT_BULK : STANDALONE_DIRECT_BULK).matcher(clause).find();
                if (!printing && !directBulk) continue;
                String instruction = NO_BULK.matcher(NO_SAMPLE.matcher(clause).replaceAll("")).replaceAll("");
                if (NON_INSTRUCTION.matcher(clause).find()) continue;
                sample |= printing && SAMPLE_MENTION.matcher(instruction).find();
                bulk |= directBulk || BULK_MENTION.matcher(instruction).find();
            }
        }
        if ((sample && noSample) || (bulk && noBulk)) return Collections.emptyList();
        List<String> types = new ArrayList<>(2);
        if (sample) types.add(SAMPLE);
        if (bulk) types.add(BULK);
        return types;
    }

    private static boolean held(Map<String, Object> order) {
        return "FINISHED".equals(order.get("orderStatus")) || "CANCELED".equals(order.get("orderStatus"))
            || "CANCELED".equals(order.get("flowStatus")) || "CLOSED".equals(order.get("flowStatus"))
            || "ON_HOLD".equals(order.get("flowStatus")) || "WAIT_CLOSE".equals(order.get("flowStatus"));
    }

    private static String ownerKey(String key) {
        return key == null ? "" : key.trim();
    }

    private static boolean truthy(Object value) {
        return Boolean.TRUE.equals(value) || "1".equals(String.valueOf(value));
    }

    private static String marks(int size) {
        return String.join(",", Collections.nCopies(size, "?"));
    }
}
