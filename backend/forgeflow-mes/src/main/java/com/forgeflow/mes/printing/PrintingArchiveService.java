package com.forgeflow.mes.printing;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Lists the current MES orders with confirmed dispatch and indexed screen references. */
@Service
public class PrintingArchiveService {
    private static final Pattern FILENAME = Pattern.compile("^\\s*[A-Z]{1,12}[0-9]{6}-[0-9]+-([^/\\\\]+?)\\.ai$", Pattern.CASE_INSENSITIVE);
    private static final Pattern DESIGN = Pattern.compile("(?:[0-9]{6}[A-Z][0-9]{2,3}|B[0-9]{5}[A-Z]?|[A-Z][0-9]{2}-[0-9]{4})");
    private static final int PAGE_SIZE = 25;
    private static final String NO_PRINT_TASKS = " AND NOT EXISTS(SELECT 1 FROM mes_print_assignment pa"
        + " JOIN mes_print_task pt ON pt.assignment_id=pa.assignment_id WHERE pa.workorder_id=w.workorder_id)";
    private static final long REFRESH_NANOS = java.util.concurrent.TimeUnit.SECONDS.toNanos(30);
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final String rootSetting;
    private final String indexSetting;
    private volatile Archive archive;

    public PrintingArchiveService(JdbcTemplate jdbc, ObjectMapper json, Environment environment) {
        this.jdbc = jdbc;
        this.json = json;
        this.rootSetting = environment.getProperty("forgeflow.printing.screen-root", "").trim();
        this.indexSetting = environment.getProperty("forgeflow.printing.archive-index", "").trim();
    }

    public static class Index {
        public List<IndexedFile> files;
    }

    public static class IndexedFile {
        public String relativePath;
        public long size, modifiedMillis;
        public List<String> designs;
        public Map<String,Long> importedOrders;
    }

    private static class Entry {
        final Set<String> files = new LinkedHashSet<>();
    }

    private static class Archive {
        final Map<String, Map<String, Entry>> entries;
        final Map<Long, ImportedOrder> imported;
        final long readAt;
        Archive(Map<String, Map<String, Entry>> entries, Map<Long, ImportedOrder> imported) {
            this.entries = entries; this.imported = imported; this.readAt = System.nanoTime();
        }
    }

    private static class ImportedOrder {
        final String design;
        final Map<String, Entry> sources = new LinkedHashMap<>();
        ImportedOrder(String design) {
            this.design = design;
        }
    }

    private static class Dispatch {
        final long personId;
        final String personName;
        final boolean colorMatch;
        Dispatch(Map<String,Object> row) {
            personId = PrintingData.id(row, "personId");
            personName = normalizeOwner((String) row.get("personName"));
            colorMatch = isTrue(row.get("colorMatch"));
        }
    }

    public Map<String, Object> list(Long personId, String search, int page) {
        return list(personId,search,page,false);
    }

    public Map<String, Object> list(Long personId, String search, int page, boolean unassignedOnly) {
        return listForPeople(PrintingData.selectedPersonIds(personId, null), search, page, unassignedOnly, null);
    }

    // Both dispatch passes must see the same review orders when comparing shared source files.
    Map<String, Object> dispatchSources(int page, boolean unassignedOnly) {
        return listForPeople(Collections.emptySet(), "", page, unassignedOnly, null, true);
    }

    Map<String, Object> listForPeople(Set<Long> personIds, String search, int page, boolean unassignedOnly) {
        return listForPeople(personIds,search,page,unassignedOnly,null);
    }

    Map<String, Object> listForPeople(Set<Long> personIds, String search, int page, boolean unassignedOnly, String activityDate) {
        return listForPeople(personIds, search, page, unassignedOnly, activityDate, false);
    }

    private Map<String, Object> listForPeople(Set<Long> personIds, String search, int page, boolean unassignedOnly,
                                               String activityDate, boolean includeReview) {
        if (page < 1 || page > 10000) throw PrintingData.error(400,"无效的页码");
        String day = PrintingData.activityDay(activityDate);
        String term = PrintingData.field(search,128,"搜索内容").toUpperCase(Locale.ROOT);
        Set<String> people = Collections.emptySet();
        if (!personIds.isEmpty()) {
            List<String> names = jdbc.queryForList("SELECT person_name FROM mes_print_person WHERE active=1 AND person_id IN ("
                + placeholders(personIds) + ")", String.class, personIds.toArray());
            if (names.size() != personIds.size()) throw PrintingData.error(400,"派送人员不存在");
            people = names.stream().map(PrintingArchiveService::normalizeOwner).collect(Collectors.toSet());
        }
        Archive current = archive();
        Map<Long,List<Dispatch>> assignments = latestAssignments(term, current.imported.keySet(), day);
        List<Map<String, Object>> result = new ArrayList<>();
        String taskRestriction = unassignedOnly ? NO_PRINT_TASKS : "";
        for (Map.Entry<String,List<Map<String,Object>>> group : orders(taskRestriction, day).entrySet()) {
            String design = group.getKey();
            Map<String,Entry> indexed = current.entries.getOrDefault(design,Collections.emptyMap());
            appendRows(result,design,group.getValue(),indexed,assignments,personIds,people,term,includeReview);
        }
        if (day != null || !current.imported.isEmpty()) {
            String olderScope = day == null ? "w.workorder_id IN (" + placeholders(current.imported.keySet()) + ")"
                : PrintingData.ORDER_ACTIVITY_FILTER;
            Object[] olderArgs = day == null ? current.imported.keySet().toArray() : new Object[] {day,day};
            for (Map<String,Object> order : jdbc.queryForList(orderSelect() + "WHERE w.parent_id=0 AND " + olderScope
                + " AND "+com.forgeflow.mes.order.ExecutionGuard.LEGACY_ORDER
                    + " AND (w.order_date IS NULL OR NOT (" + PrintingData.LATEST_MAIN_ORDER + "))"
                    + taskRestriction + " ORDER BY w.serial_no,w.workorder_id", olderArgs)) {
                String design = (String) order.remove("designNo");
                ImportedOrder imported = current.imported.get(PrintingData.id(order,"workorderId"));
                boolean hasImportedSource = imported != null && imported.design.equals(design);
                if (day == null && !hasImportedSource) continue;
                order.put("hasArtwork",hasImportedSource && PrintingData.id(order,"artworkCount") > 0);
                Map<String,Entry> indexed = hasImportedSource ? imported.sources : Collections.emptyMap();
                appendRows(result,design,Collections.singletonList(order),indexed,assignments,personIds,people,term,includeReview);
            }
        }
        int first = Math.min((page-1)*PAGE_SIZE,result.size());
        Map<String,Object> response = new LinkedHashMap<>();
        response.put("rows",result.subList(first,Math.min(first+PAGE_SIZE,result.size())));
        response.put("total",result.size()); response.put("page",page); response.put("pageSize",PAGE_SIZE);
        return response;
    }

    private void appendRows(List<Map<String,Object>> result, String design, List<Map<String,Object>> orders,
                            Map<String,Entry> indexed, Map<Long,List<Dispatch>> assignments,
                            Set<Long> personIds, Set<String> people, String term, boolean includeReview) {
        Map<String,Set<Map<String,Object>>> visible = new LinkedHashMap<>();
        Set<String> confirmedOwners = new LinkedHashSet<>();
        for (Map<String,Object> order : orders) {
            List<Dispatch> assigned = assignments.get(PrintingData.id(order, "workorderId"));
            PrintIntent intent = PrintIntent.classify((String) order.remove("processRequirements"),
                (String) order.remove("productionInstructions"), (String) order.remove("remark"));
            if (assigned == null && intent != PrintIntent.REQUIRED && !(includeReview && intent == PrintIntent.REVIEW)) continue;
            boolean orderMatch = design.contains(term) || valueContains(order.get("serialNo"),term)
                || valueContains(order.get("orderNo"),term);
            if (assigned != null) {
                for (Dispatch dispatch : assigned) {
                    if (!personIds.isEmpty() && !personIds.contains(dispatch.personId)) continue;
                    if (!orderMatch && !dispatch.colorMatch && !matchesFile(indexed.get(dispatch.personName),term)) continue;
                    addOrder(visible,dispatch.personName,order);
                    confirmedOwners.add(dispatch.personName);
                }
            } else if (indexed.isEmpty()) {
                if (personIds.isEmpty() && orderMatch) addOrder(visible,"",order);
            } else {
                for (Map.Entry<String,Entry> source : indexed.entrySet()) {
                    if (!people.isEmpty() && !people.contains(source.getKey())) continue;
                    if (orderMatch || matchesFile(source.getValue(),term)) addOrder(visible,source.getKey(),order);
                }
            }
        }
        visible.forEach((owner, matched) -> result.add(view(design, owner, matched, indexed, confirmedOwners.contains(owner))));
    }

    public boolean containsDesign(String design) {
        return design != null && !design.isEmpty() && archive().entries.containsKey(design);
    }

    Map<Long,String> importedOrderDesigns() {
        if (rootSetting.isEmpty() || indexSetting.isEmpty()) return Collections.emptyMap();
        Map<Long,String> designs = new LinkedHashMap<>();
        archive().imported.forEach((id, order) -> designs.put(id,order.design));
        return designs;
    }

    public boolean hasConfirmedAssignment(long workorderId) {
        return isTrue(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM mes_print_assignment WHERE workorder_id=?)",
            Integer.class,workorderId));
    }

    public boolean containsLatestOrder(long workorderId) {
        return workorderId > 0 && Integer.valueOf(1).equals(jdbc.queryForObject(
            "SELECT COUNT(*) FROM pro_workorder w WHERE w.workorder_id=? AND " + PrintingData.LATEST_MAIN_ORDER,
            Integer.class, workorderId));
    }

    public boolean canViewOrderArtwork(long workorderId) {
        if (containsLatestOrder(workorderId)) return true;
        if(workorderId>0 && isTrue(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM mes_partial_rework_batch b"
                +" JOIN badge_order_stage s ON s.workorder_id=b.workorder_id AND s.workshop_code_snapshot='FORGEFLOW-N015'"
                +" WHERE b.workorder_id=? AND b.root_order_id<>b.workorder_id AND (b.state='MERGED' OR (b.state='ACTIVE'"
                +" AND s.stage_status IN ('WAIT_RECEIVE','IN_PROGRESS','DONE'))))",Integer.class,workorderId))) return true;
        if (workorderId <= 0 || rootSetting.isEmpty() || indexSetting.isEmpty()) return false;
        ImportedOrder imported = archive().imported.get(workorderId);
        if (imported == null) return false;
        return jdbc.queryForList("SELECT process_requirements,production_instructions,remark FROM pro_workorder w"
            + " WHERE parent_id=0 AND workorder_id=? AND UPPER(TRIM(design_no))=? AND "
            + com.forgeflow.mes.order.ExecutionGuard.LEGACY_ORDER,workorderId,imported.design)
            .stream().anyMatch(row -> PrintIntent.classify((String) row.get("process_requirements"),
                (String) row.get("production_instructions"),(String) row.get("remark")) == PrintIntent.REQUIRED
                || hasConfirmedAssignment(workorderId));
    }

    private Archive archive() {
        Archive cached = archive;
        if (cached != null && System.nanoTime()-cached.readAt<REFRESH_NANOS) return cached;
        synchronized (this) {
            cached = archive;
            if (cached != null && System.nanoTime()-cached.readAt<REFRESH_NANOS) return cached;
            try { archive = readArchive(); return archive; }
            catch (IOException | java.io.UncheckedIOException ex) { throw PrintingData.error(503,"暂时无法读取网版目录或图号索引"); }
        }
    }

    private Archive readArchive() throws IOException {
        if (rootSetting.isEmpty()) throw new IOException("No screen directory configured");
        Path root = Paths.get(rootSetting).toRealPath();
        if (!Files.isDirectory(root)) throw new IOException("Screen root unavailable");
        Map<String,IndexedFile> index = readIndex();
        Map<String,String> canonicalNames = archiveOwnerNames();
        Map<String,Map<String,Entry>> grouped = new HashMap<>();
        Map<Long,ImportedOrder> imported = new LinkedHashMap<>();
        try (Stream<Path> paths = Files.find(root,8,(path,attributes) -> attributes.isRegularFile()
                && FILENAME.matcher(path.getFileName().toString()).matches())) {
            java.util.Iterator<Path> files = paths.sorted().iterator();
            while (files.hasNext()) {
                Path file = files.next();
                if (!file.toRealPath().startsWith(root)) continue;
                String filename = file.getFileName().toString();
                Matcher match = FILENAME.matcher(filename);
                if (!match.matches()) continue;
                String owner = normalizeOwner(match.group(1));
                String person = canonicalNames.getOrDefault(owner,owner);
                String relative = root.relativize(file).toString().replace('\\','/');
                BasicFileAttributes attributes = Files.readAttributes(file,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
                IndexedFile known = index.get(relative);
                List<String> designs = known != null && known.size==attributes.size()
                    && known.modifiedMillis==attributes.lastModifiedTime().toMillis() ? known.designs : Collections.emptyList();
                for (String design : designs) {
                    grouped.computeIfAbsent(design,key -> new LinkedHashMap<>())
                        .computeIfAbsent(person,key -> new Entry()).files.add(filename);
                    Long orderId = known.importedOrders == null ? null : known.importedOrders.get(design);
                    if (orderId != null) {
                        ImportedOrder selected = imported.computeIfAbsent(orderId,key -> new ImportedOrder(design));
                        if (!selected.design.equals(design)) throw new IOException("Conflicting imported order designs");
                        selected.sources.computeIfAbsent(person,key -> new Entry()).files.add(filename);
                    }
                }
            }
        }
        return new Archive(grouped,imported);
    }

    private Map<String,String> archiveOwnerNames() {
        Map<String,String> configured = new HashMap<>();
        for (Map<String,Object> row : jdbc.queryForList(
                "SELECT person_name,aliases FROM mes_print_person WHERE active=1 ORDER BY person_id")) {
            String canonicalName = normalizeOwner((String) row.get("person_name"));
            for (String name : PrintingTaskService.names(canonicalName,(String) row.get("aliases"))) {
                configured.putIfAbsent(name,canonicalName);
            }
        }
        return configured;
    }

    private Map<String,IndexedFile> readIndex() throws IOException {
        Map<String,IndexedFile> entries = new HashMap<>();
        if (indexSetting.isEmpty()) return entries;
        Path path = Paths.get(indexSetting);
        if (!Files.isRegularFile(path) || Files.size(path)>32L*1024*1024) throw new IOException("Screen index unavailable");
        Index index = json.readValue(path.toFile(),Index.class);
        if (index.files==null) throw new IOException("Invalid screen index");
        for (IndexedFile file : index.files) {
            if (file.relativePath==null || file.designs==null || file.designs.stream().anyMatch(value -> value==null || !DESIGN.matcher(value).matches())) {
                throw new IOException("Invalid screen index entry");
            }
            if (file.importedOrders != null && file.importedOrders.entrySet().stream().anyMatch(entry ->
                    !file.designs.contains(entry.getKey()) || entry.getValue() == null || entry.getValue() <= 0)) {
                throw new IOException("Invalid imported order entry");
            }
            entries.put(file.relativePath,file);
        }
        return entries;
    }

    private Map<String,List<Map<String,Object>>> orders(String taskRestriction, String day) {
        Map<String,List<Map<String,Object>>> orders = new LinkedHashMap<>();
        String dateRestriction = day == null ? "" : " AND " + PrintingData.ORDER_ACTIVITY_FILTER;
        String sql = orderSelect() + "WHERE " + PrintingData.LATEST_MAIN_ORDER
            + taskRestriction + dateRestriction + " ORDER BY w.serial_no,w.workorder_id";
        List<Map<String,Object>> rows = day == null ? jdbc.queryForList(sql) : jdbc.queryForList(sql,day,day);
        for (Map<String,Object> row : rows) {
            String design = (String) row.remove("designNo");
            row.put("hasArtwork",PrintingData.id(row,"artworkCount")>0);
            orders.computeIfAbsent(design,key -> new ArrayList<>()).add(row);
        }
        return orders;
    }

    private String orderSelect() {
        return "SELECT w.workorder_id AS workorderId,CAST(w.serial_no AS CHAR) AS serialNo,"
            +"w.workorder_code AS orderNo,COALESCE(UPPER(TRIM(w.design_no)),'') AS designNo,"
            +PrintingOpeningArtwork.ORDER_ARTWORK_COUNT+" AS artworkCount,"+PrintingPhotoFacts.LATEST_PHOTO_AT+" AS latestPhotoAt,"
            +PrintingData.ORDER_UPLOAD_DAY+" AS orderUploadedOn,"+PrintingData.ORDER_MODIFIED_DAY+" AS orderModifiedOn,"
            +"w.process_requirements AS processRequirements,"
            +"w.production_instructions AS productionInstructions,w.remark AS remark FROM pro_workorder w ";
    }

    private static String placeholders(Set<Long> ids) {
        return String.join(",",Collections.nCopies(ids.size(),"?"));
    }

    private Map<Long,List<Dispatch>> latestAssignments(String term, Set<Long> importedIds, String day) {
        String color = PrintingData.like(term);
        List<Object> parameters = new ArrayList<>();
        parameters.add(color);
        parameters.add(color);
        String scope = "(" + PrintingData.LATEST_MAIN_ORDER + ")";
        if (day != null) {
            scope = "w.parent_id=0 AND " + PrintingData.ORDER_ACTIVITY_FILTER;
            parameters.add(day);
            parameters.add(day);
        } else if (!importedIds.isEmpty()) {
            scope += " OR (w.parent_id=0 AND w.workorder_id IN (" + placeholders(importedIds) + "))";
            parameters.addAll(importedIds);
        }
        Map<Long,List<Dispatch>> assignments = new HashMap<>();
        for (Map<String,Object> row : jdbc.queryForList("SELECT a.workorder_id AS workorderId,p.person_id AS personId,p.person_name AS personName,"
            + "MAX(CASE WHEN t.color_raw LIKE ? ESCAPE '!' OR t.color_display LIKE ? ESCAPE '!' THEN 1 ELSE 0 END) AS colorMatch"
            + " FROM mes_print_assignment a JOIN mes_print_person p ON p.person_id=a.person_id"
            + " JOIN pro_workorder w ON w.workorder_id=a.workorder_id LEFT JOIN mes_print_task t ON t.assignment_id=a.assignment_id"
            + " WHERE " + scope + " GROUP BY a.workorder_id,p.person_id,p.person_name ORDER BY p.person_id",parameters.toArray())) {
            assignments.computeIfAbsent(PrintingData.id(row,"workorderId"),key -> new ArrayList<>()).add(new Dispatch(row));
        }
        return assignments;
    }

    private static Map<String,Object> view(String design, String owner, Set<Map<String,Object>> orders,
                                            Map<String,Entry> indexed, boolean confirmed) {
        Entry source = indexed.get(owner);
        List<String> files = source == null ? Collections.emptyList() : new ArrayList<>(source.files);
        List<String> related = new ArrayList<>(indexed.keySet());
        related.remove(owner);
        Map<String,Object> row = new LinkedHashMap<>();
        row.put("designNo",design); row.put("personName",owner); row.put("orders",new ArrayList<>(orders));
        if (confirmed || owner.isEmpty()) row.put("personKnown",confirmed);
        row.put("otherPeople",related); row.put("sourceCount",files.size());
        row.put("sourceNames",files.subList(0,Math.min(20,files.size())));
        row.put("status",owner.isEmpty()?"UNMATCHED":orders.size()>1?"MULTIPLE":"MATCHED");
        return row;
    }

    private static void addOrder(Map<String,Set<Map<String,Object>>> visible, String owner, Map<String,Object> order) {
        visible.computeIfAbsent(owner,key -> new LinkedHashSet<>()).add(order);
    }

    private static boolean matchesFile(Entry indexed, String term) {
        return indexed != null && indexed.files.stream().anyMatch(file -> valueContains(file,term));
    }

    private static boolean isTrue(Object value) { return Boolean.TRUE.equals(value) || "1".equals(String.valueOf(value)); }
    private static String normalizeOwner(String name) { return name.trim(); }

    private static boolean valueContains(Object value, String term) { return value!=null && value.toString().toUpperCase(Locale.ROOT).contains(term); }
}
