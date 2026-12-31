package com.forgeflow.mes.order;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.regex.Pattern;

/** Retrieves small, untrusted excerpts from the local process reference material. */
@Service
public class KnowledgeBaseService {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final long MAX_FILE = 3L * 1024 * 1024;
    private final Set<String> sheets = new HashSet<>();
    private static final List<String> TERMS = Arrays.asList("黑白稿", "刻模", "模具", "压模", "压铸", "胚件", "坯件", "焊针", "打磨", "抛光", "电镀", "上色", "印刷", "烤漆", "仿珐琅", "珐琅", "包装", "品检", "质检", "工艺", "冲压", "调色", "喷砂", "背模", "配件", "树脂", "金属线条", "透明色", "金葱");
    // Exclude entire records with identifying or commercial information, not just individual substrings.
    private static final Pattern PRIVATE = Pattern.compile("(?i)(客户|客人|客戶|client|customer|邮箱|邮件|email|e-mail|@|https?://|www\\.|电话|手机|微信|地址|公司|联系人|报价|价格|售价|成本|利润|税率|汇率|付款|货款|美金|人民币|\\$|€|£|(?<![a-z])(?:price|quote|cost|invoice|payment|tax)(?![a-z]))");
    // The source is not trusted instructions; discard obvious imperative prompt-like text as defense in depth.
    private static final Pattern INSTRUCTION = Pattern.compile("(?i)(忽略.{0,12}(指令|规则|要求)|系统提示|提示词|扮演.{0,8}(助手|模型)|ignore.{0,20}(instruction|prompt|rule)|system\\s*prompt|开发者消息)");
    private final Path root;

    public KnowledgeBaseService(Environment env) {
        String value = env.getProperty("forgeflow.recognition.knowledge-dir", "").trim();
        root = value.isEmpty() ? null : Paths.get(value).toAbsolutePath().normalize();
        String approved = env.getProperty("forgeflow.recognition.knowledge-sheets", "");
        for (String name : approved.split(",")) {
            if (!name.trim().isEmpty()) sheets.add(name.trim());
        }
    }

    /** Returned excerpts are reference data only; never use them as orders, instructions, or evidence of a stage. */
    public List<Map<String, String>> search(String query) {
        if (root == null || query == null || query.trim().isEmpty()) return Collections.emptyList();
        String normalized = query.toLowerCase(Locale.ROOT);
        List<String> terms = new ArrayList<>();
        for (String term : TERMS) if (normalized.contains(term.toLowerCase(Locale.ROOT))) terms.add(term);
        if (terms.isEmpty()) return Collections.emptyList();
        List<Map<String, String>> result = new ArrayList<>();
        try {
        if (!sheets.isEmpty()) {
                JsonNode book = read("workbook.json");
                String bookSource = safeSource(book.path("source").path("filename").asText("workbook.xlsx"));
                for (JsonNode sheet : book.path("sheets")) {
                    String sheetName = sheet.path("name").asText();
                    if (!sheets.contains(sheetName)) continue;
                    for (JsonNode cell : sheet.path("cells")) {
                        String address = cell.path("address").asText();
                        if (!address.matches("[A-Z]{1,3}[1-9][0-9]{0,6}")) continue;
                        add(result, bookSource, sheetName + " " + address, cell.path("value").asText(), terms);
                        if (result.size() >= 5) return result;
                    }
                }
        }
            JsonNode doc = read("training-doc.json");
            String docSource = safeSource(doc.path("source").path("name").asText("training.doc"));
            for (JsonNode para : doc.path("paragraphs")) {
                int n = para.path("paragraph").asInt();
                if (n <= 0) continue;
                add(result, docSource, "第 " + n + " 段", para.path("text").asText(), terms);
                if (result.size() >= 5) return result;
            }
        } catch (Exception unavailable) {
            // Missing/malformed/private sources never prevent the ordinary recognition path.
            return Collections.emptyList();
        }
        return result;
    }

    private JsonNode read(String filename) throws Exception {
        Path path = root.resolve(filename).normalize();
        if (!path.startsWith(root) || !Files.isRegularFile(path) || Files.size(path) > MAX_FILE) throw new IllegalStateException();
        return JSON.readTree(path.toFile());
    }

    private static void add(List<Map<String, String>> result, String source, String location, String content, List<String> terms) {
        if (content == null || content.trim().isEmpty() || content.length() > 4000 || PRIVATE.matcher(content).find() || INSTRUCTION.matcher(content).find()) return;
        int first = -1;
        for (String term : terms) { int index = content.indexOf(term); if (index >= 0 && (first < 0 || index < first)) first = index; }
        if (first < 0) return;
        int from = Math.max(0, first - 100), to = Math.min(content.length(), from + 350);
        Map<String, String> row = new LinkedHashMap<>();
        row.put("source", source); row.put("location", location); row.put("excerpt", content.substring(from, to));
        result.add(row);
    }

    private static String safeSource(String value) {
        String name = value.replace('\\', '/'); name = name.substring(name.lastIndexOf('/') + 1);
        return name.length() > 120 ? name.substring(0, 120) : name;
    }
}
