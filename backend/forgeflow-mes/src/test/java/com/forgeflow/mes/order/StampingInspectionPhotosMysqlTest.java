package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.entity.SysRole;
import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.order.batch.BatchEvidenceStore;
import org.junit.After;
import org.junit.Assume;
import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionTemplate;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class StampingInspectionPhotosMysqlTest {
    private static final long OPERATOR = 81002001L;
    private static final long COWORKER = 81002002L;
    private JdbcTemplate jdbc;
    private StagePhotoService photos;
    private StampingInspectionService stamping;

    @After
    public void clearLogin() {
        SecurityContextHolder.clearContext();
    }

    @Test
    public void reviewRequiresCurrentBatchEvidenceAndUploadPublishesToGalleryImmediately() throws Exception {
        String url = System.getenv("FORGEFLOW_STAMPING_PHOTO_TEST_URL");
        String evidence = System.getenv("FORGEFLOW_STAMPING_PHOTO_TEST_EVIDENCE");
        Assume.assumeTrue("Requires a disposable loopback MySQL schema and private fixture evidence directory",
                url != null && evidence != null);
        assertTrue("Only the disposable loopback forgeflow_test schema is allowed",
                url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/forgeflow_test\\?.+"));
        DriverManagerDataSource source = new DriverManagerDataSource(url, System.getenv("FORGEFLOW_STAMPING_PHOTO_TEST_USER"),
                System.getenv("FORGEFLOW_STAMPING_PHOTO_TEST_PASSWORD"));
        DataSourceTransactionManager manager = new DataSourceTransactionManager(source);
        jdbc = new JdbcTemplate(source);
        Path folder = Paths.get(evidence).resolve(UUID.randomUUID().toString());
        BatchEvidenceStore store = new BatchEvidenceStore(new MockEnvironment()
                .withProperty("forgeflow.batch.evidence-dir", folder.toString()));
        photos = new StagePhotoService(jdbc, new OrderAccess(jdbc, null), store, manager);
        stamping = new StampingInspectionService(jdbc, photos);
        MockMultipartFile image = image();
        new TransactionTemplate(manager).executeWithoutResult(transaction -> {
            transaction.setRollbackOnly();
            verifyPhotoWorkflow(image, store);
            verifyReuseToColoring(image);
        });
        try (Stream<Path> files = Files.list(folder.resolve("uploads"))) {
            assertEquals("Rolling back the operation removes the private file",0,files.count());
        } finally {
            Files.deleteIfExists(folder.resolve("uploads"));
            Files.deleteIfExists(folder);
        }
    }

    private void verifyPhotoWorkflow(MockMultipartFile image, BatchEvidenceStore store) {
        long mouldDepartment = workshop("FORGEFLOW-N002", "刻模");
        long stampingDepartment = workshop("FORGEFLOW-N005", "冲压品检");
        long platingDepartment = workshop("FORGEFLOW-N008", "电镀前");
        String code = "STAMP-" + uuid();
        long order = insert("INSERT INTO pro_workorder(workorder_code,workorder_name,order_source,product_id,product_code,"
                + "product_name,unit_of_measure,quantity,ancestors) VALUES (?,?,'SELF',0,'FIXTURE','铁件','EA',10,'0')",code,code);
        jdbc.update("INSERT INTO mes_stamping_order(workorder_id,iron_quantity,material_group) VALUES (?,10,'IRON')",order);
        long flow = insert("INSERT INTO badge_order_flow(workorder_id,flow_status,qr_payload,create_operation_id,"
                + "created_by,created_at,updated_at) VALUES (?,'ACTIVE','FIXTURE',UUID(),1,NOW(),NOW())",order);
        long mould = stage(order,flow,1,mouldDepartment,"FORGEFLOW-N002","刻模","DONE",1);
        long stamp = stage(order,flow,2,stampingDepartment,"FORGEFLOW-N005","冲压品检","IN_PROGRESS",2);
        long plating = stage(order,flow,3,platingDepartment,"FORGEFLOW-N008","电镀前","IN_PROGRESS",1);
        jdbc.update("UPDATE badge_order_flow SET current_stage_id=? WHERE flow_id=?",stamp,flow);
        jdbc.update("INSERT INTO badge_user_department(user_id,workshop_id) VALUES (?,?),(?,?)",
                OPERATOR,stampingDepartment,COWORKER,stampingDepartment);
        jdbc.update("INSERT INTO mes_stamping_batch(workorder_id,stage_id,attempt_no,batch_no,expected_quantity,actual_quantity,"
                + "photo_pass,quantity_pass,reason,shortage_quantity,reviewed_by,next_stage_id)"
                + " VALUES (?,?,2,'HISTORY',4,4,1,1,'',0,1,?)",order,stamp,plating);
        login(1);
        StagePhotoService.PreparedPhoto prepared = StagePhotoService.prepare(image);
        photos.saveMouldAttachment(order,mould,1,uuid(),prepared.sha,prepared,false);
        photos.saveStampingInspectionPhoto(order,stamp,1,"BATCH-A",uuid(),prepared.sha,prepared);
        photos.saveMouldAttachment(order,stamp,2,uuid(),prepared.sha,prepared,false);

        login(OPERATOR);
        StampingInspectionService.ReviewInput review = review("BATCH-A",6);
        assertEquals(Integer.valueOf(409),assertThrows(ServiceException.class,() -> stamping.review(order,review)).getCode());
        StampingInspectionService.ReviewInput rejection = review("BATCH-A",6);
        rejection.photoPass = false;
        rejection.reason = " fixture ";
        assertEquals(Integer.valueOf(409),assertThrows(ServiceException.class,() -> stamping.review(order,rejection)).getCode());
        assertEquals(Long.valueOf(0L),jdbc.queryForObject("SELECT version FROM badge_order_flow WHERE flow_id=?",Long.class,flow));
        assertEquals(Long.valueOf(1L),jdbc.queryForObject("SELECT COUNT(*) FROM mes_stamping_batch WHERE workorder_id=?",Long.class,order));

        String operation = uuid();
        Map<String,Object> saved = stamping.uploadInspectionPhoto(order,2," BATCH-A ",operation,image);
        String photoId = (String)saved.get("photoId");
        assertEquals("image/png",saved.get("mimeType"));
        assertEquals(OPERATOR,((Number)saved.get("createdBy")).longValue());
        assertEquals("/mes/stamping/orders/" + order + "/inspection-photos/" + photoId,saved.get("contentUrl"));
        assertEquals(photoId,stamping.uploadInspectionPhoto(order,2,"BATCH-A",operation,image).get("photoId"));
        assertEquals(Integer.valueOf(409),assertThrows(ServiceException.class,
                () -> stamping.uploadInspectionPhoto(order,2,"BATCH-B",operation,image)).getCode());
        assertTrue(stamping.inspectionPhotos(order,2,"batch-a").isEmpty());
        assertEquals(Integer.valueOf(409),assertThrows(ServiceException.class,
                () -> stamping.review(order,review("batch-a",6))).getCode());
        assertEquals(Integer.valueOf(409),assertThrows(ServiceException.class,
                () -> stamping.inspectionPhotos(order,1,"BATCH-A")).getCode());
        byte[] raw = prepared.bytes;
        assertArrayEquals(raw,(byte[])stamping.inspectionPhoto(order, Long.parseLong(photoId)).get("bytes"));
        login(1);
        Map<String,Object> gallery = photos.list(order).stream().filter(photo -> photoId.equals(String.valueOf(photo.get("photoId"))))
                .findFirst().get();
        assertEquals(stamp,((Number)gallery.get("stageId")).longValue());
        assertEquals(2,((Number)gallery.get("attemptNo")).intValue());
        assertArrayEquals(raw,(byte[])photos.content(order,Long.parseLong(photoId)).get("bytes"));

        String key = jdbc.queryForObject("SELECT storage_key FROM badge_order_stage_photo WHERE operation_id=?",String.class,operation);
        try {
            Files.write(store.path(key),new byte[]{0,1,2});
            login(OPERATOR);
            assertEquals(Integer.valueOf(409),assertThrows(ServiceException.class,() -> stamping.review(order,review)).getCode());
            Files.write(store.path(key),raw);
        } catch (IOException unavailable) {
            throw new AssertionError(unavailable);
        }
        login(COWORKER);
        assertEquals(Integer.valueOf(403),assertThrows(ServiceException.class,
                () -> stamping.uploadInspectionPhoto(order,2,"BATCH-A",operation,image)).getCode());
        Map<String,Object> reviewed = stamping.review(order,review);
        List<?> batches = (List<?>)reviewed.get("batches");
        assertEquals(2,batches.size());
        assertTrue(((List<?>)((Map<?,?>)batches.get(0)).get("photos")).isEmpty());
        List<?> verified = (List<?>)((Map<?,?>)batches.get(1)).get("photos");
        assertEquals(1,verified.size());
        assertEquals(photoId,((Map<?,?>)verified.get(0)).get("photoId"));
        assertEquals(Long.valueOf(plating),jdbc.queryForObject("SELECT current_stage_id FROM badge_order_flow WHERE flow_id=?",Long.class,flow));
        assertEquals(batches,stamping.review(order,review).get("batches"));
        assertEquals(batches,stamping.review(order,review("HISTORY",4)).get("batches"));
        login(OPERATOR);
        assertEquals(photoId,stamping.uploadInspectionPhoto(order,2,"BATCH-A",operation,image).get("photoId"));
    }

    private void verifyReuseToColoring(MockMultipartFile image) {
        login(1);
        String code="REUSE-"+uuid();
        long order = insert("INSERT INTO pro_workorder(workorder_code,workorder_name,order_source,product_id,product_code,"
                + "product_name,unit_of_measure,quantity,ancestors) VALUES (?,?,'SELF',0,'FIXTURE','铜','EA',10,'0')",code,code);
        jdbc.update("INSERT INTO mes_stamping_order(workorder_id,iron_quantity,material_group) VALUES (?,10,'OTHER')",order);
        long flow = insert("INSERT INTO badge_order_flow(workorder_id,flow_status,qr_payload,template_version,create_operation_id,"
                + "created_by,created_at,updated_at) VALUES (?,'ACTIVE','FIXTURE','multi-v1',UUID(),1,NOW(),NOW())",order);
        stage(order,flow,1,workshop("FORGEFLOW-N001","黑白稿"),"FORGEFLOW-N001","黑白稿","DONE",2);
        long stamp=stage(order,flow,2,jdbc.queryForObject("SELECT workshop_id FROM badge_user_department WHERE user_id=?",
                Long.class,OPERATOR),"FORGEFLOW-N005","冲压品检","WAIT_RECEIVE",2);
        long coloring=stage(order,flow,3,workshop("FORGEFLOW-N011","上色过程"),"FORGEFLOW-N011","上色过程","BLOCKED",2);
        jdbc.update("UPDATE badge_order_flow SET current_stage_id=? WHERE flow_id=?",stamp,flow);
        jdbc.update("INSERT INTO mes_quality_policy(workorder_id,start_after,enabled,strict_photos,modes,actor)"
                + " VALUES (?,0,1,1,JSON_OBJECT(),1)",order);
        login(OPERATOR);
        assertThrows(ServiceException.class,()->stamping.inspectionPhotos(order,2,"B"));
        login(1);
        StampingInspectionService.MouldReceiptInput input=new StampingInspectionService.MouldReceiptInput();
        input.operationId=uuid();
        input.attemptNo=2;
        input.receivedSets=BigDecimal.ONE;
        input.appearancePassed=true;
        stamping.receiveMould(order,input);
        stamping.uploadInspectionPhoto(order,2,"A",uuid(),image);
        assertEquals(6,stamping.review(order,review("A",4)).get("remainingExpected"));
        assertEquals(6,stamping.review(order,review("A",4)).get("remainingExpected"));
        assertEquals("BLOCKED",jdbc.queryForObject("SELECT stage_status FROM badge_order_stage WHERE stage_id=?",String.class,coloring));
        stamping.uploadInspectionPhoto(order,2,"B",uuid(),image);
        jdbc.update("UPDATE badge_order_flow SET flow_status='ON_HOLD' WHERE flow_id=?",flow);
        assertThrows(ServiceException.class,()->stamping.review(order,review("B",6)));
        jdbc.update("UPDATE badge_order_flow SET flow_status='ACTIVE' WHERE flow_id=?",flow);
        stamping.review(order,review("B",6));
        assertEquals("A:4,B:6",jdbc.queryForObject("SELECT GROUP_CONCAT(CONCAT(batch_key,':',quantity) ORDER BY id)"
                + " FROM mes_quality_check WHERE stage_id=? AND attempt_no=2 AND origin='NATIVE'"
                + " AND status='PASS' AND source_photo=1",String.class,stamp));
        assertEquals(Long.valueOf(coloring),jdbc.queryForObject("SELECT current_stage_id FROM badge_order_flow WHERE flow_id=?",Long.class,flow));
        assertEquals("WAIT_RECEIVE",jdbc.queryForObject("SELECT stage_status FROM badge_order_stage WHERE stage_id=?",String.class,coloring));
    }

    private long workshop(String code, String name) {
        return insert("INSERT INTO md_workshop(workshop_code,workshop_name) VALUES (?,?)",code,name);
    }

    private long stage(long order,long flow,int seq,long department,String code,String name,String state,int attempt) {
        return insert("INSERT INTO badge_order_stage(workorder_id,flow_id,seq_no,workshop_id,workshop_code_snapshot,"
                + "workshop_name_snapshot,stage_status,attempt_no,updated_at) VALUES (?,?,?,?,?,?,?,?,NOW())",
                order,flow,seq,department,code,name,state,attempt);
    }

    private long insert(String sql,Object... args) {
        assertEquals(1,jdbc.update(sql,args));
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
    }

    private static StampingInspectionService.ReviewInput review(String batch,int quantity) {
        StampingInspectionService.ReviewInput review = new StampingInspectionService.ReviewInput();
        review.batchNo = batch;
        review.attemptNo = 2;
        review.expected = BigDecimal.valueOf(quantity);
        review.actual = review.expected;
        review.photoPass = true;
        review.quantityPass = true;
        return review;
    }

    private static MockMultipartFile image() throws IOException {
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(16,10,BufferedImage.TYPE_INT_RGB),"png",raw);
        return new MockMultipartFile("file", "stamping.png", "image/png", raw.toByteArray());
    }

    private static String uuid() {
        return UUID.randomUUID().toString();
    }

    private static void login(long actor) {
        SysUser user = new SysUser();
        user.setUserId(actor);
        user.setUserName("stamping-photo-fixture");
        SysRole role = new SysRole();
        role.setRoleKey("stamping_operator");
        role.setStatus("0");
        user.setRoles(Collections.singletonList(role));
        LoginUser login = new LoginUser(actor,1L,user,Collections.singleton(actor == 1 ? "*:*:*" : "mes:stamping:work"));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(login,null,Collections.emptyList()));
    }
}
