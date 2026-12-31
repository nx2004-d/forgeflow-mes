package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import org.junit.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

import static org.junit.Assert.*;

/** T18 and T41 use rollback-only synthetic rows in the isolated flow database. */
public class WorkshopAlertMysqlTest {
    private static final String IRON="mes:stamping:produce:iron",CHIEF="mes:route:manage",BOARD="badge:progress:board";
    private static final String DEPT="badge:flow:rework:approve";
    private final long worker=ThreadLocalRandom.current().nextLong(920000000000L,950000000000L);
    private final long manager=worker+1,department=worker+2,outsider=worker+3,observer=worker+4;
    private final String serial=String.valueOf(ThreadLocalRandom.current().nextLong(950000000000L,960000000000L));
    private JdbcTemplate db;
    private TransactionTemplate tx;
    private WorkshopAlertService service;
    private long id,stage,shop,lot;

    @Before public void setup() {
        String url=System.getenv("FORGEFLOW_PACKAGING_HANDOFF_TEST_URL");
        Assume.assumeTrue("Disposable local MySQL only",url!=null);
        assertTrue(url.matches("jdbc:mysql://127[.]0[.]0[.]1:[0-9]+/forgeflow_test([?].+)?"));
        DriverManagerDataSource source=new DriverManagerDataSource(url,System.getenv("FORGEFLOW_PACKAGING_HANDOFF_TEST_USER"),
            System.getenv("FORGEFLOW_PACKAGING_HANDOFF_TEST_PASSWORD"));
        db=new JdbcTemplate(source);
        assertEquals("forgeflow_test",db.queryForObject("SELECT DATABASE()",String.class));
        tx=new TransactionTemplate(new DataSourceTransactionManager(source));
        service=new WorkshopAlertService(db);
    }

    @After public void clear() { SecurityContextHolder.clearContext(); }

    private long num(String sql,Object... args){return db.queryForObject(sql,Long.class,args);}
    private long insert(String sql,Object... args){db.update(sql,args);return num("SELECT LAST_INSERT_ID()");}
    private static String uuid(){return UUID.randomUUID().toString();}
    private static long n(Map<String,Object> row,String key){return ((Number)row.get(key)).longValue();}
    private static Map<String,Object> fields(Object... pairs){
        Map<String,Object> m=new LinkedHashMap<>();
        for(int i=0;i<pairs.length;i+=2) m.put((String)pairs[i],pairs[i+1]);
        return m;
    }
    private void login(long user,String... grants){
        SysUser person=new SysUser();
        person.setUserId(user);
        person.setUserName("fixture-"+user);
        LoginUser account=new LoginUser(user,1L,person,new HashSet<>(Arrays.asList(grants)));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(account,null,Collections.emptyList()));
    }
    private void fixture(){fixture(Long.parseLong(serial));}
    private void fixture(long serial){
        id=insert("INSERT INTO pro_workorder(workorder_code,workorder_name,order_source,product_id,product_code,product_name,"+
            "unit_of_measure,quantity,quantity_specified,ancestors,serial_no,status,design_no,request_date) VALUES "+
            "(?,'Fixture','SELF',0,'FIXTURE','Fixture','EA',1000,1,'0',?,'CONFIRMED',?,'2000-01-01')",uuid(),serial,"TEST-"+serial);
        long flow=insert("INSERT INTO badge_order_flow(workorder_id,flow_status,qr_payload,create_operation_id,created_by,"+
            "created_at,updated_at,template_version) VALUES (?,'ACTIVE','Fixture',UUID(),?,NOW(),NOW(),'explicit-v1')",id,worker);
        if(shop==0) {
            shop=insert("INSERT INTO md_workshop(workshop_code,workshop_name,enable_flag) VALUES ('FORGEFLOW-N005','Fixture','Y')");
            db.update("INSERT INTO badge_user_department(user_id,workshop_id) VALUES (?,?),(?,?),(?,?)",
                worker,shop,department,shop,outsider,shop);
        }
        stage=insert("INSERT INTO badge_order_stage(workorder_id,flow_id,seq_no,workshop_id,workshop_code_snapshot,"+
            "workshop_name_snapshot,stage_status,handed_off_at,received_at,received_by,updated_at) "+
            "VALUES (?,?,1,?,'FORGEFLOW-N005','Fixture','IN_PROGRESS',NOW()-INTERVAL 2 DAY,NOW()-INTERVAL 2 DAY,?,NOW())",
            id,flow,shop,worker);
        db.update("UPDATE badge_order_flow SET current_stage_id=? WHERE flow_id=?",stage,flow);
        long art=insert("INSERT INTO pro_workorder_artwork(workorder_id,upload_operation_id,uploaded_by,original_name,storage_key,"+
            "mime_type,size_bytes,sha256,width_px,height_px,status,created_at) VALUES (?,UUID(),?,'fixture.png',UUID(),"+
            "'image/png',12,SHA2(UUID(),256),1,1,'READY',NOW())",id,worker);
        db.update("INSERT INTO mes_order_execution(workorder_id,phase,sample_round,revision,state,spec_json,issues_json,source,"+
            "content_hash,artwork_id,opened_by) VALUES (?,'BULK',0,1,'ACTIVE','{\"material\":\"铁\",\"coloring\":false}','[]','WEB',"+
            "SHA2(UUID(),256),?,?)",id,art,worker);
        lot=addLot("WORKING",600);
    }
    private long addLot(String state,int quantity) {
        return insert("INSERT INTO mes_route_lot(workorder_id,stage_id,attempt_no,revision,phase,sample_round,state,quantity,"+
            "initial_qty,actor,owner_id,created_at) VALUES (?,?,1,1,'BULK',0,?,?,?,?,?,NOW()-INTERVAL 2 DAY)",
            id,stage,state,quantity,quantity,worker,worker);
    }
    private Map<String,String> query(String scope,boolean notice){
        Map<String,String> q=new HashMap<>();
        q.put("search",serial);
        q.put("scope",scope);
        q.put("notice",String.valueOf(notice));
        return q;
    }
    @SuppressWarnings("unchecked")
    private List<Map<String,Object>> rows(String scope,boolean notice) {
        return (List<Map<String,Object>>)service.list(query(scope,notice)).get("rows");
    }
    private Map<String,Object> row(long lotId,String kind) {
        return rows("OPEN",false).stream().filter(r->r.get("lotId")!=null && n(r,"lotId")==lotId && kind.equals(r.get("kind")))
            .findFirst().orElseThrow(()->new AssertionError(kind+" missing"));
    }
    private Map<String,Object> adjust(long version) {
        return fields("operationId",uuid(),"stageId",stage,"attemptNo",1,"expectedVersion",version,
            "dueAt","2001-01-01 09:30","reason","合成订单时限核验");
    }
    private Map<String,Object> policy() {
        long current=num("SELECT COALESCE(MAX(version),0) FROM mes_workshop_policy WHERE code='FORGEFLOW-N005'");
        return fields("operationId",uuid(),"code","FORGEFLOW-N005","expectedVersion",current,
            "operatorMinutes",1,"departmentMinutes",2,"chiefMinutes",3,"reason","合成短时限");
    }
    private long notices(long lotId){
        return num("SELECT COUNT(*) FROM mes_workshop_notice WHERE workorder_id=? AND lot_id=?",id,lotId);
    }

    private void assertScanMatchesOrder() {
        LocalDateTime now=LocalDateTime.now();
        List<Map<String,Object>> expected=new WorkshopAlertFacts(db,now).read(id,null);
        List<Map<String,Object>> scanned=new WorkshopAlertFacts(db,now).read(null,null);
        scanned.removeIf(r->n(r,"workorderId")!=id);
        assertEquals(expected,scanned);
    }

    @Test public void adjacentLongSerialsStaySeparateInOpenInboxAndHistory() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();login(manager,CHIEF);
            long first=900719925474099301L;
            long[] orders=new long[2];
            for(int i=0;i<orders.length;i++) {
                fixture(first+i);
                orders[i]=id;
                if(i==0) service.policy(policy());
                service.alter(id,"DEADLINE",adjust(0));
                service.scan(id);
            }
            // Older notice snapshots may contain a numeric serial instead of today's text.
            db.update("UPDATE mes_workshop_notice SET detail_json=JSON_SET(detail_json,'$.serialNo',CAST(? AS UNSIGNED)) "+
                "WHERE workorder_id=? AND level_name='CHIEF'",first,orders[0]);
            for(int i=0;i<orders.length;i++) {
                String target=Long.toString(first+i);
                for(String scope:Arrays.asList("OPEN","HISTORY")) for(boolean inbox:new boolean[]{false,true}) {
                    Map<String,String> filters=query(scope,inbox);
                    filters.put("search",target);
                    List<?> found=(List<?>)service.list(filters).get("rows");
                    assertEquals("HISTORY".equals(scope) && !inbox?4:1,found.size());
                    for(Object item:found) {
                        Map<?,?> row=(Map<?,?>)item;
                        assertEquals(orders[i],((Number)row.get("workorderId")).longValue());
                        assertEquals(target,row.get("serialNo"));
                    }
                }
            }
        });
    }

    @Test public void fullScanKeepsLossOnAFinishedStageWithoutACurrentStage() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();fixture();login(observer,BOARD);
            db.update("UPDATE mes_route_lot SET state='LOSS' WHERE lot_id=?",lot);
            db.update("UPDATE badge_order_stage SET stage_status='DONE' WHERE stage_id=?",stage);
            db.update("UPDATE badge_order_flow SET current_stage_id=NULL WHERE workorder_id=?",id);
            assertEquals(1000L,n(row(lot,"SHORTAGE"),"quantity"));
            assertScanMatchesOrder();
        });
    }

    @Test public void backgroundNotificationsEscalateOnceAndLeaveTheCurrentQueueWhenCompleted() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();fixture();login(manager,CHIEF);
            Map<String,Object> settings=policy();
            Map<String,Object> receipt=service.policy(settings);
            assertEquals(receipt,service.policy(settings));
            Map<String,Object> changed=new HashMap<>(settings);changed.put("chiefMinutes",4);
            assertThrows(ServiceException.class,()->service.policy(changed));
            assertEquals(0L,notices(lot));
            SecurityContextHolder.clearContext();
            service.scan(id);
            service.scan(id);
            assertEquals(3L,notices(lot));
            login(worker,IRON);
            List<Map<String,Object>> mine=rows("OPEN",true);
            assertEquals(1,mine.size());
            assertEquals("OPERATOR",mine.get(0).get("level"));
            assertEquals("OVERDUE",mine.get(0).get("risk"));
            login(outsider,"mes:stamping:produce:other");
            assertTrue(rows("OPEN",true).isEmpty());
            login(department,DEPT);
            assertEquals("DEPARTMENT",rows("OPEN",true).get(0).get("level"));
            login(manager,CHIEF);
            assertEquals("CHIEF",rows("OPEN",true).get(0).get("level"));
            db.update("UPDATE mes_route_lot SET quantity=0 WHERE lot_id=?",lot);
            db.update("UPDATE badge_order_stage SET stage_status='DONE' WHERE stage_id=?",stage);
            db.update("UPDATE badge_order_flow SET flow_status='CLOSED',current_stage_id=NULL WHERE workorder_id=?",id);
            service.scan(id);service.scan(id);
            assertEquals(3L,notices(lot));
            login(worker,IRON);
            assertTrue(rows("OPEN",true).isEmpty());
            assertEquals(1,rows("HISTORY",true).size());
            assertEquals("RESOLVED",rows("HISTORY",true).get(0).get("status"));
        });
    }

    @Test public void pausesFreezeOnlyProductionAndDoNotHideOutstandingDifferencesOrTheDeliveryDate() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();fixture();login(manager,CHIEF);
            long second=addLot("WORKING",380),difference=addLot("DIFFERENCE",20);
            db.update("UPDATE mes_route_lot SET paused_at=created_at+INTERVAL 10 SECOND,paused_by=? WHERE lot_id IN (?,?)",worker,lot,difference);
            db.update("INSERT INTO mes_route_issue(workorder_id,lot_id,kind,status,quantity,reason,actor,created_at) "+
                "VALUES (?,?,'DIFFERENCE','OPEN',20,'合成差额',?,NOW()-INTERVAL 2 DAY)",id,difference,worker);
            service.policy(policy());
            service.scan(id);service.scan(id);
            assertEquals(0L,notices(lot));
            assertEquals(3L,notices(second));
            assertEquals(3L,notices(difference));
            Map<String,Object> frozen=row(lot,"PAUSE"),open=row(difference,"DIFFERENCE");
            assertEquals(10L,n(frozen,"elapsedSeconds"));
            assertTrue(n(frozen,"pausedSeconds")>86000);
            assertEquals("OVERDUE",frozen.get("risk"));
            assertTrue(n(open,"waitSeconds")>86000);
            assertTrue(n(row(second,"WORKING"),"elapsedSeconds")>86000);
            assertScanMatchesOrder();
        });
    }

    @Test public void firstReminderForPartialApprovalRequiresAnotherAuthorizedManager() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();fixture();login(manager,CHIEF);
            db.update("DELETE FROM mes_workshop_policy WHERE code='FORGEFLOW-N005'");
            service.alter(id,"DEADLINE",adjust(0));
            db.update("UPDATE mes_route_lot SET state='PASS' WHERE lot_id=?",lot);
            addLot("WAIT_CHECK",400);
            db.update("INSERT INTO mes_route_issue(workorder_id,lot_id,kind,status,quantity,reason,actor) "+
                "VALUES (?,?,'PARTIAL','OPEN',300,'合成分批申请',?)",id,lot,worker);
            service.scan(id);service.scan(id);
            assertEquals(1L,notices(lot));
            for(String scope:Arrays.asList("OPEN","HISTORY")) {
                login(department,DEPT);
                List<Map<String,Object>> mine=rows(scope,true);
                assertEquals(1,mine.size());
                assertEquals("APPROVAL",mine.get(0).get("kind"));
                assertEquals("OPERATOR",mine.get(0).get("level"));
                assertEquals(300L,n(mine.get(0),"quantity"));
                login(manager,CHIEF);
                assertEquals(1,rows(scope,true).size());
                login(worker,DEPT);
                assertTrue(rows(scope,true).isEmpty());
                login(observer,DEPT);
                assertTrue(rows(scope,true).isEmpty());
                login(outsider,IRON);
                assertTrue(rows(scope,true).isEmpty());
            }
            login(manager,CHIEF);
            service.policy(policy());service.scan(id);
            login(worker,DEPT,CHIEF);
            assertTrue(rows("OPEN",true).stream().noneMatch(r->"APPROVAL".equals(r.get("kind"))));
            assertTrue(rows("HISTORY",true).stream().noneMatch(r->"APPROVAL".equals(r.get("kind"))));
        });
    }

    @Test public void firstShortageReminderUsesTheSameScopeAsMakeup() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();fixture();login(manager,CHIEF);
            db.update("DELETE FROM mes_workshop_policy WHERE code='FORGEFLOW-N005'");
            service.alter(id,"DEADLINE",adjust(0));
            db.update("UPDATE mes_route_lot SET state='PASS' WHERE lot_id=?",lot);
            service.scan(id);
            login(department,DEPT);
            List<Map<String,Object>> mine=rows("OPEN",true);
            assertEquals(1,mine.size());
            assertEquals("SHORTAGE",mine.get(0).get("kind"));
            assertEquals("OPERATOR",mine.get(0).get("level"));
            assertEquals(400L,n(mine.get(0),"quantity"));
            login(manager,CHIEF);
            assertEquals(1,rows("OPEN",true).size());
            login(observer,DEPT);
            assertTrue(rows("OPEN",true).isEmpty());
            login(worker,IRON);
            assertTrue(rows("OPEN",true).isEmpty());
            login(observer,BOARD);
            assertTrue(rows("OPEN",true).isEmpty());
            assertEquals(400L,n(row(lot,"SHORTAGE"),"quantity"));
            assertScanMatchesOrder();
        });
    }

    @Test public void deadlineIsScopedAndAuditableAndAnUnselectedColorStageCannotGenerateWork() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();fixture();
            long color=insert("INSERT INTO md_workshop(workshop_code,workshop_name,enable_flag) VALUES ('FORGEFLOW-N011','Omitted','Y')");
            db.update("INSERT INTO badge_order_stage(workorder_id,flow_id,seq_no,workshop_id,workshop_code_snapshot,"+
                "workshop_name_snapshot,stage_status,handed_off_at,updated_at) "+
                "SELECT workorder_id,flow_id,2,?,'FORGEFLOW-N011','Omitted','SKIPPED',NOW()-INTERVAL 2 DAY,NOW() "+
                "FROM badge_order_flow WHERE workorder_id=?",color,id);
            login(observer,BOARD);
            assertEquals(1,rows("OPEN",false).size());
            assertEquals(false,row(lot,"WORKING").get("canAdjust"));
            assertThrows(ServiceException.class,()->service.alter(id,"DEADLINE",adjust(0)));
            assertThrows(ServiceException.class,()->service.policy(policy()));
            login(worker,IRON);
            assertThrows(ServiceException.class,()->service.alter(id,"DEADLINE",adjust(0)));
            login(department,DEPT);
            Map<String,Object> input=adjust(0);
            Map<String,Object> receipt=service.alter(id,"DEADLINE",input);
            assertEquals(receipt,service.alter(id,"DEADLINE",input));
            assertEquals(1L,n(receipt,"version"));
            assertThrows(ServiceException.class,()->service.alter(id,"DEADLINE",adjust(0)));
            assertEquals(0L,notices(lot));
            service.scan(id);
            assertEquals(0L,num("SELECT COUNT(*) FROM mes_workshop_notice WHERE workorder_id=? AND stage_id<>?",id,stage));
            assertEquals("FORGEFLOW-N005",row(lot,"WORKING").get("code"));
            assertTrue(rows("HISTORY",false).stream().anyMatch(r->"DEADLINE".equals(r.get("kind"))));
        });
    }

    @Test public void onlyOurOwnOrderPauseCanBeResumedAndRetriesDoNotDuplicateTime() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();fixture();login(manager,CHIEF);
            Map<String,Object> pause=fields("operationId",uuid(),"expectedVersion",0,"reason","合成整单暂停");
            Map<String,Object> resume=fields("operationId",uuid(),"expectedVersion",1,"reason","合成整单恢复");
            db.update("UPDATE badge_order_flow SET flow_status='ON_HOLD' WHERE workorder_id=?",id);
            assertThrows(ServiceException.class,()->service.alter(id,"RESUME",pause));
            assertThrows(ServiceException.class,()->service.alter(id,"PAUSE",pause));
            db.update("UPDATE badge_order_flow SET flow_status='ACTIVE' WHERE workorder_id=?",id);
            login(worker,IRON);
            assertThrows(ServiceException.class,()->service.alter(id,"PAUSE",pause));
            login(manager,CHIEF);
            assertEquals(service.alter(id,"PAUSE",pause),service.alter(id,"PAUSE",pause));
            assertEquals(1L,num("SELECT COUNT(*) FROM mes_workshop_pause WHERE workorder_id=? AND ended_at IS NULL",id));
            db.update("UPDATE mes_workshop_pause SET started_at=NOW()-INTERVAL 10 MINUTE WHERE workorder_id=?",id);
            assertEquals(true,row(lot,"PAUSE").get("canResume"));
            assertEquals(service.alter(id,"RESUME",resume),service.alter(id,"RESUME",resume));
            assertEquals(1L,num("SELECT COUNT(*) FROM mes_workshop_pause WHERE workorder_id=? AND ended_at IS NOT NULL",id));
            assertTrue(n(row(lot,"WORKING"),"pausedSeconds")>=600);
            assertEquals(2L,num("SELECT version FROM badge_order_flow WHERE workorder_id=? AND flow_status='ACTIVE'",id));
        });
    }

    private void assignment(int attempt,String phase,long owner) {
        db.update("INSERT INTO mes_route_movement(operation_id,request_hash,workorder_id,stage_id,attempt_no,phase,"+
            "sample_round,lot_id,action,actor,quantity,request_json,result_json) VALUES "+
            "(UUID(),SHA2(UUID(),256),?,?,?,?,1,?,'ASSIGN',?,600,JSON_OBJECT('ownerId',?),JSON_OBJECT())",
            id,stage,attempt,phase,lot,manager,owner);
    }

    @Test public void onlyLiveColorAssignmentGetsAnInboxItemAndReassignmentRetiresTheOldOne() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();fixture();login(manager,CHIEF);
            db.update("UPDATE md_workshop SET workshop_code='FORGEFLOW-N011' WHERE workshop_id=?",shop);
            db.update("UPDATE badge_order_stage SET attempt_no=2,workshop_code_snapshot='FORGEFLOW-N011' WHERE stage_id=?",stage);
            db.update("UPDATE mes_order_execution SET spec_json=JSON_OBJECT('material','铁','coloring',true) WHERE workorder_id=?",id);
            db.update("UPDATE mes_route_lot SET state='HANDOVER',attempt_no=2,owner_id=NULL WHERE lot_id=?",lot);
            assignment(2,"BULK",worker);
            assignment(1,"BULK",outsider);
            assignment(2,"SAMPLE",outsider);
            Map<String,Object> settings=policy();
            settings.put("code","FORGEFLOW-N011");
            settings.put("expectedVersion",num("SELECT COALESCE(MAX(version),0) FROM mes_workshop_policy WHERE code='FORGEFLOW-N011'"));
            service.policy(settings);
            SecurityContextHolder.clearContext();
            service.scan(id);
            login(outsider,"mes:coloring:work");
            assertTrue(rows("OPEN",false).isEmpty());
            login(worker,"mes:coloring:work");
            assertEquals(1,rows("OPEN",true).size());
            assignment(2,"BULK",outsider);
            SecurityContextHolder.clearContext();
            service.scan(id);service.scan(id);
            login(worker,"mes:coloring:work");
            assertTrue(rows("OPEN",true).isEmpty());
            login(outsider,"mes:coloring:work");
            assertEquals(1,rows("OPEN",true).size());
            assertEquals(6L,notices(lot));
        });
    }

    @Test public void validationRejectsInvalidPolicyAndUnrelatedStageAndDoesNotPausePendingChanges() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();fixture();login(manager,CHIEF);
            for(Object minutes:Arrays.asList(-1,0,2,2.5,2147483648L)) {
                Map<String,Object> invalid=policy();invalid.put("operatorMinutes",minutes);
                assertThrows(ServiceException.class,()->service.policy(invalid));
            }
            Map<String,Object> badDate=adjust(0);badDate.put("dueAt","2026-02-30 10:00");
            assertThrows(ServiceException.class,()->service.alter(id,"DEADLINE",badDate));
            Map<String,Object> old=adjust(0);old.put("attemptNo",2);
            assertThrows(ServiceException.class,()->service.alter(id,"DEADLINE",old));
            Map<String,Object> pause=fields("operationId",uuid(),"expectedVersion",0,"reason","申请暂停");
            db.update("UPDATE mes_order_execution SET state='CHANGE_PENDING' WHERE workorder_id=?",id);
            assertThrows(ServiceException.class,()->service.alter(id,"PAUSE",pause));
            db.update("UPDATE mes_order_execution SET state='ACTIVE' WHERE workorder_id=?",id);
            db.update("UPDATE badge_order_flow SET template_version='legacy-fixture' WHERE workorder_id=?",id);
            assertThrows(ServiceException.class,()->service.alter(id,"PAUSE",pause));
            assertTrue(rows("OPEN",false).isEmpty());
            assertEquals(0L,num("SELECT COUNT(*) FROM mes_workshop_pause WHERE workorder_id=?",id));
            assertEquals(0L,num("SELECT version FROM badge_order_flow WHERE workorder_id=?",id));
        });
    }

    @Test public void sampleDecisionAndPendingChangeHaveSeparateSourcesAndCannotResumeAsAnOrderPause() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();fixture();login(manager,CHIEF);
            db.update("UPDATE mes_order_execution SET phase='SAMPLE',sample_round=1,sample_quantity=5,confirmation='FINAL' WHERE workorder_id=?",id);
            db.update("UPDATE mes_route_lot SET phase='SAMPLE',sample_round=1,state='PASS',quantity=5,initial_qty=5 WHERE lot_id=?",lot);
            db.update("UPDATE badge_order_flow SET flow_status='ON_HOLD' WHERE workorder_id=?",id);
            db.update("UPDATE badge_order_stage SET stage_status='SAMPLE_HOLD' WHERE stage_id=?",stage);
            db.update("INSERT INTO mes_sample_checkpoint(workorder_id,revision,sample_round,sample_quantity,confirmation,artwork_id,"+
                "stage_id,attempt_no,seq_no,final_stage,status) SELECT workorder_id,revision,1,5,'FINAL',artwork_id,?,1,1,1,'PENDING' "+
                "FROM mes_order_execution WHERE workorder_id=?",stage,id);
            List<Map<String,Object>> sample=rows("OPEN",false);
            assertEquals(1,sample.size());
            assertEquals("CONFIRM",sample.get(0).get("kind"));
            assertEquals("SAMPLE",sample.get(0).get("source"));
            assertEquals(false,sample.get(0).get("canResume"));
            assertScanMatchesOrder();
            db.update("INSERT INTO mes_execution_change(workorder_id,revision,draft_json,first_seq,requested_by,reason,status) "+
                "VALUES (?,1,JSON_OBJECT(),1,?,'合成变更','PENDING')",id,worker);
            db.update("UPDATE mes_order_execution SET state='CHANGE_PENDING' WHERE workorder_id=?",id);
            List<Map<String,Object>> change=rows("OPEN",false);
            assertTrue(change.stream().anyMatch(r->"CHANGE".equals(r.get("kind"))));
            assertTrue(change.stream().noneMatch(r->Boolean.TRUE.equals(r.get("canResume")) || "HANDOVER".equals(r.get("kind"))));
            assertThrows(ServiceException.class,()->service.alter(id,"RESUME",
                fields("operationId",uuid(),"expectedVersion",0,"reason","合成尝试")));
        });
    }

    @Test public void sampleNoticesFollowTheAppointedSalespersonAndThenOnlyTheOriginalOpener() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();fixture();login(manager,CHIEF);service.policy(policy());
            db.update("INSERT INTO mes_order_sales(workorder_id,sales_user_id) VALUES(?,?)",id,department);
            db.update("UPDATE mes_order_execution SET phase='SAMPLE',sample_round=1,sample_quantity=5,confirmation='FINAL' WHERE workorder_id=?",id);
            db.update("UPDATE mes_route_lot SET phase='SAMPLE',sample_round=1,state='PASS',quantity=5,initial_qty=5 WHERE lot_id=?",lot);
            db.update("UPDATE badge_order_flow SET flow_status='ON_HOLD' WHERE workorder_id=?",id);
            db.update("UPDATE badge_order_stage SET stage_status='SAMPLE_HOLD' WHERE stage_id=?",stage);
            db.update("INSERT INTO mes_sample_checkpoint(workorder_id,revision,sample_round,sample_quantity,confirmation,artwork_id,"+
                "stage_id,attempt_no,seq_no,final_stage,status,created_at) SELECT workorder_id,revision,1,5,'FINAL',artwork_id,"+
                "?,1,1,1,'PENDING',NOW()-INTERVAL 1 DAY FROM mes_order_execution WHERE workorder_id=?",stage,id);
            service.scan(id);
            login(outsider,"mes:sales:work");
            assertTrue(rows("OPEN",false).isEmpty());
            assertTrue(rows("HISTORY",true).isEmpty());
            login(department,"mes:sales:work");
            assertEquals(1,rows("OPEN",true).size());
            assertEquals(true,service.list(query("OPEN",false)).get("inboxOnly"));
            assertFalse((Boolean)rows("OPEN",false).get(0).get("canAdjust"));
            db.update("UPDATE mes_order_sales SET sales_user_id=? WHERE workorder_id=?",outsider,id);
            service.scan(id);
            assertTrue(rows("OPEN",true).isEmpty());
            assertTrue(rows("HISTORY",true).isEmpty());
            login(outsider,"mes:sales:work");
            assertEquals(1,rows("OPEN",true).size());
            db.update("UPDATE mes_sample_checkpoint SET status='CONFIRMED',decided_by=?,decided_at=NOW()-INTERVAL 2 HOUR WHERE workorder_id=?",outsider,id);
            service.scan(id);
            assertTrue(rows("OPEN",true).isEmpty());
            login(outsider,"mes:pro:workorder:add");
            assertTrue(rows("OPEN",true).isEmpty());
            login(worker,"mes:pro:workorder:add");
            assertEquals("CONFIRM",rows("OPEN",true).get(0).get("kind"));
        });
    }

    @Test public void movingDeadlineOrPausingSuspendsNoticesWithoutSendingThemTwice() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();fixture();login(manager,CHIEF);service.policy(policy());service.scan(id);
            assertEquals(3L,notices(lot));
            Map<String,Object> due=adjust(0);due.put("dueAt","2099-01-01 09:00");
            service.alter(id,"DEADLINE",due);
            assertTrue(rows("OPEN",true).isEmpty());
            service.scan(id);
            assertEquals(0L,num("SELECT COUNT(*) FROM mes_workshop_notice WHERE workorder_id=? AND closed_at IS NULL",id));
            assertEquals(3L,notices(lot));
            service.alter(id,"DEADLINE",adjust(1));
            service.scan(id);service.scan(id);
            assertEquals(3L,notices(lot));
            assertEquals(1,rows("OPEN",true).size());
            service.alter(id,"PAUSE",fields("operationId",uuid(),"expectedVersion",2,"reason","临时暂停"));
            service.scan(id);
            assertTrue(rows("OPEN",true).isEmpty());
            assertEquals(0L,num("SELECT COUNT(*) FROM mes_workshop_notice WHERE workorder_id=? AND closed_at IS NULL",id));
            assertEquals(3L,notices(lot));
        });
    }

    @Test public void provisionalReceiptUsesTheUpstreamWorkerStageAttemptAndDeadline() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();fixture();login(manager,CHIEF);service.policy(policy());
            service.alter(id,"DEADLINE",adjust(0));
            long downstream=insert("INSERT INTO md_workshop(workshop_code,workshop_name,enable_flag) VALUES ('FORGEFLOW-N020','Packing','Y')");
            long next=insert("INSERT INTO badge_order_stage(workorder_id,flow_id,seq_no,workshop_id,workshop_code_snapshot,"+
                "workshop_name_snapshot,stage_status,attempt_no,handed_off_at,updated_at) "+
                "SELECT workorder_id,flow_id,2,?,'FORGEFLOW-N020','Packing','WAIT_RECEIVE',3,NOW()-INTERVAL 2 DAY,NOW() "+
                "FROM badge_order_flow WHERE workorder_id=?",downstream,id);
            long urgent=addLot("PROVISIONAL",20);
            db.update("UPDATE mes_route_lot SET parent_id=?,stage_id=?,attempt_no=3,owner_id=? WHERE lot_id=?",lot,next,outsider,urgent);
            db.update("INSERT INTO mes_route_issue(workorder_id,lot_id,kind,status,quantity,reason,actor,created_at) "+
                "VALUES (?,?,'PROVISIONAL','OPEN',20,'合成暂收',?,NOW()-INTERVAL 1 DAY)",id,urgent,outsider);
            service.scan(id);
            login(worker,IRON);
            Map<String,Object> upstream=row(urgent,"PROVISIONAL");
            assertEquals(stage,n(upstream,"stageId"));assertEquals(1L,n(upstream,"attemptNo"));
            assertEquals("FORGEFLOW-N005",upstream.get("code"));
            assertEquals("2001-01-01 09:30:00",upstream.get("dueAt"));
            assertEquals(3L,notices(urgent));
            assertScanMatchesOrder();
            login(outsider,IRON);
            assertTrue(rows("OPEN",false).isEmpty());
        });
    }
    @Test public void shippingInboxChecksTheReceivingPersonAndDepartmentThenHandsOffToSalesAndJudgment() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();fixture();login(manager,CHIEF);
            db.update("UPDATE mes_route_lot SET quantity=0 WHERE lot_id=?",lot);
            db.update("UPDATE badge_order_stage SET workshop_code_snapshot='FORGEFLOW-N020',stage_status='DONE' WHERE stage_id=?",stage);
            long shipping=insert("INSERT INTO md_workshop(workshop_code,workshop_name,enable_flag) VALUES('FORGEFLOW-N021','Shipment','Y')");
            long next=insert("INSERT INTO badge_order_stage(workorder_id,flow_id,seq_no,workshop_id,workshop_code_snapshot,"+
                "workshop_name_snapshot,stage_status,received_at,received_by,updated_at) "+
                "SELECT workorder_id,flow_id,2,?,'FORGEFLOW-N021','Shipment','IN_PROGRESS',NOW()-INTERVAL 2 DAY,?,NOW() "+
                "FROM badge_order_flow WHERE workorder_id=?",shipping,worker,id);
            db.update("UPDATE badge_order_flow SET current_stage_id=? WHERE workorder_id=?",next,id);
            db.update("INSERT INTO badge_user_department(user_id,workshop_id) VALUES (?,?),(?,?)",worker,shipping,outsider,shipping);
            db.update("INSERT INTO mes_order_sales(workorder_id,sales_user_id) VALUES(?,?)",id,department);
            Map<String,Object> settings=policy();
            settings.put("code","FORGEFLOW-N021");
            settings.put("expectedVersion",num("SELECT COALESCE(MAX(version),0) FROM mes_workshop_policy WHERE code='FORGEFLOW-N021'"));
            service.policy(settings);service.scan(id);
            login(outsider,"mes:shipping:work");
            assertTrue(rows("OPEN",false).isEmpty());
            login(observer,"mes:shipping:work");
            assertTrue(rows("OPEN",false).isEmpty());
            login(worker,"mes:shipping:work");
            assertEquals(1,rows("OPEN",true).size());
            assertScanMatchesOrder();
            db.update("INSERT INTO mes_shipping_dispatch(workorder_id,stage_id,attempt_no,artwork_id,carrier,tracking_no,"+
                "quantity_result,quantity_difference,operation_id,closed_by,closed_at) "+
                "SELECT workorder_id,?,1,artwork_id,'UPS','fixture','ENOUGH',0,UUID(),?,UTC_TIMESTAMP()-INTERVAL 2 DAY FROM mes_order_execution WHERE workorder_id=?",
                next,worker,id);
            long photo=insert("INSERT INTO mes_commerce_photo(workorder_id,stage_id,attempt_no,version,purpose,created_by,mime_type,"+
                "storage_key,sha256,operation_id,request_hash) VALUES (?,?,1,0,'SHIPMENT',?,'image/png',UUID(),SHA2(UUID(),256),UUID(),SHA2(UUID(),256))",id,next,worker);
            db.update("INSERT INTO mes_shipping_proof(workorder_id,photo_id,shipped_quantity,recipient,address,request_hash) "+
                "VALUES (?,?,1000,'Synthetic','Synthetic',SHA2(UUID(),256))",id,photo);
            db.update("UPDATE badge_order_stage SET stage_status='DONE' WHERE stage_id=?",next);
            db.update("UPDATE badge_order_flow SET current_stage_id=NULL,flow_status='SHIPPED' WHERE workorder_id=?",id);
            service.scan(id);
            assertTrue(rows("OPEN",true).isEmpty());
            login(outsider,"mes:sales:work");
            assertTrue(rows("OPEN",true).isEmpty());
            login(department,"mes:sales:work");
            assertEquals("CONFIRM",rows("OPEN",true).get(0).get("kind"));
            assertScanMatchesOrder();
            long proof=insert("INSERT INTO mes_commerce_photo(workorder_id,stage_id,attempt_no,version,purpose,created_by,mime_type,"+
                "storage_key,sha256,operation_id,request_hash) VALUES (?,?,1,1,'COMPLAINT',?,'image/png',UUID(),SHA2(UUID(),256),UUID(),SHA2(UUID(),256))",id,next,department);
            db.update("INSERT INTO mes_after_sales_case(workorder_id,feedback,photo_id,created_by,created_at) VALUES(?,'Synthetic',?,?,NOW()-INTERVAL 1 DAY)",
                id,proof,department);
            service.scan(id);
            assertTrue(rows("OPEN",true).isEmpty());
            login(observer,"mes:service:judge");
            assertEquals("AFTER_SALES",rows("OPEN",true).get(0).get("kind"));
            assertScanMatchesOrder();
            db.update("UPDATE mes_after_sales_case SET judged_by=?,judged_at=NOW()-INTERVAL 4 HOUR WHERE workorder_id=?",observer,id);
            service.scan(id);
            assertTrue(rows("OPEN",true).isEmpty());
            login(department,"mes:sales:work");
            assertEquals("AFTER_SALES",rows("OPEN",true).get(0).get("kind"));
        });
    }

    @Test public void dualRoleWorkerGetsOwnFirstTierAndLegacyTemplatesExcludeEvenOldReceipts() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();fixture();login(manager,CHIEF);
            Map<String,Object> limits=policy();
            limits.put("departmentMinutes",3000);limits.put("chiefMinutes",4000);
            service.policy(limits);service.scan(id);
            login(department,DEPT);
            assertTrue(rows("OPEN",true).isEmpty());
            login(worker,IRON,DEPT);
            assertEquals("OPERATOR",rows("OPEN",true).get(0).get("level"));
            login(manager,CHIEF);
            service.policy(policy());service.scan(id);
            login(worker,IRON,DEPT);
            assertEquals(1,rows("OPEN",true).size());
            assertEquals("DEPARTMENT",rows("OPEN",true).get(0).get("level"));
            assertEquals(2,rows("HISTORY",true).size());
            login(manager,CHIEF);
            service.alter(id,"DEADLINE",adjust(0));
            db.update("UPDATE badge_order_flow SET template_version='legacy-fixture' WHERE workorder_id=?",id);
            assertTrue(rows("OPEN",false).isEmpty());
            assertTrue(rows("HISTORY",false).isEmpty());
        });
    }

    @Test public void artworkChangeFromTheReviewStageAlertsAnotherApproverAndCannotStartAPause() {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();fixture();login(manager,CHIEF);
            db.update("UPDATE badge_order_stage SET seq_no=2 WHERE stage_id=?",stage);
            long review=insert("INSERT INTO md_workshop(workshop_code,workshop_name,enable_flag) VALUES('FORGEFLOW-N001','Review','Y')");
            long first=insert("INSERT INTO badge_order_stage(workorder_id,flow_id,seq_no,workshop_id,workshop_code_snapshot,"+
                "workshop_name_snapshot,stage_status,handed_off_at,updated_at) "+
                "SELECT workorder_id,flow_id,1,?,'FORGEFLOW-N001','Review','DONE',NOW()-INTERVAL 2 DAY,NOW() "+
                "FROM badge_order_flow WHERE workorder_id=?",review,id);
            db.update("INSERT INTO mes_execution_change(workorder_id,revision,draft_json,first_seq,requested_by,reason,status,requested_at) "+
                "VALUES (?,1,JSON_OBJECT(),1,?,'合成换稿','PENDING',NOW()-INTERVAL 1 DAY)",id,worker);
            db.update("UPDATE mes_order_execution SET state='CHANGE_PENDING' WHERE workorder_id=?",id);
            db.update("UPDATE badge_order_flow SET flow_status='ON_HOLD' WHERE workorder_id=?",id);
            List<Map<String,Object>> visible=rows("OPEN",false);
            assertEquals(1,visible.size());
            assertEquals(first,n(visible.get(0),"stageId"));
            assertEquals("CHANGE",visible.get(0).get("kind"));
            assertEquals(false,visible.get(0).get("canPause"));
            assertScanMatchesOrder();
            Map<String,Object> settings=policy();
            settings.put("code","FORGEFLOW-N001");
            settings.put("expectedVersion",num("SELECT COALESCE(MAX(version),0) FROM mes_workshop_policy WHERE code='FORGEFLOW-N001'"));
            service.policy(settings);service.scan(id);
            login(worker,"mes:order:approve");
            assertTrue(rows("OPEN",true).isEmpty());
            login(outsider,"mes:order:approve");
            assertEquals(1,rows("OPEN",true).size());
            login(department,DEPT);
            assertTrue(rows("OPEN",false).isEmpty());
        });
    }
}
