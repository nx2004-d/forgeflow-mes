package com.forgeflow.mes.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.order.batch.BatchEvidenceStore;
import org.junit.Assume;
import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class CoatingProofPhotosMysqlTest {
    private JdbcTemplate jdbc;

    @Test
    public void confirmationPublishesPhotosToTheExactPlatingStageAndProtectsOtherLots() throws Exception {
        String url = System.getenv("FORGEFLOW_COATING_PROOF_TEST_URL");
        String evidence = System.getenv("FORGEFLOW_COATING_PROOF_TEST_EVIDENCE");
        Assume.assumeTrue("Requires a disposable loopback MySQL schema and separate evidence folder",
                url != null && evidence != null);
        assertTrue(url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/forgeflow_test\\?.+"));
        DriverManagerDataSource source = new DriverManagerDataSource(url, System.getenv("FORGEFLOW_COATING_PROOF_TEST_USER"),
                System.getenv("FORGEFLOW_COATING_PROOF_TEST_PASSWORD"));
        DataSourceTransactionManager manager = new DataSourceTransactionManager(source);
        jdbc = new JdbcTemplate(source);
        Path folder = Paths.get(evidence).resolve(uuid());
        Path uploads = folder.resolve("uploads");
        StagePhotoService photos = new StagePhotoService(jdbc, new OrderAccess(jdbc, null),
                new BatchEvidenceStore(new MockEnvironment().withProperty("forgeflow.batch.evidence-dir", folder.toString())), manager);
        CoatingService service = new CoatingService(jdbc);
        ReflectionTestUtils.setField(service, "stagePhotos", photos);
        CoatingController controller = new CoatingController(service, new PlatingRequestService(jdbc, new ObjectMapper().findAndRegisterModules(), manager));
        MockMultipartFile camera = image("camera.png");
        MockMultipartFile album = image("album.png");
        List<byte[]> originals = Arrays.asList(camera.getBytes(), album.getBytes());
        try {
            new TransactionTemplate(manager).executeWithoutResult(transaction -> {
                transaction.setRollbackOnly();
                login(1L, "*:*:*");
                verifyProof("FORGEFLOW-N008", "BEFORE", 2, controller, photos, camera, album, originals);
                verifyProof("FORGEFLOW-N009", "AFTER", 3, controller, photos, camera, album, originals);
            });
            try (Stream<Path> remaining = Files.list(uploads)) {
                assertEquals("An uncommitted proof leaves no private photo files", 0, remaining.count());
            }
        } finally {
            SecurityContextHolder.clearContext();
            Files.deleteIfExists(uploads);
            Files.deleteIfExists(folder);
        }
    }

    @SuppressWarnings("unchecked")
    private void verifyProof(String workshop, String stageKey, int attempt, CoatingController controller,
                             StagePhotoService photos, MockMultipartFile camera, MockMultipartFile album, List<byte[]> originals) {
        String orderCode = "PROOF-" + uuid();
        long order = insert("INSERT INTO pro_workorder(workorder_code,workorder_name,order_source,product_id,product_code,product_name,"
                + "unit_of_measure,quantity,ancestors) VALUES (?,?,'SELF',0,'FIXTURE','试件','EA',20,'0')", orderCode, orderCode);
        long flow = insert("INSERT INTO badge_order_flow(workorder_id,flow_status,qr_payload,create_operation_id,created_by,created_at,updated_at)"
                + " VALUES (?,'ACTIVE','FIXTURE',UUID(),1,NOW(),NOW())", order);
        long stage = stage(order, flow, 1, workshop, "IN_PROGRESS", attempt);
        long target = stage(order, flow, 2, "FORGEFLOW-N011", "BLOCKED", 1);
        jdbc.update("UPDATE badge_order_flow SET current_stage_id=? WHERE flow_id=?", stage, flow);
        jdbc.update("INSERT INTO mes_plating_route_confirmation(stage_id,next_stage_id,actor_id,note) VALUES (?,?,1,'fixture')", stage, target);
        jdbc.update("INSERT INTO mes_coat_route(source_stage_id,target_stage_id,check_mode,actor_id,basis,arrival_only)"
                + " VALUES (?,?,'REQUIRED',1,'fixture',1)", stage, target);
        long dispatch = insert("INSERT INTO mes_plating_dispatch(dispatch_no,stage_key,supplier_name,sent_at,status,created_by,operation_id)"
                + " VALUES (?,?,'fixture',NOW(),'SENT',1,UUID())", uuid().substring(0, 24), stageKey);
        long line = insert("INSERT INTO mes_plating_dispatch_line(dispatch_id,workorder_id,stage_id,stage_attempt_no,stage_version,sent_quantity)"
                + " VALUES (?,?,?,?,0,20)", dispatch, order, stage, attempt);
        long returned = insert("INSERT INTO mes_plating_return(dispatch_id,received_at,created_by,operation_id) VALUES (?,NOW(),1,UUID())", dispatch);
        long lot = insert("INSERT INTO mes_plating_return_line(return_id,dispatch_line_id,quantity) VALUES (?,?,12)", returned, line);
        long otherLot = insert("INSERT INTO mes_plating_return_line(return_id,dispatch_line_id,quantity) VALUES (?,?,8)", returned, line);

        CoatingService access = new CoatingService(jdbc);
        ReflectionTestUtils.setField(access, "stagePhotos", photos);
        Map<String,Object> detail = access.arrivalLot(lot);
        assertEquals(true, detail.get("canReceive"));
        assertEquals(true, detail.get("canMakeup"));
        assertEquals(0L, number(access.reminders().get("pendingApprovalCount")));
        assertEquals(0L, number(access.workbench(orderCode, 1, 20, true, true).get("total")));
        login(81004002L, "badge:flow:receive");
        assertEquals(0L, number(access.workbench(orderCode, 1, 20, false, true).get("total")));
        assertEquals(Integer.valueOf(403), assertThrows(ServiceException.class, () -> access.arrivalLot(lot)).getCode());
        login(1L, "*:*:*");

        CoatingService.Input missing = new CoatingService.Input();
        missing.operationId = uuid();
        missing.quantity = 12L;
        missing.evidenceType = "INSPECT_NOW";
        missing.basis = "Fixture";
        assertEquals(Integer.valueOf(400), assertThrows(ServiceException.class,
                () -> controller.replayProof(lot, missing.operationId, missing)).getCode());
        assertEquals(0L, number(jdbc.queryForObject("SELECT COUNT(*) FROM mes_coat_event WHERE return_line_id=?", Long.class, lot)));
        String operation = uuid();
        Map<String,Object> result = data(controller.proof(lot, operation, operation, 12L, "INSPECT_NOW", "Fixture",
                null, null, null, null, Arrays.asList(camera, album)));
        List<Map<String,Object>> proof = (List<Map<String,Object>>) result.get("proofPhotos");
        assertEquals(2, proof.size());
        assertEquals(12L, number(result.get("proofQuantity")));
        for (int i = 0; i < proof.size(); i++) {
            Map<String,Object> photo = proof.get(i);
            long photoId = Long.parseLong((String) photo.get("photoId"));
            assertEquals(stage, number(photo.get("stageId")));
            assertEquals(attempt, number(photo.get("attemptNo")));
            byte[] expected = originals.get(i);
            assertArrayEquals(expected, controller.proofPhoto(lot, photoId).getBody());
            assertArrayEquals(expected, (byte[])photos.content(order, photoId).get("bytes"));
            assertEquals(Integer.valueOf(404), assertThrows(ServiceException.class,
                    () -> controller.proofPhoto(otherLot, photoId)).getCode());
        }
        assertEquals(2, photos.list(order).size());
        Map<String,Object> replay = data(controller.proof(lot, operation, operation, 12L, "INSPECT_NOW", "Fixture",
                null, null, null, null, Arrays.asList(camera, album)));
        assertEquals(Boolean.TRUE, replay.get("replayed"));
        assertEquals(2, photos.list(order).size());
        assertEquals(Integer.valueOf(409), assertThrows(ServiceException.class,
                () -> controller.proof(lot, operation, operation, 12L, "INSPECT_NOW", "Fixture",
                        null, null, null, null, Collections.singletonList(album))).getCode());
        assertEquals(1L, number(jdbc.queryForObject("SELECT COUNT(*) FROM mes_coat_event WHERE return_line_id=?", Long.class, lot)));
        assertEquals(stage, number(jdbc.queryForObject("SELECT current_stage_id FROM badge_order_flow WHERE flow_id=?", Long.class, flow)));
        StagePhotoService.PreparedPhoto ordinary = StagePhotoService.prepare(camera);
        String ordinaryOperation = uuid();
        photos.saveMouldAttachment(order, stage, attempt, ordinaryOperation, ordinary.sha, ordinary, false);
        long ordinaryId = number(jdbc.queryForObject("SELECT photo_id FROM badge_order_stage_photo WHERE operation_id=?", Long.class, ordinaryOperation))*2;
        long proofId = Long.parseLong((String)proof.get(0).get("photoId"));
        assertEquals(Integer.valueOf(404), assertThrows(ServiceException.class,
                () -> photos.removeMouldGalleryPhoto(order, stage, attempt, proofId, uuid(), ordinary.sha)).getCode());
        login(81004001L, "mes:plating:work");
        assertEquals(Integer.valueOf(403), assertThrows(ServiceException.class,
                () -> controller.proofPhoto(lot, proofId)).getCode());
        login(1L, "*:*:*");
        jdbc.update("UPDATE badge_order_stage SET attempt_no=attempt_no+1 WHERE stage_id=?", stage);
        List<Map<String,Object>> history = photos.list(order);
        assertEquals(2, history.size());
        for (Map<String,Object> photo : history) {
            assertEquals("COATING_PROOF", photo.get("kind"));
            assertEquals(attempt, number(photo.get("attemptNo")));
        }
        assertArrayEquals(originals.get(0), (byte[])photos.content(order, proofId).get("bytes"));
        assertEquals(Integer.valueOf(404), assertThrows(ServiceException.class, () -> photos.content(order, ordinaryId)).getCode());
    }

    private long stage(long order,long flow,int sequence,String workshop,String status,int attempt) {
        List<Long> departments = jdbc.queryForList("SELECT workshop_id FROM md_workshop WHERE workshop_code=?", Long.class, workshop);
        long department = departments.isEmpty() ? insert("INSERT INTO md_workshop(workshop_code,workshop_name) VALUES (?,?)", workshop, workshop) : departments.get(0);
        return insert("INSERT INTO badge_order_stage(workorder_id,flow_id,seq_no,workshop_id,workshop_code_snapshot,"
                + "workshop_name_snapshot,stage_status,attempt_no,updated_at) VALUES (?,?,?,?,?,?,?,?,NOW())",
                order, flow, sequence, department, workshop, workshop, status, attempt);
    }

    private long insert(String sql, Object... args) {
        assertEquals(1, jdbc.update(sql, args));
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private static long number(Object value) {
        return ((Number)value).longValue();
    }

    @SuppressWarnings("unchecked")
    private static Map<String,Object> data(Map<String,Object> response) {
        return (Map<String,Object>)response.get("data");
    }

    private static MockMultipartFile image(String name) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        BufferedImage image = new BufferedImage(16, 10, BufferedImage.TYPE_INT_RGB);
        image.setRGB(1, 1, name.hashCode());
        ImageIO.write(image, "png", bytes);
        return new MockMultipartFile("files", name, "image/png", bytes.toByteArray());
    }

    private static String uuid() {
        return UUID.randomUUID().toString();
    }

    private static void login(long actor, String permission) {
        SysUser user = new SysUser();
        user.setUserId(actor);
        user.setUserName("coating-proof-fixture");
        LoginUser login = new LoginUser(actor, 1L, user, Collections.singleton(permission));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(login, null, Collections.emptyList()));
    }
}
