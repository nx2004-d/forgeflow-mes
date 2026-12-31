package com.forgeflow.mes.order;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.common.exception.ServiceException;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.springframework.mock.env.MockEnvironment;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

public class PrintingPhotoBackupTest {
    private static final byte[] PHOTO = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aEscAAAAASUVORK5CYII=");
    private static final String PHOTO_SHA = OrderFields.sha(PHOTO);
    private static final String PNG = "image/png";
    private final ObjectMapper json = new ObjectMapper();

    @Rule public TemporaryFolder fixture = new TemporaryFolder();

    @Test public void savesExactPhotoAndManifestAndRestoresFromVerifiedZip() throws Exception {
        Path root = sandbox("backup");
        PrintingPhotoBackup store = store(root, new MockEnvironment());
        PrintingPhotoBackup.Receipt receipt = store.save(PHOTO, PNG, manifest());
        Path archive = root.resolve(receipt.key);
        assertTrue(receipt.key.endsWith(".zip"));
        assertEquals(receipt.sha256, OrderFields.sha(Files.readAllBytes(archive)));
        assertNotEquals(PHOTO_SHA, receipt.sha256);
        assertArrayEquals(PHOTO, store.read(receipt.key, receipt.sha256, PNG, PHOTO_SHA));
        try (ZipFile zip = new ZipFile(archive.toFile()); InputStream metadata = zip.getInputStream(zip.getEntry("manifest.json"))) {
            assertEquals(2, zip.size());
            assertEquals(PHOTO.length, zip.getEntry("photo.png").getSize());
            JsonNode manifest = json.readTree(metadata);
            assertEquals(PHOTO_SHA, manifest.get("sha256").asText());
            assertEquals(PHOTO.length, manifest.get("sizeBytes").intValue());
            assertEquals(PNG, manifest.get("mimeType").asText());
            assertEquals("首件图", manifest.get("label").asText());
        }
        try (Stream<Path> children = Files.list(root)) { assertEquals(1L, children.count()); }
        store.delete(receipt.key);
        store.delete(receipt.key);
        assertFalse(Files.exists(archive));
        assertThrows(ServiceException.class, () -> store.read(receipt.key, receipt.sha256, PNG, PHOTO_SHA));
    }

    @Test public void rejectsBadHashWrongMimeTraversalAndUnexpectedArchiveEntry() throws Exception {
        Path root = sandbox("backup");
        PrintingPhotoBackup store = store(root, new MockEnvironment());
        Map<String, Object> wrongManifest = manifest();
        wrongManifest.put("sha256", OrderFields.sha(new byte[]{0}));
        assertThrows(ServiceException.class, () -> store.save(PHOTO, PNG, wrongManifest));
        Map<String, Object> wrongSize = manifest();
        wrongSize.put("sizeBytes", PHOTO.length + 1);
        assertThrows(ServiceException.class, () -> store.save(PHOTO, PNG, wrongSize));
        assertFalse(Files.exists(root));
        assertThrows(ServiceException.class, () -> store.save(PHOTO, "image/svg+xml", manifest()));
        PrintingPhotoBackup.Receipt receipt = store.save(PHOTO, PNG, manifest());
        assertThrows(ServiceException.class, () -> store.read(receipt.key, PHOTO_SHA, PNG, PHOTO_SHA));
        assertThrows(ServiceException.class, () -> store.read(receipt.key, receipt.sha256, "image/jpeg", PHOTO_SHA));
        assertThrows(ServiceException.class, () -> store.read(receipt.key, receipt.sha256, PNG, receipt.sha256));
        assertThrows(ServiceException.class, () -> store.read("../" + receipt.key, receipt.sha256, PNG, PHOTO_SHA));
        assertThrows(ServiceException.class, () -> store.delete("../" + receipt.key));
        Path archive = root.resolve(receipt.key);
        Map<String, Object> manifest = manifest();
        manifest.put("sizeBytes", PHOTO.length);
        manifest.put("mimeType", PNG);
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            zipEntry(zip, "photo.png", PHOTO);
            zipEntry(zip, "manifest.json", json.writeValueAsBytes(manifest));
            zipEntry(zip, "extra.txt", new byte[]{0});
        }
        String changedArchiveSha = OrderFields.sha(Files.readAllBytes(archive));
        assertThrows(ServiceException.class, () -> store.read(receipt.key, receipt.sha256, PNG, PHOTO_SHA));
        assertThrows(ServiceException.class, () -> store.read(receipt.key, changedArchiveSha, PNG, PHOTO_SHA));
    }

    @Test public void storesJpegBytesUnderTheJpegEntryName() throws Exception {
        byte[] bytes;
        try (ByteArrayOutputStream image = new ByteArrayOutputStream()) {
            assertTrue(ImageIO.write(new BufferedImage(3, 2, BufferedImage.TYPE_INT_RGB), "jpg", image));
            bytes = image.toByteArray();
        }
        String sha = OrderFields.sha(bytes);
        Map<String, Object> manifest = manifest();
        manifest.put("sha256", sha);
        Path root = sandbox("backup");
        PrintingPhotoBackup store = store(root, new MockEnvironment());
        PrintingPhotoBackup.Receipt receipt = store.save(bytes, "image/jpeg", manifest);
        try (ZipFile archive = new ZipFile(root.resolve(receipt.key).toFile())) {
            assertNotNull(archive.getEntry("photo.jpg"));
            assertNull(archive.getEntry("photo.png"));
        }
        assertArrayEquals(bytes, store.read(receipt.key, receipt.sha256, "image/jpeg", sha));
    }

    @Test public void disabledOrOverlappingRootsFailBeforeCreatingAnyBackup() {
        PrintingPhotoBackup disabled = new PrintingPhotoBackup(new MockEnvironment(), json, sandbox("app"), sandbox("temp"));
        assertEquals(Integer.valueOf(503), assertThrows(ServiceException.class, () -> disabled.save(PHOTO, PNG, manifest())).getCode());
        Path evidence = sandbox("evidence");
        Path publicPath = sandbox("public");
        MockEnvironment folders = new MockEnvironment().withProperty("forgeflow.batch.evidence-dir", evidence.toString())
            .withProperty("forgeflow.profile", publicPath.toString());
        for (Path root : new Path[]{evidence, evidence.resolve("backup"), publicPath.resolve("backup"), sandbox("temp").resolve("backup"), sandbox("app")}) {
            assertThrows(ServiceException.class, () -> store(root, folders).save(PHOTO, PNG, manifest()));
            assertFalse(Files.exists(root));
        }
        assertThrows(ServiceException.class, () -> store(sandbox("live"), new MockEnvironment()
            .withProperty("forgeflow.printing.reference-dir", sandbox("live").resolve("source").toString())).save(PHOTO, PNG, manifest()));
        assertFalse(Files.exists(sandbox("live")));
    }

    @Test public void refusesRedirectedRootOrFileWhenSymlinksAreSupported() throws Exception {
        Path outside = Files.createDirectory(sandbox("elsewhere"));
        Path link = sandbox("redirected");
        try { Files.createSymbolicLink(link, outside); }
        catch (IOException | UnsupportedOperationException ex) { Assume.assumeNoException(ex); }
        assertThrows(ServiceException.class, () -> store(link, new MockEnvironment()).save(PHOTO, PNG, manifest()));
        Path privateRoot = sandbox("backup");
        PrintingPhotoBackup store = store(privateRoot, new MockEnvironment());
        PrintingPhotoBackup.Receipt receipt = store.save(PHOTO, PNG, manifest());
        Path archive = privateRoot.resolve(receipt.key);
        Path redirectedArchive = Files.move(archive, outside.resolve(receipt.key));
        Files.createSymbolicLink(archive, redirectedArchive);
        assertThrows(ServiceException.class, () -> store.read(receipt.key, receipt.sha256, PNG, PHOTO_SHA));
        assertThrows(ServiceException.class, () -> store.delete(receipt.key));
        assertTrue(Files.isRegularFile(redirectedArchive));
    }

    private PrintingPhotoBackup store(Path root, MockEnvironment environment) {
        return new PrintingPhotoBackup(environment.withProperty("forgeflow.printing.photo-backup-dir", root.toString()), json,
            sandbox("app"), sandbox("temp"));
    }

    private Path sandbox(String name) { return fixture.getRoot().toPath().resolve(name); }

    private static Map<String, Object> manifest() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("sha256", PHOTO_SHA);
        map.put("label", "首件图");
        return map;
    }

    private static void zipEntry(ZipOutputStream zip, String name, byte[] bytes) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(bytes);
        zip.closeEntry();
    }
}
