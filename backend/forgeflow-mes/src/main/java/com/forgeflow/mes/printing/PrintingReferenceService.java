package com.forgeflow.mes.printing;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.core.env.Environment;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Historical dispatch records and visual screen labels, with no production state changes. */
@Service
public class PrintingReferenceService {
    private static final int PAGE_SIZE = 20;
    private static final int CANDIDATES_PER_ROW = 12;
    private static final Pattern DESIGN = Pattern.compile("(?:[0-9]{6}[A-Z][0-9]{2,3}|B[0-9]{5}[A-Z]?|[A-Z][0-9]{2}-[0-9]{4})");
    private static final Pattern FILE_HINT = Pattern.compile("^\\s*[A-Z]{1,12}[0-9]{2}([0-9]{2})([0-9]{2})-[0-9]+-\\s*([^/]+?)\\.ai$", Pattern.CASE_INSENSITIVE);
    private static final Pattern DATE_HINT = Pattern.compile("^(?:[0-9]{4}-)?([0-9]{1,2})-([0-9]{1,2})$");
    private final JdbcTemplate jdbc;
    private final PrintingScreenService screens;
    private final ObjectMapper json;
    private final Path directory;
    private volatile Snapshot snapshot;

    public PrintingReferenceService(JdbcTemplate jdbc, PrintingScreenService screens, ObjectMapper json, Environment environment) {
        this.jdbc = jdbc;
        this.screens = screens;
        this.json = json;
        String configured = environment.getProperty("forgeflow.printing.reference-dir", "").trim();
        this.directory = configured.isEmpty() ? null : Paths.get(configured).toAbsolutePath().normalize();
    }

    public static class AllocationDocument {
        public int schemaVersion;
        public String sourceName, sourceSha256;
        public List<Allocation> rows;
    }

    public static class Allocation {
        public String personName, sourceDate, sourceDateRaw, designNo, notes, raw, relatedDesignNo;
        public String transferFrom, transferTo, sourceLocation, reviewReason;
        public List<String> colors;
    }

    public static class ScreenDocument {
        public int schemaVersion;
        public List<ScreenFile> files;
    }

    public static class ScreenFile {
        public String relativePath, sha256;
        public List<Label> labels;
    }

    public static class Label {
        public String designNo, raw, colorRaw, evidence;
        public int page;
        public Double x, y, width, height;
    }

    private static final class Stamp {
        private final long size;
        private final FileTime changed;
        Stamp(Path path) throws IOException {
            BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            size = attrs.size(); changed = attrs.lastModifiedTime();
            if (!attrs.isRegularFile() || size < 1 || size > 48L * 1024 * 1024) throw new IOException("Invalid reference file");
        }
        boolean same(Stamp other) { return size == other.size && changed.equals(other.changed); }
    }

    private static final class Hit {
        final ScreenFile file;
        final Label label;
        final String filename, owner;
        final int dayOfYearHint;
        Hit(ScreenFile file, Label label) {
            this.file = file; this.label = label;
            this.filename = file.relativePath.substring(file.relativePath.lastIndexOf('/') + 1);
            Matcher filenameHint = FILE_HINT.matcher(filename);
            this.owner = filenameHint.matches() ? filenameHint.group(3).trim() : "";
            this.dayOfYearHint = owner.isEmpty() ? 0 : Integer.parseInt(filenameHint.group(1)) * 100 + Integer.parseInt(filenameHint.group(2));
        }
    }

    private static final class Snapshot {
        final Stamp allocationStamp, screenStamp;
        final AllocationDocument allocation;
        final Map<String, List<Hit>> byDesign;
        Snapshot(Stamp allocationStamp, Stamp screenStamp, AllocationDocument allocation, Map<String, List<Hit>> byDesign) {
            this.allocationStamp = allocationStamp; this.screenStamp = screenStamp; this.allocation = allocation; this.byDesign = byDesign;
        }
    }

    public Map<String, Object> list(Long personId, String search, int page) {
        if (page < 1 || page > 10000) throw PrintingData.error(400, "无效的页码");
        String term = PrintingData.field(search, 128, "搜索内容").toUpperCase(Locale.ROOT);
        Snapshot current = current();
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("available", current != null);
        response.put("sourceName", current == null ? "网版备用3.pdf" : current.allocation.sourceName);
        response.put("page", page); response.put("pageSize", PAGE_SIZE);
        if (current == null) {
            response.put("total", 0); response.put("rows", Collections.emptyList()); return response;
        }
        Set<String> people = personId == null ? Collections.emptySet() : dispatchNames(personId);
        List<Integer> refs = new ArrayList<>();
        Set<String> designs = new HashSet<>();
        int total = 0;
        for (int index = current.allocation.rows.size() - 1; index >= 0; index--) {
            Allocation row = current.allocation.rows.get(index);
            if ((personId != null && !people.contains(row.personName)) || !searches(row, term)) continue;
            int number = total++;
            if (number < (page - 1) * PAGE_SIZE || refs.size() == PAGE_SIZE) continue;
            refs.add(index + 1);
            designs.add(row.designNo);
        }
        Map<String, Map<String, Object>> active = activeScreens(current, designs);
        List<Map<String, Object>> result = new ArrayList<>();
        for (Integer id : refs) {
            Allocation row = current.allocation.rows.get(id - 1);
            List<Map<String, Object>> matches = candidates(current, row, active);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("id", id); data.put("designNo", row.designNo); data.put("personName", row.personName);
            data.put("sourceDate", text(row.sourceDateRaw).isEmpty() ? row.sourceDate : row.sourceDateRaw);
            data.put("colors", row.colors == null ? Collections.emptyList() : row.colors);
            data.put("notes", row.notes); data.put("reviewReason", row.reviewReason); data.put("relatedDesignNo", row.relatedDesignNo);
            data.put("sourceLocation", row.sourceLocation); data.put("transferFrom", row.transferFrom); data.put("transferTo", row.transferTo);
            data.put("candidateCount", matches.size()); data.put("candidates", matches.subList(0, Math.min(matches.size(), CANDIDATES_PER_ROW)));
            result.add(data);
        }
        response.put("total", total); response.put("rows", result);
        return response;
    }

    public boolean containsDispatchDesign(String design) {
        if (design == null || design.isEmpty()) return false;
        Snapshot current = current();
        return current != null && current.allocation.rows.stream().anyMatch(row -> design.equals(row.designNo));
    }

    /** Candidate order for visual suggestions, preserving the allocation sheet's original owner and date. */
    public List<String> visualDispatchScope(String design) {
        final int limit = 160;
        Set<String> scope = new LinkedHashSet<>();
        if (design != null && DESIGN.matcher(design).matches()) scope.add(design);
        Snapshot current = current();
        if (current == null || scope.isEmpty()) return new ArrayList<>(scope);
        Set<String> owners = new HashSet<>(), dateGroups = new HashSet<>();
        for (Allocation row : current.allocation.rows) if (design.equals(row.designNo)) {
            owners.add(row.personName);
            dateGroups.add(text(row.personName) + "\n" + text(row.sourceDate));
        }
        Set<String> otherDays = new LinkedHashSet<>();
        for (int i = current.allocation.rows.size() - 1; i >= 0; i--) {
            Allocation row = current.allocation.rows.get(i);
            if (!owners.contains(row.personName) || !DESIGN.matcher(text(row.designNo)).matches()) continue;
            if (dateGroups.contains(text(row.personName) + "\n" + text(row.sourceDate))) scope.add(row.designNo);
            else otherDays.add(row.designNo);
        }
        scope.addAll(otherDays);
        List<String> result = new ArrayList<>(scope);
        return result.subList(0, Math.min(result.size(), limit));
    }

    public ResponseEntity<Resource> preview(int referenceId, long screenId, int page) {
        Snapshot current = current();
        if (current == null || referenceId < 1 || referenceId > current.allocation.rows.size() || page < 1) {
            throw PrintingData.error(404, "未找到该档案网版");
        }
        Allocation row = current.allocation.rows.get(referenceId - 1);
        Map<String, Map<String, Object>> active = activeScreens(current, Collections.singleton(row.designNo));
        for (Hit hit : current.byDesign.getOrDefault(row.designNo, Collections.emptyList())) {
            Map<String, Object> file = active.get(screenKey(hit.file.relativePath, hit.file.sha256));
            if (file != null && hit.label.page == page && PrintingData.id(file, "id") == screenId) {
                return screens.candidatePreview(screenId, page, false);
            }
        }
        throw PrintingData.error(404, "该网版与这条图号档案的当前索引不符");
    }

    Map<Long, Map<String, Object>> indexHints(String search) {
        String design = text(search).toUpperCase(Locale.ROOT);
        if (!DESIGN.matcher(design).matches()) return Collections.emptyMap();
        Snapshot current = current();
        if (current == null || !current.byDesign.containsKey(design)) return Collections.emptyMap();
        Allocation lookup = new Allocation(); lookup.designNo = design;
        Map<Long, Map<String, Object>> hints = new LinkedHashMap<>();
        Map<String, Map<String, Object>> files = activeScreens(current, Collections.singleton(design));
        for (Map<String, Object> match : candidates(current, lookup, files)) {
            match.put("designNo", design);
            hints.putIfAbsent(PrintingData.id(match, "id"), match);
        }
        return hints;
    }

    private Map<String, Map<String, Object>> activeScreens(Snapshot current, Set<String> designs) {
        Set<String> hashes = new HashSet<>();
        for (String design : designs) for (Hit hit : current.byDesign.getOrDefault(design, Collections.emptyList())) {
            hashes.add(hit.file.sha256);
        }
        return screens.activeReferenceScreens(hashes);
    }

    private List<Map<String, Object>> candidates(Snapshot current, Allocation row, Map<String, Map<String, Object>> active) {
        List<Hit> hits = new ArrayList<>(current.byDesign.getOrDefault(row.designNo, Collections.emptyList()));
        hits.sort(Comparator.comparingInt((Hit hit) -> score(row, hit)).reversed()
            .thenComparing(hit -> hit.filename).thenComparingInt(hit -> hit.label.page));
        Map<String, Map<String, Object>> candidates = new LinkedHashMap<>();
        Map<String, List<Map<String, Object>>> labelsByScreenPage = new HashMap<>();
        for (Hit hit : hits) {
            String key = screenKey(hit.file.relativePath, hit.file.sha256);
            Map<String, Object> file = active.get(key);
            if (file == null || !validPage(hit.label.page, file)) continue;
            String displayKey = key + "\n" + hit.label.page;
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("raw", hit.label.raw); details.put("colorRaw", hit.label.colorRaw); details.put("bounds", bounds(hit.label));
            List<Map<String, Object>> labels = labelsByScreenPage.computeIfAbsent(displayKey, ignored -> new ArrayList<>());
            labels.add(details);
            if (candidates.containsKey(displayKey)) continue;
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", file.get("id")); view.put("name", file.get("name")); view.put("version", file.get("version"));
            view.put("page", hit.label.page); view.put("previewable", file.get("previewable")); view.put("raw", hit.label.raw);
            view.put("colorRaw", hit.label.colorRaw); view.put("preferred", score(row, hit) >= 4);
            view.put("bounds", details.get("bounds")); view.put("labels", labels);
            candidates.put(displayKey, view);
        }
        return new ArrayList<>(candidates.values());
    }

    private static boolean validPage(int page, Map<String, Object> file) {
        return file.get("pages") instanceof Number && page > 0 && page <= ((Number) file.get("pages")).intValue();
    }

    private static Map<String, Double> bounds(Label label) {
        if (!unit(label.x) || !unit(label.y) || !unit(label.width) || !unit(label.height) || label.width == 0 || label.height == 0
            || label.x + label.width > 1.01 || label.y + label.height > 1.01) return null;
        Map<String, Double> bounds = new LinkedHashMap<>();
        bounds.put("x", label.x); bounds.put("y", label.y);
        bounds.put("width", Math.min(label.width, 1 - label.x)); bounds.put("height", Math.min(label.height, 1 - label.y));
        return bounds;
    }

    private static boolean unit(Double value) { return value != null && value >= 0 && value <= 1; }

    private static int score(Allocation row, Hit hit) {
        Matcher date = DATE_HINT.matcher(text(row.sourceDate));
        int day = date.matches() ? Integer.parseInt(date.group(1)) * 100 + Integer.parseInt(date.group(2)) : 0;
        int score = day > 0 && day == hit.dayOfYearHint ? 2 : 0;
        if (!hit.owner.isEmpty() && (hit.owner.equals(row.personName) || hit.owner.equals(row.transferTo))) score += 2;
        String color = text(hit.label.colorRaw);
        if (row.colors != null && !color.isEmpty() && color.length() <= 128
            && row.colors.stream().filter(value -> value != null && value.length() <= 128)
                .map(PrintingData::colorKey).anyMatch(PrintingData.colorKey(color)::equals)) score++;
        return score;
    }

    private Set<String> dispatchNames(long personId) {
        List<Map<String, Object>> people = jdbc.queryForList("SELECT person_name,aliases FROM mes_print_person WHERE person_id=? AND active=1", personId);
        if (people.isEmpty()) throw PrintingData.error(400, "派送人员不存在");
        Map<String, Object> person = people.get(0);
        return new HashSet<>(PrintingTaskService.names((String) person.get("person_name"), (String) person.get("aliases")));
    }

    private static boolean searches(Allocation row, String term) {
        if (term.isEmpty()) return true;
        return text(row.designNo).contains(term) || text(row.raw).toUpperCase(Locale.ROOT).contains(term)
            || text(row.relatedDesignNo).toUpperCase(Locale.ROOT).contains(term) || text(row.personName).toUpperCase(Locale.ROOT).contains(term)
            || text(row.sourceDate).contains(term) || text(row.sourceDateRaw).contains(term)
            || row.colors != null && row.colors.stream().anyMatch(color -> text(color).toUpperCase(Locale.ROOT).contains(term));
    }

    private Snapshot current() {
        if (directory == null) return null;
        Path allocation = directory.resolve("dispatch-index.json"), screen = directory.resolve("ai-index.json");
        if (!Files.isRegularFile(allocation, LinkOption.NOFOLLOW_LINKS) || !Files.isRegularFile(screen, LinkOption.NOFOLLOW_LINKS)) return null;
        try {
            Stamp a = new Stamp(allocation), s = new Stamp(screen);
            Snapshot cached = snapshot;
            if (cached != null && a.same(cached.allocationStamp) && s.same(cached.screenStamp)) return cached;
            synchronized (this) {
                cached = snapshot;
                if (cached != null && a.same(cached.allocationStamp) && s.same(cached.screenStamp)) return cached;
                AllocationDocument document = read(allocation, AllocationDocument.class);
                ScreenDocument screens = read(screen, ScreenDocument.class);
                if (document.schemaVersion != 1 || screens.schemaVersion != 1 || document.rows == null || screens.files == null
                    || !sha256(document.sourceSha256) || text(document.sourceName).isEmpty()) throw new IOException("Reference schema mismatch");
                Map<String, List<Hit>> index = new HashMap<>();
                for (ScreenFile file : screens.files) {
                    if (file == null || !sha256(file.sha256) || text(file.relativePath).isEmpty() || file.labels == null) continue;
                    file.relativePath = file.relativePath.replace('\\', '/');
                    for (Label label : file.labels) if (label != null && label.page > 0 && DESIGN.matcher(text(label.designNo)).matches()) {
                        index.computeIfAbsent(label.designNo, key -> new ArrayList<>()).add(new Hit(file, label));
                    }
                }
                if (document.rows.stream().anyMatch(Objects::isNull)) throw new IOException("Invalid reference row");
                snapshot = new Snapshot(a, s, document, index);
                return snapshot;
            }
        } catch (IOException ex) { throw PrintingData.error(503, "派送与网版索引暂时无法读取"); }
    }

    private <T> T read(Path path, Class<T> type) throws IOException {
        return json.readerFor(type).without(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).readValue(path.toFile());
    }

    static String screenKey(String path, String sha256) { return path.replace('\\', '/') + "\n" + sha256; }
    private static boolean sha256(String value) { return value != null && value.matches("[a-f0-9]{64}"); }
    private static String text(String value) { return value == null ? "" : value.trim(); }
}
