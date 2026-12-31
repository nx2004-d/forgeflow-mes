package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.badge.service.BadgeFlowActionService;
import com.forgeflow.mes.order.batch.BatchEvidenceStore;
import com.forgeflow.mes.order.batch.BatchProgressMysqlTest;
import org.junit.*;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.*;
import static org.junit.Assert.*;

/** Requires the existing explicitly isolated fifth schema and the stage-photo migration. */
public class StagePhotoMysqlTest {
    @Configuration public static class Config extends BatchProgressMysqlTest.Config {
        @Bean public StagePhotoService photos(JdbcTemplate jdbc,OrderAccess access,BatchEvidenceStore files,PlatformTransactionManager tx){return new StagePhotoService(jdbc,access,files,tx);}
    }
    private AnnotationConfigApplicationContext context;
    private JdbcTemplate jdbc;private StagePhotoService photos;private OrderManagementService orders;
    @Before public void setup(){
        Assume.assumeTrue("Requires the dedicated fifth schema and private directories",System.getenv("FORGEFLOW_BATCH_TEST_URL")!=null&&System.getenv("FORGEFLOW_BATCH_TEST_EVIDENCE_DIR")!=null&&System.getenv("FORGEFLOW_BATCH_TEST_ARTWORK_DIR")!=null);
        context=new AnnotationConfigApplicationContext(Config.class);jdbc=context.getBean(JdbcTemplate.class);photos=context.getBean(StagePhotoService.class);orders=context.getBean(OrderManagementService.class);login(1,"*:*:*");
        assertEquals("Apply 20261118_01_stage_photos.sql only to the isolated test schema",Integer.valueOf(1),jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='badge_order_stage_photo'",Integer.class));
    }
    @After public void close(){SecurityContextHolder.clearContext();if(context!=null)context.close();}
    private static Map<String,Object> map(Object... values){Map<String,Object> r=new LinkedHashMap<>();for(int i=0;i<values.length;i+=2)r.put(String.valueOf(values[i]),values[i+1]);return r;}
    private static void login(long id,String... permissions){SysUser user=new SysUser();user.setUserId(id);user.setUserName("stage-photo-test");LoginUser principal=new LoginUser(id,1L,user,new HashSet<>(Arrays.asList(permissions)));SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal,null,Collections.emptyList()));}
    private long order(){return ((Number)orders.create(map("createOperationId",UUID.randomUUID().toString(),"productionSheet",map("designNo","PHOTO-"+UUID.randomUUID().toString().substring(0,8),"productName","SYNTHETIC STAGE PHOTO FIXTURE"))).get("workorderId")).longValue();}
    private long stage(long order){return jdbc.queryForObject("SELECT stage_id FROM badge_order_stage WHERE workorder_id=? ORDER BY seq_no LIMIT 1",Long.class,order);}
    private long version(long order){return jdbc.queryForObject("SELECT version FROM badge_order_flow WHERE workorder_id=?",Long.class,order);}
    private MockMultipartFile image(String name)throws Exception{ByteArrayOutputStream b=new ByteArrayOutputStream();ImageIO.write(new BufferedImage(12,8,BufferedImage.TYPE_INT_RGB),"png",b);return new MockMultipartFile("file",name,"image/png",b.toByteArray());}
    private String flowState(long order){return OrderFields.json(jdbc.queryForList("SELECT stage_id,stage_status,attempt_no,CAST(received_at AS CHAR) AS received_at,CAST(completed_at AS CHAR) AS completed_at FROM badge_order_stage WHERE workorder_id=? ORDER BY stage_id",order))+OrderFields.json(jdbc.queryForMap("SELECT current_stage_id,version,flow_status FROM badge_order_flow WHERE workorder_id=?",order));}
    @Test public void storesPrivatePhotoWithoutAdvancingAnyStageAndBindsContentToOrder()throws Exception{
        long order=order(),stage=stage(order);String before=flowState(order);MockMultipartFile file=image("process.png");Map<String,Object> saved=photos.upload(order,stage,1,UUID.randomUUID().toString(),version(order),file);
        assertEquals(before,flowState(order));assertEquals("STAGE_PHOTO",saved.get("kind"));assertEquals(false,saved.get("progressApplied"));assertArrayEquals(file.getBytes(),(byte[])photos.content(order,((Number)saved.get("photoId")).longValue()).get("bytes"));
        long other=order();assertThrows(ServiceException.class,()->photos.content(other,((Number)saved.get("photoId")).longValue()));
    }
    @Test public void identicalRetryReplaysEvenAfterVersionChangesButChangedBindingIsRejected()throws Exception{
        long order=order(),stage=stage(order),v=version(order);String op=UUID.randomUUID().toString();MockMultipartFile file=image("process.png");Map<String,Object> first=photos.upload(order,stage,1,op,v,file);
        jdbc.update("UPDATE badge_order_flow SET version=version+1 WHERE workorder_id=?",order);
        Map<String,Object> replay=photos.upload(order,stage,1,op,v,file);assertEquals(first.get("photoId"),replay.get("photoId"));assertEquals(true,replay.get("replayed"));assertEquals(Integer.valueOf(1),jdbc.queryForObject("SELECT COUNT(*) FROM badge_order_stage_photo WHERE operation_id=?",Integer.class,op));
        assertThrows(ServiceException.class,()->photos.upload(order,stage,1,op,v,image("different-name.png")));
    }
    @Test public void rejectsStaleVersionWrongRoundAndForeignStageWithoutSavingPhotos()throws Exception{
        long order=order(),stage=stage(order),other=order();String before=flowState(order);
        assertThrows(ServiceException.class,()->photos.upload(order,stage,1,UUID.randomUUID().toString(),version(order)+1,image("process.png")));
        assertThrows(ServiceException.class,()->photos.upload(order,stage,2,UUID.randomUUID().toString(),version(order),image("process.png")));
        assertThrows(ServiceException.class,()->photos.upload(order,stage(other),1,UUID.randomUUID().toString(),version(order),image("process.png")));
        assertEquals(before,flowState(order));assertEquals(Integer.valueOf(0),jdbc.queryForObject("SELECT COUNT(*) FROM badge_order_stage_photo WHERE workorder_id=?",Integer.class,order));
    }
    @Test public void previousAttemptPhotosDisappearAndTheirOldContentIsUnavailable()throws Exception{
        long order=order(),stage=stage(order);Map<String,Object> saved=photos.upload(order,stage,1,UUID.randomUUID().toString(),version(order),image("process.png"));
        jdbc.update("UPDATE badge_order_stage SET attempt_no=attempt_no+1 WHERE stage_id=?",stage);
        assertTrue(photos.list(order).isEmpty());assertThrows(ServiceException.class,()->photos.content(order,((Number)saved.get("photoId")).longValue()));
    }
    @Test public void uploadPermissionAndDepartmentAreRequired()throws Exception{
        long order=order(),stage=stage(order);login(987654321L,"mes:pro:workorder:list","mes:order:artwork:read");
        assertThrows(ServiceException.class,()->photos.upload(order,stage,1,UUID.randomUUID().toString(),0L,image("process.png")));
        login(987654321L,"mes:pro:workorder:list","mes:order:artwork:read","mes:order:artwork:upload");
        assertThrows(ServiceException.class,()->photos.upload(order,stage,1,UUID.randomUUID().toString(),0L,image("process.png")));
        assertEquals(Integer.valueOf(0),jdbc.queryForObject("SELECT COUNT(*) FROM badge_order_stage_photo WHERE workorder_id=?",Integer.class,order));
    }

    @SuppressWarnings("unchecked")
    @Test public void mouldSlotsPreserveOtherPhotosAndOnlyExplicitReportChangesFlow()throws Exception {
        long order = order();
        String serial = jdbc.queryForObject("SELECT CAST(serial_no AS CHAR) FROM pro_workorder WHERE workorder_id=?",String.class,order);
        MouldIntakeController intake = new MouldIntakeController(jdbc,photos,context.getBean(OrderArtworkService.class),
            context.getBean(BadgeFlowActionService.class));
        Map<String,Object> selected = (Map<String,Object>)intake.lookup(null,serial,null).get("data");
        assertEquals("WAIT_STAGE",selected.get("mode"));
        String code = (String)selected.get("orderNo");
        long stage = Long.parseLong((String)selected.get("stageId"));
        int attempt = ((Number)selected.get("attemptNo")).intValue();
        String before = flowState(order);

        MouldIntakeController.FinishRequest finish = new MouldIntakeController.FinishRequest();
        finish.orderNo = code;
        finish.serialNo = serial;
        finish.stageId = stage;
        finish.attemptNo = attempt;
        finish.flowVersion = version(order);
        finish.operationId = UUID.randomUUID().toString();
        assertThrows(ServiceException.class,() -> intake.finish(finish));

        photos.upload(order,stage,attempt,UUID.randomUUID().toString(),version(order),image("legacy.png"));
        MockMultipartFile front = image("top-front.png");
        String upload = UUID.randomUUID().toString();
        intake.slotPhoto(code,serial,stage,attempt,"top-front",0,upload,front);
        long firstId = photos.currentMouldSlotPhotoId(order,stage,attempt,"top-front");
        Map<String,Object> replay = (Map<String,Object>)intake.slotPhoto(code,serial,stage,attempt,"top-front",0,upload,front).get("data");
        assertEquals(true,replay.get("replayed"));
        intake.slotPhoto(code,serial,stage,attempt,"bottom-back",0,UUID.randomUUID().toString(),image("bottom-back.png"));
        long otherId = photos.currentMouldSlotPhotoId(order,stage,attempt,"bottom-back");
        MockMultipartFile replacement = image("replace.png");
        assertThrows(ServiceException.class,() -> intake.slotPhoto(code,serial,stage,attempt,"top-front",0,
            UUID.randomUUID().toString(),replacement));
        Map<String,Object> updated = (Map<String,Object>)intake.slotPhoto(code,serial,stage,attempt,"top-front",firstId,
            UUID.randomUUID().toString(),replacement).get("data");
        assertEquals(2,((List<?>)updated.get("slots")).size());
        assertEquals(1,((List<?>)updated.get("legacyPhotos")).size());
        assertEquals(otherId,photos.currentMouldSlotPhotoId(order,stage,attempt,"bottom-back"));
        assertNotEquals(firstId,photos.currentMouldSlotPhotoId(order,stage,attempt,"top-front"));
        assertThrows(ServiceException.class,() -> intake.slotPhotoContent(firstId,serial,stage,attempt,false));
        assertNotNull(intake.slotPhotoContent(otherId,serial,stage,attempt,false).getBody());
        assertEquals(3,photos.list(order).size());
        assertEquals(before,flowState(order));

        assertThrows(ServiceException.class,() -> intake.finish(finish));
        finish.allowSkip = true;
        assertEquals(true,((Map<?,?>)intake.finish(finish).get("data")).get("progressApplied"));
        assertEquals("DONE",jdbc.queryForObject("SELECT stage_status FROM badge_order_stage WHERE stage_id=?",String.class,stage));
        String after = flowState(order);
        assertEquals(true,((Map<?,?>)intake.finish(finish).get("data")).get("replayed"));
        assertEquals(after,flowState(order));
    }
}
