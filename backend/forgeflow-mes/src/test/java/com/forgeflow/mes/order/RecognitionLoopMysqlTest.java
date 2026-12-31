package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.order.batch.BatchEvidenceStore;
import com.forgeflow.mes.order.batch.BatchProgressMysqlTest;
import org.junit.*;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import com.fasterxml.jackson.databind.node.ObjectNode;
import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.*;
import java.util.List;
import static org.junit.Assert.*;

/** Dedicated stage-batch test schema and isolated private files only. */
public class RecognitionLoopMysqlTest {
    public static class FakeModel extends ArtworkRecognitionService {
        int calls;FakeModel(OrderAccess a){super(a,new MockEnvironment());}
        @Override public Map<String,Object> recognizeJson(List<byte[]> images,String prompt,ObjectNode schema){calls++;throw new ServiceException("synthetic API failure",503);}
    }
    @Configuration public static class Config extends BatchProgressMysqlTest.Config {
        @Bean @Override public MockEnvironment batchEnvironment(){MockEnvironment e=super.batchEnvironment();if(System.getenv("FORGEFLOW_TEST_OCR_SCRIPT")!=null)e.setProperty("forgeflow.recognition.ocr-script",System.getenv("FORGEFLOW_TEST_OCR_SCRIPT"));if(System.getenv("FORGEFLOW_TEST_SHADOW_SCRIPT")!=null)e.setProperty("forgeflow.recognition.shadow-script",System.getenv("FORGEFLOW_TEST_SHADOW_SCRIPT"));if(System.getenv("FORGEFLOW_TEST_SHADOW_PYTHON")!=null)e.setProperty("forgeflow.recognition.shadow-python",System.getenv("FORGEFLOW_TEST_SHADOW_PYTHON"));return e;}
        @Bean @Override public ArtworkRecognitionService model(OrderAccess a){return new FakeModel(a);}
        @Bean public ProgressImagePreviewService preview(JdbcTemplate j,OrderAccess a,MockEnvironment e){return new ProgressImagePreviewService(j,a,e);}
        @Bean public RecognitionLoopService loop(JdbcTemplate j,OrderAccess a,OrderArtworkService ar,ProgressImagePreviewService pr,ArtworkRecognitionService m,BatchEvidenceStore s,PlatformTransactionManager t,MockEnvironment e){return new RecognitionLoopService(j,a,ar,pr,m,s,t,e);}
        @Bean public RecognitionTaskService tasks(JdbcTemplate j,OrderAccess a,BatchEvidenceStore s,PlatformTransactionManager t){return new RecognitionTaskService(j,a,s,t);}
    }
    private AnnotationConfigApplicationContext context;private JdbcTemplate jdbc;private RecognitionLoopService loop;private RecognitionTaskService tasks;private OrderManagementService orders;private OrderArtworkService artwork;private FakeModel model;private String design;
    @Before public void setup(){
        Assume.assumeTrue("Requires dedicated fifth schema and private directories",System.getenv("FORGEFLOW_BATCH_TEST_URL")!=null&&System.getenv("FORGEFLOW_BATCH_TEST_EVIDENCE_DIR")!=null&&System.getenv("FORGEFLOW_BATCH_TEST_ARTWORK_DIR")!=null);
        context=new AnnotationConfigApplicationContext(Config.class);jdbc=context.getBean(JdbcTemplate.class);loop=context.getBean(RecognitionLoopService.class);tasks=context.getBean(RecognitionTaskService.class);orders=context.getBean(OrderManagementService.class);artwork=context.getBean(OrderArtworkService.class);model=(FakeModel)context.getBean(ArtworkRecognitionService.class);login(1,"*:*:*");
        for(String t:Arrays.asList("badge_visual_annotation","badge_recognition_review_task"))assertEquals(Integer.valueOf(1),jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name=?",Integer.class,t));
    }
    @After public void close(){SecurityContextHolder.clearContext();if(context!=null)context.close();}
    private static void login(long id,String... permissions){SysUser user=new SysUser();user.setUserId(id);user.setUserName("loop-test-"+id);LoginUser principal=new LoginUser(id,1L,user,new HashSet<>(Arrays.asList(permissions)));SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal,null,Collections.emptyList()));}
    private static Map<String,Object> map(Object... values){Map<String,Object> out=new LinkedHashMap<>();for(int i=0;i<values.length;i+=2)out.put(String.valueOf(values[i]),values[i+1]);return out;}
    private MockMultipartFile image(String name)throws Exception{BufferedImage b=new BufferedImage(600,160,BufferedImage.TYPE_INT_RGB);Graphics2D g=b.createGraphics();g.setColor(Color.WHITE);g.fillRect(0,0,600,160);g.setColor(Color.BLACK);g.setFont(new Font("Arial",Font.PLAIN,80));g.drawString("970104G01",10,100);g.dispose();ByteArrayOutputStream bytes=new ByteArrayOutputStream();ImageIO.write(b,"png",bytes);return new MockMultipartFile("file",name,"image/png",bytes.toByteArray());}
    private long order(){design=String.format(Locale.ROOT,"25%04dZ%02d",new Random().nextInt(10000),new Random().nextInt(100));return ((Number)orders.create(map("createOperationId",UUID.randomUUID().toString(),"productionSheet",map("designNo",design,"productName","SYNTHETIC LOOP"))).get("workorderId")).longValue();}
    private long reference(long order)throws Exception{return ((Number)artwork.upload(order,UUID.randomUUID().toString(),null,image("ref.png")).get("artworkId")).longValue();}
    private String hash(MockMultipartFile f)throws Exception{return OrderFields.sha(f.getBytes());}
    private String state(long order){return OrderFields.json(jdbc.queryForList("SELECT stage_id,stage_status,attempt_no,received_at,completed_at FROM badge_order_stage WHERE workorder_id=? ORDER BY stage_id",order))+OrderFields.json(jdbc.queryForMap("SELECT current_stage_id,version,flow_status FROM badge_order_flow WHERE workorder_id=?",order));}
    @Test public void previewNeverCallsApiWithoutConsentAndDoesNotAdvanceFlow()throws Exception{
        long id=order();reference(id);String before=state(id);MockMultipartFile f=image(design+".png");
        Map<String,Object> p=loop.preview(UUID.randomUUID().toString(),f,false,"PARTIAL",null,null,null,null,null,null);
        assertEquals(before,state(id));assertEquals(false,p.get("progressApplied"));assertEquals(true,p.get("manualConfirmation"));assertEquals("not_consented",((Map<?,?>)p.get("api")).get("state"));assertEquals(0,model.calls);assertEquals(hash(f),p.get("sourceSha256"));
        Map<String,Object> roi=loop.preview(UUID.randomUUID().toString(),f,true,"MULTIPLE",100,100,500,500,null,null);
        assertEquals(before,state(id));assertTrue(model.calls>=1);assertEquals("partial",((Map<?,?>)roi.get("api")).get("state"));assertNotEquals(hash(f),roi.get("analysisSha256"));
    }
    @Test public void installedLocalOcrAndShadowRunAsSuggestionsOnly()throws Exception{
        Assume.assumeTrue("Requires configured local OCR and shadow model",System.getenv("FORGEFLOW_TEST_OCR_SCRIPT")!=null&&System.getenv("FORGEFLOW_TEST_SHADOW_SCRIPT")!=null&&System.getenv("FORGEFLOW_TEST_SHADOW_PYTHON")!=null);
        long id=order();reference(id);String before=state(id);MockMultipartFile f=image(design+".png");Map<String,Object> p=loop.preview(UUID.randomUUID().toString(),f,false,"SINGLE",null,null,null,null,null,null);
        Map<?,?> ocr=(Map<?,?>)p.get("ocr"),shadow=(Map<?,?>)p.get("shadow");assertEquals("ok",ocr.get("state"));assertTrue(((List<?>)ocr.get("codes")).contains("970104G01"));assertEquals("ok",shadow.get("state"));assertEquals(false,shadow.get("calibrated"));assertEquals(false,shadow.get("automaticDecision"));assertEquals(false,shadow.get("automaticUpdate"));assertEquals(before,state(id));assertEquals(0,model.calls);
    }
    @Test public void manualReviewBindsExactHashAndRoiAndNeverUpdatesFlow()throws Exception{
        long id=order(),aid=reference(id);String before=state(id);MockMultipartFile f=image("photo.png"),ref=image("ref.png");String sha=hash(f),refSha=hash(ref),op=UUID.randomUUID().toString();
        assertThrows(ServiceException.class,()->loop.review(op,f,sha,refSha,"0000000000000000000000000000000000000000000000000000000000000000",id,aid,"MATCH","ok","PARTIAL",null,null,null,null,null,null));
        Map<String,Object> a=loop.review(op,f,sha,refSha,sha,id,aid,"MATCH","ok","PARTIAL",null,null,null,null,null,null);
        assertEquals(false,a.get("progressApplied"));assertEquals(false,a.get("replayed"));assertEquals(a.get("annotationId"),loop.receipt(op).get("annotationId"));
        long annotationId=((Number)a.get("annotationId")).longValue();assertEquals(1,((List<?>)loop.reviews(annotationId-1,false).get("items")).size());assertArrayEquals(f.getBytes(),(byte[])loop.reviewContent(annotationId).get("bytes"));
        login(987654321L,"mes:pro:workorder:list","mes:order:artwork:read","mes:order:artwork:upload");assertTrue(((List<?>)loop.reviews(annotationId-1,false).get("items")).isEmpty());assertThrows(ServiceException.class,()->loop.reviewContent(annotationId));assertThrows(ServiceException.class,()->loop.reviews(annotationId-1,true));login(1,"*:*:*");
        jdbc.update("UPDATE badge_visual_annotation SET source_sha256=? WHERE annotation_id=?","0000000000000000000000000000000000000000000000000000000000000000",annotationId);assertTrue(((List<?>)loop.reviews(annotationId-1,false).get("items")).isEmpty());jdbc.update("UPDATE badge_visual_annotation SET source_sha256=? WHERE annotation_id=?",sha,annotationId);
        jdbc.update("UPDATE badge_visual_annotation SET reference_sha256=? WHERE annotation_id=?","0000000000000000000000000000000000000000000000000000000000000000",annotationId);assertTrue(((List<?>)loop.reviews(annotationId-1,false).get("items")).isEmpty());jdbc.update("UPDATE badge_visual_annotation SET reference_sha256=? WHERE annotation_id=?",refSha,annotationId);

        assertEquals(true,loop.review(op,f,sha,refSha,sha,id,aid,"MATCH","ok","PARTIAL",null,null,null,null,null,null).get("replayed"));
        assertThrows(ServiceException.class,()->loop.review(op,f,sha,refSha,sha,id,aid,"DIFFERENT","ok","PARTIAL",null,null,null,null,null,null));
        Map<String,Object> preview=loop.preview(UUID.randomUUID().toString(),f,false,"MULTIPLE",100,100,500,500,null,null);String roiSha=String.valueOf(preview.get("analysisSha256"));
        Map<String,Object> b=loop.review(UUID.randomUUID().toString(),f,sha,refSha,roiSha,id,aid,"MATCH","roi","MULTIPLE",null,100,100,500,500,null);
        assertEquals("REGION_CONFIRMED",jdbc.queryForObject("SELECT review_status FROM badge_visual_annotation WHERE annotation_id=?",String.class,b.get("annotationId")));
        Map<String,Object> second=loop.preview(UUID.randomUUID().toString(),f,false,"MULTIPLE",300,100,500,500,null,null);
        Map<String,Object> c=loop.review(UUID.randomUUID().toString(),f,sha,refSha,String.valueOf(second.get("analysisSha256")),id,aid,"MATCH","second roi","MULTIPLE",null,300,100,500,500,null);
        assertNotEquals(jdbc.queryForObject("SELECT case_key FROM badge_visual_annotation WHERE annotation_id=?",String.class,a.get("annotationId")),jdbc.queryForObject("SELECT case_key FROM badge_visual_annotation WHERE annotation_id=?",String.class,b.get("annotationId")));
        assertNotEquals(jdbc.queryForObject("SELECT case_key FROM badge_visual_annotation WHERE annotation_id=?",String.class,b.get("annotationId")),jdbc.queryForObject("SELECT case_key FROM badge_visual_annotation WHERE annotation_id=?",String.class,c.get("annotationId")));assertEquals(before,state(id));
    }
    @Test public void reviewExportCursorAdvancesAcrossFullyFilteredPages()throws Exception{
        long id=order(),aid=reference(id);MockMultipartFile f=image("photo.png"),ref=image("ref.png");String sha=hash(f),refSha=hash(ref);
        Map<String,Object> a=loop.review(UUID.randomUUID().toString(),f,sha,refSha,sha,id,aid,"MATCH","ok","UNKNOWN",null,null,null,null,null,null);long start=((Number)a.get("annotationId")).longValue();
        for(int i=0;i<101;i++)jdbc.update("INSERT INTO badge_visual_annotation(event_key,case_key,item_id,label_scope,source_kind,source_id,reference_kind,reference_id,workorder_id,serial_no,source_sha256,reference_sha256,review_status,rationale,label_source,actor_user_id,created_at) SELECT SHA2(UUID(),256),SHA2(UUID(),256),UUID(),label_scope,source_kind,source_id,reference_kind,reference_id,workorder_id,serial_no,source_sha256,reference_sha256,'PENDING',rationale,label_source,actor_user_id,NOW() FROM badge_visual_annotation WHERE annotation_id=?",start);
        Map<String,Object> first=loop.reviews(start,false);assertTrue(((List<?>)first.get("items")).isEmpty());assertEquals(true,first.get("hasMore"));long cursor=((Number)first.get("nextAfterId")).longValue();assertTrue(cursor>start);
        Map<String,Object> second=loop.reviews(cursor,false);assertTrue(((List<?>)second.get("items")).isEmpty());assertEquals(false,second.get("hasMore"));assertTrue(((Number)second.get("nextAfterId")).longValue()>cursor);
    }
    @Test public void pendingTaskSupportsUnknownOrderPrivateAccessIdempotencyAndBoundResolution()throws Exception{
        long id=order(),aid=reference(id);String before=state(id);MockMultipartFile f=image("photo.png"),ref=image("ref.png");String sha=hash(f),refSha=hash(ref),op=UUID.randomUUID().toString();
        Map<String,Object> task=tasks.create(op,f,sha,sha,"UNKNOWN","无候选",null,null,null,null,null,null);String tid=String.valueOf(task.get("taskId"));assertEquals("PENDING",task.get("status"));assertEquals(false,task.get("progressApplied"));assertArrayEquals(f.getBytes(),(byte[])tasks.content(tid).get("bytes"));
        assertEquals(tid,tasks.create(op,f,sha,sha,"UNKNOWN","无候选",null,null,null,null,null,null).get("taskId"));assertThrows(ServiceException.class,()->tasks.create(op,f,sha,sha,"UNKNOWN","different",null,null,null,null,null,null));
        login(987654321L,"mes:pro:workorder:list","mes:order:artwork:read","mes:order:artwork:upload");assertThrows(ServiceException.class,()->tasks.content(tid));assertThrows(ServiceException.class,()->tasks.list(true));
        login(1,"*:*:*");Map<String,Object> review=loop.review(UUID.randomUUID().toString(),f,sha,refSha,sha,id,aid,"DIFFERENT","not match","UNKNOWN",null,null,null,null,null,null);String resolve=UUID.randomUUID().toString();Map<String,Object> body=map("operationId",resolve,"expectedVersion",0,"outcome","REVIEWED","annotationId",review.get("annotationId"),"reason","");
        Map<String,Object> done=tasks.resolve(tid,body);assertEquals("RESOLVED",done.get("status"));assertEquals(resolve,done.get("operationId"));assertEquals(true,tasks.resolve(tid,body).get("replayed"));assertEquals(before,state(id));
    }
}
