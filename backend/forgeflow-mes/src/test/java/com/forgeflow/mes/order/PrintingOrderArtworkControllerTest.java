package com.forgeflow.mes.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.printing.PrintingArchiveService;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class PrintingOrderArtworkControllerTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void readsThumbnailAndFullArtworkForLatestOrderWithoutADispatchIndex() throws Exception {
        TestArtwork artwork = new TestArtwork(temp.newFile("thumb.png").toPath(), temp.newFile("original.jpg").toPath());
        PrintingOrderArtworkController controller = controller(artwork);

        ResponseEntity<FileSystemResource> thumb = controller.content(67, false, 1);
        assertEquals(MediaType.IMAGE_PNG, thumb.getHeaders().getContentType());
        assertEquals("no-store", thumb.getHeaders().getCacheControl());
        assertEquals("nosniff", thumb.getHeaders().getFirst("X-Content-Type-Options"));
        assertEquals(artwork.thumb.toFile(), thumb.getBody().getFile());

        ResponseEntity<FileSystemResource> full = controller.content(67, true, 2);
        assertEquals(MediaType.IMAGE_JPEG, full.getHeaders().getContentType());
        assertEquals(artwork.full.toFile(), full.getBody().getFile());
        assertEquals(2, artwork.reads);
    }

    @Test public void rejectsMissingAndOlderOrdersBeforeOpeningTheArtwork() throws Exception {
        TestArtwork artwork = new TestArtwork(temp.newFile("thumb.png").toPath(), temp.newFile("original.jpg").toPath());
        PrintingOrderArtworkController controller = controller(artwork);

        assertEquals(Integer.valueOf(404), assertThrows(ServiceException.class, () -> controller.content(68, false, 1)).getCode());
        assertEquals(Integer.valueOf(404), assertThrows(ServiceException.class, () -> controller.content(69, false, 1)).getCode());
        assertEquals(Integer.valueOf(404), assertThrows(ServiceException.class, () -> controller.content(0, false, 1)).getCode());
        assertEquals(0, artwork.reads);
    }

    private PrintingOrderArtworkController controller(TestArtwork artwork) {
        JdbcTemplate orders = new JdbcTemplate() {
            @Override public <T> T queryForObject(String sql, Class<T> type, Object... args) {
                if(sql.contains("FROM mes_partial_rework_batch b")) {
                    assertTrue(sql.contains("s.stage_status IN ('WAIT_RECEIVE','IN_PROGRESS','DONE')"));
                    return type.cast(0);
                }
                assertTrue(sql.contains("w.workorder_id=? AND w.parent_id=0"));
                assertTrue(sql.contains("w.order_date=(SELECT MAX(latest.order_date)"));
                return type.cast(Long.valueOf(67).equals(args[0]) ? 1 : 0);
            }
        };
        PrintingArchiveService archive = new PrintingArchiveService(orders, new ObjectMapper(), new MockEnvironment());
        return new PrintingOrderArtworkController(archive, artwork);
    }

    private static class TestArtwork extends OrderArtworkService {
        final Path thumb, full;
        int reads;

        TestArtwork(Path thumb, Path full) {
            super(null, null, new DataSourceTransactionManager(), new MockEnvironment());
            this.thumb = thumb;
            this.full = full;
        }

        @Override Content printingOpeningArtwork(long id, boolean original, int index) {
            assertEquals(67, id);
            assertEquals(original ? 2 : 1, index);
            reads++;
            return new Content(original ? full : thumb, "original.jpg", original ? "image/jpeg" : "image/png");
        }
    }
}
