package com.forgeflow.mes.order;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.badge.service.BadgeOrderFlowService;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.text.Normalizer;
import java.util.*;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Read-only recognition and recovery for the order-list photo dialog. */
@Service
public class ProgressImagePreviewService {
    private static final String BLACK_WHITE_ARCHIVE = "black-white";
    private static final String ORDERS = "SELECT w.workorder_id AS workorderId,w.serial_no AS serialNo," +
        "w.workorder_code AS orderNo,w.design_no AS designNo FROM pro_workorder w ";
    private static final Pattern DESIGN = Pattern.compile("(?i)^([0-9]{6}[a-z][0-9]{2}|B[0-9]{5}[a-z]?)(?=$|[-_ .(（])");
    private static final long MAX_IMAGE_SIZE = 10L * 1024 * 1024;
    private final JdbcTemplate jdbc;
    private final OrderAccess access;
    private final ObjectMapper json = new ObjectMapper();
    private final Semaphore indexSlots = new Semaphore(3);
    private final String python;
    private final String script;
    private final String config;
    private final String previewRoot;

    public ProgressImagePreviewService(JdbcTemplate jdbc, OrderAccess access, Environment env) {
        this.jdbc = jdbc;
        this.access = access;
        python = env.getProperty("forgeflow.recognition.matcher-python", "");
        script = env.getProperty("forgeflow.recognition.index-script", "");
        config = env.getProperty("forgeflow.recognition.index-config", "");
        previewRoot = env.getProperty("forgeflow.recognition.index-preview-root", "");
    }

    public Map<String, Object> preview(String operationId, MultipartFile file) {
        return preview(operationId, file, "ALL");
    }

    public Map<String, Object> preview(String operationId, MultipartFile file, String requestedScope) {
        return preview(operationId,file,requestedScope,false);
    }

    /** Independent visual shortlist even when filename already supplies a candidate. */
    public Map<String, Object> previewVisual(String operationId, MultipartFile file, String requestedScope) {
        return preview(operationId,file,requestedScope,true);
    }

    private Map<String, Object> preview(String operationId, MultipartFile file, String requestedScope, boolean forceVisual) {
        String searchScope = normalizeSearchScope(requestedScope);
        BadgeOrderFlowService.normalizeOperation(operationId);
        access.permission("mes:pro:workorder:list");
        access.permission("mes:order:artwork:upload");
        access.permission("mes:order:artwork:read");
        byte[] image = imageBytes(file);
        Map<Long, Map<String, Object>> matches = new LinkedHashMap<>();
        String filename = file.getOriginalFilename() == null ? "" : file.getOriginalFilename();
        filename = Normalizer.normalize(filename, Normalizer.Form.NFKC).replace('\\', '/');
        filename = filename.substring(filename.lastIndexOf('/') + 1);
        int extension = filename.lastIndexOf('.');
        String stem = (extension < 0 ? filename : filename.substring(0, extension)).trim();
        Matcher code = DESIGN.matcher(stem);
        String exact = !stem.contains("续") && code.find() ? code.group(1) : stem;
        boolean indexUnavailable = false;

        if (!exact.isEmpty() && exact.length() <= 128) {
            addOrders(matches, exact, null);
        }
        List<Map<String, Object>> filenameMatches = new ArrayList<>(matches.values());
        if (filenameMatches.isEmpty() || forceVisual || "ALL".equals(searchScope)) {
            try {
                JsonNode answer = index("shortlist", "imageBase64", Base64.getEncoder().encodeToString(image), "RECENT".equals(searchScope));
                for (JsonNode item : answer.path("items")) {
                    if (!isBlackWhite(item) || item.path("geometricInliers").asInt() < 8) continue;
                    for (JsonNode design : item.path("designNos")) addOrders(matches, design.asText(), item);
                    if (matches.size() >= 20) break;
                }
            } catch (ServiceException ex) {
                indexUnavailable = true;
            }
        }
        if (filenameMatches.stream().anyMatch(candidate -> !candidate.containsKey("archiveReferenceId"))) {
            try {
                JsonNode answer = index("search", "query", exact);
                for (Map<String, Object> candidate : filenameMatches) {
                    if (candidate.containsKey("archiveReferenceId")) continue;
                    List<JsonNode> references = new ArrayList<>();
                    for (JsonNode item : answer.path("items")) {
                        if (belongsTo(item, candidate.get("designNo"))) references.add(item);
                    }
                    if (references.size() == 1) setArchiveReference(candidate, references.get(0));
                }
            } catch (ServiceException ex) {
                indexUnavailable = true;
            }
        }
        for (Map<String, Object> candidate : matches.values()) addAssociatedReference(candidate);
        List<Map<String, Object>> candidates = new ArrayList<>(matches.values());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("candidates", candidates);
        if (candidates.size() == 1) result.put("order", candidates.get(0));
        result.put("progressApplied", false);
        result.put("manualConfirmation", true);
        result.put("indexUnavailable", indexUnavailable);
        result.put("searchScope", searchScope);
        result.put("searchScopeNotice", "RECENT".equals(searchScope)
            ? "按文件修改时间搜索近10天黑白稿；压缩包使用压缩包修改时间。文件名精确匹配不受日期限制，可继续搜索全部黑白稿。"
            : "搜索全部已生成视觉特征的黑白稿。尚无视觉特征的图稿仍可按编号核对。");
        result.put("progressApplyReason", candidates.isEmpty()
            ? (indexUnavailable ? "本地图稿索引暂不可用，可更换照片或用清晰图号搜索。" : "暂未匹配到流水号，可更换照片或用订单图号核对。")
            : "请核对流水号和黑白稿，确认后进入订单生产进度页操作。");
        return result;
    }

    private void addOrders(Map<Long, Map<String, Object>> matches, String design, JsonNode indexed) {
        for (Map<String, Object> order : jdbc.queryForList(ORDERS + "WHERE w.design_no=? ORDER BY w.workorder_id LIMIT 20", design)) {
            if (matches.size() >= 20) break;
            Long id = ((Number) order.get("workorderId")).longValue();
            access.read(id);
            if (indexed != null && belongsTo(indexed, order.get("designNo"))) {
                setArchiveReference(order, indexed);
                order.put("localVisualCandidate", true);
            }
            Map<String,Object> previous=matches.putIfAbsent(id, order);
            if(previous!=null && Boolean.TRUE.equals(order.get("localVisualCandidate"))) {
                previous.put("localVisualCandidate",true);
                if(order.containsKey("archiveReferenceId")) previous.putIfAbsent("archiveReferenceId",order.get("archiveReferenceId"));
            }
        }
    }

    private void addAssociatedReference(Map<String, Object> candidate) {
        Integer available = jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='badge_stage_evidence'", Integer.class);
        if (available == null || available == 0) return;
        List<Long> current = jdbc.queryForList("SELECT e.evidence_id FROM badge_stage_evidence e " +
            "JOIN badge_order_stage s ON s.stage_id=e.stage_id AND s.workorder_id=e.workorder_id " +
            "WHERE e.workorder_id=? AND e.kind='BLACK_WHITE_FULL' AND s.workshop_code_snapshot='FORGEFLOW-N001' " +
            "AND s.stage_status='DONE' AND e.attempt_no=s.attempt_no ORDER BY e.evidence_id DESC LIMIT 1",
            Long.class, candidate.get("workorderId"));
        if (!current.isEmpty()) candidate.put("referenceEvidenceId", current.get(0));
    }

    public Path archiveReference(Long orderId, String assetId) {
        access.read(orderId);
        access.permission("mes:order:artwork:read");
        if (!assetId.matches("[a-f0-9]{64}")) throw new ServiceException("黑白稿不存在", 404);
        List<String> designs = jdbc.queryForList("SELECT design_no FROM pro_workorder WHERE workorder_id=?", String.class, orderId);
        JsonNode item = index("lookup", "assetId", assetId).path("item");
        if (designs.isEmpty() || !belongsTo(item, designs.get(0))) throw new ServiceException("未找到此订单对应的索引黑白稿", 404);
        if (previewRoot.isEmpty()) throw new ServiceException("黑白稿预览未配置", 503);
        JsonNode answer = index("preview", "assetId", assetId);
        try {
            Path path = Paths.get(answer.path("previewPath").asText()).toRealPath();
            if (!path.startsWith(Paths.get(previewRoot).toRealPath()) || !Files.isRegularFile(path) || Files.size(path) > MAX_IMAGE_SIZE) {
                throw new ServiceException("黑白稿预览不可用", 404);
            }
            return path;
        } catch (IOException ex) { throw new ServiceException("黑白稿预览不可用", 404); }
    }

    public List<Map<String, String>> archiveReferences(Long orderId) {
        access.read(orderId);
        access.permission("mes:order:artwork:read");
        List<String> designs = jdbc.queryForList("SELECT design_no FROM pro_workorder WHERE workorder_id=?", String.class, orderId);
        List<Map<String, String>> result = new ArrayList<>();
        if (designs.isEmpty() || designs.get(0) == null || designs.get(0).trim().isEmpty()) return result;
        for (JsonNode item : index("search", "query", designs.get(0)).path("items")) {
            String id = item.path("assetId").asText();
            if (belongsTo(item, designs.get(0)) && id.matches("[a-f0-9]{64}")) {
                Map<String, String> reference = new LinkedHashMap<>();
                reference.put("assetId", id);
                reference.put("name", item.path("name").asText());
                result.add(reference);
            }
        }
        return result;
    }

    public Map<String, Object> operation(String operationId) {
        access.permission("mes:pro:workorder:list");
        access.permission("mes:order:artwork:upload");
        String op = BadgeOrderFlowService.normalizeOperation(operationId);
        Long user = SecurityUtils.getUserId();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT workorder_id,action_name,result_version,scope_stage_id " +
            "FROM badge_order_flow_operation WHERE actor_user_id=? AND operation_id IN (?,?) ORDER BY created_at DESC",
            user, operationKey(op + ":receive"), operationKey(op + ":complete"));
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("status", "UNKNOWN");
        response.put("message", "暂无可确认的旧报工回执，旧照片仍可保留核对。");
        if (rows.isEmpty()) {
            Integer attachments = jdbc.queryForObject("SELECT COUNT(*) FROM pro_workorder_artwork " +
                "WHERE uploaded_by=? AND upload_operation_id=? AND caption='进度识别照片'", Integer.class, user, op);
            if (attachments != null && attachments > 0) {
                response.put("status", "PARTIAL");
                response.put("message", "旧请求已保存照片，未查到工序完工回执，请在订单进度中核对。");
            }
            return response;
        }
        Map<String, Object> row = rows.get(0);
        for (Map<String, Object> event : rows) if ("COMPLETE".equals(event.get("action_name"))) row = event;
        long orderId = ((Number) row.get("workorder_id")).longValue();
        access.read(orderId);
        boolean complete = "COMPLETE".equals(row.get("action_name"));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("order", jdbc.queryForMap(ORDERS + "WHERE w.workorder_id=?", orderId));
        result.put("progressApplied", complete);
        result.put("progressReceipt", row);
        response.put("status", complete ? "SUCCESS" : "PARTIAL");
        response.put("result", result);
        response.put("message", complete ? "查到旧照片的工序完工回执。" : "旧请求已接收工序，请在订单进度中核对。");
        return response;
    }

    static String normalizeSearchScope(String scope) {
        if (scope == null || scope.trim().isEmpty() || "ALL".equalsIgnoreCase(scope.trim())) return "ALL";
        if ("RECENT".equalsIgnoreCase(scope.trim())) return "RECENT";
        throw new ServiceException("搜索范围无效，请选择近10天或全部图稿", 400);
    }

    static Map<String, Object> indexRequest(String action, String key, String value, boolean recent) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("action", action);
        request.put(key, value);
        if ("shortlist".equals(action) || "search".equals(action)) {
            request.put("blackWhiteOnly", true);
        }
        if ("shortlist".equals(action)) {
            request.put("orderCandidates", true);
            if (recent) request.put("recent", true);
        }
        return request;
    }

    private JsonNode index(String action, String key, String value) {
        return index(action, key, value, false);
    }

    private JsonNode index(String action, String key, String value, boolean recent) {
        if (python.isEmpty() || script.isEmpty() || config.isEmpty()) throw new ServiceException("本地图稿索引未配置", 503);
        if (!indexSlots.tryAcquire()) throw new ServiceException("本地图稿索引正在处理其他请求", 429);
        Path input = null, output = null;
        Process process = null;
        try {
            input = Files.createTempFile("forgeflow-image-index-", ".json");
            output = Files.createTempFile("forgeflow-image-index-", ".result");
            Map<String, Object> request = indexRequest(action, key, value, recent);
            json.writeValue(input.toFile(), request);
            process = new ProcessBuilder(python, "-X", "utf8", script, "--config", config)
                .redirectInput(input.toFile()).redirectOutput(output.toFile()).redirectErrorStream(true).start();
            if (!process.waitFor(60, TimeUnit.SECONDS) || process.exitValue() != 0 || Files.size(output) > 2 * 1024 * 1024) {
                throw new ServiceException("本地图稿索引暂不可用", 503);
            }
            JsonNode answer = json.readTree(output.toFile());
            if (answer == null || !answer.path("ok").asBoolean()) throw new ServiceException("本地图稿索引结果不可用", 503);
            return answer;
        } catch (IOException ex) { throw new ServiceException("本地图稿索引暂不可用", 503); }
        catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new ServiceException("本地图稿索引已中断", 503); }
        finally {
            if (process != null && process.isAlive()) process.destroyForcibly();
            removeTemporary(input);
            removeTemporary(output);
            indexSlots.release();
        }
    }

    private static boolean isBlackWhite(JsonNode item) {
        return BLACK_WHITE_ARCHIVE.equals(item.path("rootId").asText()) && item.path("raster").asBoolean();
    }

    private static boolean belongsTo(JsonNode item, Object design) {
        if (!isBlackWhite(item) || design == null) return false;
        for (JsonNode code : item.path("designNos")) if (code.asText().equalsIgnoreCase(design.toString())) return true;
        return false;
    }

    private static void setArchiveReference(Map<String, Object> candidate, JsonNode item) {
        String id = item.path("assetId").asText();
        if (id.matches("[a-f0-9]{64}")) candidate.put("archiveReferenceId", id);
    }

    private static String operationKey(String value) {
        return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8)).toString();
    }

    private static byte[] imageBytes(MultipartFile file) {
        if (file == null || file.isEmpty()) throw new ServiceException("请选择模具照片", 400);
        if (file.getSize() > MAX_IMAGE_SIZE) throw new ServiceException("图片不能超过10 MB", 413);
        try {
            byte[] bytes = file.getBytes();
            boolean jpeg = bytes.length > 3 && (bytes[0] & 255) == 255 && (bytes[1] & 255) == 216 && (bytes[2] & 255) == 255;
            boolean png = bytes.length > 8 && Arrays.equals(Arrays.copyOf(bytes, 8), new byte[]{(byte)137,80,78,71,13,10,26,10});
            if (!jpeg && !png) throw new ServiceException("仅支持PNG或JPEG照片", 415);
            return bytes;
        } catch (IOException ex) { throw new ServiceException("照片读取失败", 400); }
    }

    private static void removeTemporary(Path file) {
        if (file != null) try { Files.deleteIfExists(file); } catch (IOException ignored) { }
    }
}
