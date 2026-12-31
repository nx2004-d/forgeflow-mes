package com.forgeflow.mes.printing;

import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.framework.web.service.PermissionService;
import com.forgeflow.mes.badge.domain.BadgeFlowActionRequest;
import com.forgeflow.mes.badge.mapper.BadgeOrderFlowMapper;
import com.forgeflow.mes.badge.service.BadgeFlowActionService;
import com.forgeflow.mes.badge.service.BadgeOrderFlowService;
import com.forgeflow.mes.order.StageExceptionService;
import com.forgeflow.mes.order.ProductionArrivalsController;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class PrintingHandoffMysqlTest {
    private static final long COLORING = 81131014L, SAMPLER = 81131015L, DISPATCHER = 81131016L,
        RECEIVER = 81131017L, OTHER_DEPARTMENT = 81131018L, DUAL_DEPARTMENT = 81131019L;
    private static final String PRINT_WORK = "mes:printing:work", PRINT_MANAGE = "mes:printing:manage";
    private JdbcTemplate jdbc;
    private TransactionTemplate tx;
    private BadgeFlowActionService flow;
    private StageExceptionService handoffs;
    private PrintingTaskService tasks;
    private PrintingArrivalDispatchController dispatch;

    @Before
    public void setup() {
        String url = System.getenv("FORGEFLOW_PRINTING_HANDOFF_TEST_URL");
        Assume.assumeTrue("Requires a disposable local MySQL database",url != null);
        assertTrue(url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/forgeflow_test\\?.+"));
        DriverManagerDataSource source = new DriverManagerDataSource(url,System.getenv("FORGEFLOW_PRINTING_HANDOFF_TEST_USER"),
            System.getenv("FORGEFLOW_PRINTING_HANDOFF_TEST_PASSWORD"));
        DataSourceTransactionManager manager = new DataSourceTransactionManager(source);
        tx = new TransactionTemplate(manager);
        jdbc = new JdbcTemplate(source);
        BadgeOrderFlowMapper mapper = new BadgeOrderFlowMapper(jdbc);
        flow = new BadgeFlowActionService(jdbc,new BadgeOrderFlowService(mapper,null,manager,"",true),manager,true);
        handoffs = new StageExceptionService(jdbc);
        ReflectionTestUtils.setField(flow,"stageExceptions",handoffs);
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
        beans.registerSingleton("flow",flow);
        ReflectionTestUtils.setField(handoffs,"flowActions",beans.getBeanProvider(BadgeFlowActionService.class));
        tasks = new PrintingTaskService(jdbc,new PermissionService(),new PrintingArchiveService(jdbc,null,new MockEnvironment()),flow);
        dispatch = new PrintingArrivalDispatchController(jdbc,tasks,flow);
    }

    @After
    public void clearLogin() { SecurityContextHolder.clearContext(); }

    @Test
    public void partialBatchesPrintIndependentlyAndOnlyMergeAfterAllReturn() {
        assertPartialBatchesMerge(false);
    }

    @Test
    public void partialBatchesMergeAfterPrintingSkippedAndAddedBack() {
        assertPartialBatchesMerge(true);
    }

    private void assertPartialBatchesMerge(boolean restoredPrinting) {
        long[] root=fixture(false), first=fixture(false), second=fixture(false);
        jdbc.update("UPDATE pro_workorder SET quantity=244 WHERE workorder_id=?",root[0]);
        jdbc.update("UPDATE badge_order_stage SET workshop_code_snapshot='FORGEFLOW-N026',workshop_name_snapshot='上色样品品检',"
            +" workshop_id=(SELECT workshop_id FROM md_workshop WHERE workshop_code='FORGEFLOW-N026'),stage_status='ROUTE_HOLD' WHERE stage_id=?",root[6]);
        jdbc.update("UPDATE badge_order_stage SET stage_status='BLOCKED' WHERE stage_id=?",root[1]);
        if(restoredPrinting) {
            // RouteWorkService.retire keeps N015-N017 at -1,-2,-3. Adding the group
            // back creates new positive stages. N020 ends up at its original position.
            assertEquals(3,jdbc.update("UPDATE badge_order_stage SET seq_no=1-seq_no,stage_status='SKIPPED'"
                +" WHERE workorder_id=? AND seq_no BETWEEN 2 AND 4 AND stage_status='BLOCKED'",root[0]));
            assertEquals(3,jdbc.update("INSERT INTO badge_order_stage(workorder_id,flow_id,seq_no,workshop_id,"
                +"workshop_code_snapshot,workshop_name_snapshot,stage_status,updated_at)"
                +" SELECT workorder_id,flow_id,1-seq_no,workshop_id,workshop_code_snapshot,workshop_name_snapshot,'BLOCKED',NOW()"
                +" FROM badge_order_stage WHERE workorder_id=? AND seq_no BETWEEN -3 AND -1",root[0]));
        }
        jdbc.update("UPDATE badge_order_flow SET flow_status='ON_HOLD',current_stage_id=? WHERE workorder_id=?",root[6],root[0]);
        jdbc.update("INSERT INTO mes_partial_rework_batch(root_order_id,workorder_id,batch_code,quantity,state) VALUES(?,?,'ROOT',244,'SPLIT')",root[0],root[0]);
        for(long[] leaf:new long[][]{first,second}) {
            jdbc.update("UPDATE pro_workorder SET parent_id=? WHERE workorder_id=?",root[0],leaf[0]);
            jdbc.update("INSERT INTO mes_partial_rework_batch(root_order_id,workorder_id,parent_order_id,batch_code,quantity,state) VALUES(?,?,?, ?,122,'ACTIVE')",root[0],leaf[0],root[0],"B-"+leaf[0]);
        }
        completePartialLeaf(first,root[0]);
        assertEquals(root[6],current(root[0]));
        assertEquals("ON_HOLD",jdbc.queryForObject("SELECT flow_status FROM badge_order_flow WHERE workorder_id=?",String.class,root[0]));
        assertEquals(122L,count("SELECT SUM(quantity) FROM mes_partial_rework_batch WHERE root_order_id=? AND workorder_id<>root_order_id AND state='MERGED'",root[0]));
        completePartialLeaf(second,root[0]);
        assertEquals(root[4],current(root[0]));
        if(restoredPrinting) {
            assertEquals(3L,count("SELECT COUNT(*) FROM badge_order_stage WHERE workorder_id=? AND seq_no<0 AND stage_status='SKIPPED'",root[0]));
            assertEquals(3L,count("SELECT COUNT(*) FROM badge_order_stage WHERE workorder_id=? AND seq_no BETWEEN 2 AND 4 AND stage_status='DONE'",root[0]));
        }
        assertEquals("WAIT_RECEIVE",jdbc.queryForObject("SELECT stage_status FROM badge_order_stage WHERE stage_id=?",String.class,root[4]));
        assertEquals(244L,count("SELECT SUM(quantity) FROM mes_partial_rework_batch WHERE root_order_id=? AND workorder_id<>root_order_id AND state='MERGED'",root[0]));
        assertEquals(244L,count("SELECT quantity FROM pro_workorder WHERE workorder_id=?",root[0]));
        assertEquals(2L,count("SELECT COUNT(*) FROM badge_order_flow WHERE workorder_id IN (?,?) AND flow_status='CLOSED' AND current_stage_id IS NULL",first[0],second[0]));
    }

    private void completePartialLeaf(long[] leaf,long root) {
        long order=leaf[0], sample=leaf[1], send=leaf[2], returned=leaf[3];
        login(SAMPLER,PRINT_MANAGE);
        Map<?,?> queue=queued(order);
        assertEquals(122L,((Number)queue.get("batchQuantity")).longValue());
        assertEquals(jdbc.queryForObject("SELECT CAST(serial_no AS CHAR) FROM pro_workorder WHERE workorder_id=?",String.class,root),queue.get("rootSerialNo"));
        PrintingArrivalDispatchController.Dispatch assignment=new PrintingArrivalDispatchController.Dispatch();
        assignment.workorderId=order; assignment.stageId=sample; assignment.attemptNo=1; assignment.personId=leaf[5];
        tx.execute(state->dispatch.assign(assignment));
        tx.execute(state->dispatch.receive(assignment));
        long task=count("SELECT t.task_id FROM mes_print_task t JOIN mes_print_assignment a ON a.assignment_id=t.assignment_id WHERE a.workorder_id=?",order);
        tx.execute(state->tasks.report(report(task,0,"DONE",2)));
        assertEquals(send,current(order));
        login(DISPATCHER,PRINT_WORK);
        start(order,send);
        rejected(409,()->complete(order,send,121));
        complete(order,send,122);
        login(RECEIVER,PRINT_WORK);
        start(order,returned);
        complete(order,returned,40);
        assertEquals(returned,current(order));
        complete(order,returned,82);
        assertEquals("CLOSED",jdbc.queryForObject("SELECT flow_status FROM badge_order_flow WHERE workorder_id=?",String.class,order));
        assertEquals("SKIPPED",jdbc.queryForObject("SELECT stage_status FROM badge_order_stage WHERE stage_id=?",String.class,leaf[4]));
    }

    @Test
    public void workerQueueFollowsSampleDispatchTwoReturnsAndPackagingWithoutPhotoStage() {
        long[] fixture=fixture(false);
        long order=fixture[0], sample=fixture[1], send=fixture[2], returned=fixture[3], pack=fixture[4];
        String serial=jdbc.queryForObject("SELECT serial_no FROM pro_workorder WHERE workorder_id=?",String.class,order);
        login(SAMPLER,PRINT_MANAGE);
        assertEquals("FORGEFLOW-N015",queued(order).get("stageCode"));
        assertEquals(1,((Number)queued(order).get("needsDispatch")).intValue());
        PrintingArrivalDispatchController.Dispatch assignment=new PrintingArrivalDispatchController.Dispatch();
        assignment.workorderId=order; assignment.stageId=sample; assignment.attemptNo=1; assignment.personId=fixture[5];
        tx.execute(state->dispatch.assign(assignment));
        login(OTHER_DEPARTMENT,PRINT_WORK);
        assertEquals("WAIT_RECEIVE",queued(order).get("stageStatus"));
        assertEquals(Long.toString(fixture[5]),queued(order).get("personIds"));
        long task=count("SELECT t.task_id FROM mes_print_task t JOIN mes_print_assignment a ON a.assignment_id=t.assignment_id"
            + " WHERE a.workorder_id=? AND t.production_type='SAMPLE'",order);
        rejected(409,()->tx.execute(state->tasks.report(report(task,0,"DONE",2))));
        tx.execute(state->dispatch.receive(assignment));
        tx.execute(state->dispatch.receive(assignment));
        assertEquals(1L,count("SELECT COUNT(*) FROM badge_order_flow_event WHERE stage_id=? AND event_type='RECEIVED_STARTED'",sample));
        assertEquals(Integer.valueOf(1),tx.execute(state->tasks.report(report(task,0,"DONE",2))));
        assertEquals(send,current(order));
        assertTrue(queued(order).isEmpty());
        rejected(403,()->start(order,send));
        login(DISPATCHER,PRINT_WORK);
        assertEquals("FORGEFLOW-N016",queued(order).get("stageCode"));
        assertEquals(Long.toString(fixture[5]),queued(order).get("personIds"));
        assertArrival(order,"FORGEFLOW-N016");
        assertOrderStatus(serial,"FORGEFLOW-N016");
        start(order,send);
        jdbc.update("UPDATE pro_workorder SET quantity_specified=0 WHERE workorder_id=?",order);
        assertTrue(flow.view(order).get("printingBlockReason").toString().contains("开单员"));
        rejected(409,()->complete(order,send,1));
        jdbc.update("UPDATE pro_workorder SET quantity_specified=1 WHERE workorder_id=?",order);
        rejected(409,()->complete(order,send,123));
        assertEquals(122L,((Number)flow.view(order).get("printingMovementLimit")).longValue());
        complete(order,send,120);
        assertEquals(returned,current(order));
        assertTrue(queued(order).isEmpty());
        login(RECEIVER,PRINT_WORK);
        assertArrival(order,"FORGEFLOW-N017");
        assertEquals(Long.toString(fixture[5]),queued(order).get("personIds"));
        assertOrderStatus(serial,"FORGEFLOW-N017");
        start(order,returned);
        assertEquals(0,confirmed(returned));
        BadgeFlowActionRequest batch=request(order,70);
        Map<?,?> before=(Map<?,?>)flow.view(order).get("printingReview");
        assertEquals(send,((Number)before.get("dispatchStage")).longValue());
        batch.setReviewVersion((String)before.get("version"));
        jdbc.update("UPDATE pro_workorder SET production_instructions='新版练习要求' WHERE workorder_id=?",order);
        rejected(409,()->flow.stageAction(returned,BadgeFlowActionService.Action.COMPLETE,batch));
        assertEquals(0L,movements(returned));
        batch.setReviewVersion((String)((Map<?,?>)flow.view(order).get("printingReview")).get("version"));
        flow.stageAction(returned,BadgeFlowActionService.Action.COMPLETE,batch);
        flow.stageAction(returned,BadgeFlowActionService.Action.COMPLETE,batch);
        assertEquals(70L,confirmed(returned));
        assertEquals(70L,movements(returned));
        assertEquals(120L,((Number)queued(order).get("sentQuantity")).longValue());
        assertEquals(70L,((Number)queued(order).get("returnedQuantity")).longValue());
        assertEquals(50L,((Number)flow.view(order).get("printingMovementRemaining")).longValue());
        rejected(409,()->complete(order,returned,51));
        rejected(409,()->receive(order,returned,51,"TOO-MANY"));
        assertEquals(returned,current(order));
        complete(order,returned,50);
        assertEquals(120L,confirmed(returned));
        assertEquals(120L,movements(returned));
        assertEquals(pack,current(order));
        assertEquals("WAIT_RECEIVE",status(pack));
        assertTrue(queued(order).isEmpty());
        login(81131020L,"mes:packaging-qc:work");
        assertArrival(order,"FORGEFLOW-N020");
    }

    @Test
    public void movementWithoutItsMatchingStageShowsTheRouteProblemAndCannotBeCompleted() {
        for (boolean outgoing : new boolean[]{true,false}) {
            long[] fixture=fixture(false);
            long order=fixture[0], current=outgoing?fixture[2]:fixture[3], missing=outgoing?fixture[3]:fixture[2];
            jdbc.update("UPDATE badge_order_stage SET stage_status='DONE' WHERE stage_id=?",fixture[1]);
            jdbc.update("UPDATE badge_order_stage SET seq_no=-seq_no WHERE stage_id=?",missing);
            jdbc.update("UPDATE badge_order_stage SET stage_status='IN_PROGRESS' WHERE stage_id=?",current);
            jdbc.update("UPDATE badge_order_flow SET current_stage_id=? WHERE workorder_id=?",current,order);
            login(outgoing?DISPATCHER:RECEIVER,PRINT_WORK);
            Map<String,Object> view=flow.view(order);
            assertEquals(true,view.get("printingMovementRequired"));
            assertTrue(view.get("printingBlockReason").toString().contains(outgoing?"印刷回":"去印刷"));
            assertFalse(((List<?>)view.get("allowedActions")).contains("COMPLETE"));
            rejected(409,()->complete(order,current,10));
            assertEquals(0,movements(current));
        }
    }

    @Test
    public void missingDispatchNeedsASignedMakeupAndNeverUsesTheOrderAsAReturn() {
        long[] fixture=fixture(false);
        long order=fixture[0], send=fixture[2], returned=fixture[3];
        jdbc.update("UPDATE badge_order_stage SET stage_status='DONE' WHERE stage_id IN (?,?)",fixture[1],send);
        jdbc.update("UPDATE badge_order_stage SET stage_status='WAIT_RECEIVE' WHERE stage_id=?",returned);
        jdbc.update("UPDATE badge_order_flow SET current_stage_id=? WHERE workorder_id=?",returned,order);
        login(RECEIVER,PRINT_WORK);
        start(order,returned);
        Map<String,Object> missing=flow.view(order);
        assertTrue(missing.get("printingBlockReason").toString().contains("没有送出记录"));
        assertFalse(((List<?>)missing.get("allowedActions")).contains("COMPLETE"));
        rejected(409,()->complete(order,returned,122));
        long exception=receive(order,returned,40,"REAL-RETURN");
        assertTrue(flow.view(order).get("printingBlockReason").toString().contains("40 件"));
        login(DISPATCHER,PRINT_WORK);
        approve(order,approval(exception,60L));
        login(RECEIVER,PRINT_WORK);
        assertEquals(20L,((Number)flow.view(order).get("printingMovementRemaining")).longValue());
        complete(order,returned,20);
        assertEquals(60L,movements(returned));
        assertEquals(60L,confirmed(returned));
    }

    private long confirmed(long stage) {
        return count("SELECT COALESCE(SUM(quantity),0) FROM mes_stage_exception_case WHERE target_stage_id=?"
            + " AND status='APPROVED' AND kind IN ('DELIVERY','EXCEPTION')",stage);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void missingDispatchMustCoverAllPendingReturnsEvenAfterApprovalFormOpened() {
        long[] fixture=fixture(false);
        long order=fixture[0], send=fixture[2], returned=fixture[3];
        jdbc.update("UPDATE badge_order_stage SET stage_status='DONE' WHERE stage_id IN (?,?)",fixture[1],send);
        jdbc.update("UPDATE badge_order_stage SET stage_status='WAIT_RECEIVE' WHERE stage_id=?",returned);
        jdbc.update("UPDATE badge_order_flow SET current_stage_id=? WHERE workorder_id=?",returned,order);
        login(RECEIVER,PRINT_WORK);
        long first=receive(order,returned,60,"BOX-60");
        StageExceptionService.Input stale=approval(first,60L);
        long second=receive(order,returned,40,"BOX-40");

        login(DISPATCHER,PRINT_WORK);
        List<Map<String,Object>> pending=(List<Map<String,Object>>)handoffs.context(order).get("exceptionReceipts");
        assertEquals(2,pending.size());
        for (Map<String,Object> receipt:pending) assertEquals(100L,receipt.get("minimumSourceQuantity"));
        ServiceException shortfall=assertThrows(ServiceException.class,()->approve(order,stale));
        assertEquals(Integer.valueOf(400),shortfall.getCode());
        assertTrue(shortfall.getMessage().contains("100 件"));
        assertEquals(0L,movements(send));
        assertEquals(0L,movements(returned));
        assertEquals(2L,count("SELECT COUNT(*) FROM mes_stage_exception_case WHERE target_stage_id=? AND status='PENDING'",returned));
        approve(order,approval(first,100L));
        approve(order,approval(second,null));
        login(RECEIVER,PRINT_WORK);
        complete(order,returned,null);
        assertEquals(100L,movements(send));
        assertEquals(100L,movements(returned));
        assertEquals(100L,confirmed(returned));
        assertEquals(fixture[4],current(order));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void oldFullOrderReceiptDoesNotConsumeThePhysicalReturnAllowance() {
        long[] fixture=fixture(false);
        long order=fixture[0], send=fixture[2], returned=fixture[3];
        jdbc.update("UPDATE badge_order_stage SET stage_status='DONE' WHERE stage_id IN (?,?)",fixture[1],send);
        jdbc.update("UPDATE badge_order_stage SET stage_status='IN_PROGRESS' WHERE stage_id=?",returned);
        jdbc.update("UPDATE badge_order_flow SET current_stage_id=? WHERE workorder_id=?",returned,order);
        jdbc.update("INSERT INTO mes_stage_exception_trial(workorder_id) VALUES (?)",order);
        jdbc.update("INSERT INTO mes_stage_exception_case(workorder_id,kind,source_stage_id,source_attempt_no,target_stage_id,"
            + "target_attempt_no,quantity,original_quantity,reference,original_reference,status,reason,requested_by)"
            + " VALUES (?,'DELIVERY',?,1,?,1,122,122,'legacy','legacy','APPROVED','正常工序签收',?)",order,send,returned,RECEIVER);
        login(RECEIVER,PRINT_WORK);
        long batch=receive(order,returned,40,"RETURN-A");
        rejected(409,()->receive(order,returned,83,"RETURN-B"));
        login(DISPATCHER,PRINT_WORK);
        approve(order,approval(batch,80L));
        login(RECEIVER,PRINT_WORK);
        rejected(409,()->receive(order,returned,41,"RETURN-B"));
        BadgeFlowActionRequest partial=request(order,15);
        flow.stageAction(returned,BadgeFlowActionService.Action.COMPLETE,partial);
        flow.stageAction(returned,BadgeFlowActionService.Action.COMPLETE,partial);
        complete(order,returned,25);
        assertEquals(80L,movements(returned));
        assertEquals(fixture[4],current(order));
        assertEquals(122L,count("SELECT quantity FROM mes_stage_exception_case WHERE workorder_id=? AND reference='legacy'",order));
        assertEquals(Long.valueOf(80),handoffs.exceptionReceiptQuantity(order,returned,1));
        Map<String,Object> context=handoffs.context(order);
        List<Map<String,Object>> starts=(List<Map<String,Object>>)context.get("historicalPrintingStarts");
        assertEquals(1,starts.size());
        assertEquals("legacy",starts.get(0).get("reference"));
        List<Map<String,Object>> receipts=(List<Map<String,Object>>)context.get("signedDeliveries");
        assertEquals(3,receipts.size());
        assertEquals(80L,receipts.stream().mapToLong(row -> ((Number)row.get("quantity")).longValue()).sum());
        assertEquals(2L,receipts.stream().filter(row -> "印刷实际回厂".equals(row.get("reason"))).count());
    }

    @SuppressWarnings("unchecked")
    private Map<String,Object> queued(long order) {
        List<Map<String,Object>> rows=(List<Map<String,Object>>)dispatch.myOrders().get("data");
        return rows.stream().filter(row->String.valueOf(order).equals(String.valueOf(row.get("workorderId"))))
            .findFirst().orElse(Collections.emptyMap());
    }

    private void assertOrderStatus(String serial,String stage) {
        PrintingTaskService.Query query=new PrintingTaskService.Query();
        query.setGroupByOrder(1);
        query.setStatus("OPEN");
        query.setSearch(serial);
        List<?> rows=(List<?>)tasks.tasks(query).get("rows");
        assertEquals(1,rows.size());
        assertEquals(stage,((Map<?,?>)rows.get(0)).get("printingStage"));
        query.setStatus("DONE");
        assertEquals(0,((List<?>)tasks.tasks(query).get("rows")).size());
    }

    @SuppressWarnings("unchecked")
    private void assertArrival(long order,String stage) {
        Map<?,?> data=(Map<?,?>)new ProductionArrivalsController(jdbc).arrivals(0L).get("data");
        List<Map<String,Object>> arrivals=(List<Map<String,Object>>)data.get("arrivals");
        assertTrue(arrivals.stream().anyMatch(row->String.valueOf(order).equals(row.get("workorderId")) && stage.equals(row.get("stageCode"))));
    }

    @Test
    public void provisionalPrintingWorkUsesNativeTasksAndApprovedReturnsAreCountedOnce() {
        long[] fixture = fixture(false);
        long order=fixture[0], sample=fixture[1], send=fixture[2], returned=fixture[3], next=fixture[4];
        try {
            login(SAMPLER,PRINT_MANAGE);
            long incoming=receive(order,sample,122,"SAMPLE-IN");
            assertEquals("IN_PROGRESS",status(sample));
            PrintingArrivalDispatchController.Dispatch assignment=new PrintingArrivalDispatchController.Dispatch();
            assignment.workorderId=order; assignment.stageId=sample; assignment.attemptNo=1; assignment.personId=fixture[5];
            AjaxResult result=tx.execute(state->dispatch.assign(assignment));
            assertEquals(result.get("data"),tx.execute(state->dispatch.assign(assignment)).get("data"));
            long task=count("SELECT t.task_id FROM mes_print_task t JOIN mes_print_assignment a ON a.assignment_id=t.assignment_id"
                + " WHERE a.workorder_id=? AND t.production_type='SAMPLE'",order);
            assertEquals(1L,count("SELECT COUNT(*) FROM mes_print_assignment WHERE workorder_id=?",order));
            assertEquals(Integer.valueOf(1),tx.execute(state->tasks.report(report(task,0,"PARTIAL",5))));
            rejected(409,()->tx.execute(state->tasks.report(report(task,1,"DONE",7))));
            assertEquals(5L,count("SELECT completed_qty FROM mes_print_task WHERE task_id=?",task));
            login(COLORING,"badge:flow:complete");
            approve(order,approval(incoming,null));

            login(DISPATCHER,PRINT_WORK);
            long outgoing=receive(order,send,122,"SEND-IN");
            assertEquals(send,current(order));
            login(SAMPLER,PRINT_MANAGE);
            assertEquals(result.get("data"),tx.execute(state->dispatch.assign(assignment)).get("data"));
            rejected(409,()->approve(order,approval(outgoing,null)));
            assertEquals(Integer.valueOf(1),tx.execute(state->tasks.report(report(task,1,"DONE",7))));
            assertEquals("DONE",status(sample));
            assertEquals(send,current(order));
            assertEquals("IN_PROGRESS",status(send));
            approve(order,approval(outgoing,null));

            login(DUAL_DEPARTMENT,PRINT_WORK);
            long firstReturn=receive(order,returned,118,"RETURN-1");
            assertEquals(returned,current(order));
            assertEquals("IN_PROGRESS",status(returned));
            assertEquals(0L,movements(send));
            assertEquals(0L,movements(returned));
            rejected(403,()->approve(order,approval(firstReturn,120L)));
            login(OTHER_DEPARTMENT,PRINT_WORK);
            rejected(403,()->approve(order,approval(firstReturn,120L)));
            login(RECEIVER,PRINT_WORK);
            rejected(409,()->complete(order,returned,118));
            login(DISPATCHER,PRINT_WORK);
            rejected(400,()->approve(order,approval(firstReturn,117L)));
            assertEquals(0L,movements(send));
            assertEquals("IN_PROGRESS",status(send));
            StageExceptionService.Input firstApproval=approval(firstReturn,120L);
            approve(order,firstApproval);
            approve(order,firstApproval);
            assertEquals(120L,movements(send));
            assertEquals(118L,movements(returned));
            assertEquals(1L,count("SELECT COUNT(*) FROM mes_print_production_movement WHERE stage_id=?",returned));
            assertEquals("DONE",status(send));

            login(RECEIVER,PRINT_WORK);
            assertEquals(2L,((Number)flow.view(order).get("printingMovementRemaining")).longValue());
            assertEquals(returned,current(order));
            long lastReturn=receive(order,returned,2,"RETURN-2");
            rejected(409,()->complete(order,returned,2));
            login(DISPATCHER,PRINT_WORK);
            approve(order,approval(lastReturn,null));
            login(RECEIVER,PRINT_WORK);
            Map<String,Object> ready=flow.view(order);
            assertEquals(0L,((Number)ready.get("printingMovementRemaining")).longValue());
            assertTrue(((List<?>)ready.get("allowedActions")).contains("COMPLETE"));
            login(OTHER_DEPARTMENT,PRINT_WORK);
            rejected(403,()->complete(order,returned,null));
            login(RECEIVER,PRINT_WORK);
            complete(order,returned,null);
            assertEquals(120L,movements(returned));
            assertEquals(2L,count("SELECT COUNT(*) FROM mes_print_production_movement WHERE stage_id=?",returned));
            assertEquals("DONE",status(returned));
            assertEquals(next,current(order));
            assertFalse(((List<?>)flow.view(order).get("allowedActions")).contains("COMPLETE"));
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    public void printingCanStartAndReportPartiallyWhileColoringKeepsTheOrder() {
        long[] fixture=fixture(true);
        long order=fixture[0], sample=fixture[1], parentColoring=fixture[6];
        login(SAMPLER,PRINT_MANAGE);
        long receipt=receive(order,sample,122,"SAMPLE-ARRIVED-EARLY");
        assertEquals(parentColoring,current(order));
        assertEquals("IN_PROGRESS",status(sample));
        assertEquals("PENDING",jdbc.queryForObject("SELECT status FROM mes_stage_exception_case WHERE case_id=?",String.class,receipt));
        PrintingArrivalDispatchController.Dispatch assignment=new PrintingArrivalDispatchController.Dispatch();
        assignment.workorderId=order; assignment.stageId=sample; assignment.attemptNo=1; assignment.personId=fixture[5];
        tx.execute(state->dispatch.assign(assignment));
        tx.execute(state->dispatch.receive(assignment));
        assertEquals(parentColoring,current(order));
        long task=count("SELECT t.task_id FROM mes_print_task t JOIN mes_print_assignment a ON a.assignment_id=t.assignment_id"
            + " WHERE a.workorder_id=? AND t.production_type='SAMPLE'",order);
        assertEquals(Integer.valueOf(1),tx.execute(state->tasks.report(report(task,0,"PARTIAL",5))));
        rejected(409,()->tx.execute(state->tasks.report(report(task,1,"DONE",7))));
        assertEquals(5L,count("SELECT completed_qty FROM mes_print_task WHERE task_id=?",task));
        assertEquals(parentColoring,current(order));
        assertEquals("BLOCKED",status(fixture[2]));
    }

    @Test
    public void receivedSampleStaysInOpenTasksAcrossOrderDaysUntilItLeavesTheStage() {
        login(SAMPLER,PRINT_WORK);
        tx.execute(state->{
            long[] older=fixture(false), newer=fixture(false);
            jdbc.update("UPDATE pro_workorder SET order_date=CURRENT_DATE() WHERE workorder_id=?",newer[0]);
            jdbc.update("UPDATE pro_workorder SET order_date=DATE_SUB(CURRENT_DATE(),INTERVAL 3 DAY) WHERE workorder_id=?",older[0]);
            jdbc.update("UPDATE badge_order_stage SET stage_status='IN_PROGRESS' WHERE stage_id=?",older[1]);
            addPrintTask(older[0],older[5],"SAMPLE","READY");

            PrintingTaskService.Query query=new PrintingTaskService.Query();
            query.setGroupByOrder(1);
            query.setStatus("OPEN");
            query.setPersonId(older[5]);
            assertEquals(1L,tasks.tasks(query).get("total"));
            query.setActivityDate("2021-01-01");
            assertEquals(0L,tasks.tasks(query).get("total"));
            query.setActivityDate("");
            jdbc.update("UPDATE badge_order_stage SET stage_status='DONE' WHERE stage_id=?",older[1]);
            assertEquals(0L,tasks.tasks(query).get("total"));
            state.setRollbackOnly();
            return null;
        });
    }

    @Test
    public void sharedQueueListsOnlyDistinctActivePrintersForThisSampleAttempt() {
        login(SAMPLER,PRINT_WORK);
        tx.execute(state->{
            long[] fixture=fixture(false);
            long order=fixture[0], sample=fixture[1], first=fixture[5];
            String firstName=jdbc.queryForObject("SELECT person_name FROM mes_print_person WHERE person_id=?",String.class,first);
            String secondName="Second-"+operation();
            String personSql="INSERT INTO mes_print_person(person_name,active) VALUES (?,?)";
            long second=insert(personSql,secondName,1);
            long ignored=insert(personSql,"Ignored-"+operation(),1);
            long inactive=insert(personSql,"Inactive-"+operation(),0);
            jdbc.update("UPDATE badge_order_stage SET attempt_no=2 WHERE stage_id=?",sample);
            long previous=addPrintTask(order,ignored,"SAMPLE","READY");
            jdbc.update("UPDATE mes_print_assignment SET created_at=DATE_SUB(NOW(),INTERVAL 1 DAY) WHERE assignment_id=?",previous);
            addPrintTask(order,ignored,"BULK","READY");
            addPrintTask(order,ignored,"SAMPLE","DONE");
            addPrintTask(order,ignored,"SAMPLE","SKIPPED");
            addPrintTask(order,inactive,"SAMPLE","READY");
            addPrintTask(order,second,"SAMPLE","PARTIAL");
            addPrintTask(order,first,"SAMPLE","READY");
            addPrintTask(order,first,"SAMPLE","IN_PROGRESS");

            int matches=0;
            for(Object item:(List<?>)dispatch.myOrders().get("data")) {
                Map<?,?> row=(Map<?,?>)item;
                if(((Number)row.get("workorderId")).longValue()!=order) continue;
                matches++;
                assertEquals("WAIT_RECEIVE",row.get("stageStatus"));
                assertEquals(firstName+"、"+secondName,row.get("personName"));
                assertEquals(first+","+second,row.get("personIds"));
            }
            assertEquals(1,matches);
            state.setRollbackOnly();
            return null;
        });
    }

    private long addPrintTask(long order,long person,String type,String status) {
        long assignment=insert("INSERT INTO mes_print_assignment(record_key,workorder_id,design_no,person_id)"
                + " VALUES (?,?,'Fixture',?)",operation(),order,person);
        jdbc.update("INSERT INTO mes_print_task(assignment_id,color_raw,color_display,color_key,production_type,task_status)"
                + " VALUES (?,'','','',?,?)",assignment,type,status);
        return assignment;
    }

    private long[] fixture(boolean colorWorkInProgress) {
        return tx.execute(state->{
            jdbc.update("UPDATE sys_config SET config_value='true' WHERE config_key='forgeflow.flow.stageHandoffs.enabled'");
            String[] codes=colorWorkInProgress
                ? new String[]{"FORGEFLOW-N011","FORGEFLOW-N013","FORGEFLOW-N014","FORGEFLOW-N015","FORGEFLOW-N016","FORGEFLOW-N017","FORGEFLOW-N020"}
                : new String[]{"FORGEFLOW-N014","FORGEFLOW-N015","FORGEFLOW-N016","FORGEFLOW-N017","FORGEFLOW-N020"};
            long[] departments=new long[codes.length];
            for(int index=0;index<codes.length;index++) {
                departments[index]=count("SELECT workshop_id FROM md_workshop WHERE workshop_code=?",codes[index]);
                jdbc.update("INSERT IGNORE INTO badge_user_department(user_id,workshop_id) VALUES (?,?)",
                    81131000L+Integer.parseInt(codes[index].substring("FORGEFLOW-N".length())),departments[index]);
            }
            int sampleIndex=colorWorkInProgress?3:1;
            jdbc.update("INSERT IGNORE INTO badge_user_department(user_id,workshop_id) VALUES (?,?),(?,?)",
                DUAL_DEPARTMENT,departments[sampleIndex+1],DUAL_DEPARTMENT,departments[sampleIndex+2]);
            long order=insert("INSERT INTO pro_workorder(workorder_code,workorder_name,order_source,product_id,product_code,product_name,"
                + "unit_of_measure,quantity,quantity_specified,ancestors,serial_no) VALUES (?,'Fixture','SELF',0,'PRINT','Fixture','EA',122,1,'0',?)",
                operation(),System.currentTimeMillis());
            long flowId=insert("INSERT INTO badge_order_flow(workorder_id,flow_status,qr_payload,create_operation_id,created_by,created_at,updated_at)"
                + " VALUES (?,'ACTIVE','Fixture',UUID(),1,NOW(),NOW())",order);
            long[] stages=new long[codes.length];
            for(int index=0;index<codes.length;index++) {
                String stageStatus=colorWorkInProgress ? (index==0?"IN_PROGRESS":"BLOCKED")
                    : (index==0?"DONE":index==1?"WAIT_RECEIVE":"BLOCKED");
                stages[index]=insert("INSERT INTO badge_order_stage(workorder_id,flow_id,seq_no,"
                + "workshop_id,workshop_code_snapshot,workshop_name_snapshot,stage_status,handed_off_at,updated_at)"
                + " SELECT ?,?,?,?,?,workshop_name,?,NOW(),NOW() FROM md_workshop WHERE workshop_id=?",
                order,flowId,index+1,departments[index],codes[index],stageStatus,departments[index]);
            }
            jdbc.update("UPDATE badge_order_flow SET current_stage_id=? WHERE flow_id=?",stages[colorWorkInProgress?0:sampleIndex],flowId);
            if(colorWorkInProgress) jdbc.update("INSERT INTO mes_coloring_job(workorder_id,stage_id,order_no,batch_no,source_record_id,"
                + "quantity,received_qty,status,created_by) VALUES (?,?,?,?,?,122,122,'WAIT_ASSIGN',?)",
                order,stages[0],operation(),"COLOR-FIXTURE",operation(),COLORING);
            String printer="Fixture-"+operation();
            long person=insert("INSERT INTO mes_print_person(person_name,active) VALUES (?,1)",printer);
            return new long[]{order,stages[sampleIndex],stages[sampleIndex+1],stages[sampleIndex+2],stages[sampleIndex+3],person,stages[0]};
        });
    }

    private long insert(String sql,Object... args) {
        assertEquals(1,jdbc.update(sql,args));
        return count("SELECT LAST_INSERT_ID()");
    }

    private long count(String sql,Object... args) { return jdbc.queryForObject(sql,Long.class,args); }
    private long current(long order) { return count("SELECT current_stage_id FROM badge_order_flow WHERE workorder_id=?",order); }
    private String status(long stage) { return jdbc.queryForObject("SELECT stage_status FROM badge_order_stage WHERE stage_id=?",String.class,stage); }
    private long movements(long stage) {
        return count("SELECT COALESCE(SUM(quantity),0) FROM mes_print_production_movement WHERE stage_id=? AND attempt_no=1",stage);
    }

    private long receive(long order,long stage,long quantity,String reference) {
        StageExceptionService.Input input=new StageExceptionService.Input();
        input.operationId=operation(); input.stageId=stage; input.attemptNo=1; input.quantity=quantity;
        input.reference=reference; input.reason="试用实物已到";
        tx.execute(state->handoffs.action(order,"exception-receive",input));
        return count("SELECT case_id FROM mes_stage_exception_case WHERE workorder_id=? AND target_stage_id=? AND reference=?",
            order,stage,reference);
    }

    private StageExceptionService.Input approval(long receipt,Long sentQuantity) {
        StageExceptionService.Input input=new StageExceptionService.Input();
        input.operationId=operation(); input.receiptId=receipt; input.accepted=true; input.sourceQuantity=sentQuantity;
        return input;
    }

    private void approve(long order,StageExceptionService.Input input) {
        tx.execute(state->handoffs.action(order,"approve-exception",input));
    }

    private BadgeFlowActionRequest request(long order,Integer quantity) {
        BadgeFlowActionRequest request=new BadgeFlowActionRequest();
        request.setOperationId(operation()); request.setHandoffQuantity(quantity);
        request.setExpectedVersion(count("SELECT version FROM badge_order_flow WHERE workorder_id=?",order));
        return request;
    }

    private void complete(long order,long stage,Integer quantity) {
        flow.stageAction(stage,BadgeFlowActionService.Action.COMPLETE,request(order,quantity));
    }

    private void start(long order,long stage) {
        flow.stageAction(stage,BadgeFlowActionService.Action.RECEIVE_START,request(order,null));
    }

    private PrintingTaskService.Report report(long task,long version,String status,long quantity) {
        PrintingTaskService.Item item=new PrintingTaskService.Item();
        item.id=task; item.version=version;
        PrintingTaskService.Report report=new PrintingTaskService.Report();
        report.operationId=operation(); report.status=status; report.quantity=quantity;
        report.items=Collections.singletonList(item);
        return report;
    }

    private static void rejected(int code,Runnable action) {
        assertEquals(Integer.valueOf(code),assertThrows(ServiceException.class,action::run).getCode());
    }

    private static String operation() { return UUID.randomUUID().toString(); }

    private static void login(long id,String permission) {
        SysUser user=new SysUser(); user.setUserId(id); user.setUserName("printing-handoff-fixture-"+id);
        LoginUser principal=new LoginUser(id,1L,user,Collections.singleton(permission));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal,null,Collections.emptyList()));
    }
}
