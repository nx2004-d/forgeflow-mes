package com.forgeflow.mes.printing;

import static org.junit.Assert.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.common.exception.ServiceException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.mock.env.MockEnvironment;

public class PrintingReferenceServiceTest {
    private static final String DIGEST = String.join("", Collections.nCopies(64, "a"));
    private static final String FILE = "2026/DEMO250629-1-OperatorA.ai";
    @Rule public TemporaryFolder storage = new TemporaryFolder();

    @Test public void filtersThePdfPersonAndListsSeparateLabelsOnTheSameSheet() throws Exception {
        PrintingReferenceService service = service();
        Map<String, Object> result = service.list(5L, "970101n02", 1);
        List<Map<String, Object>> rows = rows(result);
        assertEquals(1, rows.size());
        assertEquals("OperatorA", rows.get(0).get("personName"));
        assertEquals("6.29", rows.get(0).get("sourceDate"));
        assertEquals(1, rows.get(0).get("candidateCount"));
        @SuppressWarnings("unchecked") List<Map<String, Object>> files = (List<Map<String, Object>>) rows.get(0).get("candidates");
        assertEquals(Boolean.TRUE, files.get(0).get("preferred"));
        assertEquals(2, ((List<?>) files.get(0).get("labels")).size());
        assertEquals(Collections.singleton(42L), service.indexHints("970101N02").keySet());
        assertTrue(service.indexHints("970101N03").isEmpty());
    }

    @Test public void previewRequiresTheSameDesignFileAndIndexedPage() throws Exception {
        PrintingReferenceService service = service();
        assertEquals(200, service.preview(1, 42L, 1).getStatusCodeValue());
        assertNotFound(() -> service.preview(1, 999L, 1));
        assertNotFound(() -> service.preview(1, 42L, 2));
        assertNotFound(() -> service.preview(3, 42L, 1));
    }

    private PrintingReferenceService service() throws Exception {
        Path directory = storage.getRoot().toPath();
        String first = "{\"personName\":\"OperatorA\",\"sourceDate\":\"6-29\",\"sourceDateRaw\":\"6.29\",\"designNo\":\"970101N02\"}";
        String second = first.replace("\"OperatorA\"", "\"OperatorB\"");
        String third = second.replace("970101N02", "970101N03");
        Files.write(directory.resolve("dispatch-index.json"), ("{\"schemaVersion\":1,\"sourceName\":\"dispatch.pdf\",\"sourceSha256\":\"" + DIGEST
            + "\",\"rows\":[" + first + "," + second + "," + third + "]}").getBytes(StandardCharsets.UTF_8));
        String label = "{\"designNo\":\"970101N02\",\"page\":1,\"raw\":\"970101N02 - Black\",\"x\":0.1,\"y\":0.2,\"width\":0.3,\"height\":0.1}";
        Files.write(directory.resolve("ai-index.json"), ("{\"schemaVersion\":1,\"files\":[{\"relativePath\":\"" + FILE
            + "\",\"sha256\":\"" + DIGEST + "\",\"labels\":[" + label + "," + label.replace("0.2", "0.5") + "]},"
            + "{\"relativePath\":\"stale.ai\",\"sha256\":\"" + DIGEST + "\",\"labels\":[" + label + "]}]}").getBytes(StandardCharsets.UTF_8));
        JdbcTemplate jdbc = new JdbcTemplate() {
            @Override public List<Map<String, Object>> queryForList(String sql, Object... args) {
                if (Arrays.equals(args, new Object[] {5L})) return Collections.singletonList(Collections.singletonMap("person_name", "OperatorA"));
                throw new AssertionError(sql);
            }
        };
        MockEnvironment env = new MockEnvironment().withProperty("forgeflow.printing.reference-dir", directory.toString());
        PrintingScreenService catalog = new PrintingScreenService(jdbc, new DataSourceTransactionManager(), env) {
            @Override Map<String, Map<String, Object>> activeReferenceScreens(Set<String> hashes) {
                if (!hashes.contains(DIGEST)) return Collections.emptyMap();
                Map<String, Object> file = new HashMap<>();
                file.put("id", 42L); file.put("name", "DEMO250629-1-OperatorA.ai"); file.put("pages", 1); file.put("previewable", true);
                return Collections.singletonMap(PrintingReferenceService.screenKey(FILE, DIGEST), file);
            }
            @Override public ResponseEntity<Resource> candidatePreview(long id, int page, boolean original) {
                assertFalse(original);
                return ResponseEntity.ok(new ByteArrayResource(new byte[]{1}));
            }
        };
        return new PrintingReferenceService(jdbc, catalog, new ObjectMapper(), env);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(Map<String, Object> response) { return (List<Map<String, Object>>) response.get("rows"); }

    private static void assertNotFound(Runnable action) {
        try { action.run(); fail("Expected 404"); }
        catch (ServiceException ex) { assertEquals(Integer.valueOf(404), ex.getCode()); }
    }
}
