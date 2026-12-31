package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.core.redis.RedisCache;
import com.forgeflow.mes.badge.domain.BadgeFlowActionRequest;
import com.forgeflow.mes.badge.domain.BadgeFlowOrder;
import com.forgeflow.mes.badge.service.BadgeFlowActionService;
import com.forgeflow.mes.badge.service.BadgeOrderFlowService;
import com.forgeflow.mes.order.batch.BatchEvidenceStore;
import com.forgeflow.mes.order.routing.RoutePlanService;
import com.forgeflow.mes.order.routing.RouteWorkService;
import com.forgeflow.mes.order.quality.QualityGate;
import com.forgeflow.mes.order.quality.QualityChallenge;
import com.forgeflow.mes.order.quality.QualityService;
import com.forgeflow.mes.order.coloring.v2.ColoringV2Service;
import com.forgeflow.mes.order.coloring.v2.QrPayloadParser;
import com.forgeflow.mes.order.coloring.v2.DefaultQrPayloadParser;
import com.forgeflow.common.core.domain.entity.SysRole;
import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Assume;
import org.junit.Test;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.test.util.ReflectionTestUtils;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

/** Real service calls against the disposable loopback forgeflow_flow_test schema only. */
public class P0OrderEntryMysqlTest {
    @Configuration @Import(OrderManagementMysqlTest.Config.class)
    public static class Config {
        @Bean public QualityChallenge challenges() {
            // Keep the real actor-bound tickets local to this test context.
            return new QualityChallenge(new RedisCache() {
                private final Map<String,Object> cache=new HashMap<>();
                @Override public <T> void setCacheObject(String key,T value,Integer timeout,TimeUnit unit) { cache.put(key,value); }
                @Override @SuppressWarnings("unchecked") public <T> T getCacheObject(String key) { return (T)cache.get(key); }
            });
        }
        @Bean public QualityService quality(JdbcTemplate jdbc,OrderAccess access,QualityChallenge challenges,BatchEvidenceStore files) {
            return new QualityService(jdbc,access,challenges,files);
        }
        @Bean public BatchEvidenceStore evidence() { return new BatchEvidenceStore(new MockEnvironment().withProperty("forgeflow.batch.evidence-dir",System.getenv("FORGEFLOW_ORDER_TEST_ARTWORK_DIR")+"-evidence")); }
        @Bean public StagePhotoService photos(JdbcTemplate jdbc, OrderAccess access, BatchEvidenceStore files, PlatformTransactionManager tx) { return new StagePhotoService(jdbc,access,files,tx); }
        @Bean public StageExceptionService stageExceptions(JdbcTemplate jdbc) { return new StageExceptionService(jdbc); }
        @Bean public StampingInspectionService stamping(JdbcTemplate jdbc,StagePhotoService photos) { return new StampingInspectionService(jdbc,photos); }
        @Bean public StampingMaterialRoutingController materialRouting(JdbcTemplate jdbc) { return new StampingMaterialRoutingController(jdbc); }
        @Bean public ObjectMapper objectMapper() { return new ObjectMapper().findAndRegisterModules(); }
        @Bean public CoatingService coating(JdbcTemplate jdbc) { return new CoatingService(jdbc); }
        @Bean public PlatingMobileService mobile(JdbcTemplate jdbc,OrderArtworkService artwork,StageExceptionService exceptions) { return new PlatingMobileService(jdbc,artwork,exceptions); }
        @Bean public PlatingRequestService platingRequests(JdbcTemplate jdbc,ObjectMapper json,PlatformTransactionManager tx) { return new PlatingRequestService(jdbc,json,tx); }
        @Bean public PlatingMobileController platingMobileController(PlatingMobileService mobile,PlatingRequestService requests,PlatingService plating) { return new PlatingMobileController(mobile,requests,plating); }
        @Bean public PlatingService plating(JdbcTemplate jdbc,PlatformTransactionManager tx,OrderArtworkService artwork,BatchEvidenceStore files,ObjectMapper json,CoatingService coating) { return new PlatingService(jdbc,tx,artwork,files,json,coating); }
        @Bean public QrPayloadParser qrParser() { return new DefaultQrPayloadParser(); }
        @Bean public ColoringV2Service coloring(JdbcTemplate jdbc,BadgeFlowActionService flow,ObjectProvider<QrPayloadParser> parsers,BatchEvidenceStore files,ObjectProvider<StagePhotoService> photos,ObjectMapper json,OrderArtworkService artwork) { return new ColoringV2Service(jdbc,flow,parsers,files,photos,json,artwork); }
        @Bean public RoutePlanService routePlan(JdbcTemplate jdbc,OrderAccess access) { return new RoutePlanService(jdbc,access); }
        @Bean public RouteWorkService routeWork(JdbcTemplate jdbc,com.forgeflow.mes.badge.mapper.BadgeOrderFlowMapper mapper,RoutePlanService plans,OrderAccess access,StageExceptionService exceptions) { return new RouteWorkService(jdbc,mapper,plans,access,exceptions); }
        @Bean public CommercePhotos commerce(JdbcTemplate jdbc, BatchEvidenceStore files, BadgeFlowActionService flow) {return new CommercePhotos(jdbc,files,flow);}
        @Bean public PackagingInspectionService packaging(JdbcTemplate jdbc,OrderArtworkService artwork,BadgeFlowActionService flow,CommercePhotos evidence) { return new PackagingInspectionService(jdbc,artwork,flow,evidence); }
        @Bean public ShippingService shipping(JdbcTemplate jdbc,OrderArtworkService artwork,BadgeFlowActionService flow,CommercePhotos evidence) { return new ShippingService(jdbc,artwork,flow,evidence); }
    }
    private static Map<String,Object> map(Object... values) {
        Map<String,Object> result=new HashMap<>();
        for(int i=0;i<values.length;i+=2) result.put((String)values[i],values[i+1]);
        return result;
    }
    private static BadgeFlowActionRequest action(long version) {
        BadgeFlowActionRequest request=new BadgeFlowActionRequest();
        request.setOperationId(UUID.randomUUID().toString());
        request.setExpectedVersion(version);
        return request;
    }
    private enum Scenario { STAMPING, BAKING, PLATING_RETURNS, STRICT_FROM_SAMPLE }
    @Test public void createAndInspectTwoRealStampingBatches() throws Exception { inspectTwoBatches(Scenario.STAMPING); }
    @Test public void bakingRouteAndInspectTwoRealStampingBatches() throws Exception { inspectTwoBatches(Scenario.BAKING); }
    @Test public void bakingRouteRealPlatingReturns() throws Exception { inspectTwoBatches(Scenario.PLATING_RETURNS); }
    @Test public void bakingRouteStrictSampleReworkThroughShipping() throws Exception { inspectTwoBatches(Scenario.STRICT_FROM_SAMPLE); }
    private void inspectTwoBatches(Scenario scenario) throws Exception {
        boolean baking=scenario!=Scenario.STAMPING;
        boolean platingRequested=scenario==Scenario.PLATING_RETURNS || scenario==Scenario.STRICT_FROM_SAMPLE;
        Assume.assumeTrue(System.getenv("FORGEFLOW_FLOW_TEST_URL")!=null && System.getenv("FORGEFLOW_ORDER_TEST_ARTWORK_DIR")!=null);
        try (AnnotationConfigApplicationContext context=new AnnotationConfigApplicationContext(Config.class)) {
            OrderManagementMysqlTest.login(1,"*:*:*");
            OrderManagementService orders=context.getBean(OrderManagementService.class);
            BadgeOrderFlowService flows=context.getBean(BadgeOrderFlowService.class);
            BadgeFlowActionService actions=context.getBean(BadgeFlowActionService.class);
            StagePhotoService photos=context.getBean(StagePhotoService.class);
            StampingInspectionService stampService=context.getBean(StampingInspectionService.class);
            StampingMaterialRoutingController routing=context.getBean(StampingMaterialRoutingController.class);
            ByteArrayOutputStream output=new ByteArrayOutputStream();
            ImageIO.write(new BufferedImage(80,60,BufferedImage.TYPE_INT_RGB),"png",output);
            MockMultipartFile image=new MockMultipartFile("file","p0.png","image/png",output.toByteArray());
            Map<String,Object> request=map("createOperationId",UUID.randomUUID().toString(),
                "productionSheet",map("designNo","P0-SYNTHETIC","productName","P0 synthetic","businessOrderType","新订",
                    "clientCode","P0-TEST","orderDate","2026-10-28","requestDate","2026-11-15","quantity","100"),
                "orderInfo",map("purchaseOrderNo","P0-SYNTHETIC","remark","isolated test"));
            if(baking) {
                JdbcTemplate jdbc=context.getBean(JdbcTemplate.class);
                OrderAccess access=context.getBean(OrderAccess.class);
                PlatformTransactionManager tx=context.getBean(PlatformTransactionManager.class);
                flows=new BadgeOrderFlowService(context.getBean(com.forgeflow.mes.badge.mapper.BadgeOrderFlowMapper.class),
                    context.getBean(com.forgeflow.system.strategy.AutoCodeUtil.class),tx,
                    new MockEnvironment().withProperty("forgeflow.flow.scan-base-url","https://example.test").withProperty("forgeflow.flow.enabled","true"),
                    new RoutePlanService(jdbc,access));
                orders=new OrderManagementService(jdbc,flows,access,tx);
                Map<String,Object> template=jdbc.queryForMap("SELECT id,version FROM mes_route_template WHERE craft=? AND method=? AND needs_print=0 AND enabled=1","烤漆","压模");
                @SuppressWarnings("unchecked") Map<String,Object> sheet=(Map<String,Object>)request.get("productionSheet");
                sheet.put("processRequirements","烤漆");sheet.put("materialDescription","铁");sheet.put("platingRequirements","镍");
                request.put("routeSpec",map("craft","烤漆","material","铁","print",false,"reuse",false,
                    "templateId",template.get("id"),"templateVersion",template.get("version"),"extras",Collections.emptyList()));
            }
            Map<String,Object> created=orders.create(request);
            long id=((Number)created.get("workorderId")).longValue();
            long artworkId=0;
            if(platingRequested) artworkId=((Number)context.getBean(OrderArtworkService.class).upload(id,UUID.randomUUID().toString(),"P0 synthetic artwork",image).get("artworkId")).longValue();
            BadgeFlowOrder order=flows.detail(id);
            if(baking) assertEquals("multi-v1",order.getTemplateVersion());
            assertEquals("FORGEFLOW-N001",order.getCurrentStage().getWorkshopCodeSnapshot());
            for(String expected:new String[]{"FORGEFLOW-N001","FORGEFLOW-N002"}) {
                assertEquals(expected,order.getCurrentStage().getWorkshopCodeSnapshot());
                long stage=order.getCurrentStageId();
                actions.stageAction(stage,BadgeFlowActionService.Action.RECEIVE_START,action(order.getVersion()));
                order=flows.detail(id);
                if("FORGEFLOW-N002".equals(expected)) photos.upload(id,stage,order.getCurrentStage().getAttemptNo(),UUID.randomUUID().toString(),order.getVersion(),image);
                actions.stageAction(stage,BadgeFlowActionService.Action.COMPLETE,action(order.getVersion()));
                order=flows.detail(id);
            }
            assertEquals("FORGEFLOW-N005",order.getCurrentStage().getWorkshopCodeSnapshot());
            final BadgeFlowOrder stamping=order;
            ServiceException blocked=assertThrows(ServiceException.class,()->actions.stageAction(stamping.getCurrentStageId(),
                BadgeFlowActionService.Action.RECEIVE_START,action(stamping.getVersion())));
            assertEquals(Integer.valueOf(403),blocked.getCode());
            assertTrue(blocked.getMessage().contains("冲压工作台"));
            StampingMaterialRoutingController.Routing allocation=new StampingMaterialRoutingController.Routing();
            allocation.workorderId=id; allocation.stageId=stamping.getCurrentStageId(); allocation.attemptNo=stamping.getCurrentStage().getAttemptNo();
            allocation.quantity=100; allocation.materialGroup="IRON";
            routing.route(allocation);
            StampingInspectionService.MouldReceiptInput receipt=new StampingInspectionService.MouldReceiptInput();
            receipt.operationId=UUID.randomUUID().toString(); receipt.attemptNo=allocation.attemptNo;
            receipt.receivedSets=BigDecimal.ONE; receipt.appearancePassed=true;
            stampService.receiveMould(id,receipt);
            for(int quantity:new int[]{60,40}) {
                String batch="P0-"+quantity;
                stampService.uploadInspectionPhoto(id,allocation.attemptNo,batch,UUID.randomUUID().toString(),image);
                StampingInspectionService.ReviewInput review=new StampingInspectionService.ReviewInput();
                review.batchNo=batch; review.attemptNo=allocation.attemptNo; review.expected=BigDecimal.valueOf(quantity);
                review.actual=review.expected; review.photoPass=true; review.quantityPass=true;
                Map<String,Object> result=stampService.review(id,review);
                assertEquals(quantity==60?40:0,((Number)result.get("remainingExpected")).intValue());
            }
            assertEquals("FORGEFLOW-N008",flows.detail(id).getCurrentStage().getWorkshopCodeSnapshot());
            if(platingRequested) exercisePlating(context,flows,id,String.valueOf(created.get("serialNo")),String.valueOf(created.get("orderNo")),image,artworkId,scenario==Scenario.STRICT_FROM_SAMPLE);
        } finally { SecurityContextHolder.clearContext(); }
    }

    @SuppressWarnings("unchecked")
    private static void exercisePlating(AnnotationConfigApplicationContext context,BadgeOrderFlowService flows,long orderId,String serial,String orderNo,MockMultipartFile image,long artworkId,boolean strict) {
        PlatingMobileService mobile=context.getBean(PlatingMobileService.class);
        PlatingMobileController controller=context.getBean(PlatingMobileController.class);
        PlatingService plating=context.getBean(PlatingService.class);
        JdbcTemplate jdbc=context.getBean(JdbcTemplate.class);
        long receiver=3000000000L+Math.abs(UUID.randomUUID().getMostSignificantBits()%1000000000L);
        long role=receiver;
        jdbc.update("INSERT INTO sys_user(user_id,user_name,nick_name) VALUES (?,?,?)",receiver,"p0receiver"+receiver,"P0合成上色签收员");
        jdbc.update("INSERT INTO sys_role(role_id,role_name,role_key,role_sort,status) VALUES (?,?,?,?,?)",role,"P0合成签收角色","p0receive"+role,1,"0");
        Long permission=jdbc.queryForObject("SELECT MIN(menu_id) FROM sys_menu WHERE perms='badge:flow:receive' AND status='0'",Long.class);
        assertNotNull("isolated seed needs a receive permission",permission);
        jdbc.update("INSERT INTO sys_role_menu(role_id,menu_id) VALUES (?,?)",role,permission);
        jdbc.update("INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?)",receiver,role);
        jdbc.update("INSERT INTO badge_user_department(user_id,workshop_id) SELECT ?,workshop_id FROM md_workshop WHERE workshop_code='FORGEFLOW-N011' AND enable_flag='Y'",receiver);
        for(int expected:new int[]{60,40}) {
            List<Map<String,Object>> rows=(List<Map<String,Object>>)mobile.tasks(serial,"RECEIVE",1,100).get("rows");
            Map<String,Object> source=rows.stream().filter(r->((Number)r.get("quantity")).longValue()==expected).findFirst().orElseThrow(()->new AssertionError("No actual plating receipt for "+expected));
            PlatingMobileService.Intake intake=new PlatingMobileService.Intake();
            intake.operationId=UUID.randomUUID().toString(); intake.workorderId=orderId;
            intake.stageId=((Number)source.get("stageId")).longValue(); intake.stageVersion=((Number)source.get("stageVersion")).longValue();
            intake.attemptNo=((Number)source.get("attemptNo")).intValue();intake.quantity=(long)expected;
            intake.sourceBatch=(String)source.get("sourceBatch");intake.decision="ACCEPT";
            controller.intake(intake.operationId,intake);
            BadgeFlowOrder current=flows.detail(orderId);
            PlatingService.DispatchLineInput line=new PlatingService.DispatchLineInput();
            line.workorderId=orderId;line.stageId=current.getCurrentStageId();line.stageVersion=current.getVersion();
            line.attemptNo=current.getCurrentStage().getAttemptNo();line.quantity=(long)expected;line.sourceBatch=intake.sourceBatch;line.platingColor="镍";line.batchKind="BULK";
            PlatingService.DispatchInput dispatch=new PlatingService.DispatchInput();
            dispatch.operationId=UUID.randomUUID().toString();dispatch.stageKey="BEFORE";dispatch.supplierName="P0 synthetic supplier";dispatch.sentAt="2026-10-29T10:00:00";dispatch.lines=Collections.singletonList(line);
            Map<String,Object> sent=plating.createDispatch(dispatch);
            Map<String,Object> header=(Map<String,Object>)sent.get("dispatch");long dispatchId=((Number)header.get("dispatchId")).longValue();
            Map<String,Object> sentLine=((List<Map<String,Object>>)header.get("lines")).get(0);
            PlatingService.ReturnLineInput back=new PlatingService.ReturnLineInput();back.dispatchLineId=((Number)sentLine.get("dispatchLineId")).longValue();back.quantity=(long)expected;
            back.reviewVersion=(String)sentLine.get("reviewVersion");
            PlatingService.ReturnInput returns=new PlatingService.ReturnInput();returns.operationId=UUID.randomUUID().toString();returns.receivedAt="2026-10-29T11:00:00";returns.lines=Collections.singletonList(back);
            Map<String,Object> received=plating.addReturns(dispatchId,returns);long returnId=((Number)received.get("returnId")).longValue();
            long returnLineId=((Number)((List<Map<String,Object>>)received.get("lines")).get(0).get("returnLineId")).longValue();
            plating.uploadPhotos(returnId,UUID.randomUUID().toString(),Collections.singletonList(image),returnLineId);
            PlatingService.InspectionLineInput inspectLine=new PlatingService.InspectionLineInput();inspectLine.returnLineId=returnLineId;inspectLine.quantity=(long)expected;inspectLine.qualifiedQuantity=expected==40?35L:60L;inspectLine.replateQuantity=expected==40?5L:0L;inspectLine.defectQuantity=0L;
            inspectLine.reviewVersion=(String)((List<Map<String,Object>>)received.get("lines")).get(0).get("reviewVersion");
            inspectLine.remark=expected==40?"镀层色差":"";
            PlatingService.InspectionInput inspection=new PlatingService.InspectionInput();inspection.operationId=UUID.randomUUID().toString();inspection.inspectedAt="2026-10-29T12:00:00";inspection.lines=Collections.singletonList(inspectLine);
            plating.inspect(returnId,inspection);
            confirmQualified(plating,jdbc,orderId,returnId,returnLineId,inspectLine.qualifiedQuantity,receiver);
            if(expected==40) {
                PlatingService.ReplateDispatchInput replate=new PlatingService.ReplateDispatchInput();
                replate.operationId=UUID.randomUUID().toString();replate.returnLineId=returnLineId;replate.quantity=5L;
                replate.targetType="ORIGINAL_SUPPLIER";replate.sentAt="2026-10-29T13:00:00";
                Map<String,Object> resent=plating.createReplateDispatch(returnId,replate);
                PlatingService.ReturnLineInput backAgain=new PlatingService.ReturnLineInput();
                backAgain.dispatchLineId=((Number)resent.get("dispatchLineId")).longValue();
                backAgain.replateDispatchId=((Number)resent.get("replateDispatchId")).longValue();backAgain.sourceReturnLineId=returnLineId;backAgain.quantity=5L;
                backAgain.reviewVersion=(String)((List<Map<String,Object>>)plating.detail(dispatchId).get("replateDispatches")).get(0).get("reviewVersion");
                PlatingService.ReturnInput replateReturn=new PlatingService.ReturnInput();replateReturn.operationId=UUID.randomUUID().toString();
                replateReturn.receivedAt="2026-10-29T14:00:00";replateReturn.lines=Collections.singletonList(backAgain);
                Map<String,Object> returned=plating.addReturns(dispatchId,replateReturn);
                long returnedId=((Number)returned.get("returnId")).longValue();
                long returnedLine=((Number)((List<Map<String,Object>>)returned.get("lines")).get(0).get("returnLineId")).longValue();
                plating.uploadPhotos(returnedId,UUID.randomUUID().toString(),Collections.singletonList(image),returnedLine);
                PlatingService.InspectionLineInput reinspection=new PlatingService.InspectionLineInput();reinspection.returnLineId=returnedLine;
                reinspection.quantity=5L;reinspection.qualifiedQuantity=5L;reinspection.replateQuantity=0L;reinspection.defectQuantity=0L;
                reinspection.reviewVersion=(String)((List<Map<String,Object>>)returned.get("lines")).get(0).get("reviewVersion");
                PlatingService.InspectionInput checked=new PlatingService.InspectionInput();checked.operationId=UUID.randomUUID().toString();
                checked.inspectedAt="2026-10-29T15:00:00";checked.lines=Collections.singletonList(reinspection);
                plating.inspect(returnedId,checked);
                confirmQualified(plating,jdbc,orderId,returnedId,returnedLine,5L,receiver);
            }
        }
        long received=jdbc.queryForObject("SELECT COALESCE(SUM(h.received_quantity),0) FROM mes_plating_handoff_line h JOIN mes_plating_inspection i ON i.inspection_id=h.inspection_id JOIN mes_plating_return_line r ON r.return_line_id=i.return_line_id JOIN mes_plating_dispatch_line d ON d.dispatch_line_id=r.dispatch_line_id WHERE d.workorder_id=? AND h.received_by=? AND h.received_at IS NOT NULL",Long.class,orderId,receiver);
        assertEquals(100L,received);
        assertEquals(100L,jdbc.queryForObject("SELECT received_qty FROM mes_coloring_job WHERE workorder_id=? AND status='WAIT_ASSIGN'",Long.class,orderId).longValue());
        exerciseColoring(context,jdbc,orderId,orderNo,receiver,image,artworkId,strict);
    }

    private static void exerciseColoring(AnnotationConfigApplicationContext context,JdbcTemplate jdbc,long orderId,String orderNo,long receiver,MockMultipartFile image,long artworkId,boolean strict) {
        ColoringV2Service coloring=context.getBean(ColoringV2Service.class);
        OrderManagementMysqlTest.login(receiver,"badge:flow:receive");
        assertEquals(Integer.valueOf(403),assertThrows(ServiceException.class,()->coloring.scan(orderNo,null)).getCode());
        long role=jdbc.queryForObject("SELECT role_id FROM sys_role WHERE role_key='coloring_operator' AND status='0' AND del_flag='0'",Long.class);
        jdbc.update("INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?)",receiver,role);
        SysRole coloringRole=new SysRole();coloringRole.setRoleKey("coloring_operator");
        SysUser user=new SysUser();user.setUserId(receiver);user.setUserName("p0receiver"+receiver);user.setRoles(Collections.singletonList(coloringRole));
        LoginUser operator=new LoginUser(receiver,1L,user,new HashSet<>(java.util.Arrays.asList("badge:flow:receive","mes:coloring:work")));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(operator,null,Collections.emptyList()));
        try {
            long job=((Number)coloring.scan(orderNo,null).get("id")).longValue();
            long actual=jdbc.queryForObject("SELECT received_qty FROM mes_coloring_job WHERE job_id=?",Long.class,job);
            assertEquals(100L,actual);
            long assignment=((Number)coloring.assign(job,map("operationId",UUID.randomUUID().toString(),"workerName","P0合成上色人员","quantity",actual)).get("id")).longValue();
            for(String stage:new String[]{"FORGEFLOW-N011","FORGEFLOW-N013"}) {
                coloring.uploadProgressPhoto(job,stage,UUID.randomUUID().toString(),image);
                coloring.completeProgress(job,stage);
            }
            assertEquals("WAIT_INSPECT",jdbc.queryForObject("SELECT status FROM mes_coloring_job WHERE job_id=?",String.class,job));
            // Synthetic scenario: all 100 assigned pieces are inspected and pass. This is not a sample-size rule.
            Map<String,Object> item=map("assignmentId",assignment,"passedQty",actual,"rejectedQty",0,"reworkQty",0);
            Map<String,Object> inspected=coloring.inspect(job,map("operationId",UUID.randomUUID().toString(),"items",Collections.singletonList(item)));
            long inspectionId=((Number)inspected.get("id")).longValue();
            coloring.report(job,map("operationId",UUID.randomUUID().toString(),"inspectionId",inspectionId));
            assertEquals("DONE",jdbc.queryForObject("SELECT status FROM mes_coloring_job WHERE job_id=?",String.class,job));
            assertEquals("FORGEFLOW-N026",jdbc.queryForObject("SELECT s.workshop_code_snapshot FROM badge_order_flow f JOIN badge_order_stage s ON s.stage_id=f.current_stage_id WHERE f.workorder_id=?",String.class,orderId));
            // All received products are inspected at the independent fine-inspection stage.
            long inspector=receiver+1;
            createDepartmentUser(jdbc,inspector,"FORGEFLOW-N026","mes:route:inspect");
            OrderManagementMysqlTest.login(inspector,"mes:route:inspect");
            BadgeFlowOrder current=context.getBean(BadgeOrderFlowService.class).detail(orderId);
            assertFalse(QualityGate.enabled(jdbc,current.getCurrentStageId()));
            Map<String,Object> sample=map("operationId",UUID.randomUUID().toString(),"action","PASS",
                "expectedVersion",current.getVersion(),"stageId",current.getCurrentStageId(),"samples",actual,"remark","P0合成场景：完成整单细检");
            Runnable release=()->context.getBean(RouteWorkService.class).act(orderId,sample);
            if(strict) exerciseStrictSample(context,jdbc,orderId,orderNo,current.getCurrentStageId(),inspector,operator,release,image,Math.toIntExact(actual));
            release.run();
            assertEquals((long)actual,jdbc.queryForObject("SELECT samples FROM mes_route_receipt WHERE stage_id=? AND status='PASS'",Long.class,current.getCurrentStageId()).longValue());
            assertEquals("FORGEFLOW-N020",jdbc.queryForObject("SELECT s.workshop_code_snapshot FROM badge_order_flow f JOIN badge_order_stage s ON s.stage_id=f.current_stage_id WHERE f.workorder_id=?",String.class,orderId));
            exercisePackagingAndShipping(context,jdbc,orderId,artworkId,receiver+2,receiver+3,strict,image);
            verifyTrace(context,jdbc,orderId,receiver);
        } finally { OrderManagementMysqlTest.login(1,"*:*:*"); }
    }

    @SuppressWarnings("unchecked")
    private static Map<String,Object> qualityPrompt(AnnotationConfigApplicationContext context,Runnable release,String batch,int quantity) {
        RuntimeException required=assertThrows(RuntimeException.class,release::run);
        assertEquals("请完成本次质检",required.getMessage());
        // The exception type is package-private. Invoke the same advice that handles the rolled-back request.
        AjaxResult response=ReflectionTestUtils.invokeMethod(context.getBean(QualityChallenge.class),"needed",required);
        assertEquals(460,response.get("code"));
        Map<String,Object> data=(Map<String,Object>)response.get("data");
        assertEquals(batch,data.get("batchKey"));
        assertEquals(quantity,((Number)data.get("quantity")).intValue());
        assertEquals(true,data.get("photoRequired"));
        return data;
    }

    private static Map<String,String> inspection(Map<String,Object> prompt,int rejected) {
        Map<String,String> input=new HashMap<>();
        input.put("ticket",(String)prompt.get("ticket"));
        input.put("operationId",UUID.randomUUID().toString());
        input.put("rejected",String.valueOf(rejected));
        return input;
    }

    private static void exerciseStrictSample(AnnotationConfigApplicationContext context,JdbcTemplate jdbc,long orderId,String orderNo,
            long stage,long inspector,LoginUser operator,Runnable release,MockMultipartFile image,int inspectedQuantity) {
        QualityService quality=context.getBean(QualityService.class);
        assertEquals(Integer.valueOf(403),assertThrows(ServiceException.class,()->quality.strict(map("orderNo",orderNo))).getCode());
        OrderManagementMysqlTest.login(1,"*:*:*");
        quality.strict(map("orderNo",orderNo));
        assertTrue(QualityGate.enabled(jdbc,stage));
        OrderManagementMysqlTest.login(inspector,"mes:route:inspect");
        Map<String,Object> prompt=qualityPrompt(context,release,"SAMPLE",inspectedQuantity);
        assertEquals(Integer.valueOf(400),assertThrows(ServiceException.class,()->quality.submit(inspection(prompt,0),null)).getCode());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM mes_quality_check WHERE stage_id=?",Integer.class,stage).intValue());
        long coloring=jdbc.queryForObject("SELECT stage_id FROM badge_order_stage WHERE workorder_id=? AND workshop_code_snapshot='FORGEFLOW-N011'",Long.class,orderId);
        Map<String,String> defect=inspection(prompt,1);
        defect.put("reason","漏色");defect.put("disposition","REWORK");defect.put("targetStageId",String.valueOf(coloring));
        assertEquals(false,quality.submit(defect,image).get("passed"));
        long check=jdbc.queryForObject("SELECT id FROM mes_quality_check WHERE stage_id=? AND actor=? AND rejected=1 AND status='OPEN'",Long.class,stage,inspector);
        assertEquals(Integer.valueOf(409),assertThrows(ServiceException.class,release::run).getCode());
        Map<String,Object> repair=map("operationId",UUID.randomUUID().toString(),"action","REPAIR","remark","P0合成场景：补色1件交回复检");
        assertEquals(Integer.valueOf(403),assertThrows(ServiceException.class,()->quality.action(check,repair)).getCode());
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(operator,null,Collections.emptyList()));
        quality.action(check,repair);
        assertEquals(Integer.valueOf(403),assertThrows(ServiceException.class,()->quality.recheck(check)).getCode());
        assertEquals(Integer.valueOf(403),assertThrows(ServiceException.class,release::run).getCode());
        OrderManagementMysqlTest.login(inspector,"mes:route:inspect");
        assertEquals(Integer.valueOf(409),assertThrows(ServiceException.class,release::run).getCode());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM mes_route_receipt WHERE stage_id=?",Integer.class,stage).intValue());
        assertEquals(stage,jdbc.queryForObject("SELECT current_stage_id FROM badge_order_flow WHERE workorder_id=?",Long.class,orderId).longValue());
        Map<String,Object> recheck=quality.recheck(check);
        assertEquals(1,((Number)recheck.get("quantity")).intValue());
        assertEquals(true,quality.submit(inspection(recheck,0),image).get("passed"));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM mes_quality_check WHERE stage_id=? AND actor=? AND origin='RECHECK' AND status='PASS' AND quantity=1 AND photo_key IS NOT NULL",Integer.class,stage,inspector).intValue());
    }

    private static void createDepartmentUser(JdbcTemplate jdbc,long id,String code,String permission) {
        jdbc.update("INSERT INTO sys_user(user_id,user_name,nick_name) VALUES (?,?,?)",id,"p0worker"+id,"P0合成岗位");
        jdbc.update("INSERT INTO sys_role(role_id,role_name,role_key,role_sort,status) VALUES (?,?,?,?,?)",id,"P0合成岗位角色","p0role"+id,1,"0");
        Long menu=jdbc.queryForObject("SELECT MIN(menu_id) FROM sys_menu WHERE perms=? AND status='0'",Long.class,permission);
        assertNotNull("isolated seed must contain " + permission,menu);
        jdbc.update("INSERT INTO sys_role_menu(role_id,menu_id) VALUES (?,?)",id,menu);
        jdbc.update("INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?)",id,id);
        assertEquals(1,jdbc.update("INSERT INTO badge_user_department(user_id,workshop_id) SELECT ?,workshop_id FROM md_workshop WHERE workshop_code=? AND enable_flag='Y'",id,code));
    }

    private static void exercisePackagingAndShipping(AnnotationConfigApplicationContext context,JdbcTemplate jdbc,long orderId,long artworkId,long packer,long shipper,boolean strict,MockMultipartFile image) {
        createDepartmentUser(jdbc,packer,"FORGEFLOW-N020","mes:packaging-qc:work");
        createDepartmentUser(jdbc,shipper,"FORGEFLOW-N021","mes:shipping:work");
        PackagingInspectionService packaging=context.getBean(PackagingInspectionService.class);
        ShippingService shipping=context.getBean(ShippingService.class);
        OrderManagementMysqlTest.login(shipper,"mes:shipping:work");
        PackagingInspectionService.ReviewInput first=new PackagingInspectionService.ReviewInput();
        first.batchNo="P0-PACK-60";first.attemptNo=1;first.expected=BigDecimal.valueOf(60);first.actual=first.expected;first.photoPass=true;first.quantityPass=true;
        assertEquals(Integer.valueOf(403),assertThrows(ServiceException.class,()->packaging.review(orderId,first)).getCode());
        OrderManagementMysqlTest.login(packer,"mes:packaging-qc:work");
        PackagingInspectionService.ReviewInput second=new PackagingInspectionService.ReviewInput();
        second.batchNo="P0-PACK-40";second.attemptNo=1;second.expected=BigDecimal.valueOf(40);second.actual=second.expected;second.photoPass=true;second.quantityPass=true;
        CommercePhotos commerce=new CommercePhotos(jdbc,context.getBean(BatchEvidenceStore.class),context.getBean(BadgeFlowActionService.class));
        first.version=jdbc.queryForObject("SELECT version FROM badge_order_flow WHERE workorder_id=?",Long.class,orderId);
        Map<String,Object> partial=packaging.review(orderId,first);
        assertEquals(false,partial.get("canBox"));
        second.version=((Number)partial.get("version")).longValue();
        assertEquals(Integer.valueOf(400),assertThrows(ServiceException.class,()->packaging.review(orderId,second)).getCode());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM mes_packaging_qc_batch WHERE workorder_id=? AND batch_no=?",Integer.class,orderId,second.batchNo).intValue());
        second.photoId=((Number)commerce.upload(orderId,second.version,UUID.randomUUID().toString(),"PACKAGING",image).get("photoId")).longValue();
        Map<String,Object> inspected=packaging.review(orderId,second);
        assertEquals(true,inspected.get("canBox"));
        assertEquals(second.photoId,packaging.review(orderId,second).get("finalPhotoId"));
        if(strict) assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM mes_quality_check q JOIN badge_order_stage s USING(stage_id)"
            +" WHERE s.workorder_id=? AND s.workshop_code_snapshot='FORGEFLOW-N020' AND q.mode='SPECIAL' AND q.status='PASS'",Integer.class,orderId).intValue());
        PackagingInspectionService.BoxInput box=new PackagingInspectionService.BoxInput();
        box.attemptNo=1; box.version=((Number)inspected.get("version")).longValue(); box.operationId=UUID.randomUUID().toString();
        Map<String,Object> boxed=packaging.box(orderId,box);
        assertEquals(100L,((Number)boxed.get("boxedQuantity")).longValue());
        assertEquals(boxed.get("boxes"),packaging.box(orderId,box).get("boxes"));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM mes_box_revision WHERE workorder_id=?",Integer.class,orderId).intValue());
        assertEquals(100L,jdbc.queryForObject("SELECT COALESCE(SUM(actual_quantity),0) FROM mes_packaging_qc_batch WHERE workorder_id=? AND batch_no IN ('P0-PACK-60','P0-PACK-40') AND photo_pass=1 AND quantity_pass=1",Long.class,orderId).longValue());
        assertEquals("FORGEFLOW-N021",jdbc.queryForObject("SELECT s.workshop_code_snapshot FROM badge_order_flow f JOIN badge_order_stage s ON s.stage_id=f.current_stage_id WHERE f.workorder_id=?",String.class,orderId));
        ShippingService.CloseInput close=new ShippingService.CloseInput();close.operationId=UUID.randomUUID().toString();
        close.attemptNo=BigDecimal.ONE;close.artworkId=BigDecimal.valueOf(artworkId);close.carrier="UPS";
        close.shippedQuantity=BigDecimal.valueOf(100);
        close.trackingNo="SYN-"+orderId;close.recipient="合成收件";close.address="合成测试";
        assertEquals(Integer.valueOf(403),assertThrows(ServiceException.class,()->shipping.close(orderId,close)).getCode());
        OrderManagementMysqlTest.login(shipper,"mes:shipping:work");
        assertEquals(Integer.valueOf(409),assertThrows(ServiceException.class,()->shipping.close(orderId,close)).getCode());
        close.expectedVersion=jdbc.queryForObject("SELECT version FROM badge_order_flow WHERE workorder_id=?",Long.class,orderId);
        close.photoId=second.photoId;
        assertEquals(Integer.valueOf(409),assertThrows(ServiceException.class,()->shipping.ship(orderId,close)).getCode());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM mes_shipping_dispatch WHERE workorder_id=?",Integer.class,orderId).intValue());
        close.photoId=((Number)commerce.upload(orderId,close.expectedVersion,UUID.randomUUID().toString(),"SHIPMENT",image).get("photoId")).longValue();
        shipping.ship(orderId,close);
        shipping.ship(orderId,close);
        assertEquals("SHIPPED",jdbc.queryForObject("SELECT flow_status FROM badge_order_flow WHERE workorder_id=?",String.class,orderId));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM badge_order_flow_event WHERE workorder_id=? AND event_type='ORDER_CLOSED'",Integer.class,orderId).intValue());
        assertEquals(shipper,jdbc.queryForObject("SELECT received_by FROM badge_order_stage WHERE workorder_id=? AND workshop_code_snapshot='FORGEFLOW-N021'",Long.class,orderId).longValue());
        assertEquals(shipper,jdbc.queryForObject("SELECT closed_by FROM mes_shipping_dispatch WHERE workorder_id=?",Long.class,orderId).longValue());
    }

    @SuppressWarnings("unchecked")
    private static void verifyTrace(AnnotationConfigApplicationContext context,JdbcTemplate jdbc,long id,long user) {
        WorkshopTrace trace=new WorkshopTrace(jdbc,context.getBean(OrderAccess.class),context.getBean(StagePhotoService.class));
        OrderManagementMysqlTest.login(user,"badge:progress:board");
        Map<String,Object> limited=trace.read(id);
        for(String key:Arrays.asList("platingInspections","returns","dispatches","receipts","packaging","shipped"))
            assertFalse(limited.containsKey(key));
        OrderManagementMysqlTest.login(1,"mes:route:manage");
        Map<String,Object> data=trace.read(id);
        List<Map<String,Object>> returns=(List<Map<String,Object>>)data.get("returns");
        List<Map<String,Object>> checks=(List<Map<String,Object>>)data.get("platingInspections");
        List<Map<String,Object>> receipts=(List<Map<String,Object>>)data.get("receipts");
        List<Map<String,Object>> packs=(List<Map<String,Object>>)data.get("packaging");
        assertEquals(2,packs.size());
        assertEquals("P0-PACK-60",packs.get(0).get("batchKey"));
        assertEquals("P0-PACK-40",packs.get(1).get("batchKey"));
        assertEquals(3,returns.size());
        assertEquals(3,checks.size());
        assertEquals(3,receipts.size());
        Map<String,Object> again=returns.stream().filter(r->r.get("sourceReturnLineId")!=null).findFirst().get();
        assertEquals(5L,((Number)again.get("quantity")).longValue());
        assertTrue(returns.stream().anyMatch(r->again.get("sourceReturnLineId").equals(r.get("returnLineId"))
            &&again.get("dispatchLineId").equals(r.get("dispatchLineId"))&&((Number)r.get("quantity")).longValue()==40L));
        for(Map<String,Object> receipt:receipts) {
            assertTrue(checks.stream().anyMatch(c->c.get("inspectionId").equals(receipt.get("inspectionId"))
                &&c.get("returnLineId").equals(receipt.get("returnLineId"))&&c.get("qualified").equals(receipt.get("received"))));
        }
        assertEquals(100L,receipts.stream().mapToLong(r->((Number)r.get("received")).longValue()).sum());
    }

    @SuppressWarnings("unchecked")
    private static void confirmQualified(PlatingService plating,JdbcTemplate jdbc,long orderId,long returnId,long returnLineId,long quantity,long receiver) {
        long inspectionId=jdbc.queryForObject("SELECT MAX(inspection_id) FROM mes_plating_inspection WHERE return_line_id=?",Long.class,returnLineId);
        PlatingService.HandoffLineInput line=new PlatingService.HandoffLineInput();line.inspectionId=inspectionId;line.quantity=quantity;
        PlatingService.HandoffInput handoff=new PlatingService.HandoffInput();handoff.operationId=UUID.randomUUID().toString();
        handoff.handoffAt="2026-10-29T16:00:00";handoff.nextReceiverId=receiver;handoff.lines=Collections.singletonList(line);
        Map<String,Object> sent=plating.createHandoff(returnId,handoff);
        long handoffId=((Number)sent.get("handoffId")).longValue();
        long handoffLineId=((Number)((List<Map<String,Object>>)sent.get("lines")).get(0).get("handoffLineId")).longValue();
        PlatingService.ConfirmHandoffLineInput received=new PlatingService.ConfirmHandoffLineInput();received.handoffLineId=handoffLineId;received.receivedQuantity=quantity;
        PlatingService.ConfirmHandoffInput confirm=new PlatingService.ConfirmHandoffInput();confirm.operationId=UUID.randomUUID().toString();confirm.lines=Collections.singletonList(received);
        ServiceException self=assertThrows(ServiceException.class,()->plating.confirmHandoff(handoffId,confirm));
        assertEquals(Integer.valueOf(403),self.getCode());
        assertNull(jdbc.queryForObject("SELECT received_by FROM mes_plating_handoff_line WHERE handoff_line_id=?",Long.class,handoffLineId));
        OrderManagementMysqlTest.login(receiver,"badge:flow:receive");
        try { plating.confirmHandoff(handoffId,confirm); }
        finally { OrderManagementMysqlTest.login(1,"*:*:*"); }
        assertEquals("本人签收记录",receiver,jdbc.queryForObject("SELECT received_by FROM mes_plating_handoff_line WHERE handoff_line_id=?",Long.class,handoffLineId).longValue());
    }

    @Test public void createConfirmedBakingIronRouteFromExistingTemplate() {
        Assume.assumeTrue(System.getenv("FORGEFLOW_FLOW_TEST_URL")!=null && System.getenv("FORGEFLOW_ORDER_TEST_ARTWORK_DIR")!=null);
        try (AnnotationConfigApplicationContext context=new AnnotationConfigApplicationContext(Config.class)) {
            OrderManagementMysqlTest.login(1,"*:*:*");
            JdbcTemplate jdbc=context.getBean(JdbcTemplate.class);
            OrderAccess access=context.getBean(OrderAccess.class);
            PlatformTransactionManager tx=context.getBean(PlatformTransactionManager.class);
            BadgeOrderFlowService flows=new BadgeOrderFlowService(context.getBean(com.forgeflow.mes.badge.mapper.BadgeOrderFlowMapper.class),
                context.getBean(com.forgeflow.system.strategy.AutoCodeUtil.class),tx,
                new MockEnvironment().withProperty("forgeflow.flow.scan-base-url","https://example.test").withProperty("forgeflow.flow.enabled","true"),
                new RoutePlanService(jdbc,access));
            for(String craft:new String[]{"烤漆","仿珐琅"}) {
            Map<String,Object> template=jdbc.queryForMap("SELECT id,version FROM mes_route_template WHERE craft=? AND method=? AND needs_print=0 AND enabled=1",craft,"压模");
            Map<String,Object> request=map("createOperationId",UUID.randomUUID().toString(),
                "productionSheet",map("designNo","P0-BAKE","productName","P0 synthetic","businessOrderType","新订",
                    "clientCode","P0-TEST","orderDate","2026-10-28","requestDate","2026-11-15","quantity","100",
                    "processRequirements",craft,"materialDescription","铁","platingRequirements","镍"),
                "orderInfo",map("purchaseOrderNo","P0-BAKE","remark","isolated test"),
                "routeSpec",map("craft",craft,"material","铁","print",false,"reuse",false,
                    "templateId",template.get("id"),"templateVersion",template.get("version"),"extras",Collections.emptyList()));
            long id=((Number)new OrderManagementService(jdbc,flows,access,tx).create(request).get("workorderId")).longValue();
            BadgeFlowOrder order=flows.detail(id);
            assertEquals("multi-v1",order.getTemplateVersion());
            assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM mes_order_route WHERE workorder_id=? AND template_id=? AND template_version=?",Integer.class,id,template.get("id"),template.get("version")).intValue());
            List<String> codes=new ArrayList<>();
            for(BadgeFlowOrder.Stage stage:order.getStages()) codes.add(stage.getWorkshopCodeSnapshot());
            assertEquals("FORGEFLOW-N001",codes.get(0));
            assertEquals("FORGEFLOW-N002",codes.get(1));
            assertEquals("FORGEFLOW-N005",codes.get(2));
            assertEquals(codes.indexOf("FORGEFLOW-N008")+1,codes.indexOf("FORGEFLOW-N009"));
            assertEquals("烤漆".equals(craft),codes.indexOf("FORGEFLOW-N008")<codes.indexOf("FORGEFLOW-N011"));
            }
        } finally { SecurityContextHolder.clearContext(); }
    }
}
