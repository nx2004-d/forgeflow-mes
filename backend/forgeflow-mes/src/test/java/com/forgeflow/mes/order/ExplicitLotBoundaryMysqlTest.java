package com.forgeflow.mes.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.common.core.domain.entity.SysRole;
import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.badge.mapper.BadgeOrderFlowMapper;
import com.forgeflow.mes.badge.service.BadgeFlowActionService;
import com.forgeflow.mes.badge.service.BadgeOrderFlowService;
import com.forgeflow.mes.order.batch.BatchEvidenceStore;
import com.forgeflow.mes.order.boxing.PackingTotals;
import com.forgeflow.mes.order.quality.QualityService;
import com.forgeflow.mes.order.routing.RouteWorkService;
import com.forgeflow.mes.printing.PrintingArchiveService;
import com.forgeflow.mes.printing.PrintingArrivalDispatchController;
import org.junit.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import static org.junit.Assert.*;

/** Real endpoint services on a disposable transaction. Each legacy control uses the same synthetic rows. */
public class ExplicitLotBoundaryMysqlTest {
    private final long who=ThreadLocalRandom.current().nextLong(920000000000L,980000000000L);
    private final String serial=String.valueOf(ThreadLocalRandom.current().nextLong(940000000000L,960000000000L));
    private final Map<String,Long> stages=new LinkedHashMap<>();
    private JdbcTemplate db;
    private DataSourceTransactionManager manager;
    private TransactionTemplate tx;
    private long order;
    private Path work;
    private BatchEvidenceStore files;
    private BadgeFlowActionService actions;
    private final List<String> saved=new ArrayList<>();

    @Before public void setup() throws Exception {
        String url=System.getenv("FORGEFLOW_PACKAGING_HANDOFF_TEST_URL");
        String evidence=System.getenv("FORGEFLOW_PACKAGING_HANDOFF_TEST_EVIDENCE");
        Assume.assumeTrue("Requires disposable local MySQL and private synthetic evidence",url!=null && evidence!=null);
        assertTrue(url.matches("jdbc:mysql://127[.]0[.]0[.]1:[0-9]+/forgeflow_test([?].+)?"));
        DriverManagerDataSource source=new DriverManagerDataSource(url,System.getenv("FORGEFLOW_PACKAGING_HANDOFF_TEST_USER"),
            System.getenv("FORGEFLOW_PACKAGING_HANDOFF_TEST_PASSWORD"));
        db=new JdbcTemplate(source);
        assertEquals("forgeflow_test",db.queryForObject("SELECT DATABASE()",String.class));
        manager=new DataSourceTransactionManager(source);
        tx=new TransactionTemplate(manager);
        work=Files.createDirectory(Paths.get(evidence).resolve("lot-boundary-"+uuid()));
        files=new BatchEvidenceStore(new MockEnvironment().withProperty("forgeflow.batch.evidence-dir",work.toString()));
        BadgeOrderFlowMapper mapper=new BadgeOrderFlowMapper(db);
        actions=new BadgeFlowActionService(db,new BadgeOrderFlowService(mapper,null,manager,"",true),manager,true);
        // Controller calls use savepoints so they can see the enclosing transaction's uncommitted fixtures.
        TransactionTemplate nested=(TransactionTemplate)ReflectionTestUtils.getField(actions,"tx");
        assertNotNull(nested);
        nested.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
    }

    @After public void cleanup() throws Exception {
        SecurityContextHolder.clearContext();
        if(work!=null) {
            for(String key:saved) Files.deleteIfExists(files.path(key));
            Files.deleteIfExists(work.resolve("uploads"));
            Files.deleteIfExists(work);
        }
    }

    private void fixture(String current) {
        order=insert("INSERT INTO pro_workorder(workorder_code,workorder_name,order_source,product_id,product_code,product_name,"+
            "unit_of_measure,quantity,quantity_specified,ancestors,serial_no,status,design_no,plating_requirements) VALUES "+
            "(?,'Fixture','SELF',0,'FIXTURE','Fixture','EA',1000,1,'0',?,'CONFIRMED',?,'test')",uuid(),serial,"TEST-"+serial);
        long flow=insert("INSERT INTO badge_order_flow(workorder_id,flow_status,qr_payload,create_operation_id,created_by,created_at,"+
            "updated_at,template_version) VALUES (?,'ACTIVE','Fixture',UUID(),?,NOW(),NOW(),'explicit-v1')",order,who);
        boolean past=true;
        for(String n:Arrays.asList("002","005","008","009","011","026","016","017","020","021")) {
            String code="FORGEFLOW-N"+n;
            long dept=insert("INSERT INTO md_workshop(workshop_code,workshop_name,enable_flag) VALUES (?,?,'Y')",code,"Fixture-"+n);
            String state=n.equals(current)?"IN_PROGRESS":past?"DONE":"BLOCKED";
            stages.put(n,insert("INSERT INTO badge_order_stage(workorder_id,flow_id,seq_no,workshop_id,workshop_code_snapshot,"+
                "workshop_name_snapshot,stage_status,updated_at) VALUES (?,?,?,?,?,?,?,NOW())",order,flow,stages.size()+1,dept,code,"Fixture-"+n,state));
            if(n.equals(current)) {
                past=false;
                db.update("INSERT INTO badge_user_department(user_id,workshop_id) VALUES (?,?)",who,dept);
            }
        }
        db.update("UPDATE badge_order_flow SET current_stage_id=? WHERE flow_id=?",stages.get(current),flow);
    }

    private void login(String grant) {
        SysUser person=new SysUser();
        person.setUserId(who);
        person.setUserName("fixture-"+who);
        if("mes:stamping:work".equals(grant)||"mes:coloring:work".equals(grant)) {
            SysRole role=new SysRole();
            role.setRoleKey("mes:coloring:work".equals(grant)?"coloring_operator":"stamping_operator");
            role.setStatus("0");
            person.setRoles(Collections.singletonList(role));
        }
        LoginUser user=new LoginUser(who,1L,person,Collections.singleton(grant));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user,null,Collections.emptyList()));
    }

    private long scalar(String sql,Object... args) { return db.queryForObject(sql,Long.class,args); }
    private long insert(String sql,Object... args) { db.update(sql,args); return scalar("SELECT LAST_INSERT_ID()"); }
    private static String uuid() { return UUID.randomUUID().toString(); }
    private void legacy() {
        db.update("UPDATE badge_order_flow SET template_version='legacy-v1' WHERE workorder_id=?",order);
    }

    @Test public void oldReceiptTrialCannotInventAFullOrderDeliveryOnExplicitFlows() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();
            fixture("016");
            login("mes:printing:work");
            db.update("INSERT INTO mes_stage_exception_trial(workorder_id) VALUES (?)",order);
            StageExceptionService old=new StageExceptionService(db);
            LoginUser user=(LoginUser)SecurityContextHolder.getContext().getAuthentication().getPrincipal();
            long stage=stages.get("016");
            old.recordNormalReceipt(order,stage,uuid(),user);
            assertEquals(0L,scalar("SELECT COUNT(*) FROM mes_stage_exception_case WHERE workorder_id=?",order));
            assertEquals(false,old.context(order).get("enabled"));
            legacy();
            old.recordNormalReceipt(order,stage,uuid(),user);
            assertEquals(1000L,scalar("SELECT quantity FROM mes_stage_exception_case WHERE workorder_id=?",order));
            assertEquals(true,old.context(order).get("enabled"));
        });
    }

    @Test public void latestOrderDateCannotGrantLegacyPrintingArtworkAccess() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();
            fixture("005");
            login("mes:printing:work");
            db.update("UPDATE pro_workorder SET order_date='9999-12-31' WHERE workorder_id=?",order);
            PrintingArchiveService archive=new PrintingArchiveService(db,new ObjectMapper(),new MockEnvironment());
            assertFalse(archive.canViewOrderArtwork(order));
            legacy();
            assertTrue(archive.canViewOrderArtwork(order));
        });
    }

    @Test public void oldPrintingQueueCannotOfferUnmeasuredSampleOrBulkMovement() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();
            fixture("016");
            login("mes:printing:work");
            PrintingArrivalDispatchController old=new PrintingArrivalDispatchController(db,null,actions);
            // Other committed legacy orders may legitimately remain for this fixture operator on rerun.
            assertEquals(0,offeredToOperator(old));
            legacy();
            assertEquals(1,offeredToOperator(old));
        });
    }

    private long offeredToOperator(PrintingArrivalDispatchController old) {
        List<?> rows=(List<?>)old.myOrders().get("data");
        return rows.stream().filter(row->((Number)((Map<?,?>)row).get("workorderId")).longValue()==order).count();
    }

    @Test public void oldColoringCompletionCannotSkipLotReceiptAndInspection() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();
            fixture("011");
            login("mes:coloring:work");
            long stage=stages.get("011");
            db.update("UPDATE badge_order_stage SET workshop_name_snapshot='上色' WHERE stage_id=?",stage);
            assertThrows(ServiceException.class,()->actions.batchTransaction(order,ctx->ctx.completeColoring(stage,uuid(),1000)));
            assertEquals(stage,scalar("SELECT current_stage_id FROM badge_order_flow WHERE workorder_id=?",order));
            legacy();
            actions.batchTransaction(order,ctx->ctx.completeColoring(stage,uuid(),1000));
            assertEquals(stages.get("026").longValue(),scalar("SELECT current_stage_id FROM badge_order_flow WHERE workorder_id=?",order));
        });
    }

    @Test public void oldQualityHistoryAndActionCannotReadOrDecideALotInspection() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();
            packaging();
            long check=inspection("020",10,1);
            db.update("UPDATE mes_quality_check SET status='OPEN' WHERE id=?",check);
            lot("020","PASS",9,null,check);
            QualityService old=new QualityService(db,new OrderAccess(db,new BadgeOrderFlowMapper(db)),null,files);
            Map<String,Object> decision=new HashMap<>();
            decision.put("operationId",uuid());
            decision.put("action","SCRAP");
            decision.put("remark","合成核验");
            for(String grant:Arrays.asList("mes:packaging-qc:work","badge:progress:report:any","badge:flow:rework:approve")) {
                login(grant);
                assertEquals(0,old.center("HISTORY",serial,1,check).get("total"));
                assertEquals(0,old.center("OPEN",serial,1,check).get("total"));
                assertEquals(Integer.valueOf(403),assertThrows(ServiceException.class,()->old.photo(check)).getCode());
                assertEquals(Integer.valueOf(403),assertThrows(ServiceException.class,()->old.action(check,decision)).getCode());
            }
            assertEquals(0L,scalar("SELECT COUNT(*) FROM mes_quality_action WHERE check_id=?",check));
            legacy();
            db.update("UPDATE mes_quality_check SET origin='NATIVE' WHERE id=?",check);
            assertEquals(1,old.center("HISTORY",serial,1,check).get("total"));
        });
    }

    @Test public void oldStampingRoutingCannotCreateUnverifiedProductionForANewOrder() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();
            fixture("005");
            login("badge:progress:report:any");
            StampingMaterialRoutingController old=new StampingMaterialRoutingController(db);
            StampingMaterialRoutingController.Routing input=new StampingMaterialRoutingController.Routing();
            input.workorderId=order;
            input.stageId=stages.get("005");
            input.attemptNo=1;
            input.quantity=1000;
            input.materialGroup="IRON";
            assertThrows(ServiceException.class,()->old.route(input));
            assertEquals(0L,scalar("SELECT COUNT(*) FROM mes_stamping_order WHERE workorder_id=?",order));
            legacy();
            old.route(input);
            assertEquals(1000L,scalar("SELECT iron_quantity FROM mes_stamping_order WHERE workorder_id=?",order));
        });
    }

    @Test public void oldStampingPhotoEndpointCannotClaimANewOrder() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();
            fixture("005");
            login("mes:stamping:work");
            db.update("INSERT INTO mes_stamping_order(workorder_id,iron_quantity) VALUES (?,5)",order);
            StampingInspectionService old=new StampingInspectionService(db,new StagePhotoService(db,null,files,manager));
            assertThrows(ServiceException.class,()->old.inspectionPhotos(order,1,"Fixture"));
            legacy();
            assertTrue(old.inspectionPhotos(order,1,"Fixture").isEmpty());
        });
    }

    @Test public void oldPlatingDispatchCannotUseTheCustomerOrderAsSampleSupply() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();
            fixture("008");
            login("mes:plating:work");
            PlatingService old=new PlatingService(db,manager,null,files,new ObjectMapper(),null);
            assertTrue(((List<?>)old.eligible("BEFORE",serial,1,10).get("rows")).isEmpty());
            Map<String,Object> hidden=old.dispatchSources("BEFORE",String.valueOf(order)).get(0);
            assertEquals(false,hidden.get("eligible"));
            assertNull(hidden.get("stageId"));
            assertNull(hidden.get("stageCapacityQuantity"));
            assertFalse(hidden.containsKey("platingRequirements"));
            legacy();
            assertEquals(1,((List<?>)old.eligible("BEFORE",serial,1,10).get("rows")).size());
            assertEquals(stages.get("008"),old.dispatchSources("BEFORE",String.valueOf(order)).get(0).get("stageId"));
        });
    }

    @Test public void oldRouteMatchingDoesNotTreatHeldSamplesAsUnplannedRoutes() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();
            fixture("026");
            login("mes:route:manage");
            db.update("INSERT INTO mes_order_route(workorder_id,craft,material,needs_print,reuse_mould,source) VALUES (?, '烤漆','铁',1,0,'WEB')",order);
            db.update("UPDATE badge_order_flow SET flow_status='ON_HOLD' WHERE workorder_id=?",order);
            db.update("UPDATE badge_order_stage SET stage_status='SAMPLE_HOLD' WHERE stage_id=?",stages.get("026"));
            BadgeOrderFlowMapper mapper=new BadgeOrderFlowMapper(db);
            RouteWorkService old=new RouteWorkService(db,mapper,null,new OrderAccess(db,mapper),null);
            assertTrue(old.queue("unmatched",serial).isEmpty());
            legacy();
            assertEquals(1,old.queue("unmatched",serial).size());
        });
    }

    private long policy;
    private CommercePhotos photos;
    private PackagingInspectionService packaging;

    private void packaging() {
        fixture("020");
        login("mes:packaging-qc:work");
        db.update("UPDATE badge_order_stage SET attempt_no=2 WHERE stage_id=?",stages.get("020"));
        long art=insert("INSERT INTO pro_workorder_artwork(workorder_id,upload_operation_id,uploaded_by,original_name,storage_key,"+
            "mime_type,size_bytes,sha256,width_px,height_px,status,created_at) VALUES (?,UUID(),?,'fixture.png',UUID(),"+
            "'image/png',12,SHA2(UUID(),256),1,1,'READY',NOW())",order,who);
        db.update("INSERT INTO mes_order_execution(workorder_id,phase,sample_round,revision,state,spec_json,issues_json,source,"+
            "content_hash,artwork_id,opened_by) VALUES (?,'BULK',0,1,'ACTIVE','{\"sample\":false}','[]','WEB',SHA2(UUID(),256),?,?)",order,art,who);
        policy=insert("INSERT INTO mes_quality_policy(workorder_id,start_after,enabled,strict_photos,modes,actor) "+
            "VALUES (?,0,1,1,'{}',?)",order,who);
        photos=new CommercePhotos(db,files,actions);
        packaging=new PackagingInspectionService(db,null,actions,photos);
    }

    private long lot(String n,String state,int qty,Long parent,Long check) {
        return insert("INSERT INTO mes_route_lot(workorder_id,stage_id,attempt_no,revision,phase,sample_round,state,quantity,"+
            "initial_qty,actor,parent_id,check_id) VALUES (?,?,?,1,'BULK',0,?,?,?,?,?,?)",order,stages.get(n),
            "020".equals(n)?2:1,state,qty,qty,who,parent,check);
    }

    private long inspection(String n,int qty,int rejects) {
        return insert("INSERT INTO mes_quality_check(stage_id,attempt_no,batch_key,check_key,round_no,policy_id,mode,origin,"+
            "quantity,rejected,status,reason,disposition,remark,actor,operation_id,request_hash) "+
            "VALUES (?,?,UUID(),SHA2(UUID(),256),1,?,'SPECIAL','LOT',?,?,?,'',?,'',?,UUID(),SHA2(UUID(),256))",
            stages.get(n),"020".equals(n)?2:1,policy,qty,rejects,rejects==0?"PASS":"CLOSED",rejects==0?"":"SCRAP",who);
    }

    private long finalPhoto() {
        byte[] png=Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=");
        long photo=((Number)photos.upload(order,0,uuid(),"PACKAGING",
            new MockMultipartFile("file","synthetic.png","image/png",png)).get("photoId")).longValue();
        saved.add(db.queryForObject("SELECT storage_key FROM mes_commerce_photo WHERE photo_id=?",String.class,photo));
        return photo;
    }

    private Map<String,Object> pack(long photo) { return packaging.addFinalPhoto(order,2,0,photo); }
    private Map<String,Object> box(long version) {
        PackagingInspectionService.BoxInput input=new PackagingInspectionService.BoxInput();
        input.operationId=uuid();
        input.attemptNo=2;
        input.version=version;
        return packaging.box(order,input);
    }

    @Test public void legacyWholeOrderReviewCannotBypassUninspectedOrMissingSupply() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();
            packaging();
            long lot=lot("020","WAIT_CHECK",980,null,null);
            long photo=finalPhoto();
            PackagingInspectionService.ReviewInput body=new PackagingInspectionService.ReviewInput();
            body.attemptNo=2;body.version=0L;body.photoId=photo;body.batchNo="Fixture";
            body.expected=body.actual=BigDecimal.valueOf(1000);
            body.photoPass=body.quantityPass=true;
            assertThrows(ServiceException.class,()->packaging.review(order,body));
            assertFalse((Boolean)packaging.orders(serial).get(0).get("canReview"));
            assertThrows(ServiceException.class,()->pack(photo));
            db.update("UPDATE mes_route_lot SET state='PASS',check_id=? WHERE lot_id=?",inspection("020",980,0),lot);
            assertThrows(ServiceException.class,()->pack(photo));
            assertEquals(0,scalar("SELECT COUNT(*) FROM mes_packaging_qc_batch WHERE workorder_id=?",order));
            assertEquals(0,scalar("SELECT COUNT(*) FROM mes_commerce_photo WHERE photo_id=? AND subject IS NOT NULL",photo));
        });
    }

    @Test public void qualifiedBulkAloneFeedsFinalPhotoBoxesAndShipmentRecheck() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();
            packaging();
            long one=lot("020","PASS",600,null,inspection("020",600,0));
            long check=inspection("020",500,80);
            long two=lot("020","PASS",420,null,check);
            lot("020","LOSS",80,null,check);
            long sample=lot("020","PASS",5,null,null),old=lot("020","PASS",77,null,null);
            db.update("UPDATE mes_route_lot SET phase='SAMPLE',sample_round=1 WHERE lot_id=?",sample);
            db.update("UPDATE mes_route_lot SET attempt_no=1 WHERE lot_id=?",old);
            Map<String,Object> preview=packaging.orders(serial).get(0);
            assertEquals(true,preview.get("lotBased"));
            assertEquals(true,preview.get("canAddFinalPhoto"));
            assertEquals(1020L,((Number)preview.get("qualifiedQuantity")).longValue());
            long photo=finalPhoto();
            db.update("UPDATE mes_route_lot SET quantity=599 WHERE lot_id=?",one);
            assertThrows(ServiceException.class,()->pack(photo));
            db.update("UPDATE mes_route_lot SET quantity=600 WHERE lot_id=?",one);
            db.update("INSERT INTO mes_route_issue(workorder_id,lot_id,kind,status,quantity,reason,actor) "+
                "VALUES (?,?,'DIFFERENCE','OPEN',1,'fixture',?)",order,two,who);
            assertThrows(ServiceException.class,()->pack(photo));
            db.update("UPDATE mes_route_issue SET status='CLOSED' WHERE workorder_id=?",order);
            db.update("UPDATE mes_route_lot SET paused_at=NOW() WHERE lot_id=?",two);
            assertThrows(ServiceException.class,()->pack(photo));
            db.update("UPDATE mes_route_lot SET paused_at=NULL WHERE lot_id=?",two);
            assertEquals(true,pack(photo).get("canBox"));
            assertEquals(true,pack(photo).get("canBox"));
            assertEquals(2L,scalar("SELECT COUNT(*) FROM mes_packaging_route_lot WHERE lot_id IN (?,?)",one,two));
            assertEquals(2L,scalar("SELECT COUNT(*) FROM mes_route_lot WHERE workorder_id=? AND state='PACKED'",order));
            Map<String,Object> boxed=box(1L);
            assertEquals(1000L,boxed.get("boxedQuantity"));
            assertEquals(20L,boxed.get("spareQuantity"));
            assertEquals("",PackingTotals.read(db,order).get("blockedReason"));
            db.update("UPDATE mes_route_lot SET quantity=419 WHERE lot_id=?",two);
            assertNotEquals("",PackingTotals.read(db,order).get("blockedReason"));
            db.update("UPDATE mes_route_lot SET quantity=420 WHERE lot_id=?",two);
            db.update("UPDATE mes_route_issue SET status='OPEN' WHERE workorder_id=?",order);
            assertNotEquals("",PackingTotals.read(db,order).get("blockedReason"));
        });
    }

    @Test public void mergedPackagingTracesEachShippedOriginAndExcludesUnboxedSpare() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();
            packaging();
            long plate=lot("009","PASS",600,null,inspection("009",600,0));
            db.update("UPDATE mes_route_lot SET quantity=0,supplier='fixture-plant' WHERE lot_id=?",plate);
            long first=lot("020","PASS",600,plate,inspection("020",600,0));
            long second=lot("020","PASS",400,null,inspection("020",400,0));
            db.update("UPDATE mes_route_lot SET quantity=0 WHERE lot_id IN (?,?)",first,second);
            long combined=lot("020","PASS",1000,null,null);
            long spare=lot("020","PASS",20,null,inspection("020",20,0));
            db.update("INSERT INTO mes_route_merge(lot_id,source_id,quantity) VALUES (?,?,600),(?,?,400)",
                combined,first,combined,second);
            long photo=finalPhoto();
            db.update("UPDATE mes_route_merge SET quantity=399 WHERE lot_id=? AND source_id=?",combined,second);
            assertThrows(ServiceException.class,()->pack(photo));
            db.update("UPDATE mes_route_merge SET quantity=400 WHERE lot_id=? AND source_id=?",combined,second);
            db.update("UPDATE mes_route_lot SET state='LOSS' WHERE lot_id=?",second);
            assertThrows(ServiceException.class,()->pack(photo));
            db.update("UPDATE mes_route_lot SET state='PASS' WHERE lot_id=?",second);
            pack(photo);
            box(1L);
            CustomerService sales=new CustomerService(db,actions,photos,null);
            List<Map<String,Object>> choices=ReflectionTestUtils.invokeMethod(sales,"batches",order);
            assertNotNull(choices);
            Map<String,Object> source=choices.stream().filter(r->("LOT:"+plate).equals(r.get("batchRef"))).findFirst().get();
            assertTrue(source.get("label").toString().contains("fixture-plant"));
            assertEquals(1,((List<?>)source.get("inspectionHistory")).size());
            assertTrue(choices.stream().noneMatch(r->("LOT:"+spare).equals(r.get("batchRef"))));
        });
    }
}
