package com.forgeflow.mes.order;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class OrderArtworkServiceTest {
    @Rule public TemporaryFolder files = new TemporaryFolder();

    @Test public void downloadNamesFollowTheReturnedImageAndLeaveTheOriginalUntouched() throws IOException {
        checkDownload("history-1.jpg", "jpeg", ".thumb.png", "history-1.png", "png");
        checkDownload("样单.v2.PNG", "png", ".preview.jpg", "样单.v2.jpg", "jpeg");
        checkDownload("scan.JPEG", "jpeg", ".thumb.png", "scan.png", "png");
    }

    private void checkDownload(String name, String format, String suffix, String previewName, String previewFormat)
            throws IOException {
        Path original = files.newFile(name).toPath(), preview = files.newFile(name + suffix).toPath();
        BufferedImage sample = new BufferedImage(4, 3, BufferedImage.TYPE_INT_RGB);
        assertTrue(ImageIO.write(sample, format, original.toFile()));
        assertTrue(ImageIO.write(sample, previewFormat, preview.toFile()));
        byte[] bytes = Files.readAllBytes(original);
        OrderArtworkService artwork = new OrderArtworkService(null, null, new DataSourceTransactionManager(), new MockEnvironment()) {
            @Override public Content content(Long id, Long fileId, boolean download, boolean thumbnail) {
                return thumbnail ? Content.preview(preview, name) : new Content(original, name, "image/" + format);
            }
        };
        OrderManagementController controller = new OrderManagementController(null, artwork, null, null);
        ResponseEntity<FileSystemResource> small = controller.content(1L, 2L, true, true);
        assertEquals(previewName, small.getHeaders().getContentDisposition().getFilename());
        assertEquals("image/" + previewFormat, small.getHeaders().getContentType().toString());
        assertArrayEquals(Files.readAllBytes(preview), Files.readAllBytes(small.getBody().getFile().toPath()));
        ResponseEntity<FileSystemResource> full = controller.content(1L, 2L, true, false);
        assertEquals(name, full.getHeaders().getContentDisposition().getFilename());
        assertEquals("image/" + format, full.getHeaders().getContentType().toString());
        assertArrayEquals(bytes, Files.readAllBytes(full.getBody().getFile().toPath()));
    }
}
