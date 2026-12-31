package com.forgeflow.mes.order;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.common.config.ForgeflowConfig;
import com.forgeflow.common.exception.ServiceException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/** Private backup storage for confirmed, separately authenticated printing-photo records. */
@Component
public class PrintingPhotoBackup {
    private static final int MAX_PHOTO = 10 * 1024 * 1024;
    private static final int MAX_MANIFEST = 128 * 1024;
    private static final int MAX_ARCHIVE = MAX_PHOTO + MAX_MANIFEST + 64 * 1024;
    private static final String MANIFEST = "manifest.json";
    private static final Pattern KEY = Pattern.compile("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\\.zip");
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{64}");
    private static final List<String> OTHER_ROOTS = Arrays.asList("forgeflow.profile", "forgeflow.batch.evidence-dir",
        "forgeflow.order.artwork-dir", "forgeflow.printing.screen-root", "forgeflow.printing.screen-cache", "forgeflow.printing.reference-dir");
    private final String configuredRoot;
    private final List<String> protectedRoots = new ArrayList<>();
    private final ObjectMapper json;

    @Autowired
    public PrintingPhotoBackup(Environment environment, ObjectMapper json) {
        this(environment, json, Paths.get(System.getProperty("user.dir")), Paths.get(System.getProperty("java.io.tmpdir")));
    }

    PrintingPhotoBackup(Environment environment, ObjectMapper json, Path appRoot, Path tempRoot) {
        this.json = json;
        configuredRoot = environment.getProperty("forgeflow.printing.photo-backup-dir", "").trim();
        protectedRoots.add(appRoot.toString());
        protectedRoots.add(tempRoot.toString());
        protectedRoots.add(ForgeflowConfig.getProfile());
        for (String property : OTHER_ROOTS) protectedRoots.add(environment.getProperty(property));
    }

    public static final class Receipt {
        public final String key, sha256;

        Receipt(String key, String sha256) {
            this.key = key;
            this.sha256 = sha256;
        }
    }

    public Receipt save(byte[] bytes, String mime, Map<String, Object> manifest) {
        Path temporary = null;
        try {
            String photoName = photoEntry(mime);
            if (bytes == null || bytes.length == 0 || bytes.length > MAX_PHOTO || manifest == null) throw new IOException("invalid backup input");
            String photoSha = OrderFields.sha(bytes);
            if (!photoSha.equals(manifest.get("sha256"))) throw new IOException("original hash mismatch");
            Map<String, Object> snapshot = new LinkedHashMap<>(manifest);
            snapshot.putIfAbsent("sizeBytes", bytes.length);
            snapshot.putIfAbsent("mimeType", mime);
            byte[] jsonBytes = json.writeValueAsBytes(snapshot);
            if (jsonBytes.length > MAX_MANIFEST) throw new IOException("manifest is too large");
            verifyManifest(jsonBytes, mime, photoSha, bytes.length);

            Path directory = root(true);
            String key = UUID.randomUUID().toString() + ".zip";
            Path destination = target(directory, key);
            if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) throw new IOException("backup key already exists");
            temporary = createTemporary(directory);
            try (ZipOutputStream archive = new ZipOutputStream(new BufferedOutputStream(
                    Files.newOutputStream(temporary, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)))) {
                write(archive, photoName, bytes);
                write(archive, MANIFEST, jsonBytes);
            }
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                channel.force(true);
            }
            byte[] saved = archiveBytes(temporary);
            verify(saved, mime, photoSha, bytes.length, jsonBytes);
            String archiveSha = OrderFields.sha(saved);
            noRedirects(destination);
            Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE);
            temporary = null;
            return new Receipt(key, archiveSha);
        } catch (IOException | InvalidPathException ex) {
            throw unavailable("印刷照片备份写入或校验失败，请保留原照片重试");
        } finally {
            if (temporary != null) removeTemporary(temporary);
        }
    }

    public byte[] read(String key, String backupSha256, String mime, String expectedPhotoSha256) {
        try {
            if (!validHash(backupSha256) || !validHash(expectedPhotoSha256)) throw new IOException("invalid backup hash");
            byte[] saved = archiveBytes(target(root(false), key));
            if (!backupSha256.equals(OrderFields.sha(saved))) throw new IOException("archive hash mismatch");
            return verify(saved, mime, expectedPhotoSha256, -1, null);
        } catch (IOException | InvalidPathException ex) {
            throw unavailable("印刷照片备份暂不可用或校验失败");
        }
    }

    /** Removes only an unpublished transaction's randomly keyed backup. Missing files are already clean. */
    public void delete(String key) {
        try {
            Path file = target(root(false), key);
            if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return;
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IOException("backup is not a file");
            Files.deleteIfExists(file);
        } catch (IOException | InvalidPathException ex) {
            throw unavailable("印刷照片备份清理失败");
        }
    }

    private byte[] verify(byte[] archive, String mime, String photoSha, int expectedSize, byte[] expectedManifest) throws IOException {
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(archive))) {
            byte[] photo = readEntry(zip, photoEntry(mime), MAX_PHOTO);
            byte[] manifest = readEntry(zip, MANIFEST, MAX_MANIFEST);
            if (photo.length == 0 || (expectedSize >= 0 && photo.length != expectedSize) || !photoSha.equals(OrderFields.sha(photo))
                    || (expectedManifest != null && !Arrays.equals(expectedManifest, manifest)) || zip.getNextEntry() != null) {
                throw new IOException("backup entries do not match the manifest");
            }
            verifyManifest(manifest, mime, photoSha, photo.length);
            return photo;
        }
    }

    private void verifyManifest(byte[] manifest, String mime, String photoSha, int size) throws IOException {
        JsonNode info = json.readTree(manifest);
        if (info == null || !info.isObject() || !photoSha.equals(info.path("sha256").asText())
                || !mime.equals(info.path("mimeType").asText()) || !info.path("sizeBytes").isIntegralNumber()
                || !info.path("sizeBytes").canConvertToInt() || info.path("sizeBytes").intValue() != size) {
            throw new IOException("backup manifest does not identify the original photo");
        }
    }

    private static void write(ZipOutputStream archive, String name, byte[] value) throws IOException {
        archive.putNextEntry(new ZipEntry(name));
        archive.write(value);
        archive.closeEntry();
    }

    private static byte[] readEntry(ZipInputStream zip, String name, int limit) throws IOException {
        ZipEntry entry = zip.getNextEntry();
        if (entry == null || entry.isDirectory() || !name.equals(entry.getName()) || entry.getSize() > limit) {
            throw new IOException("unexpected backup entry");
        }
        byte[] result = boundedBytes(zip, limit);
        if (entry.getSize() != result.length) throw new IOException("backup entry length mismatch");
        zip.closeEntry();
        return result;
    }

    private static byte[] archiveBytes(Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IOException("backup is not a file");
        try (InputStream input = Files.newInputStream(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            return boundedBytes(input, MAX_ARCHIVE);
        }
    }

    private static byte[] boundedBytes(InputStream input, int limit) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int length;
        while ((length = input.read(buffer)) != -1) {
            if (output.size() + length > limit) throw new IOException("backup file is too large");
            output.write(buffer, 0, length);
        }
        return output.toByteArray();
    }

    private Path root(boolean create) throws IOException {
        if (configuredRoot.isEmpty()) throw unavailable("尚未配置印刷照片私有备份目录");
        Path directory = Paths.get(configuredRoot).normalize();
        if (!directory.isAbsolute() || directory.getParent() == null) throw new IOException("an absolute backup directory is required");
        noRedirects(directory);
        for (String configuredProtected : protectedRoots) {
            if (configuredProtected == null || configuredProtected.trim().isEmpty()) continue;
            Path protectedPath = Paths.get(configuredProtected.trim()).toAbsolutePath().normalize();
            if (overlaps(protectedPath, directory) || overlaps(physicalPath(protectedPath), directory)) {
                throw new IOException("backup cannot overlap protected storage");
            }
        }
        for (Path parent = directory; parent != null; parent = parent.getParent()) {
            if (Files.exists(parent.resolve(".git"), LinkOption.NOFOLLOW_LINKS)) throw new IOException("source checkout cannot contain backups");
        }
        if (create) {
            if (Files.getFileStore(existingAncestor(directory)).supportsFileAttributeView("posix")) {
                Files.createDirectories(directory, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            } else Files.createDirectories(directory);
            noRedirects(directory);
            if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS) || !Files.isWritable(directory)) {
                throw new IOException("backup directory is not writable");
            }
        }
        return directory;
    }

    private static Path target(Path root, String key) throws IOException {
        if (key == null || !KEY.matcher(key).matches()) throw new IOException("invalid backup key");
        Path target = root.resolve(key);
        noRedirects(target);
        return target;
    }

    private static void noRedirects(Path path) throws IOException {
        for (Path current = path; current != null; current = current.getParent()) {
            if (Files.exists(current, LinkOption.NOFOLLOW_LINKS)
                    && (Files.isSymbolicLink(current) || !current.equals(current.toRealPath()))) {
                throw new IOException("redirected backup path");
            }
        }
    }

    private static Path physicalPath(Path path) throws IOException {
        Path parent = existingAncestor(path);
        return parent.toRealPath().resolve(parent.relativize(path));
    }

    private static Path existingAncestor(Path path) {
        Path ancestor = path;
        while (ancestor.getParent() != null && !Files.exists(ancestor, LinkOption.NOFOLLOW_LINKS)) ancestor = ancestor.getParent();
        return ancestor;
    }

    private static boolean overlaps(Path first, Path second) { return first.startsWith(second) || second.startsWith(first); }

    private static Path createTemporary(Path directory) throws IOException {
        if (Files.getFileAttributeView(directory, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS) != null) {
            return Files.createTempFile(directory, ".printing-photo-", ".part",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        }
        return Files.createTempFile(directory, ".printing-photo-", ".part");
    }

    private static void removeTemporary(Path temporary) {
        try {
            noRedirects(temporary);
            Files.deleteIfExists(temporary);
        } catch (IOException ignored) { }
    }

    private static String photoEntry(String mime) throws IOException {
        if ("image/png".equals(mime)) return "photo.png";
        if ("image/jpeg".equals(mime)) return "photo.jpg";
        throw new IOException("unsupported backup photo format");
    }

    private static boolean validHash(String value) { return value != null && SHA.matcher(value).matches(); }

    private static ServiceException unavailable(String message) { return new ServiceException(message,503); }
}
