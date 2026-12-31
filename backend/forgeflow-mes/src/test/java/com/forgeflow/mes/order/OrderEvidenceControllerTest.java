package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import java.util.*;
import org.junit.After;
import org.junit.Test;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import static com.forgeflow.mes.order.ExecutionRegistry.map;
import static org.junit.Assert.*;

public class OrderEvidenceControllerTest {
    private static final String READ="mes:order:artwork:read";
    private static final String QUERY="mes:pro:workorder:query";
    private final byte[] png=Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=");

    private void login(String... grants) {
        LoginUser user=new LoginUser(10L,2L,new SysUser(),new HashSet<>(Arrays.asList(grants)));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user,null,Collections.emptyList()));
    }
    @After public void clear() {SecurityContextHolder.clearContext();}

    @Test public void projectionExcludesFileKeysQueriesAndInternalData() {
        Map<String,Object> raw=map("recordId","4","kind","stage","revision",2,"storageKey","private",
            "sha256","hash","sourcePath","private","operationId","op","token","secret","stageName","刻模","name","private\\old/picture.png");
        assertEquals(map("recordId","4","kind","stage","revision",2,"stageName","刻模","name","picture.png"),
            OrderEvidenceController.metadata(raw));
    }

    @Test public void artworkBindingOnlyExposesTheTraceIdentifiers() {
        Map<String,Object> row=map("kind","quality","recordId","14","checkId",14L,"ruleId",13L,"artworkId",9L,
            "qualityLot",7L,"scopeHash","internal","verdicts","internal","versionArt",9L,"qualityPhase","SAMPLE","qualitySample",1);
        assertEquals(map("kind","quality","recordId","14","checkId",14L,"ruleId",13L,"artworkId",9L),
            OrderEvidenceController.metadata(row));
    }

    @Test public void exactBytesAndSafeMediaTypeAreRequiredForBothDownloadAndPreview() {
        Map<String,Object> row=map("recordId","4","kind","stage","sizeBytes",png.length,
            "name","wrong.jpg","sha256",OrderFields.sha(png));
        for(boolean download:new boolean[]{false,true}) {
            ResponseEntity<byte[]> response=OrderEvidenceController.image(row,png,download);
            if(download) assertArrayEquals(png,response.getBody());
            else assertFalse(Arrays.equals(png,response.getBody()));
            assertEquals("private, no-store",response.getHeaders().getCacheControl());
            assertEquals("nosniff",response.getHeaders().getFirst("X-Content-Type-Options"));
            assertEquals(download?"attachment":"inline",response.getHeaders().getContentDisposition().getType());
            assertEquals(download?"stage-4.png":"stage-4.jpg",response.getHeaders().getContentDisposition().getFilename());
            assertEquals(download?MediaType.IMAGE_PNG:MediaType.IMAGE_JPEG,response.getHeaders().getContentType());
            byte[] damaged=png.clone();
            damaged[damaged.length-1]^=1;
            assertThrows(ServiceException.class,()->OrderEvidenceController.image(row,damaged,download));
        }
        row.put("sizeBytes",1);
        assertThrows(ServiceException.class,()->OrderEvidenceController.image(row,png,false));
        byte[] text="<html>".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        row.put("sizeBytes",text.length);
        row.put("sha256",OrderFields.sha(text));
        assertThrows(ServiceException.class,()->OrderEvidenceController.image(row,text,false));
    }

    @Test public void fileGrantAndOrderScopeAreIndependentAndDownloadIsCheckedAgain() {
        JdbcTemplate db=new JdbcTemplate();
        OrderAccess access=new OrderAccess(db,null) {
            @Override public void readBusiness(Long id) {permission(QUERY);}
        };
        OrderEvidenceController controller=new OrderEvidenceController(db,access,null,null,null,null,null,null,null,null,null);
        login(QUERY);
        assertEquals(403,(int)assertThrows(ServiceException.class,()->controller.list(7L)).getCode());
        login(READ);
        assertEquals(403,(int)assertThrows(ServiceException.class,()->controller.content(7L,"art",5L,false,1)).getCode());
        login(QUERY,READ);
        assertEquals(403,(int)assertThrows(ServiceException.class,()->controller.content(7L,"art",5L,true,1)).getCode());
        assertEquals(404,(int)assertThrows(ServiceException.class,()->controller.content(7L,"unknown",5L,false,1)).getCode());
    }

    @Test public void historicalRoundsNeedBothManagerAndArtworkScope() {
        JdbcTemplate db=new JdbcTemplate() {
            @Override public List<Map<String,Object>> queryForList(String sql,Object... args) {
                assertArrayEquals(new Object[]{7L,8L},args);
                if(sql.contains("badge_stage_evidence")) return Collections.emptyList();
                assertTrue(sql.contains("badge_order_stage_photo_removal"));
                return Collections.singletonList(map("attemptNo",1,"currentAttempt",2,"recordId","8"));
            }
        };
        OrderAccess access=new OrderAccess(db,null) {
            @Override public void readBusiness(Long id) {permission(QUERY);}
        };
        StagePhotoService stage=new StagePhotoService(db,access,null,new DataSourceTransactionManager()) {
            @Override public List<Map<String,Object>> list(Long id) {return Collections.emptyList();}
        };
        login(READ,QUERY);
        assertTrue(new OrderEvidenceIndex(db,access,7L,"stage",8L).read(stage,null).isEmpty());
        login(READ,QUERY,"mes:route:manage");
        List<Map<String,Object>> files=new OrderEvidenceIndex(db,access,7L,"stage",8L).read(stage,null);
        assertEquals(1,files.size());
        assertEquals("历史留档",files.get(0).get("usageLabel"));
    }
}
