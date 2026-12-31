package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.badge.domain.BadgeFlowActionRequest;
import com.forgeflow.mes.badge.mapper.BadgeOrderFlowMapper;
import com.forgeflow.mes.badge.service.BadgeFlowActionService;
import com.forgeflow.mes.badge.service.BadgeOrderFlowService;
import org.junit.Assume;
import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import com.forgeflow.mes.order.batch.BatchEvidenceStore;
import org.springframework.mock.web.MockMultipartFile;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class PackagingShippingHandoffMysqlTest {
    private final long fixtureBase = 8000000000000L + java.util.concurrent.ThreadLocalRandom.current().nextLong(100000000000L) * 10;
    private final long PRINTER = fixtureBase + 1, PACKER = fixtureBase + 2, SHIPPER = fixtureBase + 3;
    private static final String PRINT_WORK = "mes:printing:work";
    private static final String PACKAGE_WORK = "mes:packaging-qc:work", SHIP_WORK = "mes:shipping:work";
    private final long SERIAL = 810000000L + java.util.concurrent.ThreadLocalRandom.current().nextInt(10000000) * 3L;
    private JdbcTemplate jdbc;
    private TransactionTemplate tx;
    private StageExceptionService handoffs;
    private CommercePhotos photos;
    private long reviewOrder;

    @Test
    public void adjacentWorkbenchesAllowProvisionalWorkAndBlockUnapprovedRelease() throws Exception {
        String url = System.getenv("FORGEFLOW_PACKAGING_HANDOFF_TEST_URL");
        String evidence = System.getenv("FORGEFLOW_PACKAGING_HANDOFF_TEST_EVIDENCE");
        Assume.assumeTrue("Requires the disposable local MySQL schema and a private evidence directory",
                url != null && evidence != null);
        assertTrue(url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/forgeflow_test\\?.+"));
        DriverManagerDataSource source = new DriverManagerDataSource(url, System.getenv("FORGEFLOW_PACKAGING_HANDOFF_TEST_USER"),
            System.getenv("FORGEFLOW_PACKAGING_HANDOFF_TEST_PASSWORD"));
        DataSourceTransactionManager manager = new DataSourceTransactionManager(source);
        jdbc = new JdbcTemplate(source);
        tx = new TransactionTemplate(manager);
        BadgeOrderFlowMapper mapper = new BadgeOrderFlowMapper(jdbc);
        BadgeFlowActionService flow = new BadgeFlowActionService(jdbc,new BadgeOrderFlowService(mapper,null,manager,"",true),manager,true);
        Path work = Files.createDirectories(Paths.get(evidence).resolve(op()));
        OrderArtworkService artwork = new OrderArtworkService(jdbc,null,manager,
            new MockEnvironment().withProperty("forgeflow.order.artwork-dir",work.toString()));
        photos = new CommercePhotos(jdbc,new BatchEvidenceStore(new MockEnvironment()
            .withProperty("forgeflow.batch.evidence-dir",work.resolve("private").toString())),flow);
        PackagingInspectionService packaging = new PackagingInspectionService(jdbc,artwork,flow,photos);
        handoffs = new StageExceptionService(jdbc);
        ReflectionTestUtils.setField(flow,"stageExceptions",handoffs);
        ReflectionTestUtils.setField(packaging,"stageExceptions",handoffs);
        ShippingService shipping = new ShippingService(jdbc,artwork,flow,photos);
        ReflectionTestUtils.setField(shipping,"stageExceptions",handoffs);
        String flag = "forgeflow.flow.stageHandoffs.enabled";
        List<String> previous = jdbc.queryForList("SELECT config_value FROM sys_config WHERE config_key=?",String.class,flag);
        assertTrue("Duplicate handoff setting",previous.size() <= 1);
        try {
            if (previous.isEmpty()) {
                jdbc.update("INSERT INTO sys_config(config_name,config_key,config_value,config_type) VALUES ('Fixture',?,'true','Y')",flag);
            } else {
                jdbc.update("UPDATE sys_config SET config_value='true' WHERE config_key=?",flag);
            }
            long[] fixture = fixture();
            long order = fixture[0], returned = fixture[1], packagingStage = fixture[2], shippingStage = fixture[3];
            jdbc.update("UPDATE pro_workorder SET request_date=DATE_SUB("+WorkshopTime.TODAY+",INTERVAL 2 DAY) WHERE workorder_id=?",order);

            reviewOrder=order;
            login(81012022L,"badge:progress:board");
            rejected(403,() -> handoffs.workbenchOrders("PACKAGING",String.valueOf(SERIAL)));
            login(PACKER,SHIP_WORK);
            assertEquals(0,handoffs.workbenchOrders("SHIPPING",String.valueOf(SERIAL)).get("total"));
            login(PACKER,PACKAGE_WORK);
            assertEquals(1,handoffs.workbenchOrders("PACKAGING",String.valueOf(SERIAL)).get("total"));
            assertEquals(0,handoffs.workbenchOrders("PACKAGING",String.valueOf(SERIAL+1)).get("total"));
            rejected(400,() -> handoffs.workbenchOrders("PACKAGING","9223372036854775808"));
            assertTrue(packaging.orders("").stream().noneMatch(row -> ((Number)row.get("workorderId")).longValue()==order));
            Map<String,Object> waiting = packaging.orders(String.valueOf(SERIAL)).get(0);
            assertEquals(Boolean.FALSE,waiting.get("canReview"));
            assertTrue(waiting.get("reviewBlockedReason").toString().contains("印刷订单"));
            rejected(409,() -> receive(order,packagingStage,10,"BOX-TOO-EARLY"));
            assertEquals("IN_PROGRESS",stageStatus(returned));
            assertEquals("BLOCKED",stageStatus(packagingStage));
            login(PRINTER,PRINT_WORK);
            BadgeFlowActionRequest returnedBatch = new BadgeFlowActionRequest();
            returnedBatch.setExpectedVersion(jdbc.queryForObject("SELECT version FROM badge_order_flow WHERE workorder_id=?",Long.class,order));
            returnedBatch.setOperationId(op());
            returnedBatch.setHandoffQuantity(6);
            flow.stageAction(returned,BadgeFlowActionService.Action.COMPLETE,returnedBatch);
            assertEquals("DONE",stageStatus(returned));
            assertEquals("WAIT_RECEIVE",stageStatus(packagingStage));
            rejected(403,() -> packaging.review(order,review("WRONG-DEPT",10)));

            login(PACKER,PACKAGE_WORK);
            Map<String,Object> ready = packaging.orders("").stream().filter(row -> ((Number)row.get("workorderId")).longValue()==order).findFirst().orElseThrow(AssertionError::new);
            assertEquals(Boolean.TRUE,ready.get("canReview"));
            assertTrue(((List<?>)ready.get("photos")).isEmpty());
            long packagingReceipt = receive(order,packagingStage,4,"BOX-PACK");
            assertEquals("IN_PROGRESS",stageStatus(packagingStage));
            rejected(403,() -> approve(order,packagingReceipt));
            rejected(409,() -> packaging.review(order,review("PACK-FINAL",10)));
            assertEquals(Long.valueOf(0),jdbc.queryForObject("SELECT COUNT(*) FROM mes_packaging_qc_batch WHERE workorder_id=?",Long.class,order));
            PackagingInspectionService.ReviewInput rejectedBatch = review("PACK-REJECTED",4);
            rejectedBatch.photoPass=false;
            rejected(400,() -> packaging.review(order,rejectedBatch));
            rejectedBatch.reason="封口松开";
            packaging.review(order,rejectedBatch);
            assertProduced(order,0);
            PackagingInspectionService.ReviewInput first=review("PACK-FIRST",4);
            packaging.review(order,first);
            packaging.review(order,first);
            assertProduced(order,4);
            assertTrue(packaging.orders("").stream().filter(row -> ((Number)row.get("workorderId")).longValue()==order).findFirst().orElseThrow(AssertionError::new).get("reviewBlockedReason").toString().contains("还差 6 件"));
            long rest = receive(order,packagingStage,6,"BOX-REST");
            PackagingInspectionService.ReviewInput premature=review("PACK-FINAL",6);
            premature.photoId=photo(order,"PACKAGING");
            rejected(409,() -> packaging.review(order,premature));
            assertEquals(Integer.valueOf(0),jdbc.queryForObject("SELECT COUNT(*) FROM mes_commerce_photo WHERE photo_id=? AND subject IS NOT NULL",Integer.class,premature.photoId));
            assertProduced(order,4);
            login(SHIPPER,SHIP_WORK);
            rejected(409,() -> receive(order,shippingStage,8,"BOX-SHIP"));

            login(PRINTER,PRINT_WORK);
            approve(order,packagingReceipt);
            approve(order,rest);
            long artworkId = addArtwork(work,order);
            login(PRINTER,PACKAGE_WORK);
            rejected(403,() -> packaging.photo(order,artworkId));
            login(PACKER,PACKAGE_WORK);
            assertEquals("image/png",packaging.photo(order,artworkId).mime);
            rejected(404,() -> packaging.photo(order,artworkId+1));
            login(SHIPPER,SHIP_WORK);
            assertTrue(shipping.orders("","PENDING").stream().noneMatch(row -> ((Number)row.get("workorderId")).longValue()==order));
            assertEquals(Boolean.FALSE,shipping.orders(String.valueOf(SERIAL),"PENDING").get(0).get("canClose"));
            long shippingReceipt = receive(order,shippingStage,8,"BOX-SHIP");
            assertEquals("IN_PROGRESS",stageStatus(shippingStage));
            rejected(409,() -> shipping.close(order,shipment(artworkId,"SHORT",2)));

            login(PACKER,PACKAGE_WORK);
            rejected(409,() -> approve(order,shippingReceipt));
            PackagingInspectionService.ReviewInput last=review("PACK-FINAL",6);
            rejected(400,()->packaging.review(order,last));
            last.photoId=photo(order,"PACKAGING");
            packaging.review(order,last);
            assertProduced(order,10);
            assertEquals("DONE",stageStatus(packagingStage));
            assertEquals("IN_PROGRESS",stageStatus(shippingStage));
            assertEquals(1L,mapper.boardCount(String.valueOf(SERIAL), BusinessDateRange.UNFILTERED, "OVERDUE"));
            assertEquals(Long.valueOf(shippingStage),jdbc.queryForObject("SELECT current_stage_id FROM badge_order_flow WHERE workorder_id=?",Long.class,order));

            login(SHIPPER,SHIP_WORK);
            rejected(409,() -> shipping.close(order,shipment(artworkId,"SHORT",2)));
            rejected(403,() -> approve(order,shippingReceipt));
            login(PACKER,PACKAGE_WORK);
            approve(order,shippingReceipt);
            login(SHIPPER,SHIP_WORK);
            rejected(409,() -> shipping.close(order,shipment(artworkId,"ENOUGH",0)));
            ShippingService.CloseInput close = shipment(artworkId,"SHORT",2);
            // This also covers orders already waiting to ship when quantity sync is introduced.
            jdbc.update("UPDATE pro_workorder SET quantity_produced=0 WHERE workorder_id=?",order);
            rejected(409,() -> shipping.close(order,close));
            assertEquals(Long.valueOf(0),jdbc.queryForObject("SELECT COUNT(*) FROM mes_shipping_dispatch WHERE workorder_id=?",Long.class,order));
            assertEquals("IN_PROGRESS",stageStatus(shippingStage));
            ShippingService.CloseInput valid=shipment(artworkId,null,0);
            valid.quantityDifference=null;
            valid.trackingNo="SYN-"+order; valid.recipient="合成收件";valid.address="合成测试";
            valid.expectedVersion=version(order);valid.shippedQuantity=BigDecimal.TEN;
            valid.photoId=photo(order,"SHIPMENT");
            rejected(409,()->shipping.ship(order,valid));
            long restReceipt=receive(order,shippingStage,2,"BOX-SHIP-REST");
            login(PACKER,PACKAGE_WORK);
            approve(order,restReceipt);
            PackagingInspectionService.BoxInput box=new PackagingInspectionService.BoxInput();
            box.attemptNo=1;box.version=version(order);box.operationId=op();
            packaging.box(order,box);
            login(SHIPPER,SHIP_WORK);
            valid.expectedVersion=version(order);
            valid.photoId=photo(order,"SHIPMENT");
            valid.shippedQuantity=BigDecimal.valueOf(8);
            rejected(409,()->shipping.ship(order,valid));
            valid.shippedQuantity=BigDecimal.TEN;
            verifyOtherDepartment(order,valid,artworkId);
            String storage=jdbc.queryForObject("SELECT storage_key FROM mes_commerce_photo WHERE photo_id=?",String.class,valid.photoId);
            Path file=work.resolve("private").resolve(storage);
            byte[] original=Files.readAllBytes(file);
            try {
                Files.write(file,new byte[]{0});
                rejected(409,()->shipping.ship(order,valid));
                assertEquals(Integer.valueOf(0),jdbc.queryForObject("SELECT COUNT(*) FROM mes_shipping_dispatch WHERE workorder_id=?",Integer.class,order));
            } finally {Files.write(file,original);}
            assertEquals(1L,mapper.boardCount(String.valueOf(SERIAL), BusinessDateRange.UNFILTERED, "OVERDUE"));
            assertEquals("PENDING",shipping.ship(order,valid).get("customerStatus"));
            assertEquals(0L,mapper.boardCount(String.valueOf(SERIAL), BusinessDateRange.UNFILTERED, "OVERDUE"));
            assertEquals(1L,mapper.boardCount(String.valueOf(SERIAL), BusinessDateRange.UNFILTERED, "SHIPPED"));
            shipping.ship(order,valid);
            valid.trackingNo="OTHER";
            rejected(409,()->shipping.ship(order,valid));
            assertEquals("SHIPPED",jdbc.queryForObject("SELECT flow_status FROM badge_order_flow WHERE workorder_id=?",String.class,order));
            assertEquals(Integer.valueOf(0),jdbc.queryForObject("SELECT COUNT(*) FROM mes_customer_confirmation WHERE workorder_id=?",Integer.class,order));
            assertProduced(order,10);
            assertEquals("DONE",stageStatus(shippingStage));
            assertEquals(Long.valueOf(1),jdbc.queryForObject("SELECT COUNT(*) FROM mes_shipping_dispatch WHERE workorder_id=?",Long.class,order));
            verifyNonPrintingRoute(packaging,artworkId);
        } finally {
            SecurityContextHolder.clearContext();
            if (previous.isEmpty()) {
                jdbc.update("DELETE FROM sys_config WHERE config_key=? AND config_name='Fixture'",flag);
            } else {
                jdbc.update("UPDATE sys_config SET config_value=? WHERE config_key=?",previous.get(0),flag);
            }
            List<Path> files;
            try (Stream<Path> paths = Files.walk(work)) {
                files = paths.sorted(Comparator.reverseOrder()).collect(Collectors.toList());
            }
            for (Path path : files) Files.deleteIfExists(path);
        }
    }

    private void verifyOtherDepartment(long order,ShippingService.CloseInput valid,long artworkId) {
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();
            long other=insert("INSERT INTO md_workshop(workshop_code,workshop_name,enable_flag) VALUES ('FORGEFLOW-N021','合成另一部门','Y')");
            jdbc.update("INSERT INTO badge_user_department(user_id,workshop_id) VALUES (?,?)",fixtureBase+4,other);
            login(fixtureBase+4,SHIP_WORK);
            try {
                ShippingService shipping=new ShippingService(jdbc,null,null,photos);
                assertTrue(shipping.orders(String.valueOf(SERIAL),"PENDING").isEmpty());
                rejected(404,()->shipping.image(order,artworkId,false));
                rejected(403,()->photos.content(order,valid.photoId));
                rejected(403,()->photo(order,"SHIPMENT"));
            } finally { login(SHIPPER,SHIP_WORK); }
        });
    }

    private void verifyNonPrintingRoute(PackagingInspectionService packaging,long foreignArtwork) {
        long[] stages=tx.execute(status -> {
            long coloring=workshop("FORGEFLOW-N014","上色打样样品");
            long packing=jdbc.queryForObject("SELECT workshop_id FROM md_workshop WHERE workshop_code='FORGEFLOW-N020'",Long.class);
            long order=insert("INSERT INTO pro_workorder(workorder_code,workorder_name,order_source,product_id,product_code,product_name,"
                    + "unit_of_measure,quantity,quantity_specified,ancestors,serial_no) VALUES (?,'Direct','SELF',0,'DIRECT','Direct','EA',5,1,'0',?)",
                    op(),SERIAL+2);
            long flow=insert("INSERT INTO badge_order_flow(workorder_id,flow_status,qr_payload,create_operation_id,created_by,created_at,updated_at)"
                    + " VALUES (?,'ACTIVE','Direct',UUID(),1,NOW(),NOW())",order);
            long previous=stage(order,flow,1,coloring,"FORGEFLOW-N014","上色打样样品","DONE");
            long pack=stage(order,flow,2,packing,"FORGEFLOW-N020","包装品检","WAIT_RECEIVE");
            jdbc.update("UPDATE badge_order_flow SET current_stage_id=? WHERE flow_id=?",pack,flow);
            return new long[]{order,previous,pack};
        });
        login(PACKER,PACKAGE_WORK);
        long order=stages[0];
        reviewOrder=order;
        rejected(404,() -> packaging.photo(order,foreignArtwork));
        verifyPackagingQuality(packaging, order);
        PackagingInspectionService.ReviewInput direct=review("DIRECT-PACK",5);
        direct.photoId=photo(order,"PACKAGING");
        Map<String,Object> result=packaging.review(order,direct);
        assertEquals("WAIT_CLOSE",result.get("flowStatus"));
        assertTrue(((List<?>)result.get("photos")).isEmpty());
        assertEquals(Long.valueOf(PACKER),jdbc.queryForObject("SELECT received_by FROM badge_order_stage WHERE stage_id=?",Long.class,stages[2]));
        assertEquals(Long.valueOf(5),jdbc.queryForObject("SELECT quantity FROM mes_stage_exception_case WHERE workorder_id=?"
                + " AND source_stage_id=? AND target_stage_id=? AND kind='DELIVERY' AND status='APPROVED'",Long.class,order,stages[1],stages[2]));
    }

    private void verifyPackagingQuality(PackagingInspectionService packaging, long order) {
        jdbc.update("UPDATE badge_order_flow SET template_version='multi-v1' WHERE workorder_id=?",order);
        jdbc.update("INSERT INTO mes_quality_policy(workorder_id,start_after,enabled,strict_photos,modes,actor)"
                +" VALUES (?,0,1,0,JSON_OBJECT(),?)",order,PACKER);
        {
            PackagingInspectionService.ReviewInput input=review("DIRECT-PACK",5);
            input.actual=BigDecimal.valueOf(4);
            input.quantityPass=false;
            input.photoPass=false;
            input.reason="包装破损";
            RuntimeException error=assertThrows(RuntimeException.class,() -> packaging.review(order,input));
            assertEquals("请完成本次质检",error.getMessage());
            Map<?,?> data=(Map<?,?>)ReflectionTestUtils.getField(error,"data");
            assertEquals(4,data.get("quantity"));
            assertEquals(4,data.get("existingRejected"));
            assertEquals(true,data.get("photoRequired"));
        }
        assertEquals(Integer.valueOf(0),jdbc.queryForObject("SELECT COUNT(*) FROM mes_packaging_qc_batch WHERE workorder_id=?",Integer.class,order));
        PackagingInspectionService.ReviewInput shortage=review("DIRECT-SHORT",5);
        shortage.actual=BigDecimal.valueOf(4);
        shortage.quantityPass=false;
        shortage.reason="数量短缺";
        packaging.review(order,shortage);
        assertEquals(Integer.valueOf(0),jdbc.queryForObject("SELECT COUNT(*) FROM mes_packaging_qc_batch WHERE workorder_id=? AND quantity_pass=1",Integer.class,order));
        jdbc.update("INSERT INTO mes_quality_check(stage_id,attempt_no,batch_key,check_key,round_no,policy_id,mode,origin,"
                +"quantity,rejected,status,reason,disposition,remark,actor,operation_id,request_hash) "
                +"SELECT s.stage_id,s.attempt_no,'PHONE-A',SHA2(UUID(),256),1,p.id,'SPECIAL','INLINE',5,2,'OPEN','划痕',"
                +"'REWORK','',?,UUID(),SHA2(UUID(),256) FROM mes_quality_policy p JOIN badge_order_stage s USING(workorder_id)"
                +" WHERE p.workorder_id=? AND s.workshop_code_snapshot='FORGEFLOW-N020'",PACKER,order);
        try {
            RuntimeException blocked=assertThrows(RuntimeException.class,() -> packaging.review(order,review("PHONE-B",5)));
            assertTrue(blocked.getMessage().contains("完成返工和复检"));
        } finally {
            jdbc.update("DELETE c FROM mes_quality_check c JOIN badge_order_stage s USING(stage_id) WHERE s.workorder_id=?",order);
        }
        jdbc.update("UPDATE mes_quality_policy SET enabled=0 WHERE workorder_id=?",order);
    }

    private long addArtwork(Path root,long order) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(10,10,BufferedImage.TYPE_INT_RGB),"png",bytes);
        String key = "orders/" + order + "/" + op() + ".png";
        Files.createDirectories(root.resolve(key).getParent());
        Files.write(root.resolve(key),bytes.toByteArray());
        return tx.execute(status -> insert("INSERT INTO pro_workorder_artwork(workorder_id,upload_operation_id,uploaded_by,original_name,storage_key,"
                + "mime_type,size_bytes,sha256,width_px,height_px,status,created_at) VALUES (?,UUID(),1,'reference.png',?,'image/png',?,?,10,10,'READY',NOW())",
                order,key,bytes.size(),OrderFields.sha(bytes.toByteArray())));
    }

    private long[] fixture() {
        return tx.execute(status -> {
            long sendDept = workshop("FORGEFLOW-N016","去印刷");
            long returnDept = workshop("FORGEFLOW-N017","印刷回");
            long packagingDept = workshop("FORGEFLOW-N020","包装品检");
            long shippingDept = workshop("FORGEFLOW-N021","出货");
            jdbc.update("INSERT INTO badge_user_department(user_id,workshop_id) VALUES (?,?),(?,?),(?,?)",
                    PRINTER,returnDept,PACKER,packagingDept,SHIPPER,shippingDept);
            long order = insert("INSERT INTO pro_workorder(workorder_code,workorder_name,order_source,product_id,product_code,product_name,"
                + "unit_of_measure,quantity,quantity_specified,ancestors,serial_no) VALUES (?,'Fixture','SELF',0,'FIXTURE','Fixture','EA',10,1,'0',?)",op(),SERIAL);
            jdbc.update("INSERT INTO pro_workorder(workorder_code,workorder_name,order_source,product_id,product_code,product_name,"
                + "unit_of_measure,quantity,quantity_specified,ancestors,serial_no) VALUES (?,'Legacy fixture','SELF',0,'FIXTURE','Fixture','EA',10,1,'0',?)",op(),SERIAL+1);
            long flow = insert("INSERT INTO badge_order_flow(workorder_id,flow_status,qr_payload,create_operation_id,created_by,created_at,updated_at)"
                + " VALUES (?,'ACTIVE','Fixture',UUID(),1,NOW(),NOW())",order);
            long sent = stage(order,flow,1,sendDept,"FORGEFLOW-N016","去印刷","DONE");
            long returned = stage(order,flow,2,returnDept,"FORGEFLOW-N017","印刷回","IN_PROGRESS");
            long pack = stage(order,flow,3,packagingDept,"FORGEFLOW-N020","包装品检","BLOCKED");
            long ship = stage(order,flow,4,shippingDept,"FORGEFLOW-N021","出货","BLOCKED");
            jdbc.update("INSERT INTO mes_print_production_movement(stage_id,attempt_no,operation_id,workorder_id,quantity,actor_id)"
                + " VALUES (?,1,UUID(),?,10,?),(?,1,UUID(),?,4,?)",sent,order,PRINTER,returned,order,PRINTER);
            jdbc.update("UPDATE badge_order_flow SET current_stage_id=? WHERE flow_id=?",returned,flow);
            return new long[]{order,returned,pack,ship};
        });
    }

    private long workshop(String code, String label) {
        List<Long> ids = jdbc.queryForList("SELECT workshop_id FROM md_workshop WHERE workshop_code=?",Long.class,code);
        if (ids.isEmpty()) {
            return insert("INSERT INTO md_workshop(workshop_code,workshop_name) VALUES (?,?)",code,label);
        }
        assertEquals("Expected one workshop for " + code,1,ids.size());
        return ids.get(0);
    }

    private long stage(long order,long flow,int seq,long workshop,String code,String label,String status) {
        return insert("INSERT INTO badge_order_stage(workorder_id,flow_id,seq_no,workshop_id,workshop_code_snapshot,"
                + "workshop_name_snapshot,stage_status,updated_at) VALUES (?,?,?,?,?,?,?,NOW())",order,flow,seq,workshop,code,label,status);
    }

    private long insert(String sql,Object... args) {
        assertEquals(1,jdbc.update(sql,args));
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
    }

    private void assertProduced(long order, long expected) {
        assertEquals(Long.valueOf(expected),jdbc.queryForObject(
                "SELECT quantity_produced FROM pro_workorder WHERE workorder_id=?",Long.class,order));
    }

    private String stageStatus(long stage) {
        return jdbc.queryForObject("SELECT stage_status FROM badge_order_stage WHERE stage_id=?",String.class,stage);
    }

    @SuppressWarnings("unchecked")
    private long receive(long order,long target,long quantity,String reference) {
        StageExceptionService.Input in = input();
        in.stageId=target; in.attemptNo=1; in.quantity=quantity; in.reference=reference;
        Map<String,Object> updated = tx.execute(status -> handoffs.action(order,"exception-receive",in));
        return ((List<Map<String,Object>>)updated.get("exceptionReceipts")).stream()
                .filter(receipt -> reference.equals(receipt.get("reference")))
                .mapToLong(receipt -> ((Number)receipt.get("receiptId")).longValue()).findFirst().getAsLong();
    }

    private void approve(long order,long id) {
        StageExceptionService.Input in = input();
        in.receiptId=id; in.accepted=true;
        tx.executeWithoutResult(status -> handoffs.action(order,"approve-exception",in));
    }

    private static StageExceptionService.Input input() {
        StageExceptionService.Input in = new StageExceptionService.Input();
        in.operationId=op(); in.reason="Fixture";
        return in;
    }

    private long version(long order) { return jdbc.queryForObject("SELECT version FROM badge_order_flow WHERE workorder_id=?",Long.class,order); }

    private long photo(long order,String purpose) {
        try {
            ByteArrayOutputStream data=new ByteArrayOutputStream();
            ImageIO.write(new BufferedImage(12,12,BufferedImage.TYPE_INT_RGB),"png",data);
            MockMultipartFile file=new MockMultipartFile("file","proof.png","image/png",data.toByteArray());
            return ((Number)photos.upload(order,version(order),op(),purpose,file).get("photoId")).longValue();
        } catch (java.io.IOException failure) { throw new AssertionError(failure); }
    }

    private PackagingInspectionService.ReviewInput review(String batch,int quantity) {
        PackagingInspectionService.ReviewInput in = new PackagingInspectionService.ReviewInput();
        in.version=version(reviewOrder);
        in.batchNo=batch; in.attemptNo=1; in.actual=BigDecimal.valueOf(quantity); in.expected=in.actual;
        in.photoPass=true; in.quantityPass=true;
        return in;
    }

    private static ShippingService.CloseInput shipment(long artwork,String result,int difference) {
        ShippingService.CloseInput in = new ShippingService.CloseInput();
        in.operationId=op(); in.artworkId=BigDecimal.valueOf(artwork); in.attemptNo=BigDecimal.ONE;
        in.carrier="UPS"; in.quantityResult=result; in.quantityDifference=BigDecimal.valueOf(difference);
        return in;
    }

    private static String op() {return UUID.randomUUID().toString();}
    private static void rejected(int status,Runnable action) {
        assertEquals(Integer.valueOf(status),assertThrows(ServiceException.class,action::run).getCode());
    }

    private static void login(long actor,String permission) {
        SysUser user = new SysUser(); user.setUserId(actor); user.setUserName("packaging-handoff-fixture");
        LoginUser principal = new LoginUser(actor,1L,user,Collections.singleton(permission));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal,null,Collections.emptyList()));
    }
}
