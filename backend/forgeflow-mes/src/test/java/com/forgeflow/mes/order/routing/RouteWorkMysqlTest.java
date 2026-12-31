package com.forgeflow.mes.order.routing;

import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.badge.mapper.BadgeOrderFlowMapper;
import com.forgeflow.mes.order.OrderAccess;
import com.forgeflow.mes.order.WorkshopOverview;
import com.forgeflow.mes.order.WorkshopQueue;
import com.forgeflow.mes.order.WorkshopTrace;
import com.forgeflow.mes.order.quality.QualityService;
import org.junit.After;
import org.junit.Assume;
import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import static com.forgeflow.mes.order.routing.RoutePlanService.map;
import static org.junit.Assert.*;

/** Requires the migrated, disposable loopback forgeflow_test database. Every fixture is rolled back. */
public class RouteWorkMysqlTest {
    private static final String INSPECT = "mes:route:inspect";
    private static final String PLATING = "mes:plating:work";
    private static final String REVIEW = "badge:flow:rework:approve";
    private JdbcTemplate jdbc;
    private RouteWorkService work;
    private final Map<String,Long> stages = new HashMap<>();
    private long order, alloyUser, sampleUser, platingUser, reviewer;

    @After
    public void clearLogin() {
        SecurityContextHolder.clearContext();
    }

    @Test
    public void alloyDraftConservesPiecesAndPassReplaysOnlyOnce() {
        fixture("025", () -> {
            login(sampleUser, INSPECT);
            Map<String,Object> draft = action("DRAFT", "sent", 12, "got", 10, "passed", 9);
            rejected(403, draft);
            assertEquals(0, receiptCount("025"));

            login(alloyUser, INSPECT);
            submit(draft);
            at("025");
            assertEquals("DRAFT:12:10:9", receipt("025"));
            rejected(400, action("DRAFT", "sent", 13, "got", 12, "passed", 12));
            rejected(400, action("DRAFT", "sent", 10, "got", 11, "passed", 10));
            rejected(400, action("DRAFT", "sent", 12, "got", 10, "passed", 11));
            rejected(409, action("PASS", "sent", 12, "got", 10, "passed", 10));
            assertEquals("DRAFT:12:10:9", receipt("025"));
            at("025");

            Map<String,Object> pass = action("PASS", "sent", 12, "got", 12, "passed", 12);
            submit(pass);
            long version = version();
            submit(pass);
            assertEquals(version, version());
            assertEquals(1, receiptCount("025"));
            assertEquals("PASS:12:12:12", receipt("025"));
            assertEquals(1L, scalar("SELECT COUNT(*) FROM badge_order_flow_event WHERE workorder_id=? AND event_type='ROUTE_PASS'", order));
            at("EXTRA");
            rejected(409, action("PASS", "passed", 11));
            submit(action("PASS", "passed", 12));
            at("011");
        });
    }

    @Test
    public void sampleQualityRequiresRealSampleCountBeforeRoutePass() {
        fixture("026", () -> {
            login(sampleUser, INSPECT);
            assertEquals(true, work.detail(order).get("sampleCountRequired"));
            enableQuality();
            assertEquals(true, work.detail(order).get("sampleCountRequired"));
            ServiceException missing = assertThrows(ServiceException.class, () -> work.act(order, action("PASS")));
            assertEquals(Integer.valueOf(400), missing.getCode());
            assertEquals("请填写本次实际检查件数", missing.getMessage());
            rejected(400, action("PASS", "samples", null));
            rejected(400, action("PASS", "samples", 0));
            rejected(400, action("PASS", "samples", 2));
            assertQualityRequired("026", "SAMPLE", 12, action("PASS", "samples", 12));
            assertEquals(0, receiptCount("026"));
        });
    }

    @Test
    public void fullInspectionIsRequiredEvenWhenQualityIsOff() {
        fixture("026", () -> {
            login(sampleUser, INSPECT);
            assertEquals(true, work.detail(order).get("sampleCountRequired"));
            rejected(400, action("PASS", "samples", null));
            rejected(400, action("PASS", "samples", 11));
            submit(action("PASS", "samples", 12));
            at("008");
            assertEquals(1L, scalar("SELECT COUNT(*) FROM mes_route_receipt WHERE stage_id=? AND status='PASS' AND samples=12", stages.get("026")));
            assertEquals(1L, scalar("SELECT COUNT(*) FROM mes_quality_check WHERE stage_id=? AND status='PASS' AND quantity=12 AND actor=?",stages.get("026"),sampleUser));
        });
    }

    @Test
    public void alloyQualityDoesNotInterruptDraftOrConsumeItOnMissingEvidence() {
        fixture("025", () -> {
            enableQuality();
            login(alloyUser, INSPECT);
            submit(action("DRAFT", "sent", 12, "got", 10, "passed", 9));
            rejected(409, action("PASS", "sent", 12, "got", 10, "passed", 10));
            assertQualityRequired("025", "ALLOY", 12, action("PASS", "sent", 12, "got", 12, "passed", 12));
            assertEquals("DRAFT:12:10:9", receipt("025"));
        });
    }

    private void enableQuality() {
        jdbc.update("INSERT INTO mes_quality_policy(workorder_id,start_after,enabled,strict_photos,modes,actor)"
                + " VALUES (?,0,1,0,JSON_OBJECT(),?)", order, reviewer);
    }

    private void assertQualityRequired(String stage, String batch, int quantity, Map<String,Object> body) {
        long before = version();
        RuntimeException error = assertThrows(RuntimeException.class, () -> work.act(order, body));
        assertEquals("请完成本次质检", error.getMessage());
        Map<?,?> data = (Map<?,?>) ReflectionTestUtils.getField(error, "data");
        assertEquals(stages.get(stage), data.get("stageId"));
        assertEquals(batch, data.get("batchKey"));
        assertEquals(quantity, data.get("quantity"));
        assertEquals(true, data.get("photoRequired"));
        assertEquals(before, version());
        at(stage);
    }

    @Test
    public void sampleInspectionCannotBeSkippedAndDoesNotConsumeOrderQuantity() {
        fixture("014", () -> {
            login(sampleUser, "mes:coloring:work");
            assertEquals(false, work.detail(order).get("canSkip"));
            rejected(409, action("REQUEST", "type", "SKIP", "reason", "不能跳过样品品检"));
            at("014");
            // Only the upstream coloring workstation owns completion of N014.
            jdbc.update("UPDATE badge_order_stage SET stage_status='DONE' WHERE stage_id=?", stages.get("014"));
            jdbc.update("UPDATE badge_order_stage SET stage_status='WAIT_RECEIVE' WHERE stage_id=?", stages.get("026"));
            jdbc.update("UPDATE badge_order_flow SET current_stage_id=?,version=version+1 WHERE workorder_id=?", stages.get("026"), order);

            login(alloyUser, INSPECT);
            rejected(403, action("PASS", "samples", 2));
            login(sampleUser, INSPECT);
            rejected(400, action("PASS", "samples", 0));
            rejected(409, action("REQUEST", "type", "SKIP", "reason", "不能跳过电镀"));
            Map<String,Object> pass = action("PASS", "samples", 12, "remark", "颜色合格");
            submit(pass);
            submit(pass);
            at("008");
            assertEquals(1, receiptCount("026"));
            assertEquals(12L, scalar("SELECT samples FROM mes_route_receipt WHERE stage_id=? AND status='PASS'", stages.get("026")));
            assertEquals(12L, scalar("SELECT quantity FROM pro_workorder WHERE workorder_id=?", order));
        });
    }

    @Test
    public void printingChangesStayAfterPlatingAndAnUnsignedHandoffBlocksRework() {
        fixture("008", () -> {
            login(platingUser, PLATING);
            assertEquals(true, work.detail(order).get("canAddPrint"));
            submit(action("REQUEST", "type", "ADD", "name", "印刷", "reason", "增加整组印刷"));
            assertEquals("FORGEFLOW-N009,FORGEFLOW-N020,FORGEFLOW-N021", downstream());
            approve();
            assertEquals("FORGEFLOW-N009,FORGEFLOW-N015,FORGEFLOW-N016,FORGEFLOW-N017,FORGEFLOW-N020,FORGEFLOW-N021", downstream());
            assertEquals(true, work.detail(order).get("canSkip"));
            submit(action("REQUEST", "type", "SKIP", "reason", "取消未开工的整组印刷"));
            approve();
            at("008");
            assertEquals("FORGEFLOW-N009,FORGEFLOW-N020,FORGEFLOW-N021", downstream());
            assertEquals(3L, scalar("SELECT COUNT(*) FROM badge_order_stage WHERE workorder_id=? AND seq_no<0 AND stage_status='SKIPPED'", order));

            long dispatch = insert("INSERT INTO mes_plating_dispatch(dispatch_no,stage_key,supplier_name,sent_at,status,created_by,operation_id)"
                    + " VALUES (REPLACE(UUID(),'-',''),'BEFORE','合成电镀厂',NOW(),'RETURNING',?,UUID())", platingUser);
            long returned = insert("INSERT INTO mes_plating_return(dispatch_id,received_at,created_by,operation_id) VALUES (?,NOW(),?,UUID())",
                    dispatch, platingUser);
            jdbc.update("INSERT INTO mes_plating_handoff(dispatch_id,return_id,handoff_at,next_stage_id,next_stage_name,next_receiver_id,status,created_by,operation_id)"
                    + " VALUES (?,?,NOW(),?,'包装品检',?,'PENDING_CONFIRM',?,UUID())", dispatch, returned, stages.get("020"), sampleUser, platingUser);
            assertTrue(String.valueOf(work.detail(order).get("reworkIssue")).contains("签收"));
            rejected(409, action("REQUEST", "type", "REWORK", "targetStageId", stages.get("026"), "reason", "待签收不能返工"));
            at("008");
            assertNull(work.detail(order).get("pending"));
        });
    }

    private void seedUnresolvedLot() {
        enableQuality();
        long policy=scalar("SELECT id FROM mes_quality_policy WHERE workorder_id=?",order);
        jdbc.update("INSERT INTO mes_quality_check(stage_id,attempt_no,batch_key,check_key,round_no,policy_id,mode,origin,"
                +"quantity,rejected,status,reason,disposition,target_stage_id,remark,actor,operation_id,request_hash)"
                +" VALUES (?,1,'ALLOY',SHA2(UUID(),256),1,?,'SPECIAL','INLINE',12,3,'OPEN','划痕','REWORK',?,'',?,UUID(),SHA2(UUID(),256))",
                stages.get("025"),policy,stages.get("025"),alloyUser);
    }

    @Test
    public void oldPendingReturnWithUnfinishedQualityCanOnlyBeRejected() {
        fixture("025",()->{
            login(alloyUser,INSPECT);
            submit(action("REQUEST","type","REWORK","targetStageId",stages.get("025"),"reason","整单核对"));
            long request=scalar("SELECT id FROM mes_route_request WHERE pending_key=?",order);
            seedUnresolvedLot();
            login(reviewer,REVIEW);
            assertTrue(String.valueOf(work.detail(order).get("reworkIssue")).contains("3 件"));
            rejected(409,action("APPROVE","requestId",request,"reason","先验实物"));
            rejected(409,action("REVOKE_RETURN","requestId",request,"reason","未审批"));
            submit(action("REJECT","requestId",request,"reason","先完成局部返工"));
            at("025");
            assertEquals(1,scalar("SELECT COUNT(*) FROM mes_route_request WHERE id=? AND status='REJECTED'",request));
        });
    }

    @Test
    public void onlyAnIndependentReviewerCanReopenBlockedApprovalInPlaceAndOnlyOnce() {
        fixture("025",()->{
            login(alloyUser,INSPECT);
            submit(action("REQUEST","type","REWORK","targetStageId",stages.get("025"),"reason","整单核对"));
            long request=scalar("SELECT id FROM mes_route_request WHERE pending_key=?",order);
            approve();
            login(reviewer,REVIEW);
            rejected(409,action("REVOKE_RETURN","requestId",request,"reason","无质检冲突"));
            seedUnresolvedLot();
            assertEquals(request,((Number)work.detail(order).get("revocableReturnId")).longValue());
            assertTrue(work.queue("pending","").stream().anyMatch(row->Long.valueOf(order).equals(row.get("workorderId"))));
            rejected(409,action("REVOKE_RETURN","requestId",request+1,"reason","编号不符"));
            rejected(400,action("REVOKE_RETURN","requestId",request,"reason","  "));
            Map<String,Object> revoke=action("REVOKE_RETURN","requestId",request,"reason","整单还在原岗位");
            login(alloyUser,INSPECT);
            rejected(409,action("RETURN"));
            rejected(403,revoke);
            login(alloyUser,REVIEW);
            assertNull(work.detail(order).get("revocableReturnId"));
            rejected(403,revoke);
            login(reviewer,REVIEW);
            long before=version();
            submit(revoke);
            submit(revoke);
            assertEquals(before+1,version());
            at("025");
            assertEquals(1,scalar("SELECT COUNT(*) FROM mes_quality_check WHERE stage_id=? AND status='OPEN' AND rejected=3",stages.get("025")));
            assertEquals(1,scalar("SELECT COUNT(*) FROM mes_route_request WHERE id=? AND status='REVOKED' AND reviewer=? AND review_note='合成验收'",request,reviewer));
            assertEquals(1,scalar("SELECT COUNT(*) FROM badge_order_flow_event WHERE workorder_id=? AND event_type='ROUTE_REVOKE_RETURN' AND attempt_no=1",order));
            assertEquals(1,scalar("SELECT COUNT(*) FROM mes_order_route WHERE workorder_id=? AND return_stage_id IS NULL",order));
            rejected(409,action("REVOKE_RETURN","requestId",request,"reason","重复请求"));
        });
    }

    @Test
    public void traceShowsOnlyEligibleNamesOnTheLatestPendingRequest() {
        fixture("026", () -> {
            long role=insert("INSERT INTO sys_role(role_key,role_name,role_sort,status) VALUES ('route_department_review','合成部门审批',99,'0')");
            long lead=account("trace","source");
            assign(lead,workshop("FORGEFLOW-N026"));
            assign(reviewer,workshop("FORGEFLOW-N011"));
            long coloring=insert("INSERT INTO sys_role(role_key,role_name,role_sort,status) VALUES ('coloring_operator','合成上色',99,'0')");
            jdbc.update("INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?)",reviewer,coloring);
            for(long id:new long[]{lead,reviewer,sampleUser,platingUser})
                jdbc.update("INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?)",id,role);
            long global=insert("INSERT INTO sys_role(role_key,role_name,role_sort,status) VALUES ('test_trace_review','合成路线审批',98,'0')");
            long menu=insert("INSERT INTO sys_menu(menu_name,perms) VALUES ('合成审批',?)","test:read,"+REVIEW);
            jdbc.update("INSERT INTO sys_role_menu(role_id,menu_id) VALUES (?,?)",global,menu);
            for(long id:new long[]{alloyUser,reviewer,sampleUser})
                jdbc.update("INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?)",id,global);
            login(sampleUser,INSPECT);
            submit(action("REQUEST","type","REWORK","targetStageId",stages.get("011"),"reason","复核"));
            assertFalse(requestEvents("badge:progress:board").get(0).containsKey("reviewerNames"));
            List<?> names=(List<?>)requestEvents("mes:route:manage").get(0).get("reviewerNames");
            assertNotNull(names);
            assertTrue(names.contains("source") && names.contains("review") && names.contains("alloy"));
            assertEquals(1,Collections.frequency(names,"review"));
            assertFalse(names.contains("plating") || names.contains("sample"));
            long restricted=insert("INSERT INTO sys_role(role_key,role_name,role_sort,status) VALUES ('shipping_operator','合成出货',99,'0')");
            jdbc.update("INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?)",reviewer,restricted);
            assertFalse(((List<?>)requestEvents("mes:route:manage").get(0).get("reviewerNames")).contains("review"));
            jdbc.update("DELETE FROM sys_user_role WHERE user_id=? AND role_id=?",reviewer,restricted);
            jdbc.update("UPDATE sys_user SET status='1' WHERE user_id=?",lead);
            jdbc.update("UPDATE sys_menu SET status='1' WHERE menu_id=?",menu);
            names=(List<?>)requestEvents("mes:route:manage").get(0).get("reviewerNames");
            assertFalse(names.contains("source") || names.contains("alloy"));
            assertTrue(names.contains("review"));
            login(reviewer,"");
            work.reviewReturn(order,action("REJECT","requestId",scalar("SELECT id FROM mes_route_request WHERE pending_key=?",order),"reason","复查"));
            assertFalse(requestEvents("mes:route:manage").get(0).containsKey("reviewerNames"));
            login(sampleUser,INSPECT);
            submit(action("REQUEST","type","REWORK","targetStageId",stages.get("011"),"reason","再次复核"));
            List<Map<String,Object>> events=requestEvents("mes:route:manage");
            assertEquals(2,events.size());
            assertFalse(events.get(0).containsKey("reviewerNames"));
            assertTrue(((List<?>)events.get(1).get("reviewerNames")).contains("review"));
        });
    }

    @Test
    public void departmentGrantDoesNotQualifyForAddedStages() {
        fixture("008", () -> {
            long role=insert("INSERT INTO sys_role(role_key,role_name,role_sort,status) VALUES ('route_department_review','合成部门审批',99,'0')");
            assign(reviewer,workshop("FORGEFLOW-N008"));
            jdbc.update("INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?)",reviewer,role);
            login(platingUser,PLATING);
            submit(action("REQUEST","type","ADD","name","印刷","reason","申请返工至上色过程，模拟备注"));
            List<?> names=(List<?>)requestEvents("mes:route:manage").get(0).get("reviewerNames");
            assertFalse(names.contains("review"));
            assertTrue(names.contains(jdbc.queryForObject("SELECT nick_name FROM sys_user WHERE user_id=1",String.class)));
            long menu=insert("INSERT INTO sys_menu(menu_name,perms) VALUES ('合成管理','*:*:*')");
            jdbc.update("INSERT INTO sys_role_menu(role_id,menu_id) VALUES (?,?)",role,menu);
            assertTrue(((List<?>)requestEvents("mes:route:manage").get(0).get("reviewerNames")).contains("review"));
            long coloring=insert("INSERT INTO sys_role(role_key,role_name,role_sort,status) VALUES ('coloring_operator','合成上色',99,'0')");
            jdbc.update("INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?)",reviewer,coloring);
            assertFalse(((List<?>)requestEvents("mes:route:manage").get(0).get("reviewerNames")).contains("review"));
        });
    }

    @SuppressWarnings("unchecked")
    private List<Map<String,Object>> requestEvents(String permission) {
        login(reviewer,permission);
        WorkshopTrace trace=new WorkshopTrace(jdbc,new OrderAccess(jdbc,new BadgeOrderFlowMapper(jdbc)),null);
        List<Map<String,Object>> events=(List<Map<String,Object>>)trace.read(order).get("events");
        events.removeIf(event->!"ROUTE_REQUEST".equals(event.get("type")));
        return events;
    }

    @Test
    public void departmentReturnNeedsIndependentReviewerAndPhysicalHandoff() {
        fixture("026", () -> {
            long role=insert("INSERT INTO sys_role(role_key,role_name,role_sort,data_scope,status) VALUES ('route_department_review','合成审批',99,'5','0')");
            long sourceLead=account(UUID.randomUUID().toString().substring(0,8),"source");
            assign(sourceLead,workshop("FORGEFLOW-N026"));
            assign(reviewer,workshop("FORGEFLOW-N011"));
            login(sampleUser,INSPECT);
            submit(action("REQUEST","type","REWORK","targetStageId",stages.get("011"),"reason","核对上色"));
            long request=scalar("SELECT id FROM mes_route_request WHERE pending_key=?",order);
            BadgeOrderFlowMapper mapper=new BadgeOrderFlowMapper(jdbc);
            assertEquals(stages.get("011"),mapper.byOrder(order).getPendingReworkStageId());
            long receiver=coloringReceiver();
            Map<String,Object> decision=action("APPROVE","requestId",request,"reason","现场核实","receiverId",receiver,"workInstruction","检查颜色");
            login(reviewer,"");
            assertTrue(work.departmentReturns().isEmpty());
            assertThrows(ServiceException.class,()->work.reviewReturn(order,decision));
            for(long uid:new long[]{reviewer,sourceLead,sampleUser,platingUser})
                jdbc.update("INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?)",uid,role);
            login(platingUser,PLATING);
            assertTrue(work.departmentReturns().isEmpty());
            assertThrows(ServiceException.class,()->work.reviewReturn(order,decision));
            login(sampleUser,INSPECT);
            assertThrows(ServiceException.class,()->work.reviewReturn(order,decision));
            login(sourceLead,"");
            assertEquals(1,work.departmentReturns().size());
            login(reviewer,"");
            assertEquals(1,work.departmentReturns().size());
            rejected(403,decision);
            assertThrows(ServiceException.class,()->work.reviewReturn(order,action("APPROVE","requestId",request,"reason","缺接收人")));
            assertThrows(ServiceException.class,()->work.reviewReturn(order,action("RETURN")));
            work.reviewReturn(order,decision);
            work.reviewReturn(order,decision);
            assertNull(mapper.byOrder(order).getPendingReworkStageId());
            assertEquals(stages.get("026"),mapper.byOrder(order).getCurrentStageId());
            assertEquals(stages.get("011"),mapper.byOrder(order).getReturnStageId());
            login(sourceLead,"");
            assertEquals("APPROVED",work.departmentReturns().get(0).get("status"));
            assertThrows(ServiceException.class,()->work.reviewReturn(order,decision));
            login(sampleUser,INSPECT);
            submit(action("RETURN"));
            assertTrue(work.departmentReturns().isEmpty());
            assertNull(mapper.byOrder(order).getReturnStageId());
            assertEquals(stages.get("011"),mapper.byOrder(order).getCurrentStageId());
            assertEquals(4,scalar("SELECT COUNT(*) FROM badge_order_stage WHERE workorder_id=? AND attempt_no=2 AND completed_at IS NULL",order));
            assertEquals("WAIT_RECEIVE",jdbc.queryForObject("SELECT stage_status FROM badge_order_stage WHERE stage_id=?",String.class,stages.get("011")));
        });
    }

    @Test
    @SuppressWarnings("unchecked")
    public void designatedColoringReturnTracksPhysicalHandoffAndRejectsOtherReceivers() {
        fixture("026", () -> {
            long role=insert("INSERT INTO sys_role(role_key,role_name,role_sort,status) VALUES ('route_department_review','合成返工工作台',99,'0')");
            long coloringRole=insert("INSERT INTO sys_role(role_key,role_name,role_sort,status) VALUES ('coloring_operator','合成上色签收',99,'0')");
            long menu=insert("INSERT INTO sys_menu(menu_name,perms,status) VALUES ('合成上色签收','mes:coloring:work','0')");
            jdbc.update("INSERT INTO sys_role_menu(role_id,menu_id) VALUES (?,?)",coloringRole,menu);
            long receiver=account(UUID.randomUUID().toString().substring(0,8),"receiver");
            assign(receiver,workshop("FORGEFLOW-N011"));
            assign(reviewer,workshop("FORGEFLOW-N026"));
            jdbc.update("INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?),(?,?)",receiver,coloringRole,reviewer,role);
            login(sampleUser,INSPECT);
            submit(action("REQUEST","type","REWORK","targetStageId",stages.get("011"),"reason","颜色偏差"));
            long request=scalar("SELECT id FROM mes_route_request WHERE pending_key=?",order);
            login(platingUser,PLATING);
            assertTrue(((List<?>)work.reworkWorkbench().get("rows")).isEmpty());
            login(reviewer,"");
            List<Map<String,Object>> rows=(List<Map<String,Object>>)work.reworkWorkbench().get("rows");
            Map<String,Object> row=rows.stream().filter(r->((Number)r.get("requestId")).longValue()==request).findFirst().get();
            assertEquals("PENDING",row.get("status"));
            assertEquals(true,row.get("canReview"));
            assertTrue(((List<Map<String,Object>>)row.get("candidates")).stream().anyMatch(c->((Number)c.get("userId")).longValue()==receiver));
            Map<String,Object> missing=action("APPROVE","requestId",request,"reason","批准");
            assertThrows(ServiceException.class,()->work.reviewWorkbench(order,missing));
            work.reviewWorkbench(order,action("APPROVE","requestId",request,"reason","批准","receiverId",receiver,"workInstruction","重做颜色"));
            rows=(List<Map<String,Object>>)work.reworkWorkbench().get("rows");
            assertEquals("WAIT_RETURN",rows.stream().filter(r->((Number)r.get("requestId")).longValue()==request).findFirst().get().get("status"));
            login(sampleUser,INSPECT);
            submit(action("RETURN"));
            login(reviewer,"");
            rows=(List<Map<String,Object>>)work.reworkWorkbench().get("rows");
            assertEquals("WAIT_RECEIVE",rows.stream().filter(r->((Number)r.get("requestId")).longValue()==request).findFirst().get().get("status"));
            assertThrows(ServiceException.class,()->ColoringReturn.requireReceiver(jdbc,stages.get("011"),2));
            login(receiver,"mes:coloring:work");
            ColoringReturn.requireReceiver(jdbc,stages.get("011"),2);
            Map<String,Object> context=ColoringReturn.current(jdbc,stages.get("011"),2);
            assertEquals("重做颜色",context.get("workInstruction"));
            assertEquals(true,context.get("canReceive"));
        });
    }

    @Test public void administratorIssuesTrackUnresolvedReworkThroughRepeatedRequests() {
        fixture("026", () -> {
            long receiver=coloringReceiver();
            login(sampleUser,INSPECT);
            submit(action("REQUEST","type","REWORK","targetStageId",stages.get("011"),"reason","颜色偏差"));
            long first=scalar("SELECT id FROM mes_route_request WHERE pending_key=?",order);
            assertReworkIssue(first,"PENDING");
            login(reviewer,REVIEW);
            rejected(400,action("APPROVE","requestId",first,"reason","漏选接收人"));
            rejected(400,action("APPROVE","requestId",first,"reason","漏填要求","receiverId",receiver));
            submit(action("APPROVE","requestId",first,"reason","同意返工","receiverId",receiver,"workInstruction","检查颜色"));
            assertReworkIssue(first,"WAIT_RETURN");
            login(sampleUser,INSPECT);
            submit(action("RETURN"));
            assertReworkIssue(first,"WAIT_RECEIVE");

            // Simulate production and reinspection entry after the supported return action reset the attempts.
            jdbc.update("UPDATE badge_order_stage SET stage_status='IN_PROGRESS' WHERE stage_id=?",stages.get("011"));
            assertReworkIssue(first,"IN_PROGRESS");
            jdbc.update("UPDATE badge_order_stage SET stage_status='DONE' WHERE workorder_id=? AND seq_no<?",order,position("026"));
            jdbc.update("UPDATE badge_order_stage SET stage_status='WAIT_RECEIVE' WHERE stage_id=?",stages.get("026"));
            jdbc.update("UPDATE badge_order_flow SET current_stage_id=? WHERE workorder_id=?",stages.get("026"),order);
            assertReworkIssue(first,"WAIT_REINSPECT");

            login(sampleUser,INSPECT);
            submit(action("REQUEST","type","REWORK","targetStageId",stages.get("011"),"reason","重新复检仍有偏差"));
            long second=scalar("SELECT id FROM mes_route_request WHERE pending_key=?",order);
            assertReworkIssue(second,"PENDING");
            login(reviewer,REVIEW);
            submit(action("REJECT","requestId",second,"reason","再次核对"));
            assertReworkIssue(first,"WAIT_REINSPECT");
            login(sampleUser,INSPECT);
            submit(action("REQUEST","type","REWORK","targetStageId",stages.get("011"),"reason","核实后再次申请"));
            long third=scalar("SELECT id FROM mes_route_request WHERE pending_key=?",order);
            assertReworkIssue(third,"PENDING");
            login(reviewer,REVIEW);
            submit(action("APPROVE","requestId",third,"reason","同意第二轮返工","receiverId",receiver,"workInstruction","检查颜色"));
            assertReworkIssue(third,"WAIT_RETURN");
            login(sampleUser,INSPECT);
            submit(action("RETURN"));
            assertReworkIssue(third,"WAIT_RECEIVE");
            jdbc.update("UPDATE badge_order_stage SET stage_status='DONE' WHERE workorder_id=? AND seq_no<=?",order,position("026"));
            jdbc.update("UPDATE badge_order_stage SET stage_status='WAIT_RECEIVE' WHERE stage_id=?",stages.get("008"));
            jdbc.update("UPDATE badge_order_flow SET current_stage_id=? WHERE workorder_id=?",stages.get("008"),order);
            assertEquals(0,reworkIssueView("ISSUE",1).get("total"));
            assertEquals("DONE",((Map<?,?>)((List<?>)work.reworkWorkbench(third).get("rows")).get(0)).get("status"));
            jdbc.update("UPDATE badge_order_stage SET stage_status='WAIT_RECEIVE' WHERE stage_id=?",stages.get("011"));
            jdbc.update("UPDATE badge_order_stage SET stage_status='BLOCKED' WHERE stage_id=?",stages.get("026"));
            jdbc.update("UPDATE badge_order_flow SET current_stage_id=? WHERE workorder_id=?",stages.get("011"),order);
            assertReworkIssue(third,"WAIT_RECEIVE");
            jdbc.update("UPDATE pro_workorder SET status='CANCELED' WHERE workorder_id=?",order);
            assertEquals(0,reworkIssueView("ISSUE",1).get("total"));
            assertEquals("CANCELED",((Map<?,?>)((List<?>)work.reworkWorkbench(third).get("rows")).get(0)).get("status"));
        });
    }

    @Test public void disabledReturnStagePreventsApprovalAndPhysicalReturn() {
        fixture("026", () -> {
            long receiver=coloringReceiver();
            long department=workshop("FORGEFLOW-N013");
            login(sampleUser,INSPECT);
            submit(action("REQUEST","type","REWORK","targetStageId",stages.get("011"),"reason","检查颜色"));
            long request=scalar("SELECT id FROM mes_route_request WHERE pending_key=?",order);
            login(reviewer,REVIEW);
            jdbc.update("UPDATE md_workshop SET enable_flag='N' WHERE workshop_id=?",department);
            Map<?,?> detail=(Map<?,?>)((List<?>)work.reworkWorkbench(request).get("rows")).get(0);
            assertTrue(((String)detail.get("reworkIssue")).contains("已停用"));
            assertEquals(true,detail.get("canReview"));
            List<?> affected=(List<?>)detail.get("affectedStages");
            assertEquals(4,affected.size());
            assertEquals(stages.get("011"),((Map<?,?>)affected.get(0)).get("stageId"));
            assertEquals(stages.get("026"),((Map<?,?>)affected.get(3)).get("stageId"));
            Map<String,Object> approval=action("APPROVE","requestId",request,"reason","同意","receiverId",receiver,"workInstruction","重做");
            rejected(409,approval);
            jdbc.update("UPDATE md_workshop SET enable_flag='Y' WHERE workshop_id=?",department);
            submit(approval);
            jdbc.update("UPDATE md_workshop SET enable_flag='N' WHERE workshop_id=?",department);
            login(sampleUser,INSPECT);
            rejected(409,action("RETURN"));
            assertEquals(0,scalar("SELECT COUNT(*) FROM badge_order_stage WHERE workorder_id=? AND attempt_no>1",order));
            jdbc.update("UPDATE md_workshop SET enable_flag='Y' WHERE workshop_id=?",department);
            submit(action("RETURN"));
            login(reviewer,REVIEW);
            detail=(Map<?,?>)((List<?>)work.reworkWorkbench(request).get("rows")).get(0);
            affected=(List<?>)detail.get("affectedStages");
            assertEquals(4,affected.size());
            assertEquals("WAIT_RECEIVE",((Map<?,?>)affected.get(0)).get("status"));
            for(int i=0;i<affected.size();i++) {
                Map<?,?> stage=(Map<?,?>)affected.get(i);
                assertEquals(2,((Number)stage.get("attemptNo")).intValue());
                if(i>0) assertEquals("BLOCKED",stage.get("status"));
            }
        });
    }

    @Test public void canceledPendingReturnCannotBeReviewed() {
        fixture("026", () -> {
            login(sampleUser,INSPECT);
            submit(action("REQUEST","type","REWORK","targetStageId",stages.get("011"),"reason","颜色偏差"));
            long request=scalar("SELECT id FROM mes_route_request WHERE pending_key=?",order);
            jdbc.update("UPDATE pro_workorder SET status='CANCELED' WHERE workorder_id=?",order);
            login(reviewer,REVIEW);
            Map<?,?> detail=(Map<?,?>)((List<?>)work.reworkWorkbench(request).get("rows")).get(0);
            assertEquals("CANCELED",detail.get("status"));
            assertEquals(false,detail.get("canReview"));
            assertTrue(work.queue("pending",String.valueOf(order)).stream().noneMatch(row->((Number)row.get("workorderId")).longValue()==order));
            rejected(409,action("REJECT","requestId",request,"reason","已取消"));
        });
    }

    @Test public void invalidatedReceiverRequiresNewApprovalBeforePhysicalReturn() {
        fixture("026", () -> {
            long receiver=coloringReceiver();
            login(sampleUser,INSPECT);
            submit(action("REQUEST","type","REWORK","targetStageId",stages.get("011"),"reason","颜色偏差"));
            long request=scalar("SELECT id FROM mes_route_request WHERE pending_key=?",order);
            login(reviewer,REVIEW);
            submit(action("APPROVE","requestId",request,"reason","批准","receiverId",receiver,"workInstruction","重做"));
            jdbc.update("UPDATE sys_user SET status='1' WHERE user_id=?",receiver);
            Map<?,?> detail=(Map<?,?>)((List<?>)work.reworkWorkbench(request).get("rows")).get(0);
            assertTrue(((String)detail.get("reworkIssue")).contains("失去岗位权限"));
            assertEquals(request,((Number)work.detail(order).get("revocableReturnId")).longValue());
            login(sampleUser,INSPECT);
            rejected(409,action("RETURN"));
            login(reviewer,REVIEW);
            submit(action("REVOKE_RETURN","requestId",request,"reason","更换已停用人员"));
            long replacement=coloringReceiver();
            login(sampleUser,INSPECT);
            submit(action("REQUEST","type","REWORK","targetStageId",stages.get("011"),"reason","重新安排"));
            long next=scalar("SELECT id FROM mes_route_request WHERE pending_key=?",order);
            login(reviewer,REVIEW);
            submit(action("APPROVE","requestId",next,"reason","批准","receiverId",replacement,"workInstruction","重做"));
            login(sampleUser,INSPECT);
            submit(action("RETURN"));
            assertEquals("REVOKED",jdbc.queryForObject("SELECT status FROM mes_route_request WHERE id=?",String.class,request));
            assertEquals("WAIT_RECEIVE",jdbc.queryForObject("SELECT stage_status FROM badge_order_stage WHERE stage_id=?",String.class,stages.get("011")));
        });
    }

    @Test public void wholeOrderHandoffAndReceiverReassignmentPreserveHistory() {
        fixture("026", () -> {
            long original=coloringReceiver(), replacement=coloringReceiver();
            login(sampleUser,INSPECT);
            rejected(400, action("REQUEST","type","REWORK","targetStageId",stages.get("011"),"reason","颜色偏差","inspectedQuantity",11,"defectQuantity",2));
            rejected(400, action("REQUEST","type","REWORK","targetStageId",stages.get("011"),"reason","颜色偏差","defectQuantity",0));
            submit(action("REQUEST","type","REWORK","targetStageId",stages.get("011"),"reason","颜色偏差","defectQuantity",2));
            long request=scalar("SELECT id FROM mes_route_request WHERE pending_key=?",order);
            login(reviewer,REVIEW);
            submit(action("APPROVE","requestId",request,"reason","批准","receiverId",original,"workInstruction","重做"));
            jdbc.update("UPDATE sys_user SET status='1' WHERE user_id=?",original);
            Map<String,Object> change=action("REASSIGN_RECEIVER","requestId",request,"receiverId",replacement,"reason","原人员停用");
            login(sampleUser,INSPECT);
            assertThrows(ServiceException.class,()->work.reviewWorkbench(order,change));
            login(reviewer,REVIEW);
            assertEquals(true,work.reviewWorkbench(order,change).get("ok"));
            assertEquals(true,work.reviewWorkbench(order,change).get("ok"));
            assertEquals(1L,scalar("SELECT COUNT(*) FROM mes_rework_receiver_change WHERE request_id=?",request));
            login(sampleUser,INSPECT);
            rejected(409,action("RETURN","returnQuantity",11));
            Map<String,Object> handoff=action("RETURN","returnQuantity",12,"returnNote","实物已清点");
            submit(handoff);
            submit(handoff);
            assertEquals(12L,scalar("SELECT return_quantity FROM mes_route_request WHERE id=?",request));
            assertEquals(sampleUser,scalar("SELECT returned_by FROM mes_route_request WHERE id=?",request));
            assertEquals(2L,scalar("SELECT defect_quantity FROM mes_route_request WHERE id=?",request));
            login(reviewer,REVIEW);
            long third=coloringReceiver();
            assertEquals(true,work.reviewWorkbench(order,action("REASSIGN_RECEIVER","requestId",request,"receiverId",third,"reason","交接后人员调整")).get("ok"));
            Map<?,?> detail=(Map<?,?>)((List<?>)work.reworkWorkbench(request).get("rows")).get(0);
            assertEquals(true,detail.get("canReassign"));
            assertEquals(2,((List<?>)detail.get("receiverChanges")).size());
            assertEquals(12L,((Number)detail.get("returnQuantity")).longValue());
            login(replacement,"mes:coloring:work");
            assertThrows(ServiceException.class,()->ColoringReturn.requireReceiver(jdbc,stages.get("011"),2));
            login(third,"mes:coloring:work");
            ColoringReturn.requireReceiver(jdbc,stages.get("011"),2);
            jdbc.update("UPDATE badge_order_stage SET stage_status='IN_PROGRESS',received_at=NOW(),received_by=? WHERE stage_id=?",third,stages.get("011"));
            login(reviewer,REVIEW);
            assertThrows(ServiceException.class,()->work.reviewWorkbench(order,action("REASSIGN_RECEIVER","requestId",request,"receiverId",replacement,"reason","收料后不能换人")));
        });
    }

    @Test public void partialReworkSplitsAndResplitsOnlyTheAffectedBatch() {
        fixture("026", () -> {
            long root=order;
            jdbc.update("UPDATE mes_order_route SET needs_print=1 WHERE workorder_id=?",root);
            jdbc.update("UPDATE badge_order_stage SET seq_no=seq_no+10 WHERE stage_id=?",stages.get("020"));
            jdbc.update("UPDATE badge_order_stage SET seq_no=seq_no+10 WHERE stage_id=?",stages.get("021"));
            jdbc.update("UPDATE badge_order_stage SET workshop_code_snapshot='FORGEFLOW-N015',workshop_id=? WHERE stage_id=?",workshop("FORGEFLOW-N015"),stages.get("008"));
            jdbc.update("UPDATE badge_order_stage SET workshop_code_snapshot='FORGEFLOW-N016',workshop_id=? WHERE stage_id=?",workshop("FORGEFLOW-N016"),stages.get("009"));
            long flow=scalar("SELECT flow_id FROM badge_order_flow WHERE workorder_id=?",root);
            new BadgeOrderFlowMapper(jdbc).insertStage(flow,root,9,map("workshop_id",workshop("FORGEFLOW-N017"),"workshop_code","FORGEFLOW-N017","workshop_name","印刷回"));
            jdbc.update("UPDATE badge_order_stage SET seq_no=10 WHERE stage_id=?",stages.get("020"));
            jdbc.update("UPDATE badge_order_stage SET seq_no=11 WHERE stage_id=?",stages.get("021"));
            long receiver=coloringReceiver();
            login(sampleUser,INSPECT);
            assertEquals(true,work.detail(root).get("partialEligible"));
            submit(action("REQUEST","type","REWORK","targetStageId",stages.get("011"),"reason","颜色偏差","defectQuantity",3,"reworkMode","PARTIAL"));
            long request=scalar("SELECT id FROM mes_route_request WHERE pending_key=?",root);
            login(reviewer,REVIEW);
            Map<String,Object> approve=action("APPROVE","requestId",request,"reason","批准分批","receiverId",receiver,"workInstruction","重做");
            submit(approve); submit(approve);
            long bad=scalar("SELECT workorder_id FROM mes_route_request WHERE id=?",request);
            assertEquals(1L,scalar("SELECT COUNT(*) FROM mes_quality_check c JOIN mes_route_request r ON r.quality_check_id=c.id WHERE r.id=? AND c.stage_id=? AND c.actor=? AND c.quantity=12 AND c.rejected=3 AND c.status='CLOSED'",request,stages.get("026"),sampleUser));
            assertEquals(1L,scalar("SELECT COUNT(*) FROM mes_quality_check WHERE stage_id=? AND "+com.forgeflow.mes.order.quality.QualityLots.initialSql("mes_quality_check"),stages.get("026")));
            assertEquals(3L,scalar("SELECT quantity FROM pro_workorder WHERE workorder_id=?",bad));
            assertEquals(12L,scalar("SELECT quantity FROM pro_workorder WHERE workorder_id=?",root));
            assertEquals(2L,scalar("SELECT COUNT(*) FROM mes_partial_rework_batch WHERE root_order_id=? AND state='ACTIVE'",root));
            assertEquals(9L,scalar("SELECT quantity FROM mes_partial_rework_batch WHERE root_order_id=? AND workorder_id<>? AND state='ACTIVE'",root,bad));
            assertTrue(PartialRework.parked(jdbc,root));
            Map<?,?> requestRow=(Map<?,?>)((List<?>)work.reworkWorkbench(request).get("rows")).get(0);
            assertEquals("WAIT_RETURN",requestRow.get("status"));
            login(sampleUser,INSPECT);
            order=bad;
            submit(action("RETURN","returnQuantity",3));
            assertEquals(3L,scalar("SELECT return_quantity FROM mes_route_request WHERE id=?",request));
            // Simulate completion of the exact batch's recoloring; printing is tested separately.
            long source=scalar("SELECT stage_id FROM badge_order_stage WHERE workorder_id=? AND workshop_code_snapshot='FORGEFLOW-N026'",bad);
            long target=scalar("SELECT stage_id FROM badge_order_stage WHERE workorder_id=? AND workshop_code_snapshot='FORGEFLOW-N011'",bad);
            jdbc.update("UPDATE badge_order_stage SET stage_status=CASE WHEN seq_no<6 THEN 'DONE' WHEN seq_no=6 THEN 'WAIT_RECEIVE' ELSE 'BLOCKED' END WHERE workorder_id=?",bad);
            jdbc.update("UPDATE badge_order_flow SET current_stage_id=? WHERE workorder_id=?",source,bad);
            submit(action("REQUEST","type","REWORK","targetStageId",target,"reason","仍有颜色偏差","inspectedQuantity",3,"defectQuantity",1,"reworkMode","PARTIAL"));
            long second=scalar("SELECT id FROM mes_route_request WHERE pending_key=?",bad);
            login(reviewer,REVIEW);
            submit(action("APPROVE","requestId",second,"reason","批准再次分批","receiverId",receiver,"workInstruction","重做"));
            assertEquals(1L,scalar("SELECT COUNT(*) FROM mes_quality_check c JOIN mes_route_request r ON r.quality_check_id=c.id WHERE r.id=? AND c.stage_id=? AND c.actor=? AND c.quantity=3 AND c.rejected=1 AND "+com.forgeflow.mes.order.quality.QualityLots.recheckSql("c"),second,source,sampleUser));
            assertEquals(3L,scalar("SELECT COUNT(*) FROM mes_partial_rework_batch WHERE root_order_id=? AND state='ACTIVE'",root));
            assertEquals(12L,scalar("SELECT SUM(quantity) FROM mes_partial_rework_batch WHERE root_order_id=? AND state='ACTIVE'",root));
            assertEquals("DONE",((Map<?,?>)((List<?>)work.reworkWorkbench(request).get("rows")).get(0)).get("status"));
            assertEquals("WAIT_RETURN",((Map<?,?>)((List<?>)work.reworkWorkbench(second).get("rows")).get(0)).get("status"));
            login(reviewer,"mes:route:manage");
            QualityService quality=new QualityService(jdbc,new OrderAccess(jdbc,new BadgeOrderFlowMapper(jdbc)),null,null);
            String rootNo=jdbc.queryForObject("SELECT workorder_code FROM pro_workorder WHERE workorder_id=?",String.class,root);
            quality.strict(map("orderNo",rootNo));
            quality.strict(map("orderNo",rootNo));
            assertEquals(3L,scalar("SELECT COUNT(*) FROM mes_quality_policy p JOIN mes_partial_rework_batch b USING(workorder_id) WHERE b.root_order_id=? AND b.state='ACTIVE' AND p.enabled=1 AND p.strict_photos=1",root));
            long newBad=scalar("SELECT workorder_id FROM mes_route_request WHERE id=?",second);
            String childNo=jdbc.queryForObject("SELECT workorder_code FROM pro_workorder WHERE workorder_id=?",String.class,newBad);
            quality.strict(map("orderNo",childNo));
            assertEquals(1L,scalar("SELECT COUNT(*) FROM mes_quality_policy WHERE workorder_id=?",newBad));
        });
    }

    @Test public void reworkApprovalRecordsInspectionAfterEvidenceWhenQualityEnabled() {
        fixture("026", () -> {
            enableQuality();
            long receiver=coloringReceiver();
            login(sampleUser,INSPECT);
            submit(action("REQUEST","type","REWORK","targetStageId",stages.get("011"),"reason","颜色偏差"));
            long request=scalar("SELECT id FROM mes_route_request WHERE pending_key=?",order);
            login(reviewer,REVIEW);
            Map<String,Object> approval=action("APPROVE","requestId",request,"reason","已核对","receiverId",receiver,"workInstruction","重做");
            assertNotNull(((Map<?,?>)((List<?>)work.reworkWorkbench(request).get("rows")).get(0)).get("inspectionIssue"));
            rejected(409,approval);
            assertEquals(1L,scalar("SELECT COUNT(*) FROM mes_route_request WHERE id=? AND status='PENDING' AND quality_check_id IS NULL",request));
            long stage=stages.get("026");
            String sha=String.join("",Collections.nCopies(64,"a"));
            String hash=String.join("",Collections.nCopies(64,"b"));
            long photo=insert("INSERT INTO badge_order_stage_photo(workorder_id,stage_id,attempt_no,storage_key,original_name,mime_type,size_bytes,width_px,height_px,sha256,created_by,operation_id,request_hash) VALUES(?,?,1,?,'proof.png','image/png',1,1,1,?,?,?,?)",order,stage,UUID.randomUUID().toString(),sha,reviewer,UUID.randomUUID().toString(),hash);
            submit(approval);submit(approval);
            assertEquals(photo,scalar("SELECT inspection_photo_id FROM mes_route_request WHERE id=?",request));
            assertEquals(1L,scalar("SELECT COUNT(*) FROM mes_quality_check c JOIN mes_route_request r ON r.quality_check_id=c.id WHERE r.id=? AND c.source_photo=1 AND c.photo_sha=? AND c.actor=?",request,sha,sampleUser));
            login(sampleUser,INSPECT);
            submit(action("RETURN"));
            assertEquals(1L,scalar("SELECT COUNT(*) FROM mes_quality_check c WHERE c.stage_id=? AND "+com.forgeflow.mes.order.quality.QualityLots.wholeSampleReturnedSql("c"),stage));
        });
    }

    @Test public void everySupportedReturnTargetResetsOnlyItsAffectedRange() {
        fixture("020", () -> {
            // Include all supported station groups in the synthetic route so both stamping and alloy targets are covered.
            long flow=scalar("SELECT flow_id FROM badge_order_flow WHERE workorder_id=?",order);
            int nextSeq=20;
            for(String key:new String[]{"001","002","005","015","016","017"}) {
                String code="FORGEFLOW-N"+key;
                long stage=new BadgeOrderFlowMapper(jdbc).insertStage(flow,order,nextSeq++,map("workshop_id",workshop(code),"workshop_code",code,"workshop_name",key));
                stages.put(key,stage);
            }
            jdbc.update("UPDATE badge_order_stage SET seq_no=seq_no+100 WHERE workorder_id=?",order);
            nextSeq=0;
            for(String key:new String[]{"001","002","005","025","EXTRA","008","009","011","013","014","026","015","016","017","020","021"})
                jdbc.update("UPDATE badge_order_stage SET seq_no=? WHERE stage_id=?",++nextSeq,stages.get(key));
            long receiver=coloringReceiver();
            for(String target:new String[]{"008","001","002","005","025","EXTRA","011","026","015","020"}) {
                jdbc.update("UPDATE badge_order_stage SET stage_status=CASE WHEN seq_no<? THEN 'DONE' WHEN seq_no=? THEN 'WAIT_RECEIVE' ELSE 'BLOCKED' END " +
                    "WHERE workorder_id=?",position("020"),position("020"),order);
                jdbc.update("UPDATE badge_order_flow SET current_stage_id=?,flow_status='ACTIVE' WHERE workorder_id=?",stages.get("020"),order);
                Map<Long,Long> previous=new HashMap<>();
                for(Map<String,Object> stage:jdbc.queryForList("SELECT stage_id,attempt_no FROM badge_order_stage WHERE workorder_id=?",order))
                    previous.put(((Number)stage.get("stage_id")).longValue(),((Number)stage.get("attempt_no")).longValue());
                login(sampleUser,"mes:packaging-qc:work");
                for(String blocked:new String[]{"013","014","009","016","017","021"})
                    rejected(400,action("REQUEST","type","REWORK","targetStageId",stages.get(blocked),"reason","不是工序组首站"));
                submit(action("REQUEST","type","REWORK","targetStageId",stages.get(target),"reason","核对工序"));
                long request=scalar("SELECT id FROM mes_route_request WHERE pending_key=?",order);
                login(reviewer,REVIEW);
                Map<String,Object> approval=action("APPROVE","requestId",request,"reason","批准");
                if("011".equals(target)) { approval.put("receiverId",receiver); approval.put("workInstruction","重做颜色"); }
                submit(approval);
                login(sampleUser,"mes:packaging-qc:work");
                submit(action("RETURN"));
                at(target);
                long first=position(target),last=position("020");
                for(Map<String,Object> stage:jdbc.queryForList("SELECT stage_id,attempt_no,seq_no,stage_status FROM badge_order_stage WHERE workorder_id=?",order)) {
                    long key=((Number)stage.get("stage_id")).longValue();
                    long seq=((Number)stage.get("seq_no")).longValue();
                    boolean reset=seq>=first&&seq<=last;
                    assertEquals(previous.get(key)+(reset?1:0),((Number)stage.get("attempt_no")).longValue());
                    assertEquals(seq<first?"DONE":seq==first?"WAIT_RECEIVE":"BLOCKED",stage.get("stage_status"));
                }
                if("008".equals(target)) {
                    long stage=stages.get("011");
                    int round=(int)scalar("SELECT attempt_no FROM badge_order_stage WHERE stage_id=?",stage);
                    Map<String,Object> context=ColoringReturn.current(jdbc,stage,round);
                    assertNotNull(context);
                    assertEquals(false,context.get("directReturn"));
                    assertNull(context.get("receiverId"));
                    assertEquals(round,((Number)context.get("round")).intValue());
                    assertEquals(request,((Number)context.get("requestId")).longValue());
                    assertNull(ColoringReturn.current(jdbc,stage,1));
                    long old=insert("INSERT INTO mes_coloring_job(workorder_id,stage_id,order_no,batch_no,source_type,source_record_id,quantity,received_qty,status,created_by) "+
                        "VALUES (?,?,?,'OLD','STAGE_HANDOFF',?,12,12,'DONE',?)",order,stage,"TEST-"+order,stage+":1",receiver);
                    long current=insert("INSERT INTO mes_coloring_job(workorder_id,stage_id,order_no,batch_no,source_type,source_record_id,quantity,received_qty,status,created_by) "+
                        "VALUES (?,?,?,'NEW','STAGE_HANDOFF',?,12,12,'DONE',?)",order,stage,"TEST-"+order,stage+":"+round,receiver);
                    jdbc.update("UPDATE badge_order_stage SET stage_status='DONE' WHERE stage_id=?",stages.get("008"));
                    assertNull(ColoringReturn.job(jdbc,stage,old,false));
                    context=ColoringReturn.job(jdbc,stage,current,true);
                    assertNotNull(context);
                    assertEquals("IN_PROGRESS",context.get("status"));
                    assertEquals(1,((List<?>)context.get("history")).size());
                    assertEquals(1,scalar("SELECT COUNT(*) FROM mes_coloring_job j WHERE j.stage_id=? AND "+ColoringReturn.JOB_EXISTS,stage));
                }
            }
        });
    }

    private Map<String,Object> reworkIssueView(String lane,int page) {
        return reworkIssueView(lane,page,"","","");
    }

    private Map<String,Object> reworkIssueView(String lane,int page,String issueType,String issueStage,String reworkStatus) {
        login(reviewer,"*:*:*");
        OrderAccess access=new OrderAccess(jdbc,null);
        WorkshopQueue queue=new WorkshopQueue(jdbc,access,new QualityService(jdbc,access,null,null),null);
        WorkshopOverview overview=new WorkshopOverview(jdbc,access,queue);
        String code=jdbc.queryForObject("SELECT workorder_code FROM pro_workorder WHERE workorder_id=?",String.class,order);
        return overview.view(lane,code,page,24,"","",issueType,issueStage,reworkStatus);
    }

    private void assertReworkIssue(long request,String status) {
        Map<String,Object> view=reworkIssueView("ISSUE",1);
        assertEquals(1,view.get("total"));
        Map<?,?> issue=(Map<?,?>)((List<?>)view.get("rows")).get(0);
        assertEquals("ROUTE",issue.get("kind"));
        assertEquals(request,((Number)issue.get("refId")).longValue());
        assertEquals(status,issue.get("reworkStatus"));
        String stage=(String)issue.get("code");
        Map<String,Object> filtered=reworkIssueView("ISSUE",1,"ROUTE",stage,status);
        assertEquals(1,filtered.get("total"));
        assertEquals(1,((Map<?,?>)filtered.get("counts")).get("ISSUE"));
        assertEquals(request,((Number)((Map<?,?>)((List<?>)filtered.get("rows")).get(0)).get("refId")).longValue());
        assertTrue(((List<?>)filtered.get("issueStages")).stream().anyMatch(item->stage.equals(((Map<?,?>)item).get("code"))));
        assertEquals(0,reworkIssueView("ISSUE",1,"DEFECT",stage,"").get("total"));
        assertEquals(0,reworkIssueView("ISSUE",1,"ROUTE","NO-SUCH-STAGE",status).get("total"));
        assertEquals(0,reworkIssueView("ISSUE",1,"ROUTE",stage,"PENDING".equals(status)?"WAIT_RETURN":"PENDING").get("total"));
        assertEquals(1,((Map<?,?>)reworkIssueView("TRACK",1,"DEFECT","NO-SUCH-STAGE","PENDING").get("counts")).get("ISSUE"));
        assertEquals(1,((Map<?,?>)reworkIssueView("TRACK",1).get("counts")).get("ISSUE"));
        assertTrue(((List<?>)reworkIssueView("ISSUE",2).get("rows")).isEmpty());
        Map<?,?> detail=(Map<?,?>)((List<?>)work.reworkWorkbench(request).get("rows")).get(0);
        assertEquals(status,detail.get("status"));
        login(platingUser,PLATING);
        assertTrue(((List<?>)work.reworkWorkbench(request).get("rows")).isEmpty());
    }

    private void fixture(String current, Runnable scenario) {
        String url = System.getenv("FORGEFLOW_ROUTING_TEST_URL");
        Assume.assumeTrue("Requires isolated routing MySQL", url != null);
        assertTrue("Only loopback forgeflow_test is allowed",
                url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]{1,5}/forgeflow_test\\?[^#\\s]+"));
        String user = System.getenv("FORGEFLOW_ROUTING_TEST_USER");
        String password = System.getenv("FORGEFLOW_ROUTING_TEST_PASSWORD");
        assertTrue("Set isolated MySQL credentials", user != null && !user.trim().isEmpty() && password != null && !password.isEmpty());
        DriverManagerDataSource source = new DriverManagerDataSource(url, user, password);
        jdbc = new JdbcTemplate(source);
        TransactionTemplate tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            assertEquals("forgeflow_test", jdbc.queryForObject("SELECT DATABASE()", String.class));
            seed(current);
            scenario.run();
        });
    }

    private void seed(String current) {
        BadgeOrderFlowMapper mapper = new BadgeOrderFlowMapper(jdbc);
        OrderAccess access = new OrderAccess(jdbc, mapper);
        work = new RouteWorkService(jdbc, mapper, new RoutePlanService(jdbc, access), access,
                new com.forgeflow.mes.order.StageExceptionService(jdbc));
        String tag = UUID.randomUUID().toString().substring(0, 10);
        alloyUser = account(tag, "alloy");
        sampleUser = account(tag, "sample");
        platingUser = account(tag, "plating");
        reviewer = account(tag, "review");
        order = mapper.insertOrder("TEST-" + tag, "routing-fixture");
        jdbc.update("UPDATE pro_workorder SET quantity=12,quantity_specified=1,material_description='锌合金',"
                + "process_requirements='仿珐琅',plating_requirements='镍' WHERE workorder_id=?", order);
        long flow = mapper.insertFlow(order, "TEST-" + tag, UUID.randomUUID().toString(), alloyUser);
        long template = insert("INSERT INTO mes_route_template(name,craft,method,needs_print,enabled,extras)"
                + " VALUES (?,'仿珐琅','合金模',0,0,JSON_ARRAY())", tag);
        jdbc.update("INSERT INTO mes_order_route(workorder_id,craft,material,needs_print,template_id,template_version,source)"
                + " VALUES (?,'仿珐琅','锌合金',0,?,0,'TEST')", order, template);
        jdbc.update("UPDATE badge_order_flow SET template_version='multi-v1' WHERE flow_id=?", flow);

        int seq = 0;
        for (String key : new String[]{"025","EXTRA","011","013","014","026","008","009","020","021"}) {
            String code = key.equals("EXTRA") ? "FORGEFLOW-EXTRA" : "FORGEFLOW-N" + key;
            long dept = workshop(code);
            if (key.equals("025") || key.equals("EXTRA")) assign(alloyUser, dept);
            if (key.equals("014") || key.equals("026") || key.equals("020")) assign(sampleUser, dept);
            if (key.equals("008")) assign(platingUser, dept);
            long stage = mapper.insertStage(flow, order, ++seq, map("workshop_id", dept, "workshop_code", code, "workshop_name", key));
            stages.put(key, stage);
        }
        for (String code : new String[]{"FORGEFLOW-N015","FORGEFLOW-N016","FORGEFLOW-N017"}) workshop(code);
        mapper.setInitialStage(flow, stages.get(current));
        jdbc.update("UPDATE badge_order_stage SET stage_status=CASE WHEN seq_no<? THEN 'DONE' WHEN seq_no=? THEN 'WAIT_RECEIVE'"
                + " ELSE 'BLOCKED' END WHERE workorder_id=?", position(current), position(current), order);
    }

    private void approve() {
        long request = scalar("SELECT id FROM mes_route_request WHERE pending_key=?", order);
        login(reviewer, REVIEW);
        assertEquals(true, work.detail(order).get("canReview"));
        submit(action("APPROVE", "requestId", request, "reason", "合成验收"));
        login(platingUser, PLATING);
    }

    private long workshop(String code) {
        List<Long> ids = jdbc.queryForList("SELECT workshop_id FROM md_workshop WHERE workshop_code=? AND enable_flag='Y'"
                + " AND COALESCE(attr1,'')<>'RETIRED_FLOW'", Long.class, code);
        return ids.isEmpty() ? insert("INSERT INTO md_workshop(workshop_code,workshop_name) VALUES (?,?)", code, code) : ids.get(0);
    }

    private long account(String tag, String alias) {
        return insert("INSERT INTO sys_user(user_name,nick_name) VALUES (?,?)", "rt-" + tag + "-" + alias, alias);
    }

    private void assign(long uid, long dept) {
        jdbc.update("INSERT INTO badge_user_department(user_id,workshop_id) VALUES (?,?)", uid, dept);
    }

    private long coloringReceiver() {
        long role=insert("INSERT INTO sys_role(role_key,role_name,role_sort,status) VALUES ('coloring_operator','合成上色签收',99,'0')");
        long menu=insert("INSERT INTO sys_menu(menu_name,perms,status) VALUES ('合成上色签收','mes:coloring:work','0')");
        jdbc.update("INSERT INTO sys_role_menu(role_id,menu_id) VALUES (?,?)",role,menu);
        long receiver=account(UUID.randomUUID().toString().substring(0,8),"receiver");
        assign(receiver,workshop("FORGEFLOW-N011"));
        jdbc.update("INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?)",receiver,role);
        return receiver;
    }

    private static void login(long uid, String permission) {
        SysUser user = new SysUser();
        user.setUserId(uid);
        user.setUserName("routing-" + uid);
        LoginUser actor = new LoginUser(uid, 1L, user, Collections.singleton(permission));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(actor, null, Collections.emptyList()));
    }

    private Map<String,Object> action(String name, Object... fields) {
        Map<String,Object> body = map(fields);
        body.put("operationId", UUID.randomUUID().toString());
        body.put("action", name);
        body.put("expectedVersion", version());
        body.put("stageId", scalar("SELECT current_stage_id FROM badge_order_flow WHERE workorder_id=?", order));
        if("RETURN".equals(name)) body.putIfAbsent("returnQuantity",12);
        if("REQUEST".equals(name)&&"REWORK".equals(body.get("type"))&&Objects.equals(body.get("stageId"),stages.get("026"))) {
            body.putIfAbsent("inspectedQuantity",12);
            body.putIfAbsent("defectQuantity",1);
        }
        return body;
    }

    private void submit(Map<String,Object> body) {
        assertEquals(true, work.act(order, body).get("ok"));
    }

    private void rejected(int status, Map<String,Object> body) {
        long before = version();
        ServiceException error = assertThrows(ServiceException.class, () -> work.act(order, body));
        assertEquals(Integer.valueOf(status), error.getCode());
        assertEquals(before, version());
    }

    private void at(String key) {
        assertEquals(stages.get(key), jdbc.queryForObject("SELECT current_stage_id FROM badge_order_flow WHERE workorder_id=?", Long.class, order));
        assertEquals("WAIT_RECEIVE", jdbc.queryForObject("SELECT stage_status FROM badge_order_stage WHERE stage_id=?", String.class, stages.get(key)));
    }

    private String downstream() {
        return jdbc.queryForObject("SELECT GROUP_CONCAT(workshop_code_snapshot ORDER BY seq_no) FROM badge_order_stage"
                + " WHERE workorder_id=? AND seq_no>?", String.class, order, position("008"));
    }

    private long position(String key) {
        return scalar("SELECT seq_no FROM badge_order_stage WHERE stage_id=?", stages.get(key));
    }

    private long version() {
        return scalar("SELECT version FROM badge_order_flow WHERE workorder_id=?", order);
    }

    private long receiptCount(String key) {
        return scalar("SELECT COUNT(*) FROM mes_route_receipt WHERE stage_id=?", stages.get(key));
    }

    private String receipt(String key) {
        return jdbc.queryForObject("SELECT CONCAT_WS(':',status,sent,got,passed) FROM mes_route_receipt WHERE stage_id=?",
                String.class, stages.get(key));
    }

    private long insert(String sql, Object... args) {
        assertEquals(1, jdbc.update(sql, args));
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private long scalar(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }
}
