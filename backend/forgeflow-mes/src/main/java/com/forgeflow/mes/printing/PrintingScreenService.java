package com.forgeflow.mes.printing;

import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;
import org.springframework.core.env.Environment;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class PrintingScreenService {
    private static final long MAX_FILE_BYTES = 64L * 1024 * 1024;
    private static final int PAGE_SIZE = 25;
    private static final String DISPLAY = "SELECT s.screen_id AS id,s.original_name AS name,s.version_no AS `version`,"
        + "(s.preview_kind<>'ORIGINAL') AS previewable,s.page_count AS pages,s.design_no AS designNo,"
        + "s.color_key AS colorKey,s.active ";
    private static final String FROM_LINKS = " FROM mes_print_task_screen l JOIN mes_print_screen s ON s.screen_id=l.screen_id";
    private static final String CACHE_PREVIEW_REVISION = "2";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final ReentrantLock indexing = new ReentrantLock();
    private final Semaphore decoding = new Semaphore(2);
    private final String configuredRoot;
    private final String configuredCache;

    public PrintingScreenService(JdbcTemplate jdbc, PlatformTransactionManager manager, Environment environment) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(manager);
        this.configuredRoot = environment.getProperty("forgeflow.printing.screen-root", "").trim();
        this.configuredCache = environment.getProperty("forgeflow.printing.screen-cache", "").trim();
    }

    public Map<String,Object> refresh() {
        if (!indexing.tryLock()) throw error("网版索引正在更新，请稍后重试", 409);
        try {
            return scan(sourceRoot(), cacheRoot());
        } catch (IOException | UncheckedIOException ex) {
            throw error("读取网版目录失败，请检查目录和权限", 503);
        } finally {
            indexing.unlock();
        }
    }

    private Map<String,Object> scan(Path root, Path cache) throws IOException {
        String rootKey = rootKey(root);
        Map<String,Map<String,Object>> active = new HashMap<>();
        for (Map<String,Object> row : jdbc.queryForList(
                "SELECT screen_id,path_key,sha256,size_bytes,modified_millis FROM mes_print_screen WHERE root_key=? AND active=1",
                rootKey)) {
            active.put((String) row.get("path_key"), row);
        }
        int discovered = 0;
        int updated = 0;
        int unchanged = 0;
        int unreadable = 0;
        int exactTitles = 0;
        try (Stream<Path> paths = Files.find(root, 12, (p, a) -> a.isRegularFile()
                && PrintingScreenPreview.supported(PrintingScreenPreview.extension(p.getFileName().toString())))) {
            Iterator<Path> iterator = paths.iterator();
            while (iterator.hasNext()) {
                Path path = iterator.next();
                Path relative = root.relativize(path);
                String relativeName = relative.toString();
                String name = path.getFileName().toString();
                String pathKey = PrintingData.sha256(rootKey + "/" + relativeName);
                Map<String,Object> old = active.remove(pathKey);
                discovered++;
                if (name.length() > 255 || relativeName.length() > 1024) {
                    unreadable++;
                    continue;
                }
                try {
                    Path source = checkedSource(root, relativeName);
                    BasicFileAttributes before = attributes(source);
                    if (old != null && number(old, "size_bytes") == before.size()
                            && number(old, "modified_millis") == before.lastModifiedTime().toMillis()) {
                        unchanged++;
                        continue;
                    }
                    String digest = hashFile(source);
                    PrintingScreenPreview.Metadata metadata =
                        old != null && digest.equals(old.get("sha256")) ? null : PrintingScreenPreview.inspect(source, name, cache);
                    BasicFileAttributes after = attributes(checkedSource(root, relativeName));
                    if (after.size() != before.size() || !after.lastModifiedTime().equals(before.lastModifiedTime())) {
                        unreadable++;
                        continue;
                    }
                    if (metadata == null) {
                        jdbc.update("UPDATE mes_print_screen SET size_bytes=?,modified_millis=? WHERE screen_id=?",
                            after.size(), after.lastModifiedTime().toMillis(), old.get("screen_id"));
                    } else {
                        saveVersion(rootKey, pathKey, relativeName, name, digest, after, metadata);
                        if (metadata.title != null) exactTitles++;
                    }
                    updated++;
                } catch (IOException ex) {
                    unreadable++;
                }
            }
        }

        List<Object[]> retired = new ArrayList<>();
        for (Map<String,Object> old : active.values()) retired.add(new Object[]{old.get("screen_id")});
        if (!retired.isEmpty()) {
            jdbc.batchUpdate("UPDATE mes_print_screen SET active=0 WHERE screen_id=? AND active=1", retired);
        }

        Map<String,Object> result = new LinkedHashMap<>();
        result.put("scanned", discovered);
        result.put("updated", updated);
        result.put("unchanged", unchanged);
        result.put("retired", retired.size());
        result.put("unreadable", unreadable);
        result.put("exactTitles", exactTitles);
        result.put("autoLinked", linkMissing(rootKey));
        return result;
    }

    private void saveVersion(String rootKey, String pathKey, String relativeName, String name, String digest,
                             BasicFileAttributes attrs, PrintingScreenPreview.Metadata metadata) {
        transactions.execute(status -> {
            jdbc.update("UPDATE mes_print_screen SET active=0 WHERE live_path=?", pathKey);
            int existing = jdbc.update("UPDATE mes_print_screen SET active=1,size_bytes=?,modified_millis=? "
                    + "WHERE path_key=? AND sha256=?",
                attrs.size(), attrs.lastModifiedTime().toMillis(), pathKey, digest);
            if (existing == 0) {
                int next = jdbc.queryForObject(
                    "SELECT COALESCE(MAX(version_no),0)+1 FROM mes_print_screen WHERE path_key=?", Integer.class, pathKey);
                jdbc.update("INSERT INTO mes_print_screen(root_key,path_key,relative_path,original_name,sha256,"
                        + "version_no,size_bytes,modified_millis,preview_kind,page_count,design_no,color_key) "
                        + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
                    rootKey, pathKey, relativeName, name, digest, next, attrs.size(), attrs.lastModifiedTime().toMillis(),
                    metadata.kind, metadata.pages, metadata.title == null ? null : metadata.title.designNo,
                    metadata.title == null ? null : metadata.title.colorKey);
            }
            return null;
        });
    }

    public List<Map<String,Object>> list(long taskId) {
        return jdbc.queryForList(DISPLAY + ",l.linked_at AS linkedAt" + FROM_LINKS
            + " WHERE l.task_id=? ORDER BY s.active DESC,l.linked_at DESC,s.version_no DESC,s.screen_id DESC", taskId);
    }

    Map<String, Map<String, Object>> activeReferenceScreens(Set<String> hashes) {
        Map<String, Map<String, Object>> files = new HashMap<>();
        if (hashes.isEmpty()) return files;
        final String key;
        try { key = rootKey(sourceRoot()); }
        catch (IOException ex) { throw error("网版目录暂不可用", 503); }
        List<String> digests = new ArrayList<>(hashes);
        for (int start = 0; start < digests.size(); start += 150) {
            List<String> batch = digests.subList(start, Math.min(digests.size(), start + 150));
            List<Object> args = new ArrayList<>();
            args.add(key); args.addAll(batch);
            String marks = String.join(",", java.util.Collections.nCopies(batch.size(), "?"));
            for (Map<String, Object> file : jdbc.queryForList(DISPLAY + ",s.relative_path AS relativePath,s.sha256"
                    + " FROM mes_print_screen s WHERE s.root_key=? AND s.active=1 AND s.sha256 IN (" + marks + ")", args.toArray())) {
                files.put(PrintingReferenceService.screenKey((String) file.get("relativePath"), (String) file.get("sha256")), file);
            }
        }
        return files;
    }

    public Map<String,Object> candidates(String search, int page) {
        return candidates(search, page, java.util.Collections.emptyMap());
    }

    Map<String,Object> candidates(String search, int page, Map<Long, Map<String, Object>> hints) {
        if (page < 1 || page > 10000 || (search != null && search.length() > 128)) {
            throw error("网版查询参数无效", 400);
        }
        String clean = search == null ? "" : search.trim();
        String term = PrintingData.like(clean);
        String designTerm = PrintingData.like(clean.toUpperCase(Locale.ROOT));
        String colorTerm = PrintingData.like(PrintingData.colorKey(clean));
        String rootKey;
        try {
            rootKey = rootKey(sourceRoot());
        } catch (IOException ex) {
            throw error("网版目录暂不可用", 503);
        }
        List<Object> args = new ArrayList<>(java.util.Arrays.asList(rootKey, term, designTerm, colorTerm));
        String where = " FROM mes_print_screen s WHERE s.root_key=? AND s.active=1"
            + " AND (s.relative_path LIKE ? ESCAPE '!' OR s.design_no LIKE ? ESCAPE '!' OR s.color_key LIKE ? ESCAPE '!'";
        if (!hints.isEmpty()) {
            where += " OR s.screen_id IN (" + String.join(",", java.util.Collections.nCopies(hints.size(), "?")) + ")";
            args.addAll(hints.keySet());
        }
        where += ")";
        long total = jdbc.queryForObject("SELECT COUNT(*)" + where, Long.class, args.toArray());
        args.add(PAGE_SIZE); args.add((page - 1) * PAGE_SIZE);
        List<Map<String,Object>> rows = jdbc.queryForList(DISPLAY + where
            + " ORDER BY s.original_name,s.screen_id LIMIT ? OFFSET ?", args.toArray());
        for (Map<String, Object> file : rows) {
            Map<String, Object> hint = hints.get(PrintingData.id(file, "id"));
            if (hint == null) continue;
            file.put("raw", hint.get("raw")); file.put("labelPage", hint.get("page"));
            file.put("labelColorRaw", hint.get("colorRaw")); file.put("labelDesignNo", hint.get("designNo"));
        }
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("rows", rows);
        result.put("total", total);
        result.put("page", page);
        result.put("pageSize", PAGE_SIZE);
        return result;
    }

    public void link(long taskId, long screenId) {
        if (jdbc.queryForObject("SELECT COUNT(*) FROM mes_print_task WHERE task_id=?", Long.class, taskId) == 0) {
            throw error("印刷任务不存在", 404);
        }
        linkScreen(taskId, candidate(screenId), SecurityUtils.getUserId());
    }

    public void autoLink(long taskId, String designNo, String colorKey) {
        if (configuredRoot.isEmpty() || configuredCache.isEmpty() || designNo == null || colorKey == null) return;
        try {
            matchAndLink(rootKey(sourceRoot()), taskId, designNo, colorKey);
        } catch (IOException | ServiceException ignored) {
            // An unavailable or changed original leaves the task visible as missing a screen.
        }
    }

    private int linkMissing(String rootKey) {
        int linked = 0;
        List<Map<String,Object>> tasks = jdbc.queryForList(
            "SELECT DISTINCT t.task_id,a.design_no,t.color_key FROM mes_print_task t "
            + "JOIN mes_print_assignment a ON a.assignment_id=t.assignment_id "
            + "JOIN mes_print_screen s ON s.design_no=BINARY UPPER(TRIM(a.design_no)) AND s.color_key=BINARY t.color_key "
            + "WHERE s.root_key=? AND s.active=1 AND NOT EXISTS "
            + "(SELECT 1 FROM mes_print_task_screen l WHERE l.task_id=t.task_id)",
            rootKey);
        for (Map<String,Object> task : tasks) {
            try {
                if (matchAndLink(rootKey, number(task, "task_id"), (String) task.get("design_no"),
                    (String) task.get("color_key"))) linked++;
            } catch (ServiceException ignored) {
                // A version that changed while scanning remains unresolved.
            }
        }
        return linked;
    }

    private boolean matchAndLink(String rootKey, long taskId, String designNo, String colorKey) {
        List<Map<String,Object>> matches = jdbc.queryForList(
            "SELECT s.* FROM mes_print_screen s WHERE s.root_key=? AND s.active=1 AND s.design_no=? "
            + "AND s.color_key=? AND NOT EXISTS(SELECT 1 FROM mes_print_task_screen l WHERE l.task_id=?) LIMIT 2",
            rootKey, designNo.trim().toUpperCase(Locale.ROOT), colorKey, taskId);
        return matches.size() == 1 && linkScreen(taskId, matches.get(0), null);
    }

    private boolean linkScreen(long taskId, Map<String,Object> row, Long userId) {
        try {
            snapshot(row, cacheRoot());
        } catch (IOException ex) {
            throw error("网版原件不可用或已变化，请重新建立索引", 409);
        }
        int inserted = jdbc.update("INSERT INTO mes_print_task_screen(task_id,screen_id,linked_by) VALUES(?,?,?) "
            + "ON DUPLICATE KEY UPDATE linked_at=linked_at", taskId, row.get("screen_id"), userId);
        return inserted == 1;
    }

    public ResponseEntity<Resource> preview(long taskId, long screenId) {
        return preview(taskId, screenId, 1, false);
    }

    public ResponseEntity<Resource> preview(long taskId, long screenId, int page, boolean original) {
        Map<String,Object> row = requireOne(jdbc.queryForList("SELECT s.*" + FROM_LINKS
            + " WHERE l.task_id=? AND l.screen_id=?", taskId, screenId));
        return content(row, page, original, true);
    }

    public ResponseEntity<Resource> candidatePreview(long screenId, int page, boolean original) {
        return content(candidate(screenId), page, original, false);
    }

    private Map<String,Object> candidate(long screenId) {
        try {
            return requireOne(jdbc.queryForList("SELECT * FROM mes_print_screen WHERE screen_id=? AND root_key=? AND active=1",
                screenId, rootKey(sourceRoot())));
        } catch (IOException ex) {
            throw error("网版目录暂不可用", 503);
        }
    }

    private ResponseEntity<Resource> content(Map<String,Object> row, int page, boolean original, boolean linked) {
        String name = (String) row.get("original_name");
        String kind = (String) row.get("preview_kind");
        if (!original && "ORIGINAL".equals(kind)) throw error("此格式无法在线预览，请查看原件", 415);
        if (!original && (page < 1 || page > number(row, "page_count"))) throw error("网版页码无效", 400);

        try {
            Path cache = cacheRoot();
            Path result;
            ContentDisposition disposition;
            if (original) {
                result = snapshot(row, cache);
                disposition = ContentDisposition.builder("attachment").filename(name, StandardCharsets.UTF_8).build();
            } else {
                result = cachedPreview(row, page, linked, cache);
                disposition = ContentDisposition.inline().build();
            }
            Resource resource = new FileSystemResource(result);
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Disposition", disposition.toString())
                .contentType(original ? MediaType.APPLICATION_OCTET_STREAM : MediaType.IMAGE_PNG)
                .contentLength(Files.size(result)).body(resource);
        } catch (IOException ex) {
            throw error("网版文件暂不可用，请检查原件和预览缓存", 503);
        }
    }

    private Path cachedPreview(Map<String,Object> row, int page, boolean linked, Path cache) throws IOException {
        String digest = screenDigest(row);
        Path result = cache.resolve(digest + "-p" + page + "-v" + CACHE_PREVIEW_REVISION + ".png");
        if (Files.isRegularFile(result, LinkOption.NOFOLLOW_LINKS)) return result;
        if (!decoding.tryAcquire()) throw error("网版正在生成预览，请稍后重试", 503);
        Path temporary = null;
        Path temporarySource = null;
        try {
            if (Files.isRegularFile(result, LinkOption.NOFOLLOW_LINKS)) return result;
            Path source = cache.resolve(digest + ".source");
            if (linked || Files.exists(source, LinkOption.NOFOLLOW_LINKS)) {
                source = snapshot(row, cache);
            } else {
                temporarySource = Files.createTempFile(cache, ".preview-source-", ".part");
                verifiedCopy(row, temporarySource);
                source = temporarySource;
            }
            temporary = Files.createTempFile(cache, ".preview-", ".png");
            PrintingScreenPreview.render(source, (String) row.get("preview_kind"), page, temporary);
            Files.move(temporary, result, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            return result;
        } catch (RuntimeException ex) {
            if (ex instanceof ServiceException) throw ex;
            throw new IOException("Unable to render indexed screen", ex);
        } finally {
            try {
                if (temporary != null) Files.deleteIfExists(temporary);
                if (temporarySource != null) Files.deleteIfExists(temporarySource);
            } finally {
                decoding.release();
            }
        }
    }

    private Path snapshot(Map<String,Object> row, Path cache) throws IOException {
        String digest = screenDigest(row);
        Path target = cache.resolve(digest + ".source");
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            attributes(target);
            if (!digest.equals(hashFile(target))) throw new IOException("Snapshot integrity failure");
            return target;
        }
        Path temporary = Files.createTempFile(cache, ".screen-", ".part");
        try {
            verifiedCopy(row, temporary);
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            return target;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private void verifiedCopy(Map<String,Object> row, Path target) throws IOException {
        Path root = sourceRoot();
        if (!rootKey(root).equals(row.get("root_key"))) throw new IOException("Source root has changed");
        Path input = checkedSource(root, (String) row.get("relative_path"));
        attributes(input);
        byte[] buffer = new byte[64 * 1024];
        MessageDigest digest = sha256();
        long count = 0;
        try (InputStream stream = new DigestInputStream(Files.newInputStream(input, LinkOption.NOFOLLOW_LINKS), digest);
             OutputStream output = Files.newOutputStream(target)) {
            int read;
            while ((read = stream.read(buffer)) != -1) {
                count += read;
                if (count > MAX_FILE_BYTES) throw new IOException("Original exceeds screen size limit");
                output.write(buffer, 0, read);
            }
        }
        if (count != number(row, "size_bytes") || !hex(digest.digest()).equals(screenDigest(row))) {
            throw new IOException("Original changed since indexing");
        }
    }

    private Path sourceRoot() throws IOException {
        if (configuredRoot.isEmpty()) throw new IOException("Missing source configuration");
        Path root = Paths.get(configuredRoot).toRealPath();
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Source folder unavailable");
        return root;
    }

    private Path cacheRoot() throws IOException {
        if (configuredCache.isEmpty()) throw new IOException("Missing cache configuration");
        Path cache = Paths.get(configuredCache).toAbsolutePath().normalize();
        Path cursor = cache;
        while (cursor != null) {
            if (Files.exists(cursor, LinkOption.NOFOLLOW_LINKS) && !cursor.toRealPath().equals(cursor)) {
                throw new IOException("Cache path traverses a filesystem redirect");
            }
            cursor = cursor.getParent();
        }
        if (!configuredRoot.isEmpty()) {
            Path source = Paths.get(configuredRoot).toAbsolutePath().normalize();
            if (cache.startsWith(source) || Files.exists(source) && cache.startsWith(source.toRealPath())) {
                throw new IOException("Preview cache must be outside the source directory");
            }
        }
        Files.createDirectories(cache);
        return cache;
    }

    private static Path checkedSource(Path root, String relativeName) throws IOException {
        Path relative = Paths.get(relativeName);
        Path resolved = root.resolve(relative).normalize();
        if (relative.isAbsolute() || !resolved.startsWith(root)
                || !Files.isRegularFile(resolved, LinkOption.NOFOLLOW_LINKS) || !resolved.toRealPath().startsWith(root)) {
            throw new IOException("Source is outside indexed root");
        }
        return resolved.toRealPath();
    }

    private static BasicFileAttributes attributes(Path file) throws IOException {
        BasicFileAttributes attrs = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attrs.isRegularFile() || attrs.size() <= 0 || attrs.size() > MAX_FILE_BYTES) {
            throw new IOException("Unsupported file size or type");
        }
        return attrs;
    }

    private static String rootKey(Path root) {
        return PrintingData.sha256(root.toString());
    }

    private static String screenDigest(Map<String,Object> row) throws IOException {
        String value = (String) row.get("sha256");
        if (value == null || !value.matches("[0-9a-f]{64}")) throw new IOException("Invalid indexed digest");
        return value;
    }

    private static String hashFile(Path file) throws IOException {
        MessageDigest digest = sha256();
        byte[] buffer = new byte[64 * 1024];
        long count = 0;
        try (InputStream stream = new DigestInputStream(Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS), digest)) {
            int read;
            while ((read = stream.read(buffer)) != -1) {
                count += read;
                if (count > MAX_FILE_BYTES) throw new IOException("Source exceeds screen size limit");
            }
        }
        return hex(digest.digest());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String hex(byte[] data) {
        char[] symbols = "0123456789abcdef".toCharArray();
        char[] result = new char[data.length * 2];
        for (int index = 0; index < data.length; index++) {
            int value = data[index] & 0xFF;
            result[index * 2] = symbols[value >>> 4];
            result[index * 2 + 1] = symbols[value & 15];
        }
        return new String(result);
    }

    private static long number(Map<String,Object> row, String key) {
        return ((Number) row.get(key)).longValue();
    }

    private static Map<String,Object> requireOne(List<Map<String,Object>> rows) {
        if (rows.isEmpty()) throw error("未找到该网版文件", 404);
        return rows.get(0);
    }

    private static ServiceException error(String message, int code) {
        return new ServiceException(message, code);
    }
}
