package com.forgeflow.mes.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.order.batch.BatchEvidenceStore;
import com.forgeflow.mes.printing.PrintingArchiveService;
import com.forgeflow.mes.printing.PrintingReferenceService;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;

public class PrintingOrderPhotoServiceTest {
    private static final String OPERATION = "b9099f23-6786-4ecd-8ff9-be73f7070db8";
    private static final String DESIGN = "781203N02";
    private Jdbc jdbc;
    private PrintingOrderPhotoService photos;

    @Before public void setup() {
        SysUser operator = new SysUser();
        operator.setUserId(51L);
        operator.setUserName("photo-tester");
        LoginUser user = new LoginUser(51L,1L,operator,Collections.emptySet());
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user,null,Collections.emptyList()));
        jdbc = new Jdbc();
        MockEnvironment environment = new MockEnvironment();
        ObjectMapper json = new ObjectMapper();
        PrintingArchiveService archive = new PrintingArchiveService(null,null,environment) {
            @Override public boolean containsDesign(String design) { return false; }
            @Override public boolean hasConfirmedAssignment(long workorderId) { return jdbc.assignedOrder == workorderId; }
        };
        photos = new PrintingOrderPhotoService(jdbc,archive,new BatchEvidenceStore(environment),
            new PlatformTransactionManager() {
                @Override public TransactionStatus getTransaction(TransactionDefinition definition) { return new SimpleTransactionStatus(); }
                @Override public void commit(TransactionStatus status) { }
                @Override public void rollback(TransactionStatus status) { }
            },new PrintingReferenceService(jdbc,null,json,environment),new PrintingPhotoRecognition(environment,json),
            new PrintingPhotoBackup(environment,json));
    }

    @After public void cleanup() { SecurityContextHolder.clearContext(); }

    @Test public void existingPhotoStaysVisibleIfOriginalArchiveMatchIsGone() {
        jdbc.previous = row();
        assertEquals(81L,photos.list(9L).get(0).get("id"));
        assertEquals(404, (int) assertThrows(ServiceException.class,() -> photos.list(10L)).getCode());
        assertEquals(404, (int) assertThrows(ServiceException.class,() -> photos.content(10L,81L)).getCode());
    }

    @Test public void identicalOperationReplaysWithoutWritingAndRejectsChanges() throws Exception {
        MockMultipartFile image = image();
        jdbc.previous = row();
        jdbc.previous.put("request_hash",OrderFields.hash(Arrays.asList(9L,DESIGN,"留档",image.getOriginalFilename(),OrderFields.sha(image.getBytes()))));
        Map<String,Object> result = photos.upload(9L,OPERATION,DESIGN,"留档",image);
        assertEquals(true,result.get("photoSaved"));
        assertEquals(false,result.get("progressApplied"));
        assertEquals(81L,((Map<?,?>) result.get("photo")).get("id"));
        assertEquals(409,(int)assertThrows(ServiceException.class,() -> photos.upload(9L,OPERATION,DESIGN,"其他备注",image)).getCode());
        assertEquals(0,jdbc.writes);
    }

    @Test public void newUploadRequiresCurrentArchiveMatchAndCorrectSelectedDesign() throws Exception {
        MockMultipartFile image = image();
        assertEquals(409,(int)assertThrows(ServiceException.class,() -> photos.upload(9L,OPERATION,"781203N03","",image)).getCode());
        assertEquals(404,(int)assertThrows(ServiceException.class,() -> photos.upload(9L,OPERATION,DESIGN,"",image)).getCode());
        assertEquals(400,(int)assertThrows(ServiceException.class,() -> photos.upload(9L,OPERATION,DESIGN,"",
            new MockMultipartFile("file","broken.jpg","image/jpeg",new byte[] {1,2,3}))).getCode());
        assertEquals(0,jdbc.writes);
    }

    @Test public void confirmedOrderCanOpenPhotoHistoryBeforeItsFirstUpload() {
        jdbc.assignedOrder = 9L;
        assertEquals(Collections.emptyList(),photos.list(9L));
        assertEquals(404,(int)assertThrows(ServiceException.class,() -> photos.list(10L)).getCode());
    }

    @Test public void unavailablePhotoOcrHasNoMixedArtworkSearchResult() throws Exception {
        jdbc.assignedOrder = 9L;
        Map<String,Object> result = photos.recognize(9L,image());
        assertEquals("UNAVAILABLE",result.get("status"));
        assertEquals(Collections.emptyList(),result.get("detections"));
        assertFalse(result.containsKey("visualRegions"));
        assertFalse(result.containsKey("visualStatus"));
    }

    private static MockMultipartFile image() throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(12,8,BufferedImage.TYPE_INT_RGB),"png",output);
        return new MockMultipartFile("file","sample.png","image/png",output.toByteArray());
    }

    private static Map<String,Object> row() {
        Map<String,Object> row = new HashMap<>();
        row.put("photo_id",81L);
        row.put("original_name","sample.png");
        row.put("operator_name","photo-tester");
        return row;
    }

    private static class Jdbc extends JdbcTemplate {
        Map<String,Object> previous;
        int writes;
        long assignedOrder;

        @Override public <T> List<T> queryForList(String sql,Class<T> type,Object... arguments) {
            return Collections.singletonList(type.cast(DESIGN));
        }

        @Override public List<Map<String,Object>> queryForList(String sql,Object... arguments) {
            return previous != null && (sql.contains("request_hash") || (sql.contains("ORDER BY") && arguments[0].equals(9L)))
                ? Collections.singletonList(previous) : Collections.emptyList();
        }

        @Override public int update(String sql,Object... arguments) { writes++; throw new AssertionError(sql); }
    }
}
