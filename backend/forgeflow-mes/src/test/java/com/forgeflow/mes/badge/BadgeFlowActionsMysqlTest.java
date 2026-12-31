package com.forgeflow.mes.badge;

import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.badge.domain.*;
import com.forgeflow.mes.badge.domain.BadgeFlowOrder.Stage;
import com.forgeflow.mes.badge.mapper.BadgeOrderFlowMapper;
import com.forgeflow.mes.badge.service.*;
import com.forgeflow.mes.badge.service.BadgeFlowActionService.Action;
import com.forgeflow.mes.badge.controller.BadgeFlowActionController;
import org.junit.*;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.Assert.*;

public class BadgeFlowActionsMysqlTest {
    @Configuration
    @Import(BadgeOrderFlowMysqlTest.Config.class)
    public static class Config {
        @Bean public BadgeFlowActionService actions(JdbcTemplate jdbc,BadgeOrderFlowService orders,PlatformTransactionManager tx) {
            return new BadgeFlowActionService(jdbc,orders,tx,true);
        }
        @Bean public BadgeFlowActionController actionsController(BadgeFlowActionService actions) {
            return new BadgeFlowActionController(actions);
        }
    }
    private AnnotationConfigApplicationContext context;
    private BadgeOrderFlowService orders;
    private BadgeFlowActionService actions;
    private JdbcTemplate jdbc;
    private List<Map<String,Object>> previousWorkshops;
    private List<Map<String,Object>> previousAssignments;
    private static final String[] WORK={"badge:flow:receive","badge:flow:complete","badge:flow:rework:request"};
    private static final List<Integer> WORKSHOP_IDS=Arrays.asList(217,211,212,213,216);
    @Before public void setup() {
        Assume.assumeTrue("CI explicitly provides real MySQL",System.getenv("FORGEFLOW_FLOW_TEST_URL")!=null);
        context=new AnnotationConfigApplicationContext(Config.class);
        orders=context.getBean(BadgeOrderFlowService.class);
        actions=context.getBean(BadgeFlowActionService.class);
        jdbc=context.getBean(JdbcTemplate.class);
        previousWorkshops=jdbc.queryForList("SELECT workshop_id,enable_flag,attr1,attr3 FROM md_workshop");
        previousAssignments=jdbc.queryForList("SELECT user_id,workshop_id,primary_flag,create_by,create_time FROM badge_user_department WHERE user_id BETWEEN 880001 AND 880005");
        assertEquals(5,jdbc.queryForObject("SELECT COUNT(*) FROM md_workshop WHERE workshop_id IN (217,211,212,213,216)",Integer.class).intValue());
        // This is an isolated generic state-machine route, not the production route.
        jdbc.update("UPDATE md_workshop SET enable_flag='Y',attr1=CASE WHEN workshop_id IN (217,211,212,213,216) THEN NULL ELSE 'RETIRED_FLOW' END,attr3=CASE workshop_id WHEN 211 THEN 10 WHEN 212 THEN 20 WHEN 213 THEN 30 WHEN 216 THEN 40 ELSE attr3 END");
        jdbc.update("DELETE FROM badge_user_department WHERE user_id BETWEEN 880001 AND 880005");
        for(int i=0;i<WORKSHOP_IDS.size();i++) jdbc.update("INSERT INTO badge_user_department(user_id,workshop_id) VALUES (?,?)",
            880001+i,WORKSHOP_IDS.get(i));
        login(1L,"*:*:*");
    }
    @After public void cleanup() {
        SecurityContextHolder.clearContext();
        if(context!=null) {
            try {
                if (previousWorkshops != null) for (Map<String,Object> row : previousWorkshops)
                    jdbc.update("UPDATE md_workshop SET enable_flag=?,attr1=?,attr3=? WHERE workshop_id=?",row.get("enable_flag"),row.get("attr1"),row.get("attr3"),row.get("workshop_id"));
                if (previousAssignments != null) {
                    jdbc.update("DELETE FROM badge_user_department WHERE user_id BETWEEN 880001 AND 880005");
                    for (Map<String,Object> row : previousAssignments)
                        jdbc.update("INSERT INTO badge_user_department(user_id,workshop_id,primary_flag,create_by,create_time) VALUES (?,?,?,?,?)",row.get("user_id"),row.get("workshop_id"),row.get("primary_flag"),row.get("create_by"),row.get("create_time"));
                }
            } finally { context.close(); }
        }
    }
    private static void login(Long id,String... permissions) {
        SysUser user=new SysUser(); user.setUserId(id); user.setUserName("flow-test-"+id);
        LoginUser principal=new LoginUser(id,1L,user,new HashSet<>(Arrays.asList(permissions)));
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(principal,null,Collections.emptyList()));
    }
    private BadgeFlowOrder create() { return orders.create(UUID.randomUUID().toString(),1L,"phase2-test"); }
    private BadgeFlowActionRequest request(long version) {
        BadgeFlowActionRequest r=new BadgeFlowActionRequest();
        r.setOperationId(UUID.randomUUID().toString()); r.setExpectedVersion(version); return r;
    }
    private BadgeFlowActionRequest reason(long version) {
        BadgeFlowActionRequest r=request(version); r.setRemark("fixture rework reason"); return r;
    }
    private void fail(int code,Runnable work) {
        assertEquals(Integer.valueOf(code),assertThrows(ServiceException.class,work::run).getCode());
    }
    private BadgeFlowOrder advance(BadgeFlowOrder o) {
        Stage s=o.getCurrentStage();
        actions.stageAction(s.getStageId(),Action.RECEIVE_START,request(o.getVersion()));
        o=orders.detail(o.getWorkorderId());
        actions.stageAction(s.getStageId(),Action.COMPLETE,request(o.getVersion()));
        return orders.detail(o.getWorkorderId());
    }
    @Test public void normalSequenceWaitCloseExplicitAdminAndImmutableQr() {
        BadgeFlowOrder o=create(); Long id=o.getWorkorderId(); String qr=o.getQrPayload();
        fail(409,()->actions.orderAction(id,Action.CLOSE,request(0)));
        for(int i=0;i<WORKSHOP_IDS.size();i++) {
            login(880001L+i,WORK);
            @SuppressWarnings("unchecked") List<String> allowed=(List<String>)actions.view(id).get("allowedActions");
            assertEquals(Collections.singletonList("RECEIVE_START"),allowed);
            o=advance(o);
            assertEquals((i+1)*100/WORKSHOP_IDS.size(),o.getProgressPercent());
            assertEquals(qr,o.getQrPayload());
        }
        assertEquals("WAIT_CLOSE",o.getFlowStatus());
        assertNull(o.getCurrentStageId());
        assertEquals("CONFIRMED",jdbc.queryForObject("SELECT status FROM pro_workorder WHERE workorder_id=?",String.class,id));
        long closeVersion=2L*WORKSHOP_IDS.size();
        fail(403,()->actions.orderAction(id,Action.CLOSE,request(closeVersion)));
        login(880010L,"badge:flow:close");
        assertEquals(Collections.emptyList(),actions.view(id).get("allowedActions"));
        BadgeFlowActionRequest close=request(closeVersion);
        fail(409,()->actions.orderAction(id,Action.CLOSE,close));
        fail(409,()->actions.orderAction(id,Action.CLOSE,close));
        assertEquals("WAIT_CLOSE",orders.detail(id).getFlowStatus());
        assertEquals("CONFIRMED",jdbc.queryForObject("SELECT status FROM pro_workorder WHERE workorder_id=?",String.class,id));
        assertEquals(closeVersion,orders.detail(id).getVersion().longValue());
    }
    @Test public void permissionsSequenceDisabledDepartmentAndMethodSecurity() {
        BadgeFlowOrder o=create(); Long id=o.getWorkorderId(),first=o.getCurrentStageId(),second=o.getStages().get(1).getStageId();
        login(880002L,WORK);
        fail(403,()->actions.stageAction(first,Action.RECEIVE_START,request(0)));
        fail(409,()->actions.stageAction(second,Action.RECEIVE_START,request(0)));
        login(880001L,"badge:progress:board");
        assertEquals(Collections.emptyList(),actions.view(id).get("allowedActions"));
        BadgeFlowActionController c=context.getBean(BadgeFlowActionController.class);
        assertThrows(org.springframework.security.access.AccessDeniedException.class,()->c.receive(first,request(0)));
        fail(403,()->actions.stageAction(first,Action.RECEIVE_START,request(0)));
        login(880020L,"badge:progress:report:any");
        fail(403,()->actions.stageAction(first,Action.RECEIVE_START,request(0)));
        login(880020L,"badge:flow:receive","badge:progress:report:any");
        fail(409,()->actions.stageAction(second,Action.RECEIVE_START,request(0)));
        jdbc.update("UPDATE md_workshop SET enable_flag='N' WHERE workshop_id=?",WORKSHOP_IDS.get(0));
        fail(403,()->actions.stageAction(first,Action.RECEIVE_START,request(0)));
        jdbc.update("UPDATE md_workshop SET enable_flag='Y' WHERE workshop_id=?",WORKSHOP_IDS.get(0));
        assertNotNull(c.receive(first,request(0)));
        login(880030L);
        fail(403,()->actions.resolve(o.getOrderNo()));
        SecurityContextHolder.clearContext();
        assertThrows(org.springframework.security.authentication.AuthenticationCredentialsNotFoundException.class,()->c.allowed(id));
        login(1L,"*:*:*");
        assertEquals(1L,orders.detail(id).getVersion().longValue());
    }
    @Test public void reworkResetsSuffixIncrementsAttemptsAndPreservesHistory() {
        BadgeFlowOrder o=create(); Long id=o.getWorkorderId();
        o=advance(o); o=advance(o); // First two done.
        Long third=o.getCurrentStageId(), second=o.getStages().get(1).getStageId();
        actions.stageAction(third,Action.RECEIVE_START,request(4));
        List<Map<String,Object>> history=new ArrayList<>(orders.timeline(id));
        BadgeFlowActionRequest hold=reason(5);
        actions.stageAction(third,Action.REQUEST_REWORK,hold);
        assertEquals("ON_HOLD",orders.detail(id).getFlowStatus());
        fail(409,()->actions.stageAction(third,Action.COMPLETE,request(6)));
        BadgeFlowActionRequest future=reason(6); future.setTargetStageId(o.getStages().get(3).getStageId());
        fail(409,()->actions.orderAction(id,Action.RESOLVE_REWORK,future));
        BadgeFlowActionRequest foreign=reason(6); foreign.setTargetStageId(create().getCurrentStageId());
        fail(409,()->actions.orderAction(id,Action.RESOLVE_REWORK,foreign));
        login(880003L,WORK);
        BadgeFlowActionRequest approve=reason(6); approve.setTargetStageId(second);
        fail(403,()->actions.orderAction(id,Action.RESOLVE_REWORK,approve));
        login(880010L,"badge:flow:rework:approve");
        assertEquals(Collections.singletonList("RESOLVE_REWORK"),actions.view(id).get("allowedActions"));
        actions.orderAction(id,Action.RESOLVE_REWORK,approve);
        o=orders.detail(id);
        assertEquals(100/WORKSHOP_IDS.size(),o.getProgressPercent());
        assertEquals("DONE",o.getStages().get(0).getStageStatus());
        assertEquals(1,o.getStages().get(0).getAttemptNo().intValue());
        for(int i=1;i<WORKSHOP_IDS.size();i++) {
            assertEquals(2,o.getStages().get(i).getAttemptNo().intValue());
            assertNull(o.getStages().get(i).getReceivedAt());
            assertNull(o.getStages().get(i).getCompletedAt());
        }
        assertEquals(history,orders.timeline(id).subList(0,history.size()));
        login(1L,"*:*:*");
        for(int i=1;i<WORKSHOP_IDS.size();i++) o=advance(o);
        assertEquals("WAIT_CLOSE",o.getFlowStatus());
        assertEquals(2L,jdbc.queryForObject("SELECT COUNT(*) FROM badge_order_flow_event WHERE stage_id=? AND event_type='STAGE_COMPLETED'",Long.class,second).longValue());
        assertEquals(2L,jdbc.queryForObject("SELECT COUNT(DISTINCT attempt_no) FROM badge_order_flow_event WHERE stage_id=? AND event_type='STAGE_COMPLETED'",Long.class,second).longValue());
        assertEquals(history,orders.timeline(id).subList(0,history.size()));
    }
    @Test public void historicalUnknownSurvivesLaterReworkButCanBeExplicitlyReworked() {
        BadgeFlowOrder o=create(); Long id=o.getWorkorderId();
        Long artwork=o.getStages().get(0).getStageId(), mould=o.getStages().get(1).getStageId(), third=o.getStages().get(2).getStageId();
        jdbc.update("UPDATE badge_order_stage SET workshop_code_snapshot='FORGEFLOW-N001',stage_status='HISTORICAL_UNKNOWN',handed_off_at=NULL WHERE stage_id=?",artwork);
        jdbc.update("UPDATE badge_order_stage SET stage_status='DONE' WHERE stage_id=?",mould);
        jdbc.update("UPDATE badge_order_stage SET stage_status='WAIT_RECEIVE' WHERE stage_id=?",third);
        jdbc.update("UPDATE badge_order_flow SET current_stage_id=? WHERE workorder_id=?",third,id);
        actions.stageAction(third,Action.RECEIVE_START,request(0));
        actions.stageAction(third,Action.REQUEST_REWORK,reason(1));
        BadgeFlowActionRequest reworkMould=reason(2); reworkMould.setTargetStageId(mould);
        actions.orderAction(id,Action.RESOLVE_REWORK,reworkMould);
        o=orders.detail(id);
        assertEquals("HISTORICAL_UNKNOWN",o.getStages().get(0).getStageStatus());
        assertNull(o.getStages().get(0).getCompletedAt());
        assertEquals("WAIT_RECEIVE",o.getStages().get(1).getStageStatus());
        actions.stageAction(mould,Action.RECEIVE_START,request(3));
        actions.stageAction(mould,Action.REQUEST_REWORK,reason(4));
        BadgeFlowActionRequest reworkArtwork=reason(5); reworkArtwork.setTargetStageId(artwork);
        actions.orderAction(id,Action.RESOLVE_REWORK,reworkArtwork);
        o=orders.detail(id);
        assertEquals("WAIT_RECEIVE",o.getStages().get(0).getStageStatus());
        assertNull(o.getStages().get(0).getCompletedAt());
        assertEquals("BLOCKED",o.getStages().get(1).getStageStatus());
        assertEquals("BLOCKED",o.getStages().get(2).getStageStatus());
    }
    @Test public void idempotencyBindsActorPayloadAndOriginalReceiptAcrossLaterActions() {
        BadgeFlowOrder o=create(); Long id=o.getWorkorderId(),stage=o.getCurrentStageId();
        login(880001L,WORK);
        BadgeFlowActionRequest used=request(0); used.setOperationId(o.getCreateOperationId());
        fail(409,()->actions.stageAction(stage,Action.RECEIVE_START,used));
        BadgeFlowActionRequest first=request(0);
        Map<String,Object> original=actions.stageAction(stage,Action.RECEIVE_START,first);
        actions.stageAction(stage,Action.COMPLETE,request(1));
        assertEquals(original,actions.stageAction(stage,Action.RECEIVE_START,first));
        assertEquals(1L,original.get("version"));
        first.setRemark("changed");
        fail(409,()->actions.stageAction(stage,Action.RECEIVE_START,first));
        first.setRemark(null); first.setExpectedVersion(2L);
        fail(409,()->actions.stageAction(stage,Action.RECEIVE_START,first));
        first.setExpectedVersion(0L);
        login(1L,"*:*:*");
        fail(409,()->actions.stageAction(stage,Action.RECEIVE_START,first));
        login(880001L,WORK);
        jdbc.update("DELETE FROM badge_user_department WHERE user_id=880001");
        fail(403,()->actions.stageAction(stage,Action.RECEIVE_START,first));
        assertEquals(2L,jdbc.queryForObject("SELECT COUNT(*) FROM badge_order_flow_operation WHERE workorder_id=?",Long.class,id).longValue());
        login(880002L,WORK);
        fail(409,()->actions.stageAction(o.getStages().get(1).getStageId(),Action.RECEIVE_START,request(0)));
        assertEquals(2L,orders.detail(id).getVersion().longValue());
    }
    @Test public void twoInstancesConcurrentRetriesAndCompetingActionsCommitOnce() throws Exception {
        try(AnnotationConfigApplicationContext other=new AnnotationConfigApplicationContext(Config.class)) {
            BadgeFlowActionService two=other.getBean(BadgeFlowActionService.class);
            BadgeFlowOrder o=create(); Long id=o.getWorkorderId(),stage=o.getCurrentStageId();
            BadgeFlowActionRequest same=request(0);
            ExecutorService pool=Executors.newFixedThreadPool(12);
            try {
                List<Callable<Map<String,Object>>> calls=new ArrayList<>();
                for(int i=0;i<40;i++) {
                    final BadgeFlowActionService service=i%2==0?actions:two;
                    calls.add(()->{ login(880001L,WORK); try { return service.stageAction(stage,Action.RECEIVE_START,same); }
                        finally { SecurityContextHolder.clearContext(); } });
                }
                Set<Map<String,Object>> receipts=new HashSet<>();
                for(Future<Map<String,Object>> f:pool.invokeAll(calls)) receipts.add(f.get(60,TimeUnit.SECONDS));
                assertEquals(1,receipts.size());
                assertEquals(1L,orders.detail(id).getVersion().longValue());
                List<Callable<Integer>> competing=new ArrayList<>();
                for(int i=0;i<20;i++) {
                    final BadgeFlowActionService service=i%2==0?actions:two;
                    final Action action=i%2==0?Action.COMPLETE:Action.REQUEST_REWORK;
                    competing.add(()->{ login(880001L,WORK); try {
                        service.stageAction(stage,action,reason(1)); return 200;
                    } catch(ServiceException e) { return e.getCode(); }
                    finally { SecurityContextHolder.clearContext(); } });
                }
                int wins=0;
                for(Future<Integer> f:pool.invokeAll(competing)) {
                    int code=f.get(60,TimeUnit.SECONDS); if(code==200) wins++; else assertEquals(409,code);
                }
                assertEquals(1,wins);
                assertEquals(2L,orders.detail(id).getVersion().longValue());
                assertEquals(2L,jdbc.queryForObject("SELECT COUNT(*) FROM badge_order_flow_operation WHERE workorder_id=?",Long.class,id).longValue());
            } finally { pool.shutdownNow(); }
        }
    }
    @Test public void concurrentDifferentReceiversCannotBothClaimOneStage() throws Exception {
        BadgeFlowOrder o=create(); Long stage=o.getCurrentStageId(),id=o.getWorkorderId();
        jdbc.update("INSERT INTO badge_user_department(user_id,workshop_id) VALUES (880002,?)",WORKSHOP_IDS.get(0));
        ExecutorService pool=Executors.newFixedThreadPool(2);
        CountDownLatch ready=new CountDownLatch(2),start=new CountDownLatch(1);
        try {
            List<Future<Integer>> results=new ArrayList<>();
            for(long actor:Arrays.asList(880001L,880002L)) results.add(pool.submit(()->{
                login(actor,WORK); ready.countDown(); start.await();
                try { actions.stageAction(stage,Action.RECEIVE_START,request(0)); return 200; }
                catch(ServiceException e) { return e.getCode(); }
                finally { SecurityContextHolder.clearContext(); }
            }));
            assertTrue(ready.await(10,TimeUnit.SECONDS)); start.countDown();
            List<Integer> codes=new ArrayList<>();
            for(Future<Integer> result:results) codes.add(result.get(60,TimeUnit.SECONDS));
            Collections.sort(codes);
            assertEquals(Arrays.asList(200,409),codes);
            assertEquals(1L,orders.detail(id).getVersion().longValue());
            assertEquals(1L,jdbc.queryForObject("SELECT COUNT(*) FROM badge_order_flow_event WHERE workorder_id=? AND event_type='RECEIVED_STARTED'",Long.class,id).longValue());
        } finally { start.countDown(); pool.shutdownNow(); }
    }
    @Test public void eventFailureRollsBackStateHistoryAndReceiptThenSameIdRetries() {
        BadgeFlowOrder o=create(); Long id=o.getWorkorderId(),stage=o.getCurrentStageId();
        BadgeFlowActionRequest r=request(0);
        BadgeFlowActionService broken=new BadgeFlowActionService(jdbc,orders,context.getBean(PlatformTransactionManager.class),true) {
            @Override protected void event(BadgeFlowOrder order,Stage s,String type,String from,String to,String op,LoginUser user,String remark) {
                super.event(order,s,type,from,to,op,user,remark);
                throw new IllegalStateException("forced after event insert");
            }
        };
        List<Map<String,Object>> before=orders.timeline(id);
        assertThrows(IllegalStateException.class,()->broken.stageAction(stage,Action.RECEIVE_START,r));
        assertEquals(before,orders.timeline(id));
        assertEquals("WAIT_RECEIVE",orders.detail(id).getCurrentStage().getStageStatus());
        assertEquals(0L,orders.detail(id).getVersion().longValue());
        assertEquals(0L,jdbc.queryForObject("SELECT COUNT(*) FROM badge_order_flow_operation WHERE workorder_id=?",Long.class,id).longValue());
        assertNotNull(actions.stageAction(stage,Action.RECEIVE_START,r));
        BadgeFlowActionService failHandoff=new BadgeFlowActionService(jdbc,orders,context.getBean(PlatformTransactionManager.class),true) {
            @Override protected void event(BadgeFlowOrder order,Stage s,String type,String from,String to,String op,LoginUser user,String remark) {
                super.event(order,s,type,from,to,op,user,remark);
                if("HANDOFF_READY".equals(type)) throw new IllegalStateException("forced after next stage handoff");
            }
        };
        List<Map<String,Object>> received=orders.timeline(id);
        BadgeFlowActionRequest complete=request(1);
        assertThrows(IllegalStateException.class,()->failHandoff.stageAction(stage,Action.COMPLETE,complete));
        assertEquals(received,orders.timeline(id));
        assertEquals("IN_PROGRESS",orders.detail(id).getCurrentStage().getStageStatus());
        assertEquals("BLOCKED",orders.detail(id).getStages().get(1).getStageStatus());
        assertEquals(1L,orders.detail(id).getVersion().longValue());
        assertNotNull(actions.stageAction(stage,Action.COMPLETE,complete));
    }
    @Test public void cancelIsAuditedTerminalAndFeatureSwitchBlocksWrites() {
        BadgeFlowOrder o=create(); Long id=o.getWorkorderId();
        BadgeFlowActionService off=new BadgeFlowActionService(jdbc,orders,context.getBean(PlatformTransactionManager.class),false);
        assertEquals(Collections.emptyList(),off.view(id).get("allowedActions"));
        fail(409,()->off.stageAction(o.getCurrentStageId(),Action.RECEIVE_START,request(0)));
        fail(400,()->actions.orderAction(id,Action.CANCEL,request(0)));
        actions.orderAction(id,Action.CANCEL,reason(0));
        assertEquals("CANCELED",orders.detail(id).getFlowStatus());
        assertEquals("CANCELED",jdbc.queryForObject("SELECT status FROM pro_workorder WHERE workorder_id=?",String.class,id));
        assertTrue(orders.detail(id).getStages().stream().allMatch(s->"CANCELED".equals(s.getStageStatus())));
        fail(409,()->actions.stageAction(o.getCurrentStageId(),Action.RECEIVE_START,request(1)));
        fail(409,()->actions.orderAction(id,Action.CANCEL,reason(1)));
        assertEquals(Collections.emptyList(),actions.view(id).get("allowedActions"));
    }
    @Test public void legacyAnonymousQueryAndReportDenyNewFlowButKeepOldOrderPayload() {
        BadgeFlowOrder fresh=create();
        com.forgeflow.mes.pro.domain.ProWorkorder freshOrder=new com.forgeflow.mes.pro.domain.ProWorkorder();
        freshOrder.setWorkorderId(fresh.getWorkorderId()); freshOrder.setWorkorderCode(fresh.getOrderNo());
        freshOrder.setStatus("CONFIRMED");
        com.forgeflow.mes.pro.domain.ProWorkorder old=new com.forgeflow.mes.pro.domain.ProWorkorder();
        old.setWorkorderId(-1L); old.setWorkorderCode("LEGACY-FIXTURE"); old.setStatus("CONFIRMED");
        BadgeScanReportService legacy=new BadgeScanReportService();
        ReflectionTestUtils.setField(legacy,"orderFlowMapper",context.getBean(BadgeOrderFlowMapper.class));
        Object mapper=java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{com.forgeflow.mes.pro.mapper.ProWorkorderMapper.class},(proxy,method,args)->{
                if(method.getDeclaringClass()==Object.class) {
                    if(method.getName().equals("toString")) return "fixture mapper";
                    if(method.getName().equals("hashCode")) return System.identityHashCode(proxy);
                    return proxy==args[0];
                }
                if(method.getName().equals("selectProWorkorderList")) {
                    String code=((com.forgeflow.mes.pro.domain.ProWorkorder)args[0]).getWorkorderCode();
                    return Collections.singletonList(code.equals(fresh.getOrderNo())?freshOrder:old);
                }
                if(method.getName().equals("selectProWorkorderByWorkorderId")) return freshOrder;
                throw new AssertionError(method.getName());
            });
        ReflectionTestUtils.setField(legacy,"workorderMapper",mapper);
        SecurityContextHolder.clearContext();
        AjaxResult denied=legacy.order(fresh.getOrderNo());
        assertEquals(403,denied.get("code")); assertNull(denied.get("data"));
        AjaxResult permitted=legacy.order(old.getWorkorderCode());
        assertEquals(200,permitted.get("code")); assertNotNull(permitted.get("data"));
        BadgeScanReportRequest report=new BadgeScanReportRequest(); report.setWorkorderId(fresh.getWorkorderId());
        fail(409,()->legacy.report(report,new BadgeScanReportService.Reporter("public","public","PUBLIC","")));
        context.getBean(BadgeOrderFlowMapper.class).requireLegacyOrder(-1L);
        // Customer token reads cannot expose new-flow orders through the legacy sharing surface.
        com.forgeflow.mes.badge.service.impl.BadgePublicServiceImpl publicService=new com.forgeflow.mes.badge.service.impl.BadgePublicServiceImpl();
        ReflectionTestUtils.setField(publicService,"orderFlowMapper",context.getBean(BadgeOrderFlowMapper.class));
        ReflectionTestUtils.setField(publicService,"proWorkorderMapper",mapper);
        BadgePublicToken token=new BadgePublicToken(); token.setWorkorderId(fresh.getWorkorderId());
        Object tokenMapper=java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{com.forgeflow.mes.badge.mapper.BadgePublicTokenMapper.class},(proxy,method,args)->{
                if(method.getName().equals("toString")) return "token fixture";
                if(method.getName().equals("selectActiveTokenByToken")) return token;
                throw new AssertionError(method.getName());
            });
        ReflectionTestUtils.setField(publicService,"badgePublicTokenMapper",tokenMapper);
        assertNull(publicService.selectPublicOrderByToken("fixture"));
        fail(409,()->publicService.publishOrder(fresh.getWorkorderId(),"","","test"));
        assertEquals(0L,orders.detail(fresh.getWorkorderId()).getVersion().longValue());
    }
}
