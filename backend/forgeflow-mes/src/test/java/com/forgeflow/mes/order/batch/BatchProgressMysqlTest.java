package com.forgeflow.mes.order.batch;

import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.badge.BadgeOrderFlowMysqlTest;
import com.forgeflow.mes.badge.domain.*;
import com.forgeflow.mes.badge.service.*;
import com.forgeflow.mes.order.*;
import org.junit.*;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import javax.sql.DataSource;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.Assert.*;

/** Real DB rollback/concurrency tests; explicit new fifth test schema only, never application settings. */
public class BatchProgressMysqlTest {
    @Configuration
    public static class Config extends BadgeOrderFlowMysqlTest.Config {
        @Override @Bean public DataSource dataSource(){
            String url=System.getenv("FORGEFLOW_BATCH_TEST_URL");
            if(System.getenv("FORGEFLOW_TEST_SERVER_UUID")!=null) return isolatedCompose(url,"FORGEFLOW_BATCH_TEST_PASSWORD");
            if(url==null||!url.startsWith("jdbc:mysql://127.0.0.1:23306/forgeflow_stage_batch_test?"))throw new IllegalStateException("Only the isolated fifth stage batch test schema is permitted");
            return new DriverManagerDataSource(url,"root",System.getenv("FORGEFLOW_BATCH_TEST_PASSWORD"));
        }
        @Bean public MockEnvironment batchEnvironment(){return new MockEnvironment().withProperty("forgeflow.batch.evidence-dir",System.getenv("FORGEFLOW_BATCH_TEST_EVIDENCE_DIR")).withProperty("forgeflow.order.artwork-dir",System.getenv("FORGEFLOW_BATCH_TEST_ARTWORK_DIR"));}
        @Bean public OrderAccess access(JdbcTemplate jdbc,com.forgeflow.mes.badge.mapper.BadgeOrderFlowMapper mapper){return new OrderAccess(jdbc,mapper);}
        @Bean public OrderManagementService management(JdbcTemplate jdbc,BadgeOrderFlowService flow,OrderAccess access,PlatformTransactionManager tx){return new OrderManagementService(jdbc,flow,access,tx);}
        @Bean public OrderArtworkService artwork(JdbcTemplate jdbc,OrderAccess access,PlatformTransactionManager tx,MockEnvironment env){return new OrderArtworkService(jdbc,access,tx,env);}
        @Bean public BadgeFlowActionService actions(JdbcTemplate jdbc,BadgeOrderFlowService flow,PlatformTransactionManager tx){return new BadgeFlowActionService(jdbc,flow,tx,true);}
        @Bean public ArtworkRecognitionService model(OrderAccess access){return new ArtworkRecognitionService(access,new MockEnvironment());}
        @Bean public BatchEvidenceStore evidence(MockEnvironment env){return new BatchEvidenceStore(env);}
        @Bean public FakeRecognition recognition(ArtworkRecognitionService model,JdbcTemplate jdbc,MockEnvironment env){return new FakeRecognition(model,jdbc,env);}
        @Bean public BatchProgressService batch(JdbcTemplate jdbc,OrderAccess access,BatchEvidenceStore evidence,FakeRecognition recognition,ArtworkRecognitionService model,BadgeFlowActionService actions,MockEnvironment env,PlatformTransactionManager manager){return new BatchProgressService(jdbc,access,evidence,recognition,model,actions,env,manager);}
    }
    public static class FakeRecognition extends StageEvidenceRecognitionService {
        List<Map<String,Object>> filenames=new ArrayList<>();Map<String,Object> mould=map("items",Collections.emptyList());int calls;
        CountDownLatch entered,release;List<Map<String,Object>> comparedReferences;Map<String,Object> header=map("designNo",null,"requiresStaffConfirmation",true),comparison=map("needsConfirmation",true,"candidates",Collections.emptyList());
        FakeRecognition(ArtworkRecognitionService model,JdbcTemplate jdbc,MockEnvironment env){super(model,jdbc,env);}
        @Override public List<Map<String,Object>> recognizeFilenames(byte[] image,String mime){calls++;if(entered!=null){entered.countDown();try{if(!release.await(30,TimeUnit.SECONDS))throw new IllegalStateException("fixture release timed out");}catch(InterruptedException ex){Thread.currentThread().interrupt();throw new IllegalStateException(ex);}}return filenames;}
        @Override public Map<String,Object> recognizeHeader(byte[] image,String mime){calls++;return header;}
        @Override public Map<String,Object> compareDesignReferences(byte[] image,String mime,List<Map<String,Object>> refs){calls++;return comparison;}
        @Override public Map<String,Object> matchMould(byte[] image,String mime,List<Map<String,Object>> refs){calls++;comparedReferences=refs;return mould;}
    }
    private AnnotationConfigApplicationContext context;
    private JdbcTemplate jdbc;private BatchProgressService batch;private OrderManagementService orders;
    private BadgeOrderFlowService flows;private BadgeFlowActionService actions;private FakeRecognition visual;
    @Before public void setup(){
        Assume.assumeTrue("Requires dedicated fifth schema and private evidence/artwork dirs",System.getenv("FORGEFLOW_BATCH_TEST_URL")!=null&&System.getenv("FORGEFLOW_BATCH_TEST_EVIDENCE_DIR")!=null&&System.getenv("FORGEFLOW_BATCH_TEST_ARTWORK_DIR")!=null);
        context=new AnnotationConfigApplicationContext(Config.class);jdbc=context.getBean(JdbcTemplate.class);batch=context.getBean(BatchProgressService.class);orders=context.getBean(OrderManagementService.class);flows=context.getBean(BadgeOrderFlowService.class);actions=context.getBean(BadgeFlowActionService.class);visual=context.getBean(FakeRecognition.class);login(1,"*:*:*");
    }
    @After public void cleanup(){SecurityContextHolder.clearContext();if(context!=null)context.close();}
    private static Map<String,Object> map(Object... values){Map<String,Object> result=new LinkedHashMap<>();for(int i=0;i<values.length;i+=2)result.put(String.valueOf(values[i]),values[i+1]);return result;}
    private static void login(long id,String... permissions){SysUser user=new SysUser();user.setUserId(id);user.setUserName("batch-test-"+id);LoginUser principal=new LoginUser(id,1L,user,new HashSet<>(Arrays.asList(permissions)));SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal,null,Collections.emptyList()));}
    private long create(String design){return ((Number)orders.create(map("createOperationId",UUID.randomUUID().toString(),"productionSheet",map("designNo",design,"productName","SYNTHETIC BATCH FIXTURE"))).get("workorderId")).longValue();}
    private MockMultipartFile image(String filename)throws Exception{BufferedImage im=new BufferedImage(64,48,BufferedImage.TYPE_INT_RGB);ByteArrayOutputStream bytes=new ByteArrayOutputStream();ImageIO.write(im,"png",bytes);return new MockMultipartFile("file",filename,"image/png",bytes.toByteArray());}
    @SuppressWarnings("unchecked") private Map<String,Object> first(Map<String,Object> upload){return ((List<Map<String,Object>>)upload.get("items")).get(0);}
    @SuppressWarnings("unchecked") private Map<String,Object> candidate(Map<String,Object> item){return ((List<Map<String,Object>>)item.get("candidates")).get(0);}
    private Map<String,Object> request(Map<String,Object> item){Map<String,Object> candidate=candidate(item);return map("operationId",UUID.randomUUID().toString(),"workorderId",candidate.get("workorderId"),"stageId",candidate.get("stageId"),"attemptNo",candidate.get("attemptNo"),"expectedVersion",candidate.get("version"),"manualConfirmed",false);}
    private Map<String,Object> upload(String design)throws Exception{return batch.upload(UUID.randomUUID().toString(),"BLACK_WHITE_FULL",false,image(design+".png"));}
    private void fail(int code,Runnable action){assertEquals(Integer.valueOf(code),assertThrows(ServiceException.class,action::run).getCode());}

    @Test public void pendingUploadsAreOwnedAndDisappearAfterCompletion()throws Exception{
        String design="TODO-"+UUID.randomUUID();create(design);Map<String,Object> upload=upload(design),item=first(upload);
        assertTrue(batch.todos().stream().anyMatch(v->upload.get("uploadId").equals(v.get("uploadId"))));
        login(2,"*:*:*");assertFalse(batch.todos().stream().anyMatch(v->upload.get("uploadId").equals(v.get("uploadId"))));
        login(1,"*:*:*");batch.complete((String)item.get("itemId"),request(item));
        assertFalse(batch.todos().stream().anyMatch(v->upload.get("uploadId").equals(v.get("uploadId"))));
    }

    @Test public void tentativeVisualCandidateRequiresConfirmationAndManualSerialCanFindOrder()throws Exception{
        String design="TENTATIVE-"+UUID.randomUUID();long id=create(design);Map<String,Object> bw=first(upload(design)),done=batch.complete((String)bw.get("itemId"),request(bw));
        batch.next((String)bw.get("itemId"),map("operationId",UUID.randomUUID().toString(),"workorderId",id,"nextStageId",done.get("nextStageId"),"attemptNo",1,"expectedVersion",done.get("version")));
        visual.mould=map("items",Collections.singletonList(map("candidates",Collections.singletonList(map("workorderId",id,"evidenceId",done.get("evidenceId"),"matchedReference",false,"confidence",.95)),"needsConfirmation",false)));
        Map<String,Object> photo=first(batch.upload(UUID.randomUUID().toString(),"MOULD_PHOTO",true,image("tentative.png")));
        assertEquals("CONFIRM",photo.get("decision"));assertNotNull(candidate(photo).get("referenceContentUrl"));
        Map<String,Object> denied=request(photo);fail(428,()->batch.complete((String)photo.get("itemId"),denied));
        Object serial=candidate(photo).get("serialNo");Map<String,Object> manual=batch.identify((String)photo.get("itemId"),map("serialNo",serial));
        assertEquals("CONFIRM",manual.get("decision"));assertEquals(id,((Number)candidate(manual).get("workorderId")).longValue());
    }

    @Test public void blackWhiteAtomicTwoEventsSeparateEvidenceAndReplay()throws Exception{
        String design="BATCH-"+UUID.randomUUID();long id=create(design);Map<String,Object> item=first(upload(design));assertEquals("AUTO_READY",item.get("decision"));assertEquals(0,visual.calls);
        Map<String,Object> request=request(item),receipt=batch.complete((String)item.get("itemId"),request);
        assertEquals(2L,((Number)receipt.get("version")).longValue());assertNotNull(receipt.get("receivedAt"));assertNotNull(receipt.get("completedAt"));
        BadgeFlowOrder order=flows.detail(id);assertEquals("DONE",order.getStages().get(0).getStageStatus());assertEquals("WAIT_RECEIVE",order.getCurrentStage().getStageStatus());
        assertEquals(2L,jdbc.queryForObject("SELECT COUNT(*) FROM badge_order_flow_event WHERE stage_id=? AND event_type IN ('RECEIVED_STARTED','STAGE_COMPLETED')",Long.class,receipt.get("stageId")).longValue());
        assertEquals(1L,jdbc.queryForObject("SELECT COUNT(*) FROM badge_stage_evidence WHERE workorder_id=? AND kind='BLACK_WHITE_FULL'",Long.class,id).longValue());assertEquals(0L,jdbc.queryForObject("SELECT COUNT(*) FROM pro_workorder_artwork WHERE workorder_id=?",Long.class,id).longValue());
        long events=jdbc.queryForObject("SELECT COUNT(*) FROM badge_order_flow_event WHERE workorder_id=?",Long.class,id);assertEquals(true,batch.complete((String)item.get("itemId"),request).get("replayed"));assertEquals(events,jdbc.queryForObject("SELECT COUNT(*) FROM badge_order_flow_event WHERE workorder_id=?",Long.class,id).longValue());
        request.put("expectedVersion",2);fail(409,()->batch.complete((String)item.get("itemId"),request));
    }

    @Test public void adjacentSelectionReceivesOnlyAndRejectsSkipping()throws Exception{
        String design="NEXT-"+UUID.randomUUID();long id=create(design);Map<String,Object> item=first(upload(design)),done=batch.complete((String)item.get("itemId"),request(item));BadgeFlowOrder order=flows.detail(id);
        Map<String,Object> skip=map("operationId",UUID.randomUUID().toString(),"workorderId",id,"nextStageId",order.getStages().get(2).getStageId(),"attemptNo",1,"expectedVersion",done.get("version"));fail(409,()->batch.next((String)item.get("itemId"),skip));
        Map<String,Object> next=map("operationId",UUID.randomUUID().toString(),"workorderId",id,"nextStageId",done.get("nextStageId"),"attemptNo",done.get("nextAttemptNo"),"expectedVersion",done.get("version"));Map<String,Object> received=batch.next((String)item.get("itemId"),next);assertEquals("IN_PROGRESS",received.get("stageStatus"));assertNull(flows.detail(id).getCurrentStage().getCompletedAt());assertEquals(true,batch.next((String)item.get("itemId"),next).get("replayed"));
    }

    @Test public void failureSavingEvidenceRollsBackReceiveCompleteEventsAndReceipts()throws Exception{
        String design="ROLLBACK-"+UUID.randomUUID();long id=create(design);Map<String,Object> item=first(upload(design)),request=request(item);String trigger="batch_fixture_failure";
        jdbc.execute("CREATE TRIGGER "+trigger+" BEFORE INSERT ON badge_stage_evidence FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='synthetic failure'");
        try{assertThrows(RuntimeException.class,()->batch.complete((String)item.get("itemId"),request));}finally{jdbc.execute("DROP TRIGGER "+trigger);}
        BadgeFlowOrder order=flows.detail(id);assertEquals(0L,order.getVersion().longValue());assertEquals("WAIT_RECEIVE",order.getCurrentStage().getStageStatus());assertEquals(3,flows.timeline(id).size());assertEquals(0L,jdbc.queryForObject("SELECT COUNT(*) FROM badge_order_flow_operation WHERE workorder_id=?",Long.class,id).longValue());assertEquals(0L,jdbc.queryForObject("SELECT COUNT(*) FROM badge_progress_operation WHERE item_id=?",Long.class,item.get("itemId")).longValue());
        assertEquals("SUCCESS",batch.complete((String)item.get("itemId"),request).get("status"));
    }

    @Test public void twoConcurrentSameRequestsCommitExactlyOnce()throws Exception{
        String design="RACE-"+UUID.randomUUID();long id=create(design);Map<String,Object> item=first(upload(design)),request=request(item);ExecutorService pool=Executors.newFixedThreadPool(2);
        try{List<Future<Map<String,Object>>> results=new ArrayList<>();for(int i=0;i<2;i++)results.add(pool.submit(()->{login(1,"*:*:*");try{return batch.complete((String)item.get("itemId"),request);}finally{SecurityContextHolder.clearContext();}}));for(Future<Map<String,Object>> result:results)assertEquals("SUCCESS",result.get(45,TimeUnit.SECONDS).get("status"));}finally{pool.shutdownNow();}
        assertEquals(2L,flows.detail(id).getVersion().longValue());assertEquals(1L,jdbc.queryForObject("SELECT COUNT(*) FROM badge_stage_evidence WHERE workorder_id=?",Long.class,id).longValue());
    }

    @Test public void screenshotMultipleNamesPreservedAndDuplicateOrdersRequireConfirmation()throws Exception{
        String design="DUP-"+UUID.randomUUID();create(design);create(design);String other="SECOND-"+UUID.randomUUID();create(other);
        visual.filenames=Arrays.asList(map("originalFilename",design+".png","designNo",design,"uncertain",false),map("originalFilename",other+".jpg","designNo",other,"uncertain",false));
        Map<String,Object> upload=batch.upload(UUID.randomUUID().toString(),"FILENAME_SCREENSHOT",true,image("names.png"));Map<String,Object> first=first(upload);assertEquals(design,first.get("designNo"));assertEquals("VISIBLE_FILENAME_ONLY",first.get("matchingMethod"));assertEquals(false,first.get("hasFullArtwork"));assertEquals("CONFIRM",first.get("decision"));Map<String,Object> request=request(first);fail(428,()->batch.complete((String)first.get("itemId"),request));request.put("manualConfirmed",true);assertEquals("SUCCESS",batch.complete((String)first.get("itemId"),request).get("status"));
    }

    @Test public void inProgressBlackWhiteKeepsOriginalReceiveAndDoesNotReceiveAgain()throws Exception{
        String design="ACTIVE-"+UUID.randomUUID();long id=create(design);BadgeFlowOrder order=flows.detail(id);BadgeFlowActionRequest receive=new BadgeFlowActionRequest();receive.setOperationId(UUID.randomUUID().toString());receive.setExpectedVersion(0L);actions.stageAction(order.getCurrentStageId(),BadgeFlowActionService.Action.RECEIVE_START,receive);
        Map<String,Object> item=first(upload(design));Map<String,Object> done=batch.complete((String)item.get("itemId"),request(item));assertEquals(2L,((Number)done.get("version")).longValue());assertEquals(1L,jdbc.queryForObject("SELECT COUNT(*) FROM badge_order_flow_event WHERE stage_id=? AND event_type='RECEIVED_STARTED'",Long.class,done.get("stageId")).longValue());
    }

    @Test public void missingConsentKeepsManualPathAndRawFilename()throws Exception{
        String design="MANUAL-"+UUID.randomUUID();create(design);Map<String,Object> upload=batch.upload(UUID.randomUUID().toString(),"FILENAME_SCREENSHOT",false,image("wechat screenshot.png"));Map<String,Object> item=first(upload);assertEquals("MANUAL_REQUIRED",upload.get("analysisState"));assertEquals(0,visual.calls);Map<String,Object> corrected=batch.identify((String)item.get("itemId"),map("designNo",design));assertEquals("wechat screenshot.png",corrected.get("originalFilename"));assertEquals("CONFIRM",corrected.get("decision"));Map<String,Object> request=request(corrected);request.put("manualConfirmed",true);batch.complete((String)item.get("itemId"),request);fail(409,()->batch.identify((String)item.get("itemId"),map("designNo","OTHER")));
    }

    @Test public void manualConfirmationCannotBypassStaleVersionOrCurrentStage()throws Exception{
        String design="STALE-"+UUID.randomUUID();long id=create(design);Map<String,Object> item=first(upload(design)),old=request(item);BadgeFlowActionRequest receive=new BadgeFlowActionRequest();receive.setOperationId(UUID.randomUUID().toString());receive.setExpectedVersion(0L);actions.stageAction(flows.detail(id).getCurrentStageId(),BadgeFlowActionService.Action.RECEIVE_START,receive);old.put("manualConfirmed",true);fail(409,()->batch.complete((String)item.get("itemId"),old));assertEquals("IN_PROGRESS",flows.detail(id).getCurrentStage().getStageStatus());
    }

    @Test public void finishedAndCanceledStatusesAreNotForced()throws Exception{
        String design="FINISHED-"+UUID.randomUUID();long id=create(design);Map<String,Object> item=first(upload(design)),request=request(item);jdbc.update("UPDATE pro_workorder SET status='FINISHED' WHERE workorder_id=?",id);request.put("manualConfirmed",true);fail(409,()->batch.complete((String)item.get("itemId"),request));assertEquals("WAIT_RECEIVE",flows.detail(id).getCurrentStage().getStageStatus());
        jdbc.update("UPDATE pro_workorder SET status='CANCELED' WHERE workorder_id=?",id);fail(409,()->batch.complete((String)item.get("itemId"),request));
    }

    @Test public void mouldMustHaveRealAssociatedFullBlackWhiteAndAlreadyBeInProgress()throws Exception{
        String design="MOULD-"+UUID.randomUUID();long id=create(design);Map<String,Object> item=first(upload(design)),done=batch.complete((String)item.get("itemId"),request(item));
        visual.mould=map("items",Collections.singletonList(map("candidates",Collections.singletonList(map("workorderId",id,"evidenceId",done.get("evidenceId"),"matchedReference",true,"confidence",.99)),"needsConfirmation",false,"regions",Collections.singletonList(map("x",0,"y",0,"width",1000,"height",1000)))));
        Map<String,Object> photo=first(batch.upload(UUID.randomUUID().toString(),"MOULD_PHOTO",true,image("mould.png")));assertEquals("STATE_MISMATCH",photo.get("decision"));Map<String,Object> denied=request(photo);denied.put("manualConfirmed",true);final String mouldItemId=(String)photo.get("itemId");fail(409,()->batch.complete(mouldItemId,denied));
        batch.next((String)item.get("itemId"),map("operationId",UUID.randomUUID().toString(),"workorderId",id,"nextStageId",done.get("nextStageId"),"attemptNo",1,"expectedVersion",done.get("version")));
        photo=first(batch.detail((String)photo.get("uploadId")));assertEquals(true,photo.get("requiresReconfirmation"));Map<String,Object> request=request(photo);request.put("manualConfirmed",true);Map<String,Object> completed=batch.complete((String)photo.get("itemId"),request);assertEquals("SUCCESS",completed.get("status"));assertEquals("MOULD_PHOTO",jdbc.queryForObject("SELECT kind FROM badge_stage_evidence WHERE evidence_id=?",String.class,completed.get("evidenceId")));
    }

    @Test public void departmentWorkerCannotReceiveOtherDepartmentAfterOwnCompletion()throws Exception{
        String design="PERMISSION-"+UUID.randomUUID();long id=create(design);Long bw=jdbc.queryForObject("SELECT workshop_id FROM md_workshop WHERE workshop_code='FORGEFLOW-N001'",Long.class);
        jdbc.update("INSERT IGNORE INTO badge_user_department(user_id,workshop_id,primary_flag) VALUES (991002,?,'Y')",bw);
        login(991002,"mes:pro:workorder:list","mes:pro:workorder:query","mes:order:artwork:read","mes:order:artwork:upload","badge:flow:receive","badge:flow:complete");
        Map<String,Object> item=first(upload(design)),done=batch.complete((String)item.get("itemId"),request(item));assertEquals(false,done.get("nextEligible"));
        Map<String,Object> next=map("operationId",UUID.randomUUID().toString(),"workorderId",id,"nextStageId",done.get("nextStageId"),"attemptNo",done.get("nextAttemptNo"),"expectedVersion",done.get("version"));fail(403,()->batch.next((String)item.get("itemId"),next));assertEquals("WAIT_RECEIVE",flows.detail(id).getCurrentStage().getStageStatus());
        login(991003,"mes:pro:workorder:list","mes:pro:workorder:query","mes:order:artwork:read","mes:order:artwork:upload","badge:flow:receive","badge:flow:complete");fail(403,()->batch.operation(String.valueOf(done.get("operationId"))));
    }

    @Test public void reworkHoldAndNewAttemptCannotUseStaleRecognitionAutomatically()throws Exception{
        String design="REWORK-"+UUID.randomUUID();long id=create(design);Map<String,Object> item=first(upload(design)),pending=request(item);BadgeFlowOrder initial=flows.detail(id);
        BadgeFlowActionRequest receive=new BadgeFlowActionRequest();receive.setOperationId(UUID.randomUUID().toString());receive.setExpectedVersion(0L);actions.stageAction(initial.getCurrentStageId(),BadgeFlowActionService.Action.RECEIVE_START,receive);
        BadgeFlowActionRequest hold=new BadgeFlowActionRequest();hold.setOperationId(UUID.randomUUID().toString());hold.setExpectedVersion(1L);hold.setRemark("synthetic rework");actions.stageAction(initial.getCurrentStageId(),BadgeFlowActionService.Action.REQUEST_REWORK,hold);
        pending.put("manualConfirmed",true);fail(409,()->batch.complete((String)item.get("itemId"),pending));
        BadgeFlowActionRequest approve=new BadgeFlowActionRequest();approve.setOperationId(UUID.randomUUID().toString());approve.setExpectedVersion(2L);approve.setTargetStageId(initial.getCurrentStageId());approve.setRemark("synthetic approve");actions.orderAction(id,BadgeFlowActionService.Action.RESOLVE_REWORK,approve);
        Map<String,Object> fresh=first(batch.detail((String)item.get("uploadId")));assertEquals(true,fresh.get("requiresReconfirmation"));assertEquals("CONFIRM",fresh.get("decision"));Map<String,Object> unconfirmed=request(fresh);fail(428,()->batch.complete((String)item.get("itemId"),unconfirmed));assertEquals(2,flows.detail(id).getCurrentStage().getAttemptNo().intValue());assertEquals("WAIT_RECEIVE",flows.detail(id).getCurrentStage().getStageStatus());
    }

    @Test public void failedAnalysisPublicationIsAtomicAndOriginalUploadRecoversWithoutModelRetry()throws Exception{
        String design="RECOVER-"+UUID.randomUUID();create(design);String operation=UUID.randomUUID().toString();MockMultipartFile file=image(design+".png");
        jdbc.execute("CREATE TRIGGER batch_fixture_item_failure BEFORE INSERT ON badge_progress_item FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='synthetic item publication failure'");
        try{assertThrows(RuntimeException.class,()->batch.upload(operation,"BLACK_WHITE_FULL",false,file));}finally{jdbc.execute("DROP TRIGGER batch_fixture_item_failure");}
        assertEquals("PROCESSING",jdbc.queryForObject("SELECT analysis_state FROM badge_progress_upload WHERE upload_id=?",String.class,operation));
        assertEquals(0L,jdbc.queryForObject("SELECT COUNT(*) FROM badge_progress_item WHERE upload_id=?",Long.class,operation).longValue());
        Map<String,Object> active=batch.upload(operation,"BLACK_WHITE_FULL",false,file);assertEquals("PROCESSING",active.get("analysisState"));assertEquals(0,((List<?>)active.get("items")).size());assertEquals(0,visual.calls);
        jdbc.update("UPDATE badge_progress_upload SET updated_at=DATE_SUB(NOW(),INTERVAL 11 MINUTE) WHERE upload_id=?",operation);
        Map<String,Object> recovered=batch.upload(operation,"BLACK_WHITE_FULL",false,file);assertEquals(operation,recovered.get("uploadId"));assertEquals("MANUAL_REQUIRED",recovered.get("analysisState"));assertEquals(1,((List<?>)recovered.get("items")).size());assertEquals(0,visual.calls);
        Map<String,Object> corrected=batch.identify((String)first(recovered).get("itemId"),map("designNo",design)),request=request(corrected);request.put("manualConfirmed",true);assertEquals("SUCCESS",batch.complete((String)corrected.get("itemId"),request).get("status"));
        assertEquals(1L,jdbc.queryForObject("SELECT COUNT(*) FROM badge_progress_upload WHERE upload_id=?",Long.class,operation).longValue());
    }

    @Test public void overdueRecoveryFencesLateModelOutputAndConcurrentReplayDoesNotCallAgain()throws Exception{
        String design="LATE-"+UUID.randomUUID();create(design);String operation=UUID.randomUUID().toString();MockMultipartFile file=image("filenames.png");
        visual.filenames=Collections.singletonList(map("originalFilename",design+".png","designNo",design,"uncertain",false));visual.entered=new CountDownLatch(1);visual.release=new CountDownLatch(1);
        ExecutorService pool=Executors.newSingleThreadExecutor();
        try{
            Future<Map<String,Object>> running=pool.submit(()->{login(1,"*:*:*");try{return batch.upload(operation,"FILENAME_SCREENSHOT",true,file);}finally{SecurityContextHolder.clearContext();}});
            assertTrue(visual.entered.await(15,TimeUnit.SECONDS));
            Map<String,Object> active=batch.upload(operation,"FILENAME_SCREENSHOT",true,file);assertEquals("PROCESSING",active.get("analysisState"));assertEquals(1,visual.calls);
            jdbc.update("UPDATE badge_progress_upload SET updated_at=DATE_SUB(NOW(),INTERVAL 11 MINUTE) WHERE upload_id=?",operation);
            Map<String,Object> recovered=batch.upload(operation,"FILENAME_SCREENSHOT",true,file);assertEquals("MANUAL_REQUIRED",recovered.get("analysisState"));visual.release.countDown();
            Map<String,Object> late=running.get(20,TimeUnit.SECONDS);assertEquals("MANUAL_REQUIRED",late.get("analysisState"));assertEquals(1,((List<?>)late.get("items")).size());assertNull(first(late).get("designNo"));assertEquals(1,visual.calls);
        }finally{visual.release.countDown();pool.shutdownNow();}
    }

    @Test public void manualMouldChoiceCanCompleteWithoutInventingBlackWhiteEvidence()throws Exception{
        String design="NO-BW-"+UUID.randomUUID();long id=create(design);BadgeFlowOrder order=flows.detail(id);
        BadgeFlowActionRequest receive=new BadgeFlowActionRequest();receive.setOperationId(UUID.randomUUID().toString());receive.setExpectedVersion(0L);actions.stageAction(order.getCurrentStageId(),BadgeFlowActionService.Action.RECEIVE_START,receive);
        BadgeFlowActionRequest complete=new BadgeFlowActionRequest();complete.setOperationId(UUID.randomUUID().toString());complete.setExpectedVersion(1L);actions.stageAction(order.getCurrentStageId(),BadgeFlowActionService.Action.COMPLETE,complete);
        order=flows.detail(id);BadgeFlowActionRequest mouldReceive=new BadgeFlowActionRequest();mouldReceive.setOperationId(UUID.randomUUID().toString());mouldReceive.setExpectedVersion(2L);actions.stageAction(order.getCurrentStageId(),BadgeFlowActionService.Action.RECEIVE_START,mouldReceive);
        Map<String,Object> upload=batch.upload(UUID.randomUUID().toString(),"MOULD_PHOTO",false,image("mould-no-bw.png"));Map<String,Object> item=batch.identify((String)first(upload).get("itemId"),map("designNo",design));assertEquals("CONFIRM",item.get("decision"));assertNotNull(candidate(item).get("referenceWarning"));
        Map<String,Object> denied=request(item);fail(428,()->batch.complete((String)item.get("itemId"),denied));assertEquals("IN_PROGRESS",flows.detail(id).getCurrentStage().getStageStatus());
        Map<String,Object> badReference=request(item);badReference.put("manualConfirmed",true);badReference.put("referenceEvidenceId",Long.MAX_VALUE);fail(409,()->batch.complete((String)item.get("itemId"),badReference));
        Map<String,Object> confirmed=request(item);confirmed.put("manualConfirmed",true);Map<String,Object> done=batch.complete((String)item.get("itemId"),confirmed);assertEquals("SUCCESS",done.get("status"));
        assertEquals("MOULD_PHOTO",jdbc.queryForObject("SELECT kind FROM badge_stage_evidence WHERE evidence_id=?",String.class,done.get("evidenceId")));assertNull(jdbc.queryForObject("SELECT reference_evidence_id FROM badge_stage_evidence WHERE evidence_id=?",Long.class,done.get("evidenceId")));assertEquals(1L,jdbc.queryForObject("SELECT COUNT(*) FROM badge_stage_evidence WHERE workorder_id=?",Long.class,id).longValue());
        assertEquals(true,batch.complete((String)item.get("itemId"),confirmed).get("replayed"));
    }

    @Test public void associatedBlackWhitePreviewUsesOrderReadPermissionAndVerifiedPrivateBytes()throws Exception{
        String design="PREVIEW-"+UUID.randomUUID();create(design);Map<String,Object> item=first(upload(design)),done=batch.complete((String)item.get("itemId"),request(item));long evidence=((Number)done.get("evidenceId")).longValue();
        login(991004,"mes:pro:workorder:query","mes:order:artwork:read");
        org.springframework.http.ResponseEntity<byte[]> response=new BatchProgressController(batch).evidence(evidence);
        assertEquals(200,response.getStatusCodeValue());assertEquals("private, no-store",response.getHeaders().getCacheControl());assertEquals("nosniff",response.getHeaders().getFirst("X-Content-Type-Options"));assertArrayEquals(image(design+".png").getBytes(),response.getBody());
        login(991005,"mes:order:artwork:read");fail(403,()->batch.evidenceContent(evidence));login(991005,"mes:pro:workorder:query");fail(403,()->batch.evidenceContent(evidence));
        login(1,"*:*:*");fail(404,()->batch.evidenceContent(Long.MAX_VALUE));String hash=jdbc.queryForObject("SELECT sha256 FROM badge_stage_evidence WHERE evidence_id=?",String.class,evidence);
        jdbc.update("UPDATE badge_stage_evidence SET sha256=REPEAT('0',64) WHERE evidence_id=?",evidence);try{fail(503,()->batch.evidenceContent(evidence));}finally{jdbc.update("UPDATE badge_stage_evidence SET sha256=? WHERE evidence_id=?",hash,evidence);}
    }

    @Test public void attentionScopeMustBeExplicitEvenAfterManualIdentification()throws Exception{
        String design="SCOPE-"+UUID.randomUUID();long id=create(design);Map<String,Object> bw=first(upload(design)),done=batch.complete((String)bw.get("itemId"),request(bw));
        batch.next((String)bw.get("itemId"),map("operationId",UUID.randomUUID().toString(),"workorderId",id,"nextStageId",done.get("nextStageId"),"attemptNo",1,"expectedVersion",done.get("version")));
        visual.mould=map("items",Collections.singletonList(map("candidates",Collections.singletonList(map("workorderId",id,"evidenceId",done.get("evidenceId"),"matchedReference",true,"confidence",.99)),"needsConfirmation",true,"processingScopeNeedsConfirmation",true,"regions",Collections.singletonList(map("x",0,"y",0,"width",1000,"height",1000)))));
        Map<String,Object> photo=first(batch.upload(UUID.randomUUID().toString(),"MOULD_PHOTO",true,image("circled-mould.png")));Map<String,Object> denied=request(photo);denied.put("manualConfirmed",true);fail(428,()->batch.complete((String)photo.get("itemId"),denied));
        Map<String,Object> identified=batch.identify((String)photo.get("itemId"),map("designNo",design));assertEquals(true,((Map<?,?>)identified.get("suggestion")).get("processingScopeNeedsConfirmation"));Map<String,Object> confirmed=request(identified);confirmed.put("manualConfirmed",true);fail(428,()->batch.complete((String)identified.get("itemId"),confirmed));confirmed.put("processingScopeConfirmed",true);assertEquals("SUCCESS",batch.complete((String)identified.get("itemId"),confirmed).get("status"));
    }

    @Test public void explicitSerialScopeFiltersReferencesRequiresStaffAndIsBoundToOriginalUpload()throws Exception{
        String firstDesign="SCOPE-A-"+UUID.randomUUID(),secondDesign="SCOPE-B-"+UUID.randomUUID();long firstOrder=create(firstDesign),secondOrder=create(secondDesign);
        Map<String,Object> firstBw=first(upload(firstDesign)),firstDone=batch.complete((String)firstBw.get("itemId"),request(firstBw));Map<String,Object> secondBw=first(upload(secondDesign));batch.complete((String)secondBw.get("itemId"),request(secondBw));
        batch.next((String)firstBw.get("itemId"),map("operationId",UUID.randomUUID().toString(),"workorderId",firstOrder,"nextStageId",firstDone.get("nextStageId"),"attemptNo",1,"expectedVersion",firstDone.get("version")));
        long firstSerial=jdbc.queryForObject("SELECT serial_no FROM pro_workorder WHERE workorder_id=?",Long.class,firstOrder),secondSerial=jdbc.queryForObject("SELECT serial_no FROM pro_workorder WHERE workorder_id=?",Long.class,secondOrder);
        visual.mould=map("items",Collections.singletonList(map("candidates",Collections.singletonList(map("workorderId",firstOrder,"evidenceId",firstDone.get("evidenceId"),"matchedReference",true,"confidence",.99)),"needsConfirmation",false)));
        String operation=UUID.randomUUID().toString();MockMultipartFile photo=image("explicit-scope.png");Map<String,Object> selected=batch.upload(operation,"MOULD_PHOTO",true,photo,"000"+firstSerial+", "+firstSerial);
        assertEquals(1,visual.comparedReferences.size());assertEquals(firstOrder,((Number)visual.comparedReferences.get(0).get("workorderId")).longValue());assertEquals(1,((List<?>)selected.get("candidateSerialNos")).size());assertEquals(firstSerial,((Number)((List<?>)selected.get("candidateSerialNos")).get(0)).longValue());
        Map<String,Object> item=first(selected);assertEquals("CONFIRM",item.get("decision"));assertEquals(true,((Map<?,?>)item.get("suggestion")).get("candidateScopeLimited"));Map<String,Object> denied=request(item);fail(428,()->batch.complete((String)item.get("itemId"),denied));
        assertEquals(operation,batch.upload(operation,"MOULD_PHOTO",true,photo,String.valueOf(firstSerial)).get("uploadId"));assertEquals(1,visual.calls);fail(409,()->batch.upload(operation,"MOULD_PHOTO",true,photo,String.valueOf(secondSerial)));
        assertEquals(true,((Number)((Map<?,?>)selected.get("recognitionMetadata")).get("excludedReferenceCount")).intValue()>0);
    }

    @Test public void invalidSerialScopeIsRejectedBeforeRecognition()throws Exception{
        MockMultipartFile photo=image("scope.png");
        for(String invalid:Arrays.asList("1,","-1","0","1;2","999999999999999999999999","1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21,22,23,24,25"))fail(400,()->batch.upload(UUID.randomUUID().toString(),"MOULD_PHOTO",true,photo,invalid));
        fail(400,()->batch.upload(UUID.randomUUID().toString(),"BLACK_WHITE_FULL",false,photo,"100001"));assertEquals(0,visual.calls);
    }

    @Test public void headerSuggestionNeverClaimsOriginalFilenameMatching()throws Exception{
        String design="HEADER-"+UUID.randomUUID();long firstOrder=create(design),secondOrder=create(design);visual.header=map("designNo",design,"rawVisibleOrderNo",design,"requiresStaffConfirmation",true);
        OrderArtworkService artwork=context.getBean(OrderArtworkService.class);artwork.upload(firstOrder,UUID.randomUUID().toString(),null,image("first.png"));artwork.upload(secondOrder,UUID.randomUUID().toString(),null,image("second.png"));
        visual.comparison=map("needsConfirmation",false,"candidates",Collections.singletonList(map("workorderId",firstOrder,"matchedReference",true,"confidence",.99)));
        Map<String,Object> item=first(batch.upload(UUID.randomUUID().toString(),"BLACK_WHITE_FULL",true,image("wechat screenshot.png")));assertEquals("HEADER_OCR",item.get("identificationSource"));assertEquals("VISIBLE_HEADER_SUGGESTION_ONLY",item.get("matchingMethod"));assertEquals(1,((List<?>)item.get("candidates")).size());assertEquals("CONFIRM",item.get("decision"));assertEquals("wechat screenshot.png",item.get("originalFilename"));Map<String,Object> denied=request(item);fail(428,()->batch.complete((String)item.get("itemId"),denied));
    }
}
