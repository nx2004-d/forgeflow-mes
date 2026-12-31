package com.forgeflow.mes.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import org.junit.After;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import com.forgeflow.mes.order.batch.BatchEvidenceStore;
import com.forgeflow.mes.order.coloring.v2.ColoringV2Service;
import com.forgeflow.mes.order.coloring.v2.QrPayloadParser;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import org.junit.Assume;
import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class PlatingTasksMysqlTest {
    private static final long OPERATOR = 810000001L;
    private static final long RECEIVER = 810000002L;
    private static final long UNASSIGNED = 810000003L;
    private static final long MANAGER = 810000004L;
    private JdbcTemplate jdbc;
    private PlatingService service;
    private PlatingRequestService requests;

    @Rule public TemporaryFolder photoRoot = new TemporaryFolder();

    @After
    public void clearLogin() {
        SecurityContextHolder.clearContext();
    }

    @Test
    public void findsPendingInspectionAndDirectHandoffOnTheSameReturnLine() {
        inFixture(this::verifyPendingTasks);
    }

    @Test
    public void mobileInspectionSendsOnlyQualifiedGoodsAndAppendsActualReceipts() throws Exception {
        inFixtureWithPhoto(Scenario.REPLATE);
    }

    @Test
    public void onlyExplicitSuperAdminOverrideCanSignOwnOrdinaryColoringReceipts() throws Exception {
        inFixtureWithPhoto(Scenario.ADMIN_OVERRIDE);
    }

    @Test
    public void coloringProgressExplainsTheLastTwoPiecesAfterPhotoUpload() throws Exception {
        inFixtureWithPhoto(Scenario.PARTIAL_INSPECTION);
    }

    @Test
    public void nativeQualityUsesOneCheckPerReturnPortionAndNeverDuplicatesOnRetry() throws Exception {
        inFixtureWithPhoto(Scenario.QUALITY);
    }

    @Test
    public void alloyReleaseRequiresThisAttemptAndCannotSkipTheNextDepartment() {
        inFixture(() -> {
            login(1,"*:*:*");
            String tag=UUID.randomUUID().toString().substring(0,8);
            long order=order("ROUTE-"+tag,710000000000L+Integer.toUnsignedLong(tag.hashCode()),12);
            long flow=flow(order);
            long alloy=stage(order,flow,1,workshop("FORGEFLOW-N025","合金胚子品检"),"FORGEFLOW-N025","合金胚子品检","DONE");
            long platingDepartment=workshop("FORGEFLOW-N008","电镀前");
            long plating=stage(order,flow,2,platingDepartment,"FORGEFLOW-N008","电镀前","IN_PROGRESS");
            long proof=stage(order,flow,3,workshop("FORGEFLOW-N009","电镀后"),"FORGEFLOW-N009","电镀后","BLOCKED");
            long packingDepartment=workshop("FORGEFLOW-N020","包装品检");
            long next=stage(order,flow,4,packingDepartment,"FORGEFLOW-N020","包装品检","BLOCKED");
            long end=stage(order,flow,5,workshop("FORGEFLOW-N021","出货"),"FORGEFLOW-N021","出货","BLOCKED");
            jdbc.update("UPDATE badge_order_flow SET current_stage_id=?,template_version='multi-v1' WHERE flow_id=?",plating,flow);
            jdbc.update("UPDATE badge_order_stage SET attempt_no=2 WHERE stage_id=?",alloy);
            jdbc.update("INSERT INTO mes_route_receipt(stage_id,attempt_no,sent,got,passed,status,operator_id)"
                    +" VALUES (?,1,12,12,12,'PASS',1)",alloy);
            assertTrue(PlatingMobileQueries.inputs(jdbc,order).isEmpty());
            jdbc.update("INSERT INTO mes_route_receipt(stage_id,attempt_no,sent,got,passed,status,operator_id)"
                    +" VALUES (?,2,12,12,12,'PASS',1)",alloy);
            assertEquals(12,number(PlatingMobileQueries.inputs(jdbc,order).get(0).get("quantity")));
            PlatingService.RouteConfirmationInput route=new PlatingService.RouteConfirmationInput();
            route.note="合金回厂";
            route.operationId=UUID.randomUUID().toString();
            route.nextStageId=end;
            rejected(409,()->service.confirmRoute(plating,route));
            route.nextStageId=proof;
            rejected(409,()->service.confirmRoute(plating,route));
            assertEquals(next,number(PlatingService.confirmedNextStage(jdbc,plating,1,false).get("nextStageId")));
            service.enableMobile(new PlatingMobileService(jdbc,null,null));
            ReflectionTestUtils.invokeMethod(service,"ensurePlatingRoute",plating);
            assertEquals(next,number(PlatingService.confirmedNextStage(jdbc,plating,1,true).get("nextStageId")));
            jdbc.update("UPDATE badge_order_flow SET flow_status='ON_HOLD' WHERE flow_id=?",flow);
            assertTrue(PlatingMobileQueries.inputs(jdbc,order).isEmpty());
            rejected(409,()->PlatingService.confirmedNextStage(jdbc,plating,1,true));
            jdbc.update("UPDATE badge_order_flow SET flow_status='ACTIVE' WHERE flow_id=?",flow);
            staff(tag,packingDepartment,platingDepartment);
            long receipt=inspectedDozen(tag,order,plating);
            assignQualified(order,receipt,12,false,"FORGEFLOW-N020");
            assertEquals("BLOCKED",jdbc.queryForObject("SELECT stage_status FROM badge_order_stage WHERE stage_id=?",String.class,proof));
            signDozen();
            assertEquals("DONE",jdbc.queryForObject("SELECT stage_status FROM badge_order_stage WHERE stage_id=?",String.class,proof));
            assertEquals(next,(long)jdbc.queryForObject("SELECT current_stage_id FROM badge_order_flow WHERE flow_id=?",Long.class,flow));
        });
    }

    private long inspectedDozen(String tag,long order,long plating) {
        long dispatch=insert("INSERT INTO mes_plating_dispatch(dispatch_no,stage_key,supplier_name,sent_at,status,created_by,operation_id)"
                +" VALUES (?,'BEFORE','Sup',NOW(),'RETURNING',?,UUID())","LOT-"+tag,MANAGER);
        long sent=dispatchLine(dispatch,order,plating,12,"A");
        long receipt=insert("INSERT INTO mes_plating_return(dispatch_id,received_at,created_by,operation_id)"
                +" VALUES (?,NOW(),?,UUID())",dispatch,MANAGER);
        long lot=returnLine(receipt,sent,12);
        insert("INSERT INTO mes_plating_inspection(return_line_id,quantity,qualified_quantity,replate_quantity,"
                +"defect_quantity,remark,inspected_at,created_by,operation_id,created_at) VALUES (?,12,12,0,0,'',NOW(),?,UUID(),NOW())",
                lot,MANAGER);
        return receipt;
    }

    private void signDozen() {
        login(RECEIVER,"badge:flow:receive");
        Map<String,Object> hand=rows(service.assignedReceipts()).get(0);
        PlatingService.ConfirmHandoffLineInput line=new PlatingService.ConfirmHandoffLineInput();
        line.handoffLineId=number(hand.get("handoffLineId"));
        line.receivedQuantity=12L;
        PlatingService.ConfirmHandoffInput confirm=new PlatingService.ConfirmHandoffInput();
        confirm.lines=Collections.singletonList(line);
        confirm.operationId=UUID.randomUUID().toString();
        long id=number(hand.get("handoffId"));
        login(1,"*:*:*");
        rejected(403,()->service.confirmHandoff(id,confirm));
        login(RECEIVER,"badge:flow:receive");
        service.confirmHandoff(id,confirm);
    }

    @Test
    public void unassignedPrintArrivalRequiresNamedReceiptWithoutCreatingPrintingWork() {
        inFixture(() -> {
            login(1,"*:*:*");
            String tag=UUID.randomUUID().toString().substring(0,8);
            long order=order("PRINT-"+tag,710000000000L+Integer.toUnsignedLong(tag.hashCode()),12);
            long flow=flow(order);
            long alloy=stage(order,flow,1,workshop("FORGEFLOW-N025","合金胚子品检"),"FORGEFLOW-N025","合金胚子品检","DONE");
            jdbc.update("INSERT INTO mes_route_receipt(stage_id,attempt_no,sent,got,passed,status,operator_id)"
                    +" VALUES (?,1,12,12,12,'PASS',1)",alloy);
            long source=workshop("FORGEFLOW-N008","电镀前");
            long plating=stage(order,flow,2,source,"FORGEFLOW-N008","电镀前","IN_PROGRESS");
            stage(order,flow,3,workshop("FORGEFLOW-N009","电镀后"),"FORGEFLOW-N009","电镀后","BLOCKED");
            long target=workshop("FORGEFLOW-N015","印刷样品");
            long sample=stage(order,flow,4,target,"FORGEFLOW-N015","印刷样品","BLOCKED");
            jdbc.update("UPDATE badge_order_flow SET current_stage_id=?,template_version='multi-v1' WHERE flow_id=?",plating,flow);
            staff(tag,target,source);
            service.enableMobile(new PlatingMobileService(jdbc,null,null));
            ReflectionTestUtils.invokeMethod(service,"ensurePlatingRoute",plating);
            assertEquals(sample,number(PlatingService.confirmedNextStage(jdbc,plating,1,false).get("nextStageId")));
            jdbc.update("UPDATE badge_order_flow SET template_version='v1' WHERE flow_id=?",flow);
            rejected(409,()->PlatingService.confirmedNextStage(jdbc,plating,1,false));
            rejected(409,()->PlatingService.confirmedNextStage(jdbc,plating,1,true));
            jdbc.update("UPDATE badge_order_flow SET template_version='multi-v1' WHERE flow_id=?",flow);
            Map<String,Object> next=PlatingService.confirmedNextStage(jdbc,plating,1,true);
            assertEquals(sample,number(next.get("nextStageId")));
            assertEquals(RECEIVER,number(PlatingService.receivers(jdbc,next).get(0).get("userId")));
            assignQualified(order,inspectedDozen(tag,order,plating),12,false,"FORGEFLOW-N015");
            assertEquals(0,(int)jdbc.queryForObject("SELECT COUNT(*) FROM mes_print_assignment WHERE workorder_id=?",Integer.class,order));

            String assign="INSERT INTO mes_print_assignment(record_key,workorder_id,person_id,design_no) VALUES (SHA2(UUID(),256),?,?,'FIXTURE')";
            long person=insert("INSERT INTO mes_print_person(person_name,active) VALUES (?,0)","fixture-"+tag);
            jdbc.update(assign,order,person);
            rejected(409,()->PlatingService.confirmedNextStage(jdbc,plating,1,true));
            jdbc.update("UPDATE mes_print_person SET active=1 WHERE person_id=?",person);
            assertEquals(RECEIVER,number(PlatingService.confirmedNextStage(jdbc,plating,1,true).get("nextReceiverId")));
            jdbc.update(assign,order,insert("INSERT INTO mes_print_person(person_name) VALUES (?)","another-"+tag));
            rejected(409,()->PlatingService.confirmedNextStage(jdbc,plating,1,true));
            signDozen();
            assertEquals(sample,(long)jdbc.queryForObject("SELECT current_stage_id FROM badge_order_flow WHERE flow_id=?",Long.class,flow));
            assertEquals(RECEIVER,(long)jdbc.queryForObject("SELECT received_by FROM badge_order_stage WHERE stage_id=?",Long.class,sample));
        });
    }

    @Test
    public void standardAndMobileHandoffsRequireTheSelectedReceiverEvenWithinOneDepartment() {
        for(boolean mobile:new boolean[]{false,true}) inFixture(()->{
            if(mobile)service.enableMobile(new PlatingMobileService(jdbc,null,null));
            Map<String,Object> task=readyHandoff(false,false);
            long receipt=number(task.get("returnId"));
            assertEquals(2,((List<?>)onlyLine(task).get("receivers")).size());
            PlatingService.HandoffInput input=handoffInput(task);
            input.nextReceiverId=null;
            rejected(400,()->service.createHandoff(receipt,input));
            input.nextReceiverId=UNASSIGNED;
            rejected(409,()->service.createHandoff(receipt,input));
            input.nextReceiverId=RECEIVER;
            Map<String,Object> sent=service.createHandoff(receipt,input);
            long handoff=number(sent.get("handoffId"));
            assertEquals(RECEIVER,number(sent.get("nextReceiverId")));
            assertEquals(handoff,number(service.createHandoff(receipt,input).get("handoffId")));
            input.nextReceiverId=OPERATOR;
            rejected(409,()->service.createHandoff(receipt,input));

            PlatingService.ConfirmHandoffLineInput line=new PlatingService.ConfirmHandoffLineInput();
            line.handoffLineId=number(onlyLine(sent).get("handoffLineId"));
            line.receivedQuantity=12L;
            PlatingService.ConfirmHandoffInput confirm=new PlatingService.ConfirmHandoffInput();
            confirm.lines=Collections.singletonList(line);
            confirm.operationId=UUID.randomUUID().toString();
            login(OPERATOR,"badge:flow:receive");
            assertTrue(rows(service.assignedReceipts()).isEmpty());
            assertTrue(rows(service.coloringReceipts()).isEmpty());
            rejected(403,()->service.confirmHandoff(handoff,confirm));
            login(RECEIVER,"badge:flow:receive");
            assertEquals(handoff,number(rows(service.assignedReceipts()).get(0).get("handoffId")));
            assertEquals(handoff,number(rows(service.coloringReceipts()).get(0).get("handoffId")));
            assertEquals("CONFIRMED",service.confirmHandoff(handoff,confirm).get("status"));
            assertEquals("CONFIRMED",service.confirmHandoff(handoff,confirm).get("status"));
            confirm.operationId=UUID.randomUUID().toString();
            rejected(409,()->service.confirmHandoff(handoff,confirm));
            assertTrue(rows(service.assignedReceipts()).isEmpty());
            assertEquals(RECEIVER,(long)jdbc.queryForObject("SELECT received_by FROM badge_order_stage WHERE stage_id=?",
                    Long.class,sent.get("nextStageId")));
        });
    }

    private void workshopEnabled(long stage,boolean enabled) {
        assertEquals(1,jdbc.update("UPDATE md_workshop SET enable_flag=? WHERE workshop_id="
                +"(SELECT workshop_id FROM badge_order_stage WHERE stage_id=?)",enabled?"Y":"N",stage));
    }

    @Test
    public void disabledDestinationBlocksQueuesAndBothFreshAndReplayedConfirmations() {
        for(boolean arrival:new boolean[]{false,true}) inFixture(()->{
            Map<String,Object> task=readyHandoff(false,arrival);
            Map<String,Object> sent=service.createHandoff(number(task.get("returnId")),handoffInput(task));
            long target=number(sent.get("nextStageId")),handoff=number(sent.get("handoffId"));
            PlatingService.ConfirmHandoffLineInput line=new PlatingService.ConfirmHandoffLineInput();
            line.handoffLineId=number(onlyLine(sent).get("handoffLineId"));
            line.receivedQuantity=12L;
            PlatingService.ConfirmHandoffInput input=new PlatingService.ConfirmHandoffInput();
            input.operationId=UUID.randomUUID().toString();
            input.lines=Collections.singletonList(line);
            PlatingController controller=new PlatingController(service,null,requests);
            Runnable confirm=()->controller.confirm(handoff,input.operationId,input);
            login(RECEIVER,"badge:flow:receive");
            assertEquals(1,rows(service.assignedReceipts()).size());
            workshopEnabled(target,false);
            assertTrue(rows(service.assignedReceipts()).isEmpty());
            assertTrue(rows(service.coloringReceipts()).isEmpty());
            rejected(403,confirm);
            assertEquals(0L,(long)jdbc.queryForObject("SELECT received_quantity FROM mes_plating_handoff_line WHERE handoff_line_id=?",
                    Long.class,line.handoffLineId));
            workshopEnabled(target,true);
            confirm.run();
            confirm.run();
            workshopEnabled(target,false);
            rejected(403,confirm);
            workshopEnabled(target,true);
            login(RECEIVER,"mes:pro:workorder:list");
            rejected(403,confirm);
            login(RECEIVER,"badge:flow:receive");
            jdbc.update("DELETE FROM badge_user_department WHERE user_id=? AND workshop_id="
                    +"(SELECT workshop_id FROM badge_order_stage WHERE stage_id=?)",RECEIVER,target);
            rejected(403,confirm);
            assertEquals(12L,(long)jdbc.queryForObject("SELECT received_quantity FROM mes_plating_handoff_line"
                    +" WHERE handoff_line_id=? AND received_by=?",Long.class,line.handoffLineId,RECEIVER));
        });
    }

    @Test
    public void disabledSourcePreventsThePlatingOperatorFromReplayingAnOutgoingHandoff() {
        inFixture(()->{
            Map<String,Object> task=readyHandoff(false,false);
            long source=number(onlyLine(task).get("stageId")),id=number(task.get("returnId"));
            login(MANAGER,"mes:plating:work");
            PlatingController controller=new PlatingController(service,null,requests);
            PlatingService.HandoffInput input=handoffInput(task);
            Runnable submit=()->controller.handoff(id,input.operationId,input);
            submit.run();
            submit.run();
            workshopEnabled(source,false);
            rejected(403,submit);
            assertEquals(1,(int)jdbc.queryForObject("SELECT COUNT(*) FROM mes_plating_handoff WHERE return_id=?",Integer.class,id));
        });
    }

    @Test
    public void disabledCoatingDestinationPreventsReceiptLookupAndReplay() {
        inFixture(()->{
            Map<String,Object> task=readyHandoff(false,true);
            long lot=number(onlyLine(task).get("returnLineId"));
            long target=jdbc.queryForObject("SELECT target_stage_id FROM mes_coat_route WHERE source_stage_id=?",
                    Long.class,onlyLine(task).get("stageId"));
            CoatingService coating=new CoatingService(jdbc);
            CoatingController controller=new CoatingController(coating,requests);
            String operation=UUID.randomUUID().toString();
            Runnable receive=()->{
                CoatingService.Input input=arrivalInput();
                input.operationId=operation;
                controller.write(lot,"exception-receive",operation,input);
            };
            login(RECEIVER,"badge:flow:receive");
            assertEquals("MATCH",coating.lookup("R-"+lot,true).get("status"));
            receive.run();
            receive.run();
            workshopEnabled(target,false);
            assertEquals("MISSING",coating.lookup("R-"+lot,true).get("status"));
            rejected(403,()->coating.arrivalLot(lot));
            rejected(403,()->coating.exceptionReceive(lot,arrivalInput()));
            rejected(403,receive);
            assertEquals(1,(int)jdbc.queryForObject("SELECT COUNT(*) FROM mes_coat_receipt WHERE return_line_id=?",Integer.class,lot));
        });
    }

    @Test
    public void legacyClientKeepsOnlyAnExistingUniquePrintingAssignment() {
        inFixture(()->{
            Map<String,Object> task=readyHandoff(true,false);
            assertEquals(1,((List<?>)onlyLine(task).get("receivers")).size());
            PlatingService.HandoffInput input=handoffInput(task);
            long receipt=number(task.get("returnId"));
            input.nextReceiverId=OPERATOR;
            rejected(409,()->service.createHandoff(receipt,input));
            input.nextReceiverId=null;
            assertEquals(RECEIVER,number(service.createHandoff(receipt,input).get("nextReceiverId")));
            signDozen();
        });
    }

    @Test
    public void receiptCandidatesMustHaveAccessToTheDestinationWorkbench() {
        inFixture(()->{
            Map<String,Object> task=readyHandoff(false,false);
            long stage=number(onlyLine(task).get("stageId"));
            Map<String,Object> next=PlatingService.confirmedNextStage(jdbc,stage,1,false);
            assertEquals(2,PlatingService.receivers(jdbc,next).size());
            long restricted=insert("INSERT INTO sys_role(role_name,role_key,role_sort,status) VALUES ('合成专岗','shipping_operator',1,'0')");
            jdbc.update("INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?)",OPERATOR,restricted);
            assertEquals(1,PlatingService.receivers(jdbc,next).size());
            PlatingService.HandoffInput blocked=handoffInput(task);
            blocked.nextReceiverId=OPERATOR;
            rejected(409,()->service.createHandoff(number(task.get("returnId")),blocked));

            jdbc.update("UPDATE sys_role SET role_key='packaging_qc_operator' WHERE role_id=?",restricted);
            assertEquals(2,PlatingService.receivers(jdbc,next).size());
            jdbc.update("UPDATE sys_role SET role_key='coloring_operator' WHERE role_id=?",restricted);
            assertEquals(1,PlatingService.receivers(jdbc,next).size());
            long menu=insert("INSERT INTO sys_menu(menu_name,perms,menu_type) VALUES ('合成上色','mes:coloring:work','F')");
            jdbc.update("INSERT INTO sys_role_menu(role_id,menu_id) VALUES (?,?)",restricted,menu);
            assertEquals(2,PlatingService.receivers(jdbc,next).size());
            next.put("nextStageCode","FORGEFLOW-N020");
            assertEquals(1,PlatingService.receivers(jdbc,next).size());
        });
    }

    @Test
    public void legacyCoatingPilotReservesNamedQuantityAndLinksOnlyTheOriginalRecipient() {
        for(boolean early:new boolean[]{false,true}) inFixture(()->{
            Map<String,Object> task=readyHandoff(false,true);
            long lot=number(onlyLine(task).get("returnLineId"));
            jdbc.update("UPDATE mes_coat_route SET arrival_only=0 WHERE source_stage_id=?",onlyLine(task).get("stageId"));
            CoatingService coating=new CoatingService(jdbc);
            CoatingService.Input input=arrivalInput();
            input.checkResult="SKIP";
            if(early) {
                login(RECEIVER,"badge:flow:receive");
                coating.receive(lot,input);
                login(MANAGER,"mes:plating:manage");
            }
            Map<String,Object> sent=service.createHandoff(number(task.get("returnId")),handoffInput(task));
            long line=number(onlyLine(sent).get("handoffLineId"));
            if(!early) {
                login(OPERATOR,"badge:flow:receive");
                assertEquals(0L,number(coating.lot(lot).get("receivableQuantity")));
                rejected(403,()->coating.receive(lot,input));
                input.handoffLineId=line;
                rejected(403,()->coating.receive(lot,input));
                login(RECEIVER,"badge:flow:receive");
                assertEquals(12L,number(coating.lot(lot).get("receivableQuantity")));
                coating.receive(lot,input);
            }
            assertEquals(RECEIVER,(long)jdbc.queryForObject("SELECT received_by FROM mes_plating_handoff_line WHERE handoff_line_id=?",Long.class,line));
            assertEquals(12L,(long)jdbc.queryForObject("SELECT SUM(a.quantity) FROM mes_coat_allocation a JOIN mes_coat_receipt q ON q.receipt_id=a.receipt_id"
                    +" WHERE a.handoff_line_id=? AND q.return_line_id=? AND q.actor_id=?",Long.class,line,lot,RECEIVER));
            assertEquals(RECEIVER,(long)jdbc.queryForObject("SELECT received_by FROM badge_order_stage WHERE stage_id=?",
                    Long.class,sent.get("nextStageId")));
        });
    }

    @Test
    public void lateNamedHandoffCannotTakeAnotherPersonsRecordedReceipt() {
        for(boolean arrival:new boolean[]{false,true}) inFixture(()->{
            Map<String,Object> task=readyHandoff(false,true);
            long lot=number(onlyLine(task).get("returnLineId"));
            CoatingService coating=new CoatingService(jdbc);
            login(OPERATOR,"badge:flow:receive");
            if(arrival) coating.exceptionReceive(lot,arrivalInput());
            else {
                jdbc.update("UPDATE mes_coat_route SET arrival_only=0 WHERE source_stage_id=?",onlyLine(task).get("stageId"));
                CoatingService.Input input=arrivalInput();
                input.checkResult="SKIP";
                coating.receive(lot,input);
            }
            login(MANAGER,"mes:plating:manage");
            rejected(409,()->service.createHandoff(number(task.get("returnId")),handoffInput(task)));
            assertEquals(0L,(long)jdbc.queryForObject("SELECT COUNT(*) FROM mes_coat_allocation a JOIN mes_coat_receipt q ON q.receipt_id=a.receipt_id"
                    +" WHERE q.return_line_id=?",Long.class,lot));
        });
    }

    @Test
    public void unlinkedPartialReceiptCannotCoverTwoOtherNamedRecipients() {
        for(boolean arrival:new boolean[]{false,true}) inFixture(()->{
            Map<String,Object> task=readyHandoff(false,true);
            long lot=number(onlyLine(task).get("returnLineId"));
            jdbc.update("INSERT INTO sys_user(user_id,user_name,nick_name) VALUES (?,?,'第三名签收员')",UNASSIGNED,"third-"+lot);
            jdbc.update("INSERT INTO sys_user_role(user_id,role_id) SELECT ?,role_id FROM sys_user_role WHERE user_id=?",UNASSIGNED,RECEIVER);
            jdbc.update("INSERT INTO badge_user_department(user_id,workshop_id) SELECT ?,workshop_id FROM badge_user_department WHERE user_id=?",UNASSIGNED,RECEIVER);
            CoatingService coating=new CoatingService(jdbc);
            login(RECEIVER,"badge:flow:receive");
            CoatingService.Input input=arrivalInput();
            input.quantity=6L;
            if(arrival) coating.exceptionReceive(lot,input);
            else {
                jdbc.update("UPDATE mes_coat_route SET arrival_only=0 WHERE source_stage_id=?",onlyLine(task).get("stageId"));
                input.checkResult="PENDING";
                coating.receive(lot,input);
            }
            login(MANAGER,"mes:plating:manage");
            handoffPortion(task,OPERATOR,6);
            rejected(409,()->handoffPortion(task,UNASSIGNED,6));
        });
    }

    @Test
    public void partialReceiptsOffsetOnlyTheirOwnReservationAndStillRequireIndependentApproval() {
        inFixture(()->{
            Map<String,Object> task=readyHandoff(false,true);
            long lot=number(onlyLine(task).get("returnLineId"));
            CoatingService coating=new CoatingService(jdbc);
            login(RECEIVER,"badge:flow:receive");
            CoatingService.Input first=arrivalInput();
            first.quantity=6L;
            coating.exceptionReceive(lot,first);
            login(MANAGER,"mes:plating:manage");
            long otherLine=handoffPortion(task,OPERATOR,6);
            long firstLine=handoffPortion(task,RECEIVER,6);
            login(RECEIVER,"badge:flow:receive");
            assertEquals(0L,number(coating.arrivalLot(lot).get("receivableQuantity")));
            login(OPERATOR,"badge:flow:receive");
            assertEquals(6L,number(coating.arrivalLot(lot).get("receivableQuantity")));
            CoatingService.Input second=arrivalInput();
            second.quantity=6L;
            coating.exceptionReceive(lot,second);
            assertEquals(0L,(long)jdbc.queryForObject("SELECT COUNT(*) FROM mes_coat_allocation a JOIN mes_coat_receipt q ON q.receipt_id=a.receipt_id"
                    +" WHERE q.return_line_id=?",Long.class,lot));
            login(MANAGER,"mes:coating:reconcile");
            for(long person:new long[]{RECEIVER,OPERATOR}){
                CoatingService.Input review=arrivalInput();
                review.quantity=6L;
                review.receiptId=jdbc.queryForObject("SELECT receipt_id FROM mes_coat_receipt WHERE return_line_id=? AND actor_id=?",Long.class,lot,person);
                review.handoffLineId=person==RECEIVER?firstLine:otherLine;
                review.evidenceRef="H-"+review.handoffLineId;
                review.basis="核对实收人与包件";
                coating.reconcileArrival(lot,review);
                assertEquals(person,(long)jdbc.queryForObject("SELECT received_by FROM mes_plating_handoff_line WHERE handoff_line_id=?",Long.class,review.handoffLineId));
            }
            assertEquals(12L,(long)jdbc.queryForObject("SELECT SUM(a.quantity) FROM mes_coat_allocation a JOIN mes_coat_receipt q ON q.receipt_id=a.receipt_id"
                    +" WHERE q.return_line_id=?",Long.class,lot));
        });
    }

    @Test
    public void unequalReservationsOnlyOffsetUnlinkedReceiptsOnTheSameReturnLine() {
        inFixture(()->{
            Map<String,Object> task=readyHandoff(false,true);
            long first=number(onlyLine(task).get("returnLineId"));
            Map<String,Object> sent=jdbc.queryForMap("SELECT d.dispatch_id,d.dispatch_line_id,d.workorder_id FROM mes_plating_return_line r"
                    +" JOIN mes_plating_dispatch_line d ON d.dispatch_line_id=r.dispatch_line_id WHERE r.return_line_id=?",first);
            // One 17-piece shipment came back as 12 and 5. An early receipt on the second line cannot free the first.
            jdbc.update("UPDATE pro_workorder SET quantity=17 WHERE workorder_id=?",sent.get("workorder_id"));
            jdbc.update("UPDATE mes_plating_dispatch_line SET sent_quantity=17 WHERE dispatch_line_id=?",sent.get("dispatch_line_id"));
            long returned=insert("INSERT INTO mes_plating_return(dispatch_id,received_at,created_by,operation_id)"
                    +" VALUES (?,NOW(),?,UUID())",sent.get("dispatch_id"),MANAGER);
            long second=returnLine(returned,number(sent.get("dispatch_line_id")),5);
            long ownLine=handoffPortion(task,RECEIVER,4);
            handoffPortion(task,OPERATOR,8);
            CoatingService coating=new CoatingService(jdbc);
            login(OPERATOR,"badge:flow:receive");
            CoatingService.Input receipt=arrivalInput();
            receipt.quantity=5L;
            coating.exceptionReceive(second,receipt);
            receipt=arrivalInput();
            receipt.quantity=3L;
            coating.exceptionReceive(first,receipt);
            login(RECEIVER,"badge:flow:receive");
            assertEquals(4L,number(coating.arrivalLot(first).get("receivableQuantity")));
            assertEquals(0L,number(coating.arrivalLot(second).get("receivableQuantity")));
            CoatingService.Input mine=arrivalInput();
            mine.quantity=5L;
            rejected(403,()->coating.exceptionReceive(first,mine));
            mine.quantity=4L;
            coating.exceptionReceive(first,mine);
            login(OPERATOR,"badge:flow:receive");
            assertEquals(5L,number(coating.arrivalLot(first).get("receivableQuantity")));
            login(MANAGER,"mes:coating:reconcile");
            CoatingService.Input review=arrivalInput();
            review.receiptId=jdbc.queryForObject("SELECT receipt_id FROM mes_coat_receipt WHERE return_line_id=?",Long.class,second);
            review.quantity=4L;
            review.handoffLineId=ownLine;
            review.evidenceRef="H-"+ownLine;
            review.basis="核对包件和批次";
            rejected(409,()->coating.reconcileArrival(second,review));
            assertEquals(0L,(long)jdbc.queryForObject("SELECT COUNT(*) FROM mes_coat_allocation WHERE handoff_line_id=?",Long.class,ownLine));
            assertEquals(7L,(long)jdbc.queryForObject("SELECT SUM(quantity) FROM mes_coat_receipt WHERE return_line_id=?",Long.class,first));
            assertEquals(5L,(long)jdbc.queryForObject("SELECT SUM(quantity) FROM mes_coat_receipt WHERE return_line_id=?",Long.class,second));
        });
    }

    private long handoffPortion(Map<String,Object> task,long receiver,long quantity) {
        PlatingService.HandoffInput input=handoffInput(task);
        input.nextReceiverId=receiver;
        input.lines.get(0).quantity=quantity;
        Map<String,Object> sent=service.createHandoff(number(task.get("returnId")),input);
        return number(onlyLine(sent).get("handoffLineId"));
    }

    @Test
    public void exceptionReceiptCannotConsumeAnotherOperatorsAssignedQuantity() {
        inFixture(()->{
            Map<String,Object> task=readyHandoff(false,true);
            long lot=number(onlyLine(task).get("returnLineId"));
            Map<String,Object> sent=service.createHandoff(number(task.get("returnId")),handoffInput(task));
            CoatingService coating=new CoatingService(jdbc);
            CoatingService.Input arrival=arrivalInput();
            login(OPERATOR,"badge:flow:receive");
            assertEquals(0L,number(coating.arrivalLot(lot).get("receivableQuantity")));
            rejected(403,()->coating.exceptionReceive(lot,arrival));
            arrival.handoffLineId=number(onlyLine(sent).get("handoffLineId"));
            rejected(403,()->coating.exceptionReceive(lot,arrival));
            login(RECEIVER,"badge:flow:receive");
            assertEquals(12L,number(coating.arrivalLot(lot).get("receivableQuantity")));
            coating.exceptionReceive(lot,arrival);
            assertEquals(1,(int)jdbc.queryForObject("SELECT COUNT(*) FROM mes_coat_receipt WHERE return_line_id=? AND actor_id=?",
                    Integer.class,lot,RECEIVER));
            assertTrue(rows(service.assignedReceipts()).isEmpty());
        });
    }

    @Test
    public void originalExceptionReceiverAndUpstreamReviewerRemainDistinctOnLateNamedHandoff() {
        inFixture(()->{
            Map<String,Object> task=readyHandoff(false,true);
            long lot=number(onlyLine(task).get("returnLineId"));
            CoatingService coating=new CoatingService(jdbc);
            login(RECEIVER,"badge:flow:receive");
            coating.exceptionReceive(lot,arrivalInput());
            login(MANAGER,"mes:plating:manage");
            Map<String,Object> sent=service.createHandoff(number(task.get("returnId")),handoffInput(task));
            CoatingService.Input review=arrivalInput();
            review.receiptId=jdbc.queryForObject("SELECT receipt_id FROM mes_coat_receipt WHERE return_line_id=?",Long.class,lot);
            review.handoffLineId=number(onlyLine(sent).get("handoffLineId"));
            review.evidenceRef="H-"+review.handoffLineId;
            review.basis="核对原回执和实物";
            jdbc.update("INSERT INTO badge_user_department(user_id,workshop_id) SELECT ?,workshop_id FROM badge_order_stage WHERE stage_id=?",
                    RECEIVER,onlyLine(task).get("stageId"));
            login(RECEIVER,"mes:coating:reconcile");
            rejected(403,()->coating.reconcileArrival(lot,review));
            login(MANAGER,"mes:coating:reconcile");
            coating.reconcileArrival(lot,review);
            rejected(409,()->coating.reconcileArrival(lot,review));
            assertEquals(RECEIVER,(long)jdbc.queryForObject("SELECT received_by FROM mes_plating_handoff_line WHERE handoff_line_id=?",
                    Long.class,review.handoffLineId));
            assertEquals(12L,(long)jdbc.queryForObject("SELECT SUM(quantity) FROM mes_coat_allocation WHERE receipt_id=?",Long.class,review.receiptId));
        });
    }

    private static CoatingService.Input arrivalInput() {
        CoatingService.Input input=new CoatingService.Input();
        input.operationId=UUID.randomUUID().toString();
        input.actualAt="2026-12-11T10:01:00";
        input.quantity=12L;
        input.location="合成上色工位";
        return input;
    }

    private Map<String,Object> readyHandoff(boolean print,boolean arrival) {
        login(MANAGER,"mes:plating:manage");
        String tag=UUID.randomUUID().toString().substring(0,8);
        long serial=710000000000L+Integer.toUnsignedLong(tag.hashCode());
        long order=order("ASSIGN-"+tag,serial,12);
        long flow=flow(order);
        long source=workshop("FORGEFLOW-N008","电镀前");
        long plating=stage(order,flow,1,source,"FORGEFLOW-N008","电镀前","IN_PROGRESS");
        String code=print?"FORGEFLOW-N016":"FORGEFLOW-N011",name=print?"印刷":"上色";
        long target=workshop(code,name);
        long next=stage(order,flow,2,target,code,name,"BLOCKED");
        jdbc.update("UPDATE badge_order_flow SET current_stage_id=?,template_version='v1' WHERE flow_id=?",plating,flow);
        jdbc.update("INSERT INTO mes_plating_route_confirmation(stage_id,next_stage_id,actor_id,note) VALUES (?,?,?,'测试')",plating,next,MANAGER);
        staff(tag,target,source);
        jdbc.update("INSERT INTO sys_user(user_id,user_name,nick_name) VALUES (?,?,'同岗签收员')",OPERATOR,"peer-"+tag);
        jdbc.update("INSERT INTO sys_user_role(user_id,role_id) SELECT ?,role_id FROM sys_user_role WHERE user_id=?",OPERATOR,RECEIVER);
        jdbc.update("INSERT INTO badge_user_department(user_id,workshop_id) VALUES (?,?)",OPERATOR,target);
        if(print) {
            long person=insert("INSERT INTO mes_print_person(person_name,active) VALUES (?,1)","fixture-"+tag);
            jdbc.update("INSERT INTO mes_print_assignment(record_key,workorder_id,person_id,design_no) VALUES (SHA2(UUID(),256),?,?,'FIXTURE')",order,person);
        }
        if(arrival)jdbc.update("INSERT INTO mes_coat_route(source_stage_id,target_stage_id,check_mode,actor_id,basis,arrival_only)"
                +" VALUES (?,?,'OPTIONAL',?,'测试',1)",plating,next,MANAGER);
        inspectedDozen(tag,order,plating);
        return onlyRow("HANDOFF",String.valueOf(serial));
    }

    private static PlatingService.HandoffInput handoffInput(Map<String,Object> task) {
        PlatingService.HandoffLineInput line=new PlatingService.HandoffLineInput();
        line.inspectionId=number(onlyLine(task).get("inspectionId"));
        line.quantity=12L;
        PlatingService.HandoffInput input=new PlatingService.HandoffInput();
        input.operationId=UUID.randomUUID().toString();
        input.handoffAt="2026-12-11T10:01:00";
        input.lines=Collections.singletonList(line);
        input.nextReceiverId=RECEIVER;
        return input;
    }

    private enum Scenario { REPLATE, ADMIN_OVERRIDE, PARTIAL_INSPECTION, QUALITY }

    private void inFixtureWithPhoto(Scenario scenario) throws Exception {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(40,40,BufferedImage.TYPE_INT_RGB),"png",data);
        MockMultipartFile image = new MockMultipartFile("file","proof.png","image/png",data.toByteArray());
        inFixture(() -> verifyMobileBatches(image,scenario));
    }

    private void inFixture(Runnable test) {
        String url = System.getenv("FORGEFLOW_PLATING_TASK_TEST_URL");
        Assume.assumeTrue("Requires disposable loopback MySQL with the clean-install schema",url != null);
        assertTrue("Only a loopback forgeflow_test schema is allowed",
                url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/forgeflow_test\\?.+"));
        DriverManagerDataSource dataSource = new DriverManagerDataSource(url,
                System.getenv("FORGEFLOW_PLATING_TASK_TEST_USER"),System.getenv("FORGEFLOW_PLATING_TASK_TEST_PASSWORD"));
        DataSourceTransactionManager manager = new DataSourceTransactionManager(dataSource);
        jdbc = new JdbcTemplate(dataSource);
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        service = new PlatingService(jdbc,manager,null,null,mapper,new CoatingService(jdbc));
        requests = new PlatingRequestService(jdbc,mapper,manager);
        new TransactionTemplate(manager).executeWithoutResult(transaction -> {
            transaction.setRollbackOnly();
            test.run();
        });
    }

    private void staff(String tag,long target,long plating) {
        jdbc.update("INSERT INTO badge_user_department(user_id,workshop_id) VALUES (?,?)",RECEIVER,target);
        jdbc.update("INSERT INTO badge_user_department(user_id,workshop_id) VALUES (?,?)",MANAGER,plating);
        jdbc.update("INSERT INTO sys_user(user_id,user_name,nick_name) VALUES (?,?,'签收员')",RECEIVER,"fixture-"+tag);
        long role=insert("INSERT INTO sys_role(role_name,role_key,role_sort,status) VALUES ('测试接收','test_receipt',1,'0')");
        long menu=insert("INSERT INTO sys_menu(menu_name,perms,menu_type) VALUES ('测试接收','badge:flow:receive','F')");
        jdbc.update("INSERT INTO sys_role_menu(role_id,menu_id) VALUES (?,?)",role,menu);
        jdbc.update("INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?)",RECEIVER,role);
    }

    private void verifyMobileBatches(MockMultipartFile image,Scenario scenario) {
        boolean adminOverride=scenario==Scenario.ADMIN_OVERRIDE;
        boolean partial=scenario==Scenario.PARTIAL_INSPECTION || scenario==Scenario.QUALITY;
        long plating=workshop("FORGEFLOW-N008","电镀前");
        long coloring=workshop("FORGEFLOW-N011","上色");
        String tag=UUID.randomUUID().toString().substring(0,8);
        long serial=700000000000L+Integer.toUnsignedLong(UUID.randomUUID().hashCode());
        long order=order("MOBILE-"+tag,serial,120);
        long flow=flow(order);
        long source=stage(order,flow,1,plating,"FORGEFLOW-N008","电镀前","IN_PROGRESS");
        long proof=stage(order,flow,2,workshop("FORGEFLOW-N009","电镀后"),"FORGEFLOW-N009","电镀后","BLOCKED");
        long next=stage(order,flow,3,coloring,"FORGEFLOW-N011","上色","BLOCKED");
        stage(order,flow,4,workshop("FORGEFLOW-N013","打样过程"),"FORGEFLOW-N013","打样过程","BLOCKED");
        stage(order,flow,5,workshop("FORGEFLOW-N014","打样样品"),"FORGEFLOW-N014","打样样品","BLOCKED");
        jdbc.update("UPDATE badge_order_flow SET current_stage_id=? WHERE flow_id=?",source,flow);
        staff(tag,coloring,plating);
        if(scenario==Scenario.QUALITY) {
            jdbc.update("UPDATE badge_order_flow SET template_version='multi-v1' WHERE flow_id=?",flow);
            jdbc.update("INSERT INTO mes_quality_policy(workorder_id,start_after,enabled,strict_photos,modes,actor)"
                    +" VALUES (?,0,1,1,JSON_OBJECT(),?)",order,MANAGER);
        }
        BatchEvidenceStore files=new BatchEvidenceStore(new MockEnvironment()) {
            @Override public Path path(String key) { return photoRoot.getRoot().toPath().resolve(key); }
        };
        DataSourceTransactionManager manager=new DataSourceTransactionManager(jdbc.getDataSource());
        ReflectionTestUtils.setField(service,"stagePhotos",new StagePhotoService(jdbc,null,files,manager));
        PlatingMobileService mobile=new PlatingMobileService(jdbc,null,null);
        service.enableMobile(mobile);
        DefaultListableBeanFactory beans=new DefaultListableBeanFactory();
        ColoringV2Service jobs=new ColoringV2Service(jdbc,null,beans.getBeanProvider(QrPayloadParser.class),
                files,beans.getBeanProvider(StagePhotoService.class),new ObjectMapper(),null);
        ReflectionTestUtils.invokeMethod(jobs,"enableMobile",mobile);
        long jobId=0,firstReceipt=0,firstLot=0;
        for(int batch=1;batch<=(partial?1:2);batch++) {
            boolean own=adminOverride && batch==1;
            login(own?1L:MANAGER,"mes:plating:manage");
            long dispatch=insert("INSERT INTO mes_plating_dispatch(dispatch_no,stage_key,supplier_name,sent_at,status,created_by,operation_id)"
                    +" VALUES (?,'BEFORE','Sup',NOW(),'RETURNING',?,UUID())","PL-"+tag+"-"+batch,MANAGER);
            long sent=dispatchLine(dispatch,order,source,partial?120:60,"Batch-"+batch);
            if(batch==2)assertBlockers(PlatingService.coloringBlockers(jdbc,jobId),"REPLATE",3,"RETURN",60);
            long receipt=insert("INSERT INTO mes_plating_return(dispatch_id,received_at,created_by,operation_id)"
                    +" VALUES (?,NOW(),?,UUID())",dispatch,MANAGER);
            long lot=returnLine(receipt,sent,partial?120:60);
            if(batch==1) { firstReceipt=receipt; firstLot=lot; }
            service.uploadPhotos(receipt,UUID.randomUUID().toString(),Collections.singletonList(image),lot);
            PlatingService.InspectionLineInput line=new PlatingService.InspectionLineInput();
            line.returnLineId=lot;
            line.reviewVersion=(String)onlyLine(onlyRow("INSPECTION","r-"+lot)).get("reviewVersion");
            line.remark="镀层色差";
            line.quantity=partial?118L:60L;
            line.qualifiedQuantity=partial?118L:batch==1?57L:60L;
            line.replateQuantity=line.quantity-line.qualifiedQuantity;
            line.defectQuantity=0L;
            PlatingService.InspectionInput inspection=new PlatingService.InspectionInput();
            inspection.operationId=UUID.randomUUID().toString();
            inspection.inspectedAt="2026-12-11T10:00:00";
            inspection.lines=Collections.singletonList(line);
            service.inspect(receipt,inspection);
            service.inspect(receipt,inspection);
            if(scenario==Scenario.QUALITY) {
                inspection.operationId=UUID.randomUUID().toString();
                line.quantity=2L;
                line.qualifiedQuantity=2L;
                line.reviewVersion=(String)onlyLine(onlyRow("INSPECTION","r-"+lot)).get("reviewVersion");
                service.inspect(receipt,inspection);
                service.inspect(receipt,inspection);
                assertEquals(Arrays.asList("RETURN-"+lot+"-0:118","RETURN-"+lot+"-118:2"),
                        jdbc.queryForList("SELECT CONCAT(batch_key,':',quantity) FROM mes_quality_check WHERE stage_id=?"
                                +" AND origin='NATIVE' AND status='PASS' AND source_photo=1 ORDER BY id",String.class,proof));
                return;
            }
            assignQualified(order,receipt,line.qualifiedQuantity,adminOverride,"FORGEFLOW-N011");
            assertEquals(batch,(int)jdbc.queryForObject("SELECT COUNT(*) FROM badge_order_stage_photo WHERE stage_id=?",Integer.class,source));
            login(UNASSIGNED,"badge:flow:receive");
            assertTrue(rows(service.coloringReceipts()).isEmpty());
            assertTrue(rows(service.assignedReceipts()).isEmpty());
            login(RECEIVER,"badge:flow:receive");
            assertEquals(adminOverride?0:1,rows(service.assignedReceipts()).size());
            List<Map<String,Object>> pending=rows(service.coloringReceipts());
            assertEquals(1,pending.size());
            Map<String,Object> hand=pending.get(0);
            assertEquals(false,hand.get("adminOverride"));
            assertEquals(false,hand.get("ownHandoff"));
            assertEquals(line.qualifiedQuantity.longValue(),number(hand.get("quantity")));
            PlatingService.ConfirmHandoffLineInput received=new PlatingService.ConfirmHandoffLineInput();
            received.handoffLineId=number(hand.get("handoffLineId"));
            received.receivedQuantity=line.qualifiedQuantity;
            PlatingService.ConfirmHandoffInput confirm=new PlatingService.ConfirmHandoffInput();
            confirm.lines=Collections.singletonList(received);
            confirm.operationId=UUID.randomUUID().toString();
            long handoff=number(hand.get("handoffId"));
            if(adminOverride)verifyOverride(handoff,confirm,own,source,next);
            else {
                login(1,"*:*:*");
                rejected(403,()->service.confirmHandoff(handoff,confirm));
                confirm.adminOverride=true;
                rejected(403,()->service.confirmHandoff(handoff,confirm));
                confirm.adminOverride=false;
                login(RECEIVER,"badge:flow:receive");
                service.confirmHandoff(handoff,confirm);
                assertTrue(rows(service.assignedReceipts()).isEmpty());
            }
            assertTrue(rows(service.coloringReceipts()).isEmpty());
            int expected=partial?118:batch*60-3-(adminOverride && batch==2?1:0);
            assertEquals(expected,(int)jdbc.queryForObject("SELECT received_qty FROM mes_coloring_job WHERE stage_id=? AND status='WAIT_ASSIGN'",Integer.class,next));
            assertEquals(source,(long)jdbc.queryForObject("SELECT current_stage_id FROM badge_order_flow WHERE flow_id=?",Long.class,flow));
            jobId=jdbc.queryForObject("SELECT job_id FROM mes_coloring_job WHERE stage_id=?",Long.class,next);
            if(partial) {
                verifyPartialProgress(jobs,jobId,source,image);
                login(MANAGER,"mes:plating:manage");
                inspection.operationId=UUID.randomUUID().toString();
                line.quantity=line.qualifiedQuantity=2L;
                line.reviewVersion=(String)onlyLine(onlyRow("INSPECTION","r-"+lot)).get("reviewVersion");
                service.inspect(receipt,inspection);
                assignQualified(order,receipt,2,false,"FORGEFLOW-N011");
                assertBlockers(PlatingService.coloringBlockers(jdbc,jobId),"CONFIRM",2);
                login(RECEIVER,"badge:flow:receive");
                Map<String,Object> last=rows(service.coloringReceipts()).get(0);
                received.handoffLineId=number(last.get("handoffLineId"));
                received.receivedQuantity=2L;
                confirm.operationId=UUID.randomUUID().toString();
                service.confirmHandoff(number(last.get("handoffId")),confirm);
                login(1L,"*:*:*");
                Map<String,Object> finished=jobs.detail(jobId);
                assertEquals(false,finished.get("platingPending"));
                assertEquals(Collections.emptyList(),finished.get("platingBlockers"));
                assertEquals(120L,number(finished.get("received_qty")));
            } else if(batch==1) {
                assertBlockers(PlatingService.coloringBlockers(jdbc,jobId),"DISPATCH",60,"REPLATE",3);
            } else if(adminOverride) {
                assertBlockers(PlatingService.coloringBlockers(jdbc,jobId),"HANDOFF_REVIEW",1,"REPLATE",3);
            } else {
                assertBlockers(PlatingService.coloringBlockers(jdbc,jobId),"REPLATE",3);
                login(MANAGER,"mes:plating:manage");
                Map<String,Object> shipment=sendReplate(firstReceipt,firstLot,2L);
                PlatingService.ReturnLineInput back=new PlatingService.ReturnLineInput();
                back.dispatchLineId=number(shipment.get("dispatchLineId"));
                back.replateDispatchId=number(shipment.get("replateDispatchId"));
                back.quantity=1L;
                Map<?,?> sentAgain=(Map<?,?>)((List<?>)service.detail(number(shipment.get("dispatchId"))).get("replateDispatches")).get(0);
                back.reviewVersion=(String)sentAgain.get("reviewVersion");
                PlatingService.ReturnInput returns=new PlatingService.ReturnInput();
                returns.operationId=UUID.randomUUID().toString();
                returns.receivedAt="2026-12-11T12:00:00";
                returns.lines=Collections.singletonList(back);
                service.addReturns(number(shipment.get("dispatchId")),returns);
                assertBlockers(PlatingService.coloringBlockers(jdbc,jobId),"REINSPECTION",1,"REPLATE",1,"REPLATE_RETURN",1);
            }
        }
    }

    private void assignQualified(long order,long receipt,long expected,boolean legacy,String destination) {
        Map<String,Object> task=PlatingMobileQueries.lots(jdbc,order).stream()
                .filter(row->"HANDOFF".equals(row.get("lane"))).findFirst().orElseThrow(AssertionError::new);
        assertEquals(expected,number(task.get("quantity")));
        assertEquals(destination,task.get("nextStageCode"));
        assertEquals(1,((List<?>)task.get("receivers")).size());
        PlatingService.HandoffLineInput line=new PlatingService.HandoffLineInput();
        line.inspectionId=number(task.get("inspectionId"));
        line.quantity=expected;
        PlatingService.HandoffInput body=new PlatingService.HandoffInput();
        body.lines=Collections.singletonList(line);
        body.handoffAt="2026-12-11T10:01:00";
        body.operationId=UUID.randomUUID().toString();
        Runnable submit=()->service.createHandoff(receipt,body);
        rejected(400,submit);
        body.nextReceiverId=UNASSIGNED;
        rejected(409,submit);
        body.nextReceiverId=RECEIVER;
        line.quantity=expected+1;
        rejected(409,submit);
        line.quantity=expected;
        long handoff=number(service.createHandoff(receipt,body).get("handoffId"));
        assertEquals(handoff,number(service.createHandoff(receipt,body).get("handoffId")));
        body.operationId=UUID.randomUUID().toString();
        rejected(409,submit);
        assertTrue(PlatingMobileQueries.lots(jdbc,order).stream().noneMatch(row->"HANDOFF".equals(row.get("lane"))));
        // 模拟升级前没有指定人员的交接单，保留原代签回归用例。
        if(legacy) jdbc.update("UPDATE mes_plating_handoff SET next_receiver_id=NULL WHERE handoff_id=?",handoff);
    }

    private void verifyPartialProgress(ColoringV2Service jobs,long id,long source,MockMultipartFile image) {
        rejected(403,()->jobs.detail(id));
        login(1L,"*:*:*");
        Map<String,Object> assignment=new HashMap<>();
        assignment.put("operationId",UUID.randomUUID().toString());
        assignment.put("quantity",118);
        assignment.put("workerName","测试员工");
        jobs.assign(id,assignment);
        jobs.uploadProgressPhoto(id,"FORGEFLOW-N011",UUID.randomUUID().toString(),image);
        Map<String,Object> detail=jobs.detail(id);
        assertEquals(true,detail.get("platingPending"));
        assertEquals(true,((Map<?,?>)detail.get("stepFlags")).get("canProgress"));
        assertEquals(false,((Map<?,?>)detail.get("stepFlags")).get("canCompleteProgress"));
        assertBlockers(detail.get("platingBlockers"),"INSPECTION",2);
        jdbc.update("UPDATE badge_order_stage SET attempt_no=2 WHERE stage_id=?",source);
        assertEquals(Collections.emptyList(),jobs.detail(id).get("platingBlockers"));
        jdbc.update("UPDATE badge_order_stage SET attempt_no=1 WHERE stage_id=?",source);
    }

    private static void assertBlockers(Object value,Object... pairs) {
        List<?> rows=(List<?>)value;
        assertEquals(pairs.length/2,rows.size());
        for(int i=0;i<pairs.length;i+=2) {
            Map<?,?> row=(Map<?,?>)rows.get(i/2);
            assertEquals(2,row.size());
            assertEquals(pairs[i],row.get("kind"));
            assertEquals(number(pairs[i+1]),number(row.get("quantity")));
        }
    }

    private void verifyOverride(long handoff,PlatingService.ConfirmHandoffInput confirm,boolean own,long source,long next) {
        PlatingService.ConfirmHandoffLineInput line=confirm.lines.get(0);
        Runnable submit=()->service.confirmHandoff(handoff,confirm);
        confirm.adminOverride=true;
        rejected(403,submit); // Assigned receiver cannot claim an override.
        login(UNASSIGNED,"*:*:*");
        rejected(403,submit);
        confirm.adminOverride=false;
        rejected(403,submit);
        if(!own){
            jdbc.update("INSERT INTO badge_user_department(user_id,workshop_id) SELECT ?,workshop_id FROM badge_order_stage WHERE stage_id=?",MANAGER,next);
            login(MANAGER,"badge:flow:receive");
            assertTrue(rows(service.coloringReceipts()).isEmpty());
            rejected(403,submit);
        }
        login(1L,"*:*:*");
        rejected(403,submit);
        List<Map<String,Object>> pending=rows(service.coloringReceipts());
        assertEquals(1,pending.size());
        assertEquals(true,pending.get(0).get("adminOverride"));
        assertEquals(own,pending.get(0).get("ownHandoff"));
        confirm.adminOverride=true;
        if(own){
            jdbc.update("UPDATE mes_plating_handoff SET next_stage_id=? WHERE handoff_id=?",source,handoff);
            rejected(403,submit);
            jdbc.update("UPDATE mes_plating_handoff SET next_stage_id=?,next_receiver_id=? WHERE handoff_id=?",next,RECEIVER,handoff);
            assertTrue(rows(service.coloringReceipts()).isEmpty());
            rejected(403,submit);
            jdbc.update("UPDATE mes_plating_handoff SET next_receiver_id=NULL WHERE handoff_id=?",handoff);
            assertEquals(true,rows(service.coloringReceipts()).get(0).get("adminOverride"));
            service.authorizeHandoffReceipt(handoff,true);
            String code="H-"+confirm.lines.get(0).handoffLineId;
            PlatingScanService scan=new PlatingScanService(jdbc,service);
            Map<String,Object> result=scan.lookup("BEFORE","HANDOFF",code,"");
            assertEquals("MATCH",result.get("status"));
            assertEquals(true,((Map<?,?>)((List<?>)result.get("matches")).get(0)).get("adminOverride"));
            assertTrue(rows(service.workbench("BEFORE","HANDOFF",code,1,10)).stream()
                .anyMatch(row -> Boolean.TRUE.equals(row.get("adminOverride")) && Boolean.TRUE.equals(row.get("canReceive"))));
            login(UNASSIGNED,"badge:flow:receive");
            assertEquals("REVIEW",scan.lookup("BEFORE","HANDOFF",code,"").get("status"));
            login(1L,"*:*:*");
            jdbc.update("INSERT INTO mes_coat_route(source_stage_id,target_stage_id,check_mode,actor_id,basis,arrival_only)"
                    +" VALUES (?,?,'REQUIRED',1,'fixture',1)",source,next);
            assertTrue(rows(service.coloringReceipts()).isEmpty());
            rejected(403,submit);
            jdbc.update("DELETE FROM mes_coat_route WHERE source_stage_id=?",source);
            line.receivedQuantity++;
            rejected(409,submit);
            line.receivedQuantity--;
        } else {
            line.receivedQuantity--;
            line.remark="实收少一件";
        }
        PlatingController controller=new PlatingController(service,null,new PlatingRequestService(jdbc,
                new ObjectMapper().findAndRegisterModules(),new DataSourceTransactionManager(jdbc.getDataSource())));
        controller.confirm(handoff,confirm.operationId,confirm);
        controller.confirm(handoff,confirm.operationId,confirm);
        confirm.adminOverride=false;
        rejected(409,()->controller.confirm(handoff,confirm.operationId,confirm));
        confirm.adminOverride=true;
        confirm.operationId=UUID.randomUUID().toString();
        rejected(409,submit);
        assertEquals(1L,(long)jdbc.queryForObject("SELECT received_by FROM mes_plating_handoff_line WHERE handoff_line_id=?",Long.class,line.handoffLineId));
        assertEquals(1,(int)jdbc.queryForObject("SELECT COUNT(*) FROM mes_plating_event WHERE entity_type='HANDOFF_LINE' AND entity_id=?"
                +" AND actor_id=1 AND event_type=? AND JSON_UNQUOTE(JSON_EXTRACT(details_json,'$.adminOverride'))='true'"
                +" AND JSON_EXTRACT(details_json,'$.senderId')=? AND JSON_EXTRACT(details_json,'$.receiverId')=1"
                +" AND JSON_EXTRACT(details_json,'$.handoffReviewQuantity')=?",Integer.class,String.valueOf(line.handoffLineId),
                own?"HANDOFF_LINE_RECEIVED":"HANDOFF_REVIEW_REQUIRED",own?1L:MANAGER,own?0:1));
    }

    private static void rejected(int code,Runnable submit) {
        assertEquals(Integer.valueOf(code),assertThrows(ServiceException.class,submit::run).getCode());
    }

    private void verifyPendingTasks() {
        long plating = workshop("FORGEFLOW-N008","电镀前");
        long coloring = workshop("FORGEFLOW-N011","上色");
        String tag = UUID.randomUUID().toString().substring(0,8);
        String firstCode = "FIRST-" + tag;
        String secondCode = "SECOND-" + tag;
        long firstSerial = 700000000000L + Integer.toUnsignedLong(UUID.randomUUID().hashCode());
        long firstOrder = order(firstCode,firstSerial,120);
        long secondOrder = order(secondCode,firstSerial + 1,30);
        long firstFlow = flow(firstOrder);
        long secondFlow = flow(secondOrder);
        long firstStage = stage(firstOrder,firstFlow,1,plating,"FORGEFLOW-N008","电镀前","IN_PROGRESS");
        long secondStage = stage(secondOrder,secondFlow,1,plating,"FORGEFLOW-N008","电镀前","IN_PROGRESS");
        long destination = stage(firstOrder,firstFlow,2,coloring,"FORGEFLOW-N011","上色","BLOCKED");
        long secondDestination = stage(secondOrder,secondFlow,2,coloring,"FORGEFLOW-N011","上色","BLOCKED");
        jdbc.update("UPDATE badge_order_flow SET current_stage_id=? WHERE flow_id=?",firstStage,firstFlow);
        jdbc.update("UPDATE badge_order_flow SET current_stage_id=? WHERE flow_id=?",secondStage,secondFlow);
        jdbc.update("INSERT INTO badge_user_department(user_id,workshop_id) VALUES (?,?),(?,?)",OPERATOR,plating,RECEIVER,coloring);
        String dispatchCode = "PL-" + tag;
        long dispatch = insert("INSERT INTO mes_plating_dispatch(dispatch_no,stage_key,supplier_name,sent_at,status,created_by,operation_id)"
                +" VALUES (?,'BEFORE',?,'2026-12-10 23:59:59','RETURNING',?,UUID())",dispatchCode,"SUP-"+tag,OPERATOR);
        long firstDispatchLine = dispatchLine(dispatch,firstOrder,firstStage,120,"Source-"+tag);
        long secondDispatchLine = dispatchLine(dispatch,secondOrder,secondStage,30,"Other-"+tag);
        long receipt = insert("INSERT INTO mes_plating_return(dispatch_id,received_at,created_by,operation_id)"
                +" VALUES (?,'2026-12-11 00:00:00',?,UUID())",dispatch,OPERATOR);
        long firstReturn = returnLine(receipt,firstDispatchLine,120);
        long secondReturn = returnLine(receipt,secondDispatchLine,20);
        jdbc.update("INSERT INTO mes_plating_route_confirmation(stage_id,next_stage_id,actor_id,note) VALUES (?,?,1,'Fixture')",
                secondStage,secondDestination);
        jdbc.update("INSERT INTO mes_plating_inspection(return_line_id,quantity,qualified_quantity,replate_quantity,defect_quantity,"
                +"inspected_at,created_by,operation_id) VALUES (?,5,5,0,0,NOW(),1,UUID())",secondReturn);
        long handoff = insert("INSERT INTO mes_plating_handoff(dispatch_id,return_id,handoff_at,next_stage_id,next_stage_name,status,created_by,operation_id)"
                +" VALUES (?,?,'2026-12-12 00:00:00',?,'上色','PENDING_CONFIRM',?,UUID())",dispatch,receipt,destination,OPERATOR);
        long handoffLine = insert("INSERT INTO mes_plating_handoff_line(handoff_id,coat_return_line_id,quantity) VALUES (?,?,118)",handoff,firstReturn);

        login(1L,"*:*:*");
        assertBatchTasks(Long.toString(firstSerial),firstReturn);
        assertBatchTasks("r-"+firstReturn,firstReturn);
        assertBatchTasks("source-"+tag,firstReturn);
        assertBatchTasks(firstCode,firstReturn);
        assertEquals(118L,number(onlyLine(onlyRow("HANDOFF","h-"+handoffLine)).get("quantity")));
        assertTrue(rows(section("RETURN",Long.toString(firstSerial))).isEmpty());
        assertEquals(secondDispatchLine,number(onlyLine(onlyRow("RETURN",secondCode)).get("dispatchLineId")));
        Map<String,Object> ready = onlyRow("HANDOFF",secondCode);
        assertEquals("READY",ready.get("rowType"));
        assertEquals("上色",ready.get("nextStageName"));
        assertEquals(5L,number(onlyLine(ready).get("qualifiedUnhandedQuantity")));
        assertEquals(1L,number(onlyLine(ready).get("outboundBatchNo")));
        assertTrue(onlyLine(ready).containsKey("outboundSeq"));
        assertTrue(onlyLine(ready).get("isRemake") != null);
        assertEquals(2,lines(onlyRow("INSPECTION",dispatchCode)).size());
        assertEquals(2,lines(onlyRow("INSPECTION","SUP-"+tag)).size());
        assertTrue(rows(section("INSPECTION","r-"+firstReturn+"0")).isEmpty());
        assertTrue(rows(service.workbench("BEFORE","HANDOFF",Long.toString(firstSerial),1,10)).stream()
                .anyMatch(row -> "WAITING_CONFIRM".equals(row.get("rowType"))));
        assertTrue(rows(section("HANDOFF",Long.toString(firstSerial),2)).isEmpty());
        assertEquals(1L,number(section("HANDOFF",Long.toString(firstSerial),2).get("total")));

        String firstBatch="r-"+firstReturn;
        assertEquals(firstReturn,number(onlyLine(datedRow("INSPECTION",firstBatch,"2026-12-11")).get("returnLineId")));
        assertTrue(rows(datedSection("INSPECTION",firstBatch,"2026-12-12",1)).isEmpty());
        assertEquals("WAITING_CONFIRM",datedRow("HANDOFF",firstBatch,"2026-12-12").get("rowType"));
        assertTrue(rows(datedSection("HANDOFF",firstBatch,"2026-12-11",1)).isEmpty());
        assertEquals("READY",datedRow("HANDOFF",secondCode,"2026-12-11").get("rowType"));
        assertTrue(rows(datedSection("HANDOFF",secondCode,"2026-12-12",1)).isEmpty());
        assertEquals(secondDispatchLine,number(onlyLine(datedRow("RETURN",dispatchCode,"2026-12-10")).get("dispatchLineId")));
        assertTrue(rows(datedSection("RETURN",dispatchCode,"2026-12-11",1)).isEmpty());

        login(RECEIVER,"badge:flow:receive");
        assertEquals("HANDOFF",sections(service.tasks("BEFORE","",1,10)).get(0).get("lane"));
        assertEquals(1,sections(service.tasks("BEFORE","",1,10)).size());
        assertEquals(Boolean.TRUE,onlyRow("HANDOFF","r-"+firstReturn).get("canReceive"));
        assertEquals(Boolean.FALSE,onlyRow("HANDOFF","r-"+firstReturn).get("canViewDispatch"));
        login(UNASSIGNED,"badge:flow:receive");
        assertTrue(rows(section("HANDOFF","r-"+firstReturn)).isEmpty());
        assertTrue(rows(datedSection("HANDOFF",firstBatch,"2026-12-12",1)).isEmpty());
        login(OPERATOR,"mes:plating:work");
        assertEquals(3,sections(service.tasks("ALL","",1,10)).size());
        assertEquals(Boolean.FALSE,onlyRow("HANDOFF","r-"+firstReturn).get("canReceive"));
        jdbc.update("UPDATE mes_plating_handoff SET status='CONFIRMED' WHERE handoff_id=?",handoff);
        assertTrue(rows(section("HANDOFF","r-"+firstReturn)).isEmpty());
        verifyReplateTasks(receipt,firstReturn,firstSerial,secondCode,dispatchCode);
    }

    private void verifyReplateTasks(long receipt,long lineId,long serial,String otherOrderCode,String dispatchCode) {
        String batch = "r-" + lineId;
        login(MANAGER,"mes:plating:manage");
        assertTrue(rows(section("REPLATE",batch)).isEmpty());

        PlatingService.InspectionLineInput line = new PlatingService.InspectionLineInput();
        line.returnLineId = lineId;
        line.reviewVersion=(String)onlyLine(onlyRow("INSPECTION",batch)).get("reviewVersion");
        line.remark="镀层色差";
        line.quantity = 2L;
        line.qualifiedQuantity = 1L;
        line.replateQuantity = 1L;
        line.defectQuantity = 0L;
        PlatingService.InspectionInput inspection = new PlatingService.InspectionInput();
        inspection.operationId = UUID.randomUUID().toString();
        inspection.inspectedAt = "2026-12-11T10:00:00";
        inspection.lines = Collections.singletonList(line);
        service.inspect(receipt,inspection);

        assertTrue(rows(section("INSPECTION",batch)).isEmpty());
        assertEquals(1L,number(onlyLine(onlyRow("HANDOFF",batch)).get("qualifiedUnhandedQuantity")));
        Map<String,Object> replate = onlyRow("REPLATE",batch);
        assertEquals(receipt,number(replate.get("returnId")));
        assertEquals(lineId,number(onlyLine(replate).get("returnLineId")));
        assertEquals(1L,number(onlyLine(replate).get("replateToDispatchQuantity")));
        assertEquals(lineId,number(onlyLine(onlyRow("REPLATE",Long.toString(serial))).get("returnLineId")));
        assertEquals(lineId,number(onlyLine(datedRow("REPLATE",batch,"2026-12-11")).get("returnLineId")));
        assertTrue(rows(datedSection("REPLATE",batch,"2026-12-12",1)).isEmpty());
        assertTrue(rows(section("REPLATE",otherOrderCode)).isEmpty());
        assertTrue(rows(section("RETURN",batch)).isEmpty());
        assertEquals(Long.valueOf(0L),jdbc.queryForObject(
                "SELECT COUNT(*) FROM mes_plating_replate_dispatch WHERE source_return_line_id=?",Long.class,lineId));

        login(OPERATOR,"mes:plating:work");
        assertTrue(sections(service.tasks("BEFORE",batch,1,10)).stream().noneMatch(row -> "REPLATE".equals(row.get("lane"))));
        login(MANAGER,"mes:plating:manage");
        sendReplate(receipt,lineId,1L);

        assertTrue(rows(section("REPLATE",batch)).isEmpty());
        List<?> sent = (List<?>) onlyRow("RETURN",batch).get("replateDispatches");
        assertEquals(1,sent.size());
        assertEquals(1L,number(((Map<?,?>)sent.get(0)).get("pendingQuantity")));
        Map<String,Object> original=datedRow("RETURN",dispatchCode,"2026-12-10");
        assertEquals(1,lines(original).size());
        assertTrue(((List<?>)original.get("replateDispatches")).isEmpty());
        Map<String,Object> repair=datedRow("RETURN",dispatchCode,"2026-12-11");
        assertTrue(lines(repair).isEmpty());
        assertEquals(1,((List<?>)repair.get("replateDispatches")).size());
        Map<String,Object> otherPage=datedSection("RETURN",dispatchCode,"2026-12-11",2);
        assertEquals(1L,number(otherPage.get("total")));
        assertTrue(rows(otherPage).isEmpty());
        assertTrue(rows(datedSection("RETURN",dispatchCode,"2026-12-12",1)).isEmpty());
    }

    private Map<String,Object> sendReplate(long receipt,long lineId,long quantity) {
        PlatingService.ReplateDispatchInput dispatch = new PlatingService.ReplateDispatchInput();
        dispatch.operationId = UUID.randomUUID().toString();
        dispatch.returnLineId = lineId;
        dispatch.quantity = quantity;
        dispatch.targetType = "ORIGINAL_SUPPLIER";
        dispatch.sentAt = "2026-12-11T11:00:00";
        return service.createReplateDispatch(receipt,dispatch);
    }

    private void assertBatchTasks(String search,long returnLine) {
        Map<String,Object> inspection = onlyLine(onlyRow("INSPECTION",search));
        assertEquals(returnLine,number(inspection.get("returnLineId")));
        assertEquals(120L,number(inspection.get("quantity")));
        assertEquals(2L,number(inspection.get("pendingInspectionQuantity")));
        Map<String,Object> handoff = onlyRow("HANDOFF",search);
        assertEquals("WAITING_CONFIRM",handoff.get("rowType"));
        assertEquals("上色",handoff.get("nextStageName"));
        assertEquals(returnLine,number(onlyLine(handoff).get("returnLineId")));
        assertEquals(118L,number(onlyLine(handoff).get("quantity")));
    }

    private long order(String code,long serial,long quantity) {
        return insert("INSERT INTO pro_workorder(workorder_code,workorder_name,order_source,product_id,product_code,product_name,"
                +"unit_of_measure,quantity,ancestors,serial_no,design_no,plating_requirements)"
                +" VALUES (?,?,'SELF',0,'FIXTURE','Synthetic order','EA',?,'0',?,CONCAT('DESIGN-',?),'金色')",
                code,code,quantity,serial,code);
    }

    private long flow(long order) {
        return insert("INSERT INTO badge_order_flow(workorder_id,flow_status,qr_payload,create_operation_id,created_by,created_at,updated_at)"
                +" VALUES (?,'ACTIVE','FIXTURE',UUID(),1,NOW(),NOW())",order);
    }

    private long stage(long order,long flow,int sequence,long workshop,String code,String name,String status) {
        return insert("INSERT INTO badge_order_stage(workorder_id,flow_id,seq_no,workshop_id,workshop_code_snapshot,"
                +"workshop_name_snapshot,stage_status,updated_at) VALUES (?,?,?,?,?,?,?,NOW())",
                order,flow,sequence,workshop,code,name,status);
    }

    private long dispatchLine(long dispatch,long order,long stage,long quantity,String batch) {
        return insert("INSERT INTO mes_plating_dispatch_line(dispatch_id,workorder_id,stage_id,stage_attempt_no,stage_version,"
                +"sent_quantity,source_batch) VALUES (?,?,?,1,0,?,?)",dispatch,order,stage,quantity,batch);
    }

    private long returnLine(long receipt,long dispatchLine,long quantity) {
        return insert("INSERT INTO mes_plating_return_line(return_id,dispatch_line_id,quantity) VALUES (?,?,?)",
                receipt,dispatchLine,quantity);
    }

    private long insert(String sql,Object... args) {
        assertEquals(1,jdbc.update(sql,args));
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
    }

    private long workshop(String code,String name) {
        return insert("INSERT INTO md_workshop(workshop_code,workshop_name) VALUES (?,?)",code,name);
    }

    private static void login(long id,String permission) {
        SysUser user = new SysUser();
        user.setUserId(id);
        user.setUserName("plating-task-fixture");
        LoginUser principal = new LoginUser(id,1L,user,Collections.singleton(permission));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal,null,Collections.emptyList()));
    }

    private Map<String,Object> section(String lane,String search) {
        return section(lane,search,1);
    }

    private Map<String,Object> section(String lane,String search,int page) {
        return sections(service.tasks("BEFORE",search,page,10)).stream()
                .filter(section -> lane.equals(section.get("lane"))).findFirst().get();
    }

    private Map<String,Object> onlyRow(String lane,String search) {
        List<Map<String,Object>> rows = rows(section(lane,search));
        assertEquals(lane + " rows for " + search,1,rows.size());
        return rows.get(0);
    }

    private Map<String,Object> datedSection(String lane,String search,String day,int page) {
        BusinessDateRange range=BusinessDateRange.parse(day,day);
        return sections(service.tasks("BEFORE",search,page,1,range)).stream()
                .filter(section -> lane.equals(section.get("lane"))).findFirst().get();
    }

    private Map<String,Object> datedRow(String lane,String search,String day) {
        List<Map<String,Object>> rows=rows(datedSection(lane,search,day,1));
        assertEquals(lane+" rows for "+search+" on "+day,1,rows.size());
        return rows.get(0);
    }

    private static Map<String,Object> onlyLine(Map<String,Object> row) {
        assertEquals(1,lines(row).size());
        return lines(row).get(0);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String,Object>> sections(Map<String,Object> tasks) {
        return (List<Map<String,Object>>) tasks.get("sections");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String,Object>> rows(Map<String,Object> section) {
        return (List<Map<String,Object>>) section.get("rows");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String,Object>> lines(Map<String,Object> row) {
        return (List<Map<String,Object>>) row.get("lines");
    }

    private static long number(Object value) {
        return ((Number) value).longValue();
    }
}
