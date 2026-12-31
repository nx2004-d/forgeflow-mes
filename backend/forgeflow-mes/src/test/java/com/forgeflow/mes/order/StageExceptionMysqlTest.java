package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.badge.domain.BadgeFlowActionRequest;
import com.forgeflow.mes.badge.mapper.BadgeOrderFlowMapper;
import com.forgeflow.mes.badge.service.BadgeFlowActionService;
import com.forgeflow.mes.badge.service.BadgeOrderFlowService;
import org.springframework.test.util.ReflectionTestUtils;
import org.junit.After;
import org.junit.Assume;
import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class StageExceptionMysqlTest {
    private static final long UPSTREAM = 880201L;
    private static final long DOWNSTREAM = 880202L;
    private static final long APPROVER = 880203L;
    private static final long MOULD_WORKER = 880204L;
    private static final long UNASSIGNED_MOULD_WORKER = 880205L;
    private JdbcTemplate jdbc;
    private StageExceptionService service;
    private long sourceWorkshop;
    private long targetWorkshop;

    @After public void logout() {
        SecurityContextHolder.clearContext();
    }

    @Test
    public void signedTimeUsesTheDatabaseSessionZoneAndFallsBackToRequestTime() {
        withDatabase(() -> {
            jdbc.execute("SET SESSION time_zone='+00:00'");
            verifySignedTime("2026-12-13 16:01:00","2026-12-14 01:28:30");
            jdbc.execute("SET SESSION time_zone='+08:00'");
            verifySignedTime("2026-12-14 00:01:00","2026-12-14 09:28:30");
        });
    }

    private void verifySignedTime(String requested,String reviewed) {
        Fixture order=fixture("IN_PROGRESS","BLOCKED",false);
        long delivery=receiveAndApprove(order,"BOX-TIME",10);
        jdbc.update("UPDATE mes_stage_exception_case SET requested_at=?,reviewed_at=? WHERE case_id=?",
                requested,reviewed,delivery);
        Map<?,?> signed=only(service.context(order.id),"signedDeliveries");
        assertEquals("2026-12-13T16:01:00Z",signed.get("requestedAt"));
        assertEquals("2026-12-14T01:28:30Z",signed.get("approvedAt"));
        assertEquals(signed.get("approvedAt"),signed.get("signedAt"));

        jdbc.update("UPDATE mes_stage_exception_case SET reviewed_at=NULL WHERE case_id=?",delivery);
        assertEquals("2026-12-13T16:01:00Z",only(service.context(order.id),"signedDeliveries").get("signedAt"));
    }

    @Test
    public void actualFirstAndExceptionalReceiptRespectSeparateApprovalsAndQuantity() {
        withDatabase(() -> {
            Fixture order = fixture("WAIT_RECEIVE", "BLOCKED", false);
            login(UPSTREAM, "badge:flow:receive");
            service.assertFirstReceiptAllowed(order.id, order.source);
            Map<?,?> firstStage=rows(service.context(order.id),"stages").stream()
                    .filter(stage -> number(stage,"stageId")==order.source).findFirst().get();
            assertEquals(Boolean.TRUE,firstStage.get("canRequestFirstStage"));
            assertEquals(Boolean.FALSE,firstStage.get("canViewExceptionReceive"));
            StageExceptionService.Input badReceipt=input();
            badReceipt.stageId=order.source;
            badReceipt.attemptNo=1;
            assertEquals(Integer.valueOf(409),assertThrows(ServiceException.class,
                    () -> service.action(order.id,"exception-receive",badReceipt)).getCode());
            StageExceptionService.Input request = input();
            request.stageId = order.source;
            request.attemptNo = 1;
            Map<?,?> first = (Map<?,?>)service.action(order.id,"request-first-stage",request).get("firstStageRequest");
            assertEquals("PENDING",first.get("status"));
            assertThrows(ServiceException.class,() -> service.assertFirstReceiptAllowed(order.id,order.source));
            StageExceptionService.Input approve = input();
            approve.requestId = number(first,"requestId");
            approve.accepted = true;
            assertThrows(ServiceException.class,() -> service.action(order.id,"approve-first-stage",approve));
            login(APPROVER,"badge:flow:rework:approve");
            service.action(order.id,"approve-first-stage",approve);
            assertEquals("IN_PROGRESS",stageStatus(order.source));
            service.action(order.id,"approve-first-stage",approve);

            long delivery = receiveAndApprove(order, "BOX-10", 10);
            service.assertCompletionAllowed(order.id,order.target,1);
            login(DOWNSTREAM,"badge:flow:receive");
            StageExceptionService.Input correction = input();
            correction.deliveryId=delivery;
            correction.quantity=9L;
            correction.reference="BOX-09";
            long correctionId=number(only(service.action(order.id,"request-correction",correction),"corrections"),"correctionId");
            assertThrows(ServiceException.class,() -> service.assertCompletionAllowed(order.id,order.target,1));
            confirm(order.id,correctionId,UPSTREAM,"badge:flow:complete","UPSTREAM");
            assertEquals(10L,number(only(service.context(order.id),"signedDeliveries"),"quantity"));
            confirm(order.id,correctionId,DOWNSTREAM,"badge:flow:receive","DOWNSTREAM");
            Map<?,?> signed=only(service.context(order.id),"signedDeliveries");
            assertEquals(9L,number(signed,"quantity"));
            assertEquals(10L,number(signed,"originalQuantity"));
            assertEquals("BOX-09",signed.get("reference"));
            String shortfall=assertThrows(ServiceException.class,() -> service.assertCompletionAllowed(order.id,order.target,1)).getMessage();
            assertTrue(shortfall.contains("已确认实收 9 件，订单 10 件，还差 1 件"));
            assertTrue(shortfall.contains("异常收货"));
            receiveAndApprove(order,"BOX-01",1);
            service.assertCompletionAllowed(order.id,order.target,1);
        });
    }

    @Test
    public void rejectedReceiptGuidesResubmissionWithoutCountingRetriesTwice() {
        withDatabase(() -> {
            Fixture order=fixture("DONE","WAIT_RECEIVE",true);
            for (int i=0;i<2;i++) {
                login(DOWNSTREAM,"badge:flow:receive");
                StageExceptionService.Input receive=input();
                receive.stageId=order.target; receive.attemptNo=1; receive.quantity=10L; receive.reference="BOX-R";
                List<Map<?,?>> receipts=rows(service.action(order.id,"exception-receive",receive),"exceptionReceipts");
                String pending=assertThrows(ServiceException.class,
                        () -> service.assertCompletionAllowed(order.id,order.target,1)).getMessage();
                assertTrue(pending.contains("10 件待确认"));
                login(UPSTREAM,"badge:flow:complete");
                StageExceptionService.Input reject=input();
                reject.receiptId=number(receipts.get(i),"receiptId"); reject.accepted=false;
                service.action(order.id,"approve-exception",reject);
                String rejected=assertThrows(ServiceException.class,
                        () -> service.assertCompletionAllowed(order.id,order.target,1)).getMessage();
                assertTrue(rejected.contains("10 件被驳回"));
                assertTrue(rejected.contains("原批次或凭证"));
            }
            receiveAndApprove(order,"BOX-R",10);
            service.assertCompletionAllowed(order.id,order.target,1);
        });
    }

    @Test
    public void nativeMouldReceiverCanReportOnlyForTheAssignedDepartment() {
        withDatabase(() -> {
            Fixture order=fixture("BLOCKED","BLOCKED",false);
            long artworkWorkshop=insert("INSERT INTO md_workshop(workshop_code,workshop_name) VALUES ('FORGEFLOW-N001','黑白稿')");
            long artworkStage=jdbc.queryForObject("SELECT stage_id FROM badge_order_stage WHERE workorder_id=? AND seq_no=1",Long.class,order.id);
            jdbc.update("UPDATE badge_order_stage SET workshop_id=?,stage_status='IN_PROGRESS' WHERE stage_id=?",artworkWorkshop,artworkStage);
            jdbc.update("UPDATE badge_order_flow SET current_stage_id=? WHERE workorder_id=?",artworkStage,order.id);
            jdbc.update("INSERT INTO badge_user_department(user_id,workshop_id) VALUES (?,?),(?,?)",MOULD_WORKER,sourceWorkshop,UPSTREAM,artworkWorkshop);

            StageExceptionService.Input receipt=input();
            receipt.stageId=order.source; receipt.attemptNo=1; receipt.quantity=10L; receipt.reference="MOULD-FIXTURE";
            login(UNASSIGNED_MOULD_WORKER,"mes:mould:intake");
            assertEquals(Integer.valueOf(403),assertThrows(ServiceException.class,() ->
                    service.action(order.id,"exception-receive",receipt)).getCode());
            login(MOULD_WORKER,"mes:mould:intake");
            Map<?,?> stage=rows(service.context(order.id),"stages").stream()
                    .filter(row -> number(row,"stageId")==order.source).findFirst().get();
            assertEquals(Boolean.TRUE,stage.get("canExceptionReceive"));
            long receiptId=number(only(service.action(order.id,"exception-receive",receipt),"exceptionReceipts"),"receiptId");
            assertEquals("IN_PROGRESS",stageStatus(order.source));
            assertThrows(ServiceException.class,() -> service.assertCompletionAllowed(order.id,order.source,1));

            StageExceptionService.Input approval=input();
            approval.receiptId=receiptId; approval.accepted=true;
            login(APPROVER,"mes:mould:intake:review");
            assertEquals(Integer.valueOf(403),assertThrows(ServiceException.class,() ->
                    service.action(order.id,"approve-exception",approval)).getCode());
            login(UPSTREAM,"badge:flow:complete");
            service.action(order.id,"approve-exception",approval);
            assertEquals("DONE",stageStatus(artworkStage));
            service.assertCompletionAllowed(order.id,order.source,1);
        });
    }

    @Test
    public void firstPackagingStageAllowsNativeApplicantAndIndependentApproval() {
        withDatabase(() -> verifySpecializedFirstStage("FORGEFLOW-N020","包装品检","mes:packaging-qc:work"));
    }

    @Test
    public void firstShippingStageAllowsNativeApplicantAndIndependentApproval() {
        withDatabase(() -> verifySpecializedFirstStage("FORGEFLOW-N021","出货","mes:shipping:work"));
    }

    private void verifySpecializedFirstStage(String code,String label,String nativePermission) {
        long workshop=insert("INSERT INTO md_workshop(workshop_code,workshop_name) VALUES (?,?)",code,label);
        jdbc.update("INSERT INTO badge_user_department(user_id,workshop_id) VALUES (?,?),(?,?)",
                DOWNSTREAM,workshop,APPROVER,workshop);
        String orderCode="FIRST-"+UUID.randomUUID();
        long serial=880000000000L+Integer.toUnsignedLong(UUID.randomUUID().hashCode());
        long order=insert("INSERT INTO pro_workorder(workorder_code,workorder_name,order_source,product_id,product_code,product_name,"
                +"unit_of_measure,quantity,ancestors,serial_no) VALUES (?,?,'SELF',0,'FIXTURE','Fixture','EA',10,'0',?)",
                orderCode,orderCode,serial);
        long flow=insert("INSERT INTO badge_order_flow(workorder_id,flow_status,qr_payload,create_operation_id,created_by,created_at,updated_at)"
                +" VALUES (?,'ACTIVE','Fixture',UUID(),1,NOW(),NOW())",order);
        stage(order,flow,1,sourceWorkshop,"FORGEFLOW-N001","黑白稿","SKIPPED");
        long first=stage(order,flow,2,workshop,code,label,"WAIT_RECEIVE");
        jdbc.update("UPDATE badge_order_flow SET current_stage_id=? WHERE flow_id=?",first,flow);
        jdbc.update("INSERT INTO mes_stage_exception_trial(workorder_id) VALUES (?)",order);

        StageExceptionService.Input request=input();
        request.stageId=first;
        request.attemptNo=1;
        login(UPSTREAM,nativePermission);
        assertEquals(Integer.valueOf(403),assertThrows(ServiceException.class,() ->
                service.action(order,"request-first-stage",request)).getCode());
        login(DOWNSTREAM,nativePermission);
        Map<?,?> firstCard=rows(service.context(order),"stages").stream()
                .filter(row -> number(row,"stageId")==first).findFirst().get();
        assertEquals(Boolean.TRUE,firstCard.get("canRequestFirstStage"));
        assertEquals(Boolean.FALSE,firstCard.get("canViewExceptionReceive"));
        assertEquals(Boolean.FALSE,firstCard.get("canExceptionReceive"));

        StageExceptionService.Input receipt=input();
        receipt.stageId=first;
        receipt.attemptNo=1;
        receipt.quantity=10L;
        receipt.reference="FIRST-STAGE-FIXTURE";
        assertEquals(Integer.valueOf(409),assertThrows(ServiceException.class,() ->
                service.action(order,"exception-receive",receipt)).getCode());

        Map<?,?> pending=(Map<?,?>)service.action(order,"request-first-stage",request).get("firstStageRequest");
        assertEquals("PENDING",pending.get("status"));
        assertEquals("WAIT_RECEIVE",stageStatus(first));
        assertEquals(Integer.valueOf(409),assertThrows(ServiceException.class,() ->
                service.assertFirstReceiptAllowed(order,first)).getCode());
        StageExceptionService.Input approval=input();
        approval.requestId=number(pending,"requestId");
        approval.accepted=true;
        assertEquals(Integer.valueOf(403),assertThrows(ServiceException.class,() ->
                service.action(order,"approve-first-stage",approval)).getCode());
        login(DOWNSTREAM,"badge:flow:rework:approve");
        assertEquals(Integer.valueOf(403),assertThrows(ServiceException.class,() ->
                service.action(order,"approve-first-stage",approval)).getCode());
        login(UPSTREAM,"badge:flow:rework:approve");
        assertEquals(Integer.valueOf(403),assertThrows(ServiceException.class,() ->
                service.action(order,"approve-first-stage",approval)).getCode());

        login(APPROVER,"badge:flow:rework:approve");
        Map<?,?> approved=(Map<?,?>)service.action(order,"approve-first-stage",approval).get("firstStageRequest");
        assertEquals("APPROVED",approved.get("status"));
        assertEquals("IN_PROGRESS",stageStatus(first));
        service.assertFirstReceiptAllowed(order,first);
        assertEquals(Integer.valueOf(0),jdbc.queryForObject(
                "SELECT COUNT(*) FROM mes_packaging_qc_batch WHERE workorder_id=?",Integer.class,order));
        assertEquals(Integer.valueOf(0),jdbc.queryForObject(
                "SELECT COUNT(*) FROM mes_shipping_dispatch WHERE workorder_id=?",Integer.class,order));
    }

    @Test
    public void wrongOrderMovesSignedReceiptOnlyAfterTwoPeopleConfirm() {
        withDatabase(() -> {
            Fixture original=fixture("IN_PROGRESS","BLOCKED",false);
            Fixture destination=fixture("DONE","WAIT_RECEIVE",true);
            long delivery=receiveAndApprove(original,"BOX-WRONG",10);
            login(DOWNSTREAM,"badge:flow:receive");
            StageExceptionService.Input request=input();
            request.deliveryId=delivery;
            request.targetSerialNo=destination.serial;
            long correction=number(only(service.action(original.id,"request-correction",request),"corrections"),"correctionId");
            confirm(original.id,correction,UPSTREAM,"badge:flow:complete","UPSTREAM");
            assertEquals("IN_PROGRESS",stageStatus(original.target));
            assertEquals("WAIT_RECEIVE",stageStatus(destination.target));
            confirm(original.id,correction,DOWNSTREAM,"badge:flow:receive","DOWNSTREAM");
            assertEquals("WAIT_RECEIVE",stageStatus(original.target));
            assertEquals("IN_PROGRESS",stageStatus(destination.target));
            assertEquals("VOIDED",only(service.context(original.id),"signedDeliveries").get("status"));
            assertEquals(10L,number(only(service.context(destination.id),"signedDeliveries"),"quantity"));
        });
    }

    @Test public void bothReceiptsBlockAfterShortCorrectionUntilSupplementIsApproved() {
        withDatabase(()->{
            DataSourceTransactionManager manager=new DataSourceTransactionManager(jdbc.getDataSource());
            BadgeFlowActionService flow=new BadgeFlowActionService(jdbc,new BadgeOrderFlowService(
                new BadgeOrderFlowMapper(jdbc),null,manager,"",true),manager,true);
            ReflectionTestUtils.setField(flow,"stageExceptions",service);
            TransactionTemplate actions=(TransactionTemplate)ReflectionTestUtils.getField(flow,"tx");
            actions.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_NESTED);
            for(String kind:new String[]{"DELIVERY","EXCEPTION"}) {
                Fixture order=fixture("DONE","WAIT_RECEIVE",true);
                if("DELIVERY".equals(kind)) {
                    login(DOWNSTREAM,"badge:flow:receive");
                    flow.stageAction(order.target,BadgeFlowActionService.Action.RECEIVE_START,flowRequest(order));
                } else receiveAndApprove(order,"BOX-10",10);
                login(DOWNSTREAM,"badge:flow:receive");
                Map<?,?> signed=only(service.context(order.id),"signedDeliveries");
                assertEquals(kind,signed.get("kind"));
                assertEquals(Long.valueOf(10),service.exceptionReceiptQuantity(order.id,order.target,1));
                service.assertCompletionAllowed(order.id,order.target,1);
                StageExceptionService.Input correction=input();
                correction.deliveryId=number(signed,"deliveryId");
                correction.quantity=9L;
                correction.reference="BOX-09";
                long id=number(only(service.action(order.id,"request-correction",correction),"corrections"),"correctionId");
                confirm(order.id,id,UPSTREAM,"badge:flow:complete","UPSTREAM");
                assertThrows(ServiceException.class,()->service.assertCompletionAllowed(order.id,order.target,1));
                confirm(order.id,id,DOWNSTREAM,"badge:flow:receive","DOWNSTREAM");
                assertEquals(Long.valueOf(9),service.exceptionReceiptQuantity(order.id,order.target,1));
                assertEquals(null,service.exceptionReceiptQuantity(order.id,order.target,2));
                login(DOWNSTREAM,"badge:flow:complete");
                BadgeFlowActionRequest early=flowRequest(order);
                ServiceException shortfall=assertThrows(ServiceException.class,
                    ()->flow.stageAction(order.target,BadgeFlowActionService.Action.COMPLETE,early));
                assertTrue(shortfall.getMessage(),shortfall.getMessage().contains("还差 1 件"));
                assertEquals("IN_PROGRESS",stageStatus(order.target));
                receiveAndApprove(order,"BOX-01",1);
                assertEquals(Long.valueOf(10),service.exceptionReceiptQuantity(order.id,order.target,1));
                login(DOWNSTREAM,"badge:flow:complete");
                BadgeFlowActionRequest complete=flowRequest(order);
                flow.stageAction(order.target,BadgeFlowActionService.Action.COMPLETE,complete);
                assertEquals("DONE",stageStatus(order.target));
                long version=number(service.context(order.id),"flowVersion");
                flow.stageAction(order.target,BadgeFlowActionService.Action.COMPLETE,complete);
                assertEquals(version,number(service.context(order.id),"flowVersion"));
            }
        });
    }

    private BadgeFlowActionRequest flowRequest(Fixture order) {
        BadgeFlowActionRequest request=new BadgeFlowActionRequest();
        request.setOperationId(UUID.randomUUID().toString());
        request.setExpectedVersion(number(service.context(order.id),"flowVersion"));
        return request;
    }

    private long receiveAndApprove(Fixture order,String reference,long quantity) {
        login(DOWNSTREAM,"badge:flow:receive");
        StageExceptionService.Input receive=input();
        receive.stageId=order.target;
        receive.attemptNo=1;
        receive.quantity=quantity;
        receive.reference=reference;
        Map<?,?> receipt=rows(service.action(order.id,"exception-receive",receive),"exceptionReceipts").stream()
                .filter(row -> reference.equals(row.get("reference")) && "PENDING".equals(row.get("status"))).findFirst().get();
        assertEquals("IN_PROGRESS",stageStatus(order.target));
        assertThrows(ServiceException.class,() -> service.assertCompletionAllowed(order.id,order.target,1));
        long id=number(receipt,"receiptId");
        StageExceptionService.Input approve=input();
        approve.receiptId=id;
        approve.accepted=true;
        assertThrows(ServiceException.class,() -> service.action(order.id,"approve-exception",approve));
        login(UPSTREAM,"badge:flow:complete");
        service.action(order.id,"approve-exception",approve);
        return id;
    }

    private void confirm(long order,long id,long actor,String permission,String side) {
        login(actor,permission);
        StageExceptionService.Input input=input();
        input.correctionId=id;
        input.accepted=true;
        input.side=side;
        service.action(order,"confirm-correction",input);
    }

    private void withDatabase(Runnable test) {
        String url=System.getenv("FORGEFLOW_STAGE_EXCEPTION_TEST_URL");
        Assume.assumeTrue("Requires a disposable MySQL schema",url!=null);
        assertTrue(url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/forgeflow_test\\?.+"));
        DriverManagerDataSource data=new DriverManagerDataSource(url,System.getenv("FORGEFLOW_STAGE_EXCEPTION_TEST_USER"),
                System.getenv("FORGEFLOW_STAGE_EXCEPTION_TEST_PASSWORD"));
        jdbc=new JdbcTemplate(data);
        service=new StageExceptionService(jdbc);
        new TransactionTemplate(new DataSourceTransactionManager(data)).executeWithoutResult(transaction -> {
            transaction.setRollbackOnly();
            sourceWorkshop=insert("INSERT INTO md_workshop(workshop_code,workshop_name) VALUES ('FORGEFLOW-N002','刻模')");
            targetWorkshop=insert("INSERT INTO md_workshop(workshop_code,workshop_name) VALUES ('FORGEFLOW-N005','冲压品检')");
            jdbc.update("INSERT INTO badge_user_department(user_id,workshop_id) VALUES (?,?),(?,?),(?,?)",
                    UPSTREAM,sourceWorkshop,DOWNSTREAM,targetWorkshop,APPROVER,sourceWorkshop);
            test.run();
        });
    }

    private Fixture fixture(String firstStatus,String nextStatus,boolean nextIsCurrent) {
        String code="FLOW-"+UUID.randomUUID();
        long serial=880000000000L+Integer.toUnsignedLong(UUID.randomUUID().hashCode());
        long id=insert("INSERT INTO pro_workorder(workorder_code,workorder_name,order_source,product_id,product_code,product_name,"
                +"unit_of_measure,quantity,ancestors,serial_no) VALUES (?,?,'SELF',0,'FIXTURE','Fixture','EA',10,'0',?)",code,code,serial);
        long flow=insert("INSERT INTO badge_order_flow(workorder_id,flow_status,qr_payload,create_operation_id,created_by,created_at,updated_at)"
                +" VALUES (?,'ACTIVE','Fixture',UUID(),1,NOW(),NOW())",id);
        stage(id,flow,1,sourceWorkshop,"FORGEFLOW-N001","黑白稿","SKIPPED");
        long first=stage(id,flow,2,sourceWorkshop,"FORGEFLOW-N002","刻模",firstStatus);
        long next=stage(id,flow,3,targetWorkshop,"FORGEFLOW-N005","冲压品检",nextStatus);
        jdbc.update("UPDATE badge_order_flow SET current_stage_id=? WHERE flow_id=?",nextIsCurrent?next:first,flow);
        jdbc.update("INSERT INTO mes_stage_exception_trial(workorder_id) VALUES (?)",id);
        return new Fixture(id,serial,first,next);
    }

    private long stage(long order,long flow,int seq,long workshop,String code,String label,String status) {
        return insert("INSERT INTO badge_order_stage(workorder_id,flow_id,seq_no,workshop_id,workshop_code_snapshot,workshop_name_snapshot,"
                +"stage_status,updated_at) VALUES (?,?,?,?,?,?,?,NOW())",order,flow,seq,workshop,code,label,status);
    }

    private String stageStatus(long stage) {
        return jdbc.queryForObject("SELECT stage_status FROM badge_order_stage WHERE stage_id=?",String.class,stage);
    }

    private long insert(String sql,Object... args) {
        assertEquals(1,jdbc.update(sql,args));
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
    }

    private static StageExceptionService.Input input() {
        StageExceptionService.Input input=new StageExceptionService.Input();
        input.operationId=UUID.randomUUID().toString();
        input.reason="Synthetic verification";
        return input;
    }

    private static void login(long id,String permission) {
        SysUser user=new SysUser();
        user.setUserId(id);
        user.setUserName("exception-fixture");
        LoginUser principal=new LoginUser(id,1L,user,Collections.singleton(permission));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal,null,Collections.emptyList()));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<?,?>> rows(Map<String,Object> context,String key) {
        return (List<Map<?,?>>)context.get(key);
    }

    private static Map<?,?> only(Map<String,Object> context,String key) {
        List<Map<?,?>> rows=rows(context,key);
        assertEquals(1,rows.size());
        return rows.get(0);
    }

    private static long number(Map<?,?> row,String key) { return ((Number)row.get(key)).longValue(); }

    private static class Fixture {
        final long id,serial,source,target;
        Fixture(long id,long serial,long source,long target) {
            this.id=id;this.serial=serial;this.source=source;this.target=target;
        }
    }
}
