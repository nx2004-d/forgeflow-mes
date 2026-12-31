package com.forgeflow.mes.order.boxing;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import org.junit.Assume;
import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import static org.junit.Assert.*;

public class BoxTraceMysqlTest {
    private final ObjectMapper json = new ObjectMapper();
    private JdbcTemplate db;

    @Test public void traceAndCorrectWithoutChangingSourceRecords() {
        String url = System.getenv("FORGEFLOW_PACKAGING_HANDOFF_TEST_URL");
        Assume.assumeTrue("Requires local disposable MySQL", url != null);
        assertTrue(url.matches("jdbc:mysql://127[.]0[.]0[.]1:[0-9]+/forgeflow_test([?].+)?"));
        DriverManagerDataSource source = new DriverManagerDataSource(url,
                System.getenv("FORGEFLOW_PACKAGING_HANDOFF_TEST_USER"), System.getenv("FORGEFLOW_PACKAGING_HANDOFF_TEST_PASSWORD"));
        db = new JdbcTemplate(source);
        assertEquals("forgeflow_test", db.queryForObject("SELECT DATABASE()", String.class));
        BoxTraceController controller = new BoxTraceController(db);
        String code = UUID.randomUUID().toString();
        try {
            new TransactionTemplate(new DataSourceTransactionManager(source)).execute(status -> {
                status.setRollbackOnly();
                long order = fixture(code);
                long other = fixture(UUID.randomUUID().toString());
                login(2L);
                assertEquals(Integer.valueOf(403), assertThrows(ServiceException.class, () -> controller.detail(order)).getCode());
                login(1L);
                BoxTraceController.State state = state(controller, order);
                assertEquals(2, state.getBatches().size());
                long a = state.getBatches().iterator().next().id;
                long b = state.getBatches().stream().skip(1).findFirst().get().id;
                long h = state.getReceipts().iterator().next().id;
                long foreign = state(controller, other).getReceipts().iterator().next().id;
                ObjectNode request = box("A", 0);
                line(request, a, h, 3);
                line(request, b, h, 2);
                assertThrows(ServiceException.class, () -> controller.save(other, request));
                assertThrows(ServiceException.class, () -> controller.save(order, line(box("C", 0), a, foreign, 1)));
                String versionQuery="SELECT version FROM badge_order_flow WHERE workorder_id=?";
                long before=db.queryForObject(versionQuery,Long.class,order);
                controller.save(order, request);
                controller.save(order, request);
                assertEquals(before+1,db.queryForObject(versionQuery,Long.class,order).longValue());
                assertEquals(1, state(controller, order).history.size());
                assertThrows(ServiceException.class, () -> controller.save(order, line(box("B", 0), a, h, 1)));
                assertThrows(ServiceException.class, () -> controller.save(order, line(box("B", 0), a, null, 3)));
                controller.save(order, line(box("B", 0), a, null, 2));
                db.update("UPDATE mes_plating_handoff_line SET received_quantity=4 WHERE handoff_line_id=?", h);
                assertTrue(state(controller, order).history.get(1).lines.get(0).invalid);
                controller.save(order, line(box("A", 1), b, h, 4));
                state = state(controller, order);
                assertEquals(3, state.history.size());
                assertFalse(state.history.get(0).lines.get(0).invalid);
                assertFalse(state.history.get(2).active);
                assertEquals(3, state.getBatches().iterator().next().remaining);
                controller.save(order, box("A", 2));
                assertEquals(4, state(controller, order).getReceipts().iterator().next().remaining);
                db.update("UPDATE badge_order_stage SET attempt_no=2 WHERE workorder_id=? AND workshop_code_snapshot='FORGEFLOW-N020'", order);
                assertTrue(state(controller, order).history.get(2).lines.get(0).invalid);
                db.update("UPDATE pro_workorder SET status='HISTORICAL_UNACTIVATED' WHERE workorder_id=?", order);
                assertTrue(state(controller, order).blockedReason.contains("未启用"));
                assertThrows(ServiceException.class, () -> controller.save(order, box("B", 1)));
                return null;
            });
            assertEquals(Integer.valueOf(0), db.queryForObject("SELECT COUNT(*) FROM pro_workorder WHERE workorder_code=?", Integer.class, code));
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private BoxTraceController.State state(BoxTraceController controller, long id) {
        return (BoxTraceController.State) controller.detail(id).get("data");
    }

    private static void login(long id) {
        SysUser user = new SysUser();
        user.setUserId(id);
        user.setUserName("box-fixture");
        LoginUser principal = new LoginUser(id,1L,user,Collections.singleton("*:*:*"));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal,null,Collections.emptyList()));
    }

    private ObjectNode box(String boxNo, int revision) {
        ObjectNode node = json.createObjectNode().put("boxNo",boxNo).put("revision",revision)
            .put("reason","fixture").put("operationId", UUID.randomUUID().toString());
        node.putArray("lines");
        return node;
    }

    private ObjectNode line(ObjectNode node, long batch, Long receipt, int count) {
        node.withArray("lines").addObject().put("batchId",batch).put("handoffLineId",receipt).put("quantity",count);
        return node;
    }

    private long insert(String sql, Object... args) {
        assertEquals(1,db.update(sql,args));
        return db.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private long fixture(String code) {
        long order = insert("INSERT INTO pro_workorder(workorder_code,workorder_name,order_source,product_id,product_code,product_name,"
            + "unit_of_measure,quantity,ancestors,serial_no,status) VALUES (?,'Box','SELF',0,'FIXTURE','Box','EA',10,'0',?,'CONFIRMED')",
            code,ThreadLocalRandom.current().nextInt(850000000,860000000));
        long flow = insert("INSERT INTO badge_order_flow(workorder_id,flow_status,qr_payload,create_operation_id,created_by,created_at,updated_at)"
            + " VALUES (?,'ACTIVE','Fixture',UUID(),1,NOW(),NOW())",order);
        String stage = "INSERT INTO badge_order_stage(workorder_id,flow_id,seq_no,workshop_id,workshop_code_snapshot,"
            + "workshop_name_snapshot,stage_status,updated_at) VALUES (?,?,?,1,?,'Fixture','DONE',NOW())";
        long plating = insert(stage,order,flow,1,"FORGEFLOW-N008");
        long pack = insert(stage,order,flow,2,"FORGEFLOW-N020");
        for (String label : new String[]{"X","Y"}) {
            insert("INSERT INTO mes_packaging_qc_batch(workorder_id,stage_id,attempt_no,batch_no,expected_quantity,"
                + "actual_quantity,photo_pass,quantity_pass,reason,reviewed_by) VALUES (?,?,1,?,5,5,1,1,'',1)",order,pack,label);
        }
        long dispatch = insert("INSERT INTO mes_plating_dispatch(dispatch_no,stage_key,supplier_name,sent_at,expected_return_at,"
            + "status,created_by,operation_id) VALUES (REPLACE(UUID(),'-',''),'BEFORE','Fixture',NOW(),NOW(),'DONE',1,UUID())");
        long dl = insert("INSERT INTO mes_plating_dispatch_line(dispatch_id,workorder_id,stage_id,stage_attempt_no,stage_version,"
            + "sent_quantity,source_batch) VALUES (?,?,?,1,1,5,'fixture')",dispatch,order,plating);
        long returned = insert("INSERT INTO mes_plating_return(dispatch_id,received_at,created_by,operation_id) VALUES (?,NOW(),1,UUID())",dispatch);
        long rl = insert("INSERT INTO mes_plating_return_line(return_id,dispatch_line_id,quantity) VALUES (?,?,5)",returned,dl);
        long inspected = insert("INSERT INTO mes_plating_inspection(return_line_id,quantity,qualified_quantity,replate_quantity,"
            + "defect_quantity,inspected_at,created_by,operation_id) VALUES (?,5,5,0,0,NOW(),1,UUID())",rl);
        long handed = insert("INSERT INTO mes_plating_handoff(dispatch_id,return_id,handoff_at,next_stage_id,next_stage_name,status,"
            + "created_by,operation_id) VALUES (?,?,NOW(),?,'Fixture','CONFIRMED',1,UUID())",dispatch,returned,pack);
        insert("INSERT INTO mes_plating_handoff_line(handoff_id,inspection_id,quantity,received_quantity,received_at)"
            + " VALUES (?,?,5,5,NOW())",handed,inspected);
        return order;
    }
}
