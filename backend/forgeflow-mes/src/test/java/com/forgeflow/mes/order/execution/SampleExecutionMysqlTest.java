package com.forgeflow.mes.order.execution;

import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.badge.mapper.BadgeOrderFlowMapper;
import com.forgeflow.mes.badge.service.BadgeFlowActionService;
import com.forgeflow.mes.badge.service.BadgeOrderFlowService;
import com.forgeflow.mes.order.*;
import com.forgeflow.mes.order.batch.BatchEvidenceStore;
import org.junit.*;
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
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import static org.junit.Assert.*;

/** Disposable, rolled-back fixtures. Production and inspection work between checkpoints is simulated. */
public class SampleExecutionMysqlTest {
    private final long actorBase=ThreadLocalRandom.current().nextLong(900000000000L,990000000000L);
    private final long maker=actorBase+1,owner=actorBase+2,opener=actorBase+3,other=actorBase+4;
    private final String mouldPerm="mes:mould:intake",salesPerm="mes:sales:work",openPerm="mes:pro:workorder:add";
    private JdbcTemplate db;
    private TransactionTemplate tx;
    private MouldIntakeController mould;
    private SampleService samples;
    private BatchEvidenceStore files;
    private Path work;
    private byte[] image;
    private final List<String> saved=new ArrayList<>();

    @Before public void setup() throws Exception {
        String url=System.getenv("FORGEFLOW_PACKAGING_HANDOFF_TEST_URL");
        String storage=System.getenv("FORGEFLOW_PACKAGING_HANDOFF_TEST_EVIDENCE");
        Assume.assumeTrue("Requires disposable loopback MySQL and private synthetic evidence",url!=null && storage!=null);
        assertTrue(url.matches("jdbc:mysql://127[.]0[.]0[.]1:[0-9]+/forgeflow_test([?].+)?"));
        DriverManagerDataSource source=new DriverManagerDataSource(url,System.getenv("FORGEFLOW_PACKAGING_HANDOFF_TEST_USER"),
            System.getenv("FORGEFLOW_PACKAGING_HANDOFF_TEST_PASSWORD"));
        db=new JdbcTemplate(source);
        assertEquals("forgeflow_test",db.queryForObject("SELECT DATABASE()",String.class));
        DataSourceTransactionManager manager=new DataSourceTransactionManager(source);
        tx=new TransactionTemplate(manager);
        work=Files.createDirectory(Paths.get(storage).resolve("sample-"+uuid()));
        MockEnvironment env=new MockEnvironment().withProperty("forgeflow.batch.evidence-dir",work.toString());
        files=new BatchEvidenceStore(env);
        BadgeOrderFlowMapper mapper=new BadgeOrderFlowMapper(db);
        BadgeFlowActionService actions=new BadgeFlowActionService(db,new BadgeOrderFlowService(mapper,null,manager,"",true),manager,true);
        // Each controller action gets a savepoint inside the disposable fixture transaction.
        // A separate connection cannot lock rows that have not yet been committed.
        TransactionTemplate nested=(TransactionTemplate)org.springframework.test.util.ReflectionTestUtils.getField(actions,"tx");
        assertNotNull(nested);
        nested.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_NESTED);
        mould=new MouldIntakeController(db,new StagePhotoService(db,null,files,manager),null,actions);
        samples=new SampleService(db,files);
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(16,16,BufferedImage.TYPE_INT_RGB),"png",bytes);
        image=bytes.toByteArray();
    }

    @After public void cleanup() throws Exception {
        SecurityContextHolder.clearContext();
        if(work!=null) {
            for(String key:saved) Files.deleteIfExists(files.path(key));
            Files.deleteIfExists(work.resolve("uploads"));
            Files.deleteIfExists(work);
        }
    }

    @Test public void ordinaryAndReusedMouldsRequireTheAssignedOperatorAndCurrentArtwork() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();
            Fixture a=new Fixture("BULK","002",null);
            Fixture b=new Fixture("BULK","002",null);
            login(other,mouldPerm);
            assertEquals(0L,data(mould.pending(1,20,a.serial,"pending",null,null)).get("total"));
            assertThrows(ServiceException.class,()->mould.lookup(null,a.serial,null));
            login(maker,mouldPerm);
            assertEquals(1L,data(mould.pending(1,20,a.serial,"pending",null,null)).get("total"));
            Map<String,Object> info=data(mould.lookup(null,a.serial,null));
            assertEquals(2,((Number)info.get("mouldCount")).intValue());
            assertEquals("NEW",info.get("reuseStatus"));
            MouldIntakeController.FinishRequest legacy=new MouldIntakeController.FinishRequest();
            legacy.orderNo=a.code;legacy.serialNo=a.serial;legacy.stageId=a.stage("002");legacy.attemptNo=1;
            legacy.flowVersion=0L;legacy.operationId=uuid();
            assertThrows(ServiceException.class,()->mould.finish(legacy));
            long first=a.upload(),second=a.upload(),foreign=b.upload();
            assertThrows(ServiceException.class,()->mould.sets(a.report(1,foreign)));
            Map<String,Object> wrong=a.report(1,first);
            wrong.put("artworkId",b.artwork);
            assertThrows(ServiceException.class,()->mould.sets(wrong));
            db.update("UPDATE mes_order_execution SET spec_json=JSON_REMOVE(spec_json,'$.artworkSha256') WHERE workorder_id=?",a.order);
            assertThrows(ServiceException.class,()->mould.lookup(null,a.serial,null));
            db.update("UPDATE mes_order_execution SET spec_json=JSON_SET(spec_json,'$.artworkSha256',REPEAT('0',64)) WHERE workorder_id=?",a.order);
            assertThrows(ServiceException.class,()->mould.sets(a.report(1,first)));
            assertEquals(0L,value("SELECT COUNT(*) FROM mes_mould_report WHERE workorder_id=?",a.order));
            db.update("UPDATE mes_order_execution SET spec_json=JSON_SET(spec_json,'$.artworkSha256',?) WHERE workorder_id=?",OrderFields.sha(image),a.order);
            Map<String,Object> one=a.report(1,first);
            Map<String,Object> partial=data(mould.sets(one));
            assertEquals(false,partial.get("completed"));
            assertEquals(partial,data(mould.sets(one)));
            assertEquals(a.stage("002"),a.current());
            assertThrows(ServiceException.class,()->mould.sets(a.report(2,first)));
            MouldIntakeController.RemoveSlotPhotoRequest rm=new MouldIntakeController.RemoveSlotPhotoRequest();
            rm.orderNo=a.code;rm.serialNo=a.serial;rm.stageId=a.stage("002");rm.attemptNo=1;rm.operationId=uuid();rm.photoId=first;
            assertThrows(ServiceException.class,()->mould.removeSlotPhoto(rm));
            Map<String,Object> two=a.report(2,second);
            assertEquals(true,data(mould.sets(two)).get("completed"));
            assertEquals(true,data(mould.sets(two)).get("completed"));
            assertEquals(a.stage("005"),a.current());
            assertEquals(0L,data(mould.pending(1,20,a.serial,"pending",null,null)).get("total"));
            assertEquals(1L,data(mould.pending(1,20,a.serial,"completed",null,null)).get("total"));
            assertArrayEquals(image,mould.slotPhotoContent(first,a.serial,a.stage("002"),1,false).getBody());
            assertEquals(2L,value("SELECT COUNT(*) FROM mes_mould_report WHERE workorder_id=?",a.order));
            assertEquals(1000L,value("SELECT quantity FROM pro_workorder WHERE workorder_id=?",a.order));

            Fixture reusable=new Fixture("BULK","002",a.order);
            assertEquals("REQUESTED",data(mould.lookup(null,reusable.serial,null)).get("reuseStatus"));
            assertThrows(ServiceException.class,reusable::upload);
            Map<String,Object> approved=reusable.reuse(true);
            assertEquals(true,data(mould.reuse(approved)).get("completed"));
            assertEquals(reusable.stage("005"),reusable.current());
            assertEquals(0L,value("SELECT COUNT(*) FROM badge_order_stage_photo WHERE workorder_id=?",reusable.order));

            Fixture remake=new Fixture("BULK","002",a.order);
            assertEquals(false,data(mould.reuse(remake.reuse(false))).get("completed"));
            assertEquals(remake.stage("002"),remake.current());
            Map<String,Object> both=remake.request();
            both.put("sets",Arrays.asList(map("setNo",1,"photoId",remake.upload()),map("setNo",2,"photoId",remake.upload())));
            assertEquals(true,data(mould.sets(both)).get("completed"));
            assertEquals(remake.stage("005"),remake.current());
            assertEquals(1L,value("SELECT COUNT(*) FROM mes_mould_report WHERE workorder_id=? AND action_name='DECLINED'",remake.order));
        });
    }

    @Test public void mouldQueueFiltersByArrivalBeforePaginationAndKeepsTheOperatorScope() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();
            Fixture start=new Fixture("BULK","002",null);
            Fixture end=new Fixture("BULK","002",null);
            Fixture tomorrow=new Fixture("BULK","002",null);
            Fixture noStamp=new Fixture("BULK","002",null);
            String search="arrival-"+uuid();
            db.update("UPDATE pro_workorder SET design_no=? WHERE workorder_id IN (?,?,?,?)",
                search,start.order,end.order,tomorrow.order,noStamp.order);
            // Fixture values expressed as Beijing local time, stored in the server's NOW() convention.
            String time="TIMESTAMPADD(SECOND,TIMESTAMPDIFF(SECOND,DATE_ADD(UTC_TIMESTAMP(),INTERVAL 8 HOUR),NOW()),CAST(? AS DATETIME))";
            db.update("UPDATE badge_order_stage SET handed_off_at="+time+" WHERE stage_id=?","2026-12-22 00:00:00",start.stage("002"));
            db.update("UPDATE badge_order_stage SET handed_off_at="+time+" WHERE stage_id=?","2026-12-24 23:59:59",end.stage("002"));
            db.update("UPDATE badge_order_stage SET handed_off_at="+time+" WHERE stage_id=?","2026-12-25 00:00:00",tomorrow.stage("002"));
            login(maker,mouldPerm);
            Map<String,Object> first=data(mould.pending(1,1,search,"pending","2026-12-22","2026-12-24"));
            Map<String,Object> second=data(mould.pending(2,1,search,"pending","2026-12-22","2026-12-24"));
            assertEquals(2L,first.get("total"));
            assertEquals(2L,second.get("total"));
            Set<Object> matches=new HashSet<>();
            for (Map<String,Object> page : Arrays.asList(first,second)) {
                List<?> rows=(List<?>)page.get("rows");
                assertEquals(1,rows.size());
                matches.add(((Map<?,?>)rows.get(0)).get("serialNo"));
            }
            assertEquals(new HashSet<>(Arrays.asList(start.serial,end.serial)),matches);
            assertEquals(4L,data(mould.pending(1,20,search,"pending",null,null)).get("total"));
            assertThrows(ServiceException.class,()->mould.pending(1,20,search,"pending","2026-12-25","2026-12-24"));
            login(other,mouldPerm);
            assertEquals(0L,data(mould.pending(1,20,search,"pending","2026-12-22","2026-12-24")).get("total"));
        });
    }

    @Test public void directColorReceiptApprovalPreservesPlanAndOnlyChangesUnprocessedPieces() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();
            Fixture a=new Fixture("BULK","011",null);
            RouteLotService lots=new RouteLotService(db,samples,files,null);
            long stage=a.current();
            db.update("UPDATE pro_workorder SET quantity=100 WHERE workorder_id=?",a.order);
            db.update("UPDATE badge_order_stage SET seq_no=-seq_no WHERE workorder_id=? AND workshop_code_snapshot IN ('FORGEFLOW-N002','FORGEFLOW-N005')",a.order);
            db.update("INSERT INTO badge_user_department(user_id,workshop_id) SELECT ?,workshop_id FROM badge_order_stage WHERE stage_id=?",maker,stage);
            long sent=insert("INSERT INTO mes_route_lot(workorder_id,stage_id,attempt_no,phase,sample_round,revision,state,initial_qty,"+
                "quantity,actor,owner_id) VALUES (?,?,1,'BULK',0,1,'HANDOVER',100,100,?,?)",a.order,stage,other,maker);
            db.update("INSERT INTO mes_route_movement(operation_id,request_hash,workorder_id,stage_id,attempt_no,phase,sample_round,"+
                "lot_id,action,actor,quantity,request_json,result_json) VALUES (UUID(),SHA2(UUID(),256),?,?,1,'BULK',0,?,'ASSIGN',?,100,JSON_OBJECT('ownerId',?),'{}')",
                a.order,stage,sent,other,maker);
            login(maker,"mes:coloring:work");
            assertEquals(Collections.singleton(sent),RouteLotService.receivableLotIds(db,Collections.singleton(a.order)).get(a.order));
            Map<String,Object> receive=a.lotAction("RECEIVE",sent);
            receive.put("quantity",90);
            lots.act(a.order,receive);
            assertTrue(RouteLotService.receivableLotIds(db,Collections.singleton(a.order)).isEmpty());
            assertEquals(90,a.balance("WORKING"));
            assertEquals(10,a.balance("DIFFERENCE"));
            long shortLot=a.liveLot("DIFFERENCE");
            Map<String,Object> proposal=a.lotAction("CORRECT",shortLot);
            proposal.put("quantity",95);
            proposal.put("issueId",a.openIssue("DIFFERENCE"));
            lots.act(a.order,proposal);
            login(other,"mes:route:manage");
            Map<String,Object> reject=a.lotAction("REJECT",shortLot);
            reject.put("issueId",a.openIssue("CORRECT"));
            Map<String,Object> denied=lots.act(a.order,reject);
            assertEquals(Boolean.TRUE,denied.get("firstReceipt"));
            assertEquals(95,((Number)denied.get("requestedQuantity")).intValue());
            assertEquals(90,((Number)denied.get("receivedQuantity")).intValue());
            assertEquals(10,((Number)denied.get("differenceQuantity")).intValue());
            long rejectedVersion=a.version();
            Map<String,Object> replay=lots.receipt(a.order,(String)reject.get("operationId"));
            assertEquals(replay,lots.act(a.order,reject));
            assertEquals(rejectedVersion,a.version());
            assertEquals(90,a.balance("WORKING"));
            assertEquals(10,a.balance("DIFFERENCE"));

            for(int actual:new int[]{90,95,80}) {
                login(maker,"mes:coloring:work");
                long difference=a.liveLot("DIFFERENCE");
                Map<String,Object> change=a.lotAction("CORRECT",difference);
                change.put("quantity",actual);
                change.put("issueId",a.openIssue("DIFFERENCE"));
                lots.act(a.order,change);
                Map<String,Object> approve=a.lotAction("APPROVE",difference);
                approve.put("issueId",a.openIssue("CORRECT"));
                assertThrows(ServiceException.class,()->lots.act(a.order,approve));
                login(other,"mes:route:manage");
                Map<String,Object> result=lots.act(a.order,approve);
                assertEquals(Boolean.TRUE,result.get("firstReceipt"));
                assertEquals(actual,((Number)result.get("requestedQuantity")).intValue());
                assertEquals(actual,((Number)result.get("receivedQuantity")).intValue());
                assertEquals(100-actual,((Number)result.get("differenceQuantity")).intValue());
                long version=a.version();
                assertEquals(lots.receipt(a.order,(String)approve.get("operationId")),lots.act(a.order,approve));
                assertEquals(version,a.version());
                assertEquals(actual,a.balance("WORKING"));
                assertEquals(100-actual,a.balance("DIFFERENCE"));
                assertEquals(0,a.balance("PASS"));
            }
            login(maker,"mes:coloring:work");
            Map<String,Object> supplement=a.lotAction("SUPPLY",a.liveLot("DIFFERENCE"));
            supplement.put("quantity",20);
            supplement.put("issueId",a.openIssue("DIFFERENCE"));
            lots.act(a.order,supplement);
            assertEquals(100,a.balance("WORKING"));
            assertEquals(0,a.balance("DIFFERENCE"));
            assertEquals(0,value("SELECT COUNT(*) FROM mes_route_issue WHERE workorder_id=? AND status='OPEN'",a.order));
            assertEquals(100,value("SELECT quantity FROM pro_workorder WHERE workorder_id=?",a.order));
        });
    }

    @Test public void pausedSampleResumesOnceAndCannotBypassCustomerOrOpener() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();
            Fixture a=new Fixture("FINAL","017",null);
            RouteLotService lots=new RouteLotService(db,samples,files,null);
            long stage=a.current();
            db.update("INSERT INTO badge_user_department(user_id,workshop_id) SELECT ?,workshop_id FROM badge_order_stage WHERE stage_id=?",maker,stage);
            login(maker,"mes:route:inspect");
            long first=a.sampleLot("PASS",3),second=a.sampleLot("WAIT_CHECK",2);
            lots.act(a.order,a.lotAction("PAUSE",first));
            Map<String,Object> check=a.lotAction("CHECK",second);
            check.put("quantity",2);
            check.put("passed",2);
            check.put("rejected",0);
            SampleService.Evidence photo=a.proof();
            check.put("photoId",insert("INSERT INTO mes_route_photo(workorder_id,stage_id,attempt_no,lot_id,revision,actor,purpose,"+
                "storage_key,mime_type,sha256,operation_id,request_hash) VALUES (?,?,1,?,1,?,'INSPECT',?,'image/png',?,UUID(),SHA2(UUID(),256))",
                a.order,stage,second,maker,photo.storageKey,photo.sha256));
            lots.act(a.order,check);
            assertEquals("ACTIVE",a.flowStatus());
            assertEquals(0,value("SELECT COUNT(*) FROM mes_sample_checkpoint WHERE workorder_id=?",a.order));
            assertEquals(SampleService.PAUSE_MESSAGE,lots.detail(a.order).get("samplePauseReason"));
            Map<String,Object> resume=a.lotAction("RESUME",first);
            lots.act(a.order,resume);
            lots.act(a.order,resume);
            long point=a.latest();
            assertEquals("PENDING",a.state(point));
            assertEquals(1,value("SELECT COUNT(*) FROM mes_sample_checkpoint WHERE workorder_id=?",a.order));
            assertEquals(5,value("SELECT SUM(qualified_quantity) FROM mes_sample_evidence WHERE checkpoint_id=?",point));

            // Existing checkpoints may already contain a paused lot created before this guard.
            for(boolean release:new boolean[]{false,true}) {
                db.update("UPDATE mes_route_lot SET paused_at=NOW(),paused_by=? WHERE lot_id=?",maker,first);
                login(release?opener:owner,release?openPerm:salesPerm);
                Map<String,Object> row=samples.list(a.serial).get(0);
                assertEquals(SampleService.PAUSE_MESSAGE,row.get("samplePauseReason"));
                assertEquals(false,row.get(release?"canRelease":"canDecide"));
                assertThrows(ServiceException.class,()->samples.act(point,release?a.action():a.decision(null),release));
                login(maker,"mes:route:inspect");
                lots.act(a.order,a.lotAction("RESUME",first));
                assertEquals("ON_HOLD",a.flowStatus());
                assertEquals(release?"CONFIRMED":"PENDING",a.state(point));
                assertEquals("SAMPLE",a.phase());
                login(release?opener:owner,release?openPerm:salesPerm);
                samples.act(point,release?a.action():a.decision(null),release);
            }
            assertEquals("BULK",a.phase());
        });
    }

    @Test public void stagedConfirmationRequiresBothCheckpointsAndRetainsTheAcceptedColorAfterPrintRejection() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();
            Fixture a=new Fixture("STAGED","026",null);
            Fixture untouched=new Fixture("FINAL","005",null);
            assertThrows(ServiceException.class,()->com.forgeflow.mes.order.ExecutionGuard.requireBulk(db,a.order));
            assertEquals(5L,a.stampingQuantity());
            assertThrows(ServiceException.class,()->samples.afterInspection(a.order,a.current()));
            long color=a.checked("026");
            assertEquals("ON_HOLD",a.flowStatus());
            login(other,salesPerm);
            assertTrue(samples.list(a.serial).isEmpty());
            assertThrows(ServiceException.class,()->samples.act(color,a.decision(null),false));
            login(opener,openPerm);
            assertThrows(ServiceException.class,()->samples.act(color,a.action(),true));
            login(owner,salesPerm);
            Map<String,Object> approved=a.decision(null);
            Map<String,Object> result=samples.act(color,approved,false);
            assertEquals(result,samples.act(color,approved,false));
            assertThrows(ServiceException.class,()->samples.act(color,a.action(),true));
            assertEquals("SAMPLE",a.phase());
            login(opener,openPerm);
            Map<String,Object> release=a.action();
            assertEquals("SAMPLE",samples.act(color,release,true).get("phase"));
            assertEquals(5L,a.stampingQuantity());
            assertEquals(a.stage("016"),a.current());
            assertThrows(ServiceException.class,()->samples.act(color,a.action(),true));
            a.inspection("017");
            long printing=a.checked("017");
            assertEquals("SAMPLE",a.phase());
            login(owner,salesPerm);
            assertThrows(ServiceException.class,()->samples.act(printing,a.decision("020"),false));
            samples.act(printing,a.decision("016"),false);
            assertEquals("REJECTED",a.state(printing));
            assertEquals("RELEASED",a.state(color));
            assertEquals(a.stage("016"),a.current());
            assertEquals(2L,a.round());
            assertEquals(5L,a.stampingQuantity());
            a.inspection("017");
            long corrected=a.checked("017");
            assertEquals(3,samples.list(a.serial).size());
            samples.act(corrected,a.decision(null),false);
            login(opener,openPerm);
            Map<String,Object> bulk=a.action();
            Map<String,Object> receipt=samples.act(corrected,bulk,true);
            assertEquals(receipt,samples.act(corrected,bulk,true));
            assertEquals("BULK",receipt.get("phase"));
            assertEquals(1000L,a.stampingQuantity());
            assertEquals(5L,untouched.stampingQuantity());
            com.forgeflow.mes.order.ExecutionGuard.requireBulk(db,a.order);
            assertThrows(ServiceException.class,()->com.forgeflow.mes.order.ExecutionGuard.requireBulk(db,untouched.order));
            assertEquals(a.stage("005"),a.current());
            assertEquals(0L,a.round());
            assertEquals(1L,a.attempt("002"));
            assertEquals(2L,a.attempt("005"));
            assertEquals(3L,a.attempt("017"));
            assertEquals(1000L,value("SELECT quantity FROM pro_workorder WHERE workorder_id=?",a.order));
            assertEquals(3L,value("SELECT COUNT(*) FROM mes_sample_checkpoint WHERE workorder_id=? AND sample_quantity=5",a.order));
            assertEquals(1L,value("SELECT COUNT(*) FROM badge_order_flow_event WHERE workorder_id=? AND event_type='SAMPLE_BULK_RELEASED'",a.order));
        });
    }

    @Test public void pendingEditStopsAtItsFirstAffectedStepAndApprovedEditKeepsEarlierSample() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();
            Fixture a=new Fixture("STAGED","026",null);
            long point=a.checked("026");
            db.update("INSERT INTO mes_execution_change(workorder_id,revision,draft_json,first_seq,requested_by,reason,status) "+
                "VALUES (?,1,'{}',6,?,'Fixture','PENDING')",a.order,opener);
            db.update("UPDATE mes_order_execution SET state='CHANGE_PENDING' WHERE workorder_id=?",a.order);
            login(owner,salesPerm);
            samples.act(point,a.decision(null),false);
            login(opener,openPerm);
            samples.act(point,a.action(),true);
            assertEquals(a.stage("016"),a.current());
            assertEquals("ON_HOLD",a.flowStatus());

            Fixture b=new Fixture("STAGED","026",null);
            long old=b.checked("026");
            SampleService.invalidate(db,b.order,b.stage("016"));
            db.update("INSERT INTO mes_execution_change(workorder_id,revision,draft_json,first_seq,requested_by,reason,status) "+
                "VALUES (?,1,'{}',6,?,'Fixture','APPROVED')",b.order,opener);
            db.update("UPDATE mes_order_execution SET revision=2 WHERE workorder_id=?",b.order);
            login(owner,salesPerm);
            assertTrue((Boolean)samples.list(b.serial).get(0).get("canDecide"));
            samples.act(old,b.decision(null),false);
            login(opener,openPerm);
            assertEquals("SAMPLE",samples.act(old,b.action(),true).get("phase"));
            assertEquals("ACTIVE",b.flowStatus());
            assertEquals(b.stage("016"),b.current());
        });
    }

    @Test public void changingPrintAfterBulkReleaseRetainsOnlyTheUnchangedColorApproval() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();
            Fixture a=new Fixture("STAGED","026",null);
            long color=a.checked("026");
            login(owner,salesPerm);
            samples.act(color,a.decision(null),false);
            login(opener,openPerm);
            samples.act(color,a.action(),true);
            a.inspection("017");
            long print=a.checked("017");
            login(owner,salesPerm);
            samples.act(print,a.decision(null),false);
            login(opener,openPerm);
            assertEquals("BULK",samples.act(print,a.action(),true).get("phase"));
            assertEquals(2L,a.attempt("026"));
            SampleService.invalidate(db,a.order,a.stage("016"));
            assertEquals("RELEASED",a.state(color));
            assertEquals("SUPERSEDED",a.state(print));
            db.update("INSERT INTO mes_execution_change(workorder_id,revision,draft_json,first_seq,requested_by,reason,status) "+
                "VALUES (?,1,'{}',6,?,'Fixture','APPROVED')",a.order,opener);
            db.update("UPDATE mes_order_execution SET revision=2,phase='SAMPLE',sample_round=2 WHERE workorder_id=?",a.order);
            db.update("INSERT INTO mes_sample_resume(workorder_id,first_seq,revision) VALUES (?,6,2)",a.order);
            a.inspection("017");
            long revised=a.checked("017");
            login(owner,salesPerm);
            samples.act(revised,a.decision(null),false);
            login(opener,openPerm);
            assertEquals("BULK",samples.act(revised,a.action(),true).get("phase"));
            assertEquals(a.stage("016"),a.current());
            assertEquals(2L,a.attempt("005"));
            assertEquals(0L,value("SELECT COUNT(*) FROM mes_sample_resume WHERE workorder_id=?",a.order));
            assertEquals(1L,value("SELECT COUNT(*) FROM mes_sample_checkpoint WHERE stage_id=?",a.stage("026")));
        });
    }

    @Test public void resamplingPrintRestoresAnEarlierBulkTaskWithoutRestartingTheBlank() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();
            Fixture a=new Fixture("FINAL","017",null);
            login(owner,salesPerm);
            long print=a.checked("017");
            samples.act(print,a.decision(null),false);
            login(opener,openPerm);
            assertEquals("BULK",samples.act(print,a.action(),true).get("phase"));
            SampleService.invalidate(db,a.order,a.stage("016"));
            db.update("UPDATE mes_order_execution SET revision=2,phase='SAMPLE',sample_round=2 WHERE workorder_id=?",a.order);
            db.update("INSERT INTO mes_sample_resume(workorder_id,first_seq,resume_stage_id,revision) VALUES (?,6,?,2)",a.order,a.stage("005"));
            db.update("UPDATE badge_order_stage SET stage_status='IN_PROGRESS',received_by=?,received_at=NOW() WHERE stage_id=?",
                maker,a.stage("005"));
            db.update("UPDATE badge_order_stage SET stage_status='DONE' WHERE stage_id=?",a.stage("016"));
            db.update("UPDATE badge_order_stage SET stage_status='IN_PROGRESS' WHERE stage_id=?",a.stage("017"));
            db.update("UPDATE badge_order_flow SET current_stage_id=?,version=version+1 WHERE workorder_id=?",a.stage("017"),a.order);
            long next=a.checked("017");
            login(owner,salesPerm);
            assertEquals(1,((List<?>)samples.list(a.serial).get(0).get("targets")).size());
            assertThrows(ServiceException.class,()->samples.act(next,a.decision("005"),false));
            samples.act(next,a.decision(null),false);
            login(opener,openPerm);
            db.update("UPDATE mes_sample_resume SET revision=1 WHERE workorder_id=?",a.order);
            assertThrows(ServiceException.class,()->samples.act(next,a.action(),true));
            db.update("UPDATE mes_sample_resume SET revision=2 WHERE workorder_id=?",a.order);
            Map<String,Object> action=a.action();
            assertEquals("BULK",samples.act(next,action,true).get("phase"));
            assertEquals("BULK",samples.act(next,action,true).get("phase"));
            assertEquals(a.stage("005"),a.current());
            assertEquals(2L,a.attempt("005"));
            assertEquals(3L,a.attempt("016"));
            assertEquals(1L,value("SELECT COUNT(*) FROM badge_order_stage WHERE stage_id=? AND stage_status='IN_PROGRESS' "+
                "AND received_by=? AND received_at IS NOT NULL",a.stage("005"),maker));
            assertEquals(1L,value("SELECT COUNT(*) FROM badge_order_flow_event WHERE stage_id=? AND event_type='HANDOFF_READY'",a.stage("005")));
            assertEquals(0L,value("SELECT COUNT(*) FROM mes_sample_resume WHERE workorder_id=?",a.order));
        });
    }

    @Test public void finalOnlyUsesCurrentInspectionAndNewRevisionInvalidatesOldConfirmation() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();
            Fixture a=new Fixture("FINAL","026",null);
            Fixture b=new Fixture("BULK","026",null);
            assertFalse(samples.afterInspection(b.order,b.current()));
            assertFalse(samples.afterInspection(a.order,a.current()));
            assertEquals(0L,value("SELECT COUNT(*) FROM mes_sample_checkpoint WHERE workorder_id IN (?,?)",a.order,b.order));
            a.inspection("017");
            long finalPoint=a.checked("017");
            login(owner,salesPerm);
            long photo=value("SELECT photo_id FROM mes_sample_evidence WHERE checkpoint_id=?",finalPoint);
            assertArrayEquals(image,samples.photo(finalPoint,photo).getBody());
            login(other,salesPerm);
            assertThrows(ServiceException.class,()->samples.photo(finalPoint,photo));
            login(owner,salesPerm);
            samples.act(finalPoint,a.decision("011"),false);
            assertEquals(2L,a.round());
            assertEquals(a.stage("011"),a.current());
            assertEquals(1L,a.attempt("005"));
            a.inspection("017");
            assertThrows(ServiceException.class,()->samples.afterInspection(a.order,a.current()));
            SampleService.Evidence current=a.proof();
            assertTrue(samples.afterInspection(a.order,a.current(),Collections.singletonList(current)));
            long last=a.latest();
            samples.act(last,a.decision(null),false);
            login(opener,openPerm);
            assertTrue((Boolean)samples.list(a.serial).get(0).get("canRelease"));
            assertThrows(ServiceException.class,()->SampleService.invalidate(db,a.order,b.stage("011")));
            SampleService.invalidate(db,a.order,a.stage("011"));
            assertEquals("SUPERSEDED",a.state(last));
            assertThrows(ServiceException.class,()->samples.act(last,a.action(),true));
            assertEquals("SAMPLE",a.phase());
            assertArrayEquals(image,samples.photo(finalPoint,photo).getBody());
        });
    }

    @Test public void finalReleaseRevalidatesThePhotoBytesAndCannotReuseAnotherOperation() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();
            Fixture a=new Fixture("FINAL","017",null);
            long point=a.checked("017");
            login(owner,"*:*:*");
            assertThrows(ServiceException.class,()->samples.act(point,a.decision(null),false));
            login(owner,salesPerm);
            Map<String,Object> confirm=a.decision(null);
            samples.act(point,confirm,false);
            Map<String,Object> changed=new LinkedHashMap<>(confirm);
            changed.put("feedback","已变更");
            assertThrows(ServiceException.class,()->samples.act(point,changed,false));
            login(other,"*:*:*");
            assertTrue(samples.list(a.serial).isEmpty());
            long photo=value("SELECT photo_id FROM mes_sample_evidence WHERE checkpoint_id=?",point);
            assertThrows(ServiceException.class,()->samples.photo(point,photo));
            assertThrows(ServiceException.class,()->samples.act(point,a.action(),true));
            login(opener,"*:*:*");
            assertArrayEquals(image,samples.photo(point,photo).getBody());
            assertEquals(true,samples.list(a.serial).get(0).get("canRelease"));
            db.update("UPDATE mes_sample_evidence SET sha256=SHA2('wrong',256) WHERE checkpoint_id=?",point);
            assertThrows(ServiceException.class,()->samples.act(point,a.action(),true));
            assertEquals("CONFIRMED",a.state(point));
            db.update("UPDATE mes_sample_evidence SET sha256=? WHERE checkpoint_id=?",OrderFields.sha(image),point);
            db.update("UPDATE pro_workorder SET quantity_specified=0 WHERE workorder_id=?",a.order);
            assertThrows(ServiceException.class,()->samples.act(point,a.action(),true));
            assertEquals(5L,a.stampingQuantity());
            db.update("UPDATE pro_workorder SET quantity_specified=1,quantity=1075 WHERE workorder_id=?",a.order);
            assertEquals("BULK",samples.act(point,a.action(),true).get("phase"));
            assertEquals(1075L,a.stampingQuantity());
            assertEquals(a.stage("005"),a.current());
            assertEquals("ACTIVE",a.flowStatus());
        });
    }

    private static String uuid() { return UUID.randomUUID().toString(); }
    private static Map<String,Object> map(Object... kv) {
        Map<String,Object> out=new LinkedHashMap<>();
        for(int i=0;i<kv.length;i+=2) out.put((String)kv[i],kv[i+1]);
        return out;
    }
    @SuppressWarnings("unchecked")
    private static Map<String,Object> data(Map<String,Object> response) {
        return (Map<String,Object>)response.get("data");
    }
    private long value(String sql,Object... args) { return db.queryForObject(sql,Long.class,args); }
    private long insert(String sql,Object... args) { db.update(sql,args);return value("SELECT LAST_INSERT_ID()"); }
    private void login(long id,String permission) {
        SysUser user=new SysUser();
        user.setUserId(id);
        user.setUserName("fixture-"+id);
        LoginUser actor=new LoginUser(id,1L,user,Collections.singleton(permission));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(actor,null,Collections.emptyList()));
    }

    private final class Fixture {
        final long order,artwork,policy;
        final String serial=String.valueOf(ThreadLocalRandom.current().nextLong(930000000L,980000000L)),code="TEST-"+serial;
        final Map<String,Long> stages=new LinkedHashMap<>();

        Fixture(String mode,String current,Long source) {
            boolean sample=!"BULK".equals(mode);
            order=insert("INSERT INTO pro_workorder(workorder_code,workorder_name,order_source,product_id,product_code,product_name,"+
                "unit_of_measure,quantity,quantity_specified,ancestors,serial_no,status,reorder_source_id,design_no) VALUES "+
                "(?,'Fixture','SELF',0,'FIXTURE','Fixture','EA',1000,1,'0',?,'CONFIRMED',?,?)",uuid(),serial,source,code);
            long flow=insert("INSERT INTO badge_order_flow(workorder_id,flow_status,qr_payload,create_operation_id,created_by,created_at,"+
                "updated_at,template_version) VALUES (?,'ACTIVE','Fixture',UUID(),?,NOW(),NOW(),'explicit-v1')",order,opener);
            artwork=insert("INSERT INTO pro_workorder_artwork(workorder_id,upload_operation_id,uploaded_by,original_name,storage_key,"+
                "mime_type,size_bytes,sha256,width_px,height_px,status,created_at) VALUES (?,UUID(),?,'fixture.png',UUID(),"+
                "'image/png',?,?,16,16,'READY',NOW())",order,opener,image.length,OrderFields.sha(image));
            db.update("INSERT INTO mes_order_execution(workorder_id,phase,sample_round,revision,state,spec_json,issues_json,source,"+
                "content_hash,artwork_id,mould_user_id,mould_count,sample_quantity,confirmation,opened_by) "+
                "VALUES (?,?,?,1,'ACTIVE',?,'[]','WEB',SHA2(UUID(),256),?,?,2,?,?,?)",order,sample?"SAMPLE":"BULK",sample?1:0,
                OrderFields.json(map("reuse",source!=null,"artworkSha256",OrderFields.sha(image))),artwork,maker,sample?5:null,sample?mode:null,opener);
            db.update("INSERT INTO mes_order_sales(workorder_id,sales_user_id) VALUES (?,?)",order,owner);
            db.update("INSERT INTO mes_stamping_order(workorder_id,iron_quantity) VALUES (?,?)",order,sample?5:1000);
            policy=insert("INSERT INTO mes_quality_policy(workorder_id,start_after,enabled,strict_photos,modes,actor) "+
                "VALUES (?,0,1,1,'{}',?)",order,maker);
            boolean done=true;
            for(String n:Arrays.asList("001","002","005","011","026","016","017","020","021")) {
                String code="FORGEFLOW-N"+n;
                long dept=insert("INSERT INTO md_workshop(workshop_code,workshop_name,enable_flag) VALUES (?,?,'Y')",code,"Fixture-"+n);
                if("002".equals(n)) db.update("INSERT INTO badge_user_department(user_id,workshop_id) VALUES (?,?),(?,?)",maker,dept,other,dept);
                String status=n.equals(current)?("002".equals(n)?"WAIT_RECEIVE":"IN_PROGRESS"):(done?"DONE":"BLOCKED");
                stages.put(n,insert("INSERT INTO badge_order_stage(workorder_id,flow_id,seq_no,workshop_id,workshop_code_snapshot,"+
                    "workshop_name_snapshot,stage_status,updated_at) VALUES (?,?,?,?,?,?,?,NOW())",order,flow,stages.size()+1,dept,code,"Fixture-"+n,status));
                if(n.equals(current)) done=false;
            }
            db.update("UPDATE badge_order_flow SET current_stage_id=? WHERE flow_id=?",stage(current),flow);
        }

        long stage(String n) { return stages.get(n); }
        long current() { return value("SELECT current_stage_id FROM badge_order_flow WHERE workorder_id=?",order); }
        long round() { return value("SELECT sample_round FROM mes_order_execution WHERE workorder_id=?",order); }
        long stampingQuantity() { return value("SELECT iron_quantity FROM mes_stamping_order WHERE workorder_id=?",order); }
        long attempt(String n) { return value("SELECT attempt_no FROM badge_order_stage WHERE stage_id=?",stage(n)); }
        long version() { return value("SELECT version FROM badge_order_flow WHERE workorder_id=?",order); }
        String phase() { return db.queryForObject("SELECT phase FROM mes_order_execution WHERE workorder_id=?",String.class,order); }
        String state(long id) { return db.queryForObject("SELECT status FROM mes_sample_checkpoint WHERE id=?",String.class,id); }
        String flowStatus() { return db.queryForObject("SELECT flow_status FROM badge_order_flow WHERE workorder_id=?",String.class,order); }
        long latest() { return value("SELECT MAX(id) FROM mes_sample_checkpoint WHERE workorder_id=?",order); }
        long balance(String state) {return value("SELECT COALESCE(SUM(quantity),0) FROM mes_route_lot WHERE workorder_id=? AND state=?",order,state);}
        long liveLot(String state) {return value("SELECT lot_id FROM mes_route_lot WHERE workorder_id=? AND state=? AND quantity>0",order,state);}
        long openIssue(String kind) {return value("SELECT issue_id FROM mes_route_issue WHERE workorder_id=? AND kind=? AND status='OPEN'",order,kind);}

        long upload() {
            String op=uuid();
            mould.slotPhoto(code,serial,stage("002"),1,"front",0L,op,new MockMultipartFile("file","sample.png","image/png",image));
            return 2*value("SELECT photo_id FROM badge_order_stage_photo WHERE operation_id=?",op);
        }
        Map<String,Object> request() {
            return map("orderNo",code,"serialNo",serial,"stageId",stage("002"),"attemptNo",1,"artworkId",artwork,
                "flowVersion",version(),"operationId",uuid(),"checked",true);
        }
        Map<String,Object> report(int no,long photo) {
            Map<String,Object> body=request();
            body.put("sets",Collections.singletonList(map("setNo",no,"photoId",photo)));
            return body;
        }
        Map<String,Object> reuse(boolean usable) {
            Map<String,Object> body=request();
            body.put("usable",usable);
            body.put("reason",usable?"同图核验可复用":"原模损坏");
            return body;
        }
        Map<String,Object> action() { return map("operationId",uuid(),"expectedVersion",version()); }
        Map<String,Object> lotAction(String name,long lot) {
            Map<String,Object> body=action();
            body.putAll(map("action",name,"revision",1,"stageId",current(),"attemptNo",1,"lotId",lot,"reason","核实样品"));
            return body;
        }
        long sampleLot(String state,int quantity) {
            Long check=null;
            if("PASS".equals(state)) {
                SampleService.Evidence proof=proof();
                check=insert("INSERT INTO mes_quality_check(stage_id,attempt_no,batch_key,check_key,round_no,policy_id,mode,origin,quantity,"+
                    "rejected,status,reason,disposition,remark,photo_key,photo_sha,actor,operation_id,request_hash) "+
                    "VALUES (?,1,'First',SHA2(UUID(),256),1,?,'SPECIAL','LOT',?,0,'PASS','','PASS','',?,?,?,UUID(),SHA2(UUID(),256))",
                    current(),policy,quantity,proof.storageKey,proof.sha256,maker);
            }
            return insert("INSERT INTO mes_route_lot(workorder_id,stage_id,attempt_no,phase,sample_round,revision,state,"+
                "initial_qty,quantity,actor,owner_id,check_id) VALUES (?,?,1,'SAMPLE',1,1,?,?,?,?,?,?)",
                order,current(),state,quantity,quantity,maker,maker,check);
        }
        Map<String,Object> decision(String target) {
            Map<String,Object> body=action();
            body.put("approved",target==null);
            body.put("feedback",target==null?"合成确认":"合成改样");
            if(target!=null) body.put("targetStageId",stage(target));
            return body;
        }
        void inspection(String n) {
            db.update("UPDATE badge_order_stage SET stage_status=CASE WHEN stage_id=? THEN 'IN_PROGRESS' ELSE 'DONE' END "+
                "WHERE workorder_id=? AND seq_no BETWEEN 1 AND ?",stage(n),order,new ArrayList<>(stages.keySet()).indexOf(n)+1);
            db.update("UPDATE badge_order_flow SET current_stage_id=?,version=version+1 WHERE workorder_id=?",stage(n),order);
        }
        SampleService.Evidence proof() {
            String key=files.save(uuid(),image,"image/png");
            saved.add(key);
            return new SampleService.Evidence("BATCH",actorBase+saved.size(),maker,5,key,OrderFields.sha(image));
        }
        long checked(String n) {
            SampleService.Evidence proof=proof();
            db.update("INSERT INTO mes_quality_check(stage_id,attempt_no,batch_key,check_key,round_no,policy_id,mode,origin,quantity,"+
                "rejected,status,reason,disposition,remark,photo_key,photo_sha,actor,operation_id,request_hash) "+
                "VALUES (?,?,'Fixture',SHA2(UUID(),256),1,?,'SPECIAL','INLINE',5,0,'PASS','','','',?,?,?,UUID(),SHA2(UUID(),256))",
                stage(n),attempt(n),policy,proof.storageKey,proof.sha256,maker);
            assertTrue(samples.afterInspection(order,stage(n)));
            return latest();
        }
    }
}
