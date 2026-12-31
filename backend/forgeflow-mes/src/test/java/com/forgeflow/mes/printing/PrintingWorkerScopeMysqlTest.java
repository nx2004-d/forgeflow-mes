package com.forgeflow.mes.printing;

import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import org.junit.After;
import org.junit.Assume;
import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class PrintingWorkerScopeMysqlTest {
    private static final long SAMPLE = 81132115L, SEND = 81132116L, RETURN = 81132117L, OTHER = 81132119L;
    private final String code = UUID.randomUUID().toString();
    private final Map<Long,String> imported = new HashMap<>();
    private JdbcTemplate jdbc;
    private PrintingTaskService tasks;
    private PrintingArrivalDispatchController dispatch;
    private long order;

    @After
    public void clearLogin() { SecurityContextHolder.clearContext(); }

    @Test
    public void liveOrdersRespectWorkshopAndCurrentAssignmentWithoutNarrowingTheArchive() {
        String url = System.getenv("FORGEFLOW_PRINTING_HANDOFF_TEST_URL");
        Assume.assumeTrue("Requires a disposable local MySQL database",url != null);
        assertTrue(url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/forgeflow_test\\?.+"));
        DriverManagerDataSource source = new DriverManagerDataSource(url,System.getenv("FORGEFLOW_PRINTING_HANDOFF_TEST_USER"),
            System.getenv("FORGEFLOW_PRINTING_HANDOFF_TEST_PASSWORD"));
        jdbc = new JdbcTemplate(source);
        PrintingArchiveService archive = new PrintingArchiveService(jdbc,null,new MockEnvironment()) {
            @Override Map<Long,String> importedOrderDesigns() { return imported; }
        };
        tasks = new PrintingTaskService(jdbc,null,archive,null);
        dispatch = new PrintingArrivalDispatchController(jdbc,tasks,null);
        new TransactionTemplate(new DataSourceTransactionManager(source)).execute(tx -> {
            tx.setRollbackOnly();
            order = insert("INSERT INTO pro_workorder(workorder_code,workorder_name,order_source,product_id,product_code,"
                + "product_name,unit_of_measure,ancestors,design_no,create_time)"
                + " VALUES (?,'Test','SELF',0,'TEST','Test','EA','0','981214A01','2026-12-14 12:00:00')",code);
            long flow = insert("INSERT INTO badge_order_flow(workorder_id,flow_status,qr_payload,create_operation_id,"
                + "created_by,created_at,updated_at) VALUES (?,'ACTIVE','Test',UUID(),1,NOW(),NOW())",order);
            long sample = stage(flow,15,SAMPLE), send = stage(flow,16,SEND), returned = stage(flow,17,RETURN);
            current(flow,sample);
            assign(sample,1,"first-");
            login(OTHER);
            assertEquals("first-" + code,queued().get("personName"));
            assertEquals("FORGEFLOW-N015",grouped("OPEN",null).get(0).get("printingStage"));

            // Keep the previous assignment open and force an equal timestamp across the rework boundary.
            jdbc.update("UPDATE badge_order_stage s JOIN mes_print_assignment a ON a.workorder_id=s.workorder_id"
                + " SET s.attempt_no=2,s.handed_off_at=a.created_at WHERE s.stage_id=?",sample);
            assertHidden();
            login(SAMPLE);
            assertNull(queued().get("personName"));
            assertNull(queued().get("personIds"));
            assertEquals(0,((Number)queued().get("sampleAssigned")).intValue());
            assertEquals(1,((Number)queued().get("needsDispatch")).intValue());
            long second = assign(sample,2,"second-");
            login(OTHER);
            assertEquals("second-" + code,queued().get("personName"));
            assertEquals(Long.toString(second),queued().get("personIds"));
            assertEquals(1,((Number)queued().get("sampleAssigned")).intValue());

            jdbc.update("UPDATE mes_print_task t JOIN mes_print_assignment a ON a.assignment_id=t.assignment_id"
                + " SET t.task_status='DONE' WHERE a.workorder_id=?",order);
            current(flow,send);
            assertHidden();
            login(SEND);
            assertTrue(queued().get("personName").toString().contains("second-" + code));
            assertEquals("FORGEFLOW-N016",grouped("OPEN",null).get(0).get("printingStage"));
            current(flow,returned);
            assertHidden();
            login(RETURN);
            assertEquals("FORGEFLOW-N017",grouped("OPEN",null).get(0).get("printingStage"));
            login(OTHER,"badge:progress:report:any");
            assertEquals("FORGEFLOW-N017",queued().get("stageCode"));
            assertEquals("FORGEFLOW-N017",grouped("OPEN",null).get(0).get("printingStage"));
            login(1L);
            assertEquals("FORGEFLOW-N017",queued().get("stageCode"));
            assertEquals("FORGEFLOW-N017",grouped("OPEN",null).get(0).get("printingStage"));

            login(OTHER);
            assertHidden();
            assertEquals(2,grouped("DONE","2026-12-14").size());
            imported.put(order,"981214A01");
            List<Map<String,Object>> history = grouped("DONE",null);
            assertEquals(2,history.size());
            assertNull(history.get(0).get("printingStage"));
            return null;
        });
    }

    private void assertHidden() {
        assertTrue(queued().isEmpty());
        assertTrue(grouped("ALL",null).isEmpty());
    }

    private void current(long flow,long stage) {
        jdbc.update("UPDATE badge_order_stage SET stage_status=IF(stage_id=?,'WAIT_RECEIVE','DONE') WHERE flow_id=? AND stage_id<=?",
            stage,flow,stage);
        jdbc.update("UPDATE badge_order_flow SET current_stage_id=? WHERE flow_id=?",stage,flow);
    }

    private long stage(long flow,int number,long user) {
        long department = jdbc.queryForObject("SELECT workshop_id FROM md_workshop WHERE workshop_code=?",Long.class,"FORGEFLOW-N0"+number);
        jdbc.update("INSERT INTO badge_user_department(user_id,workshop_id) VALUES (?,?)",user,department);
        return insert("INSERT INTO badge_order_stage(flow_id,workorder_id,seq_no,workshop_id,workshop_code_snapshot,"
            + "workshop_name_snapshot,stage_status,handed_off_at,updated_at) VALUES (?,?,?,?,?,'Test','BLOCKED',NOW(),NOW())",
            flow,order,number-14,department,"FORGEFLOW-N0"+number);
    }

    private long assign(long sample,int attempt,String prefix) {
        login(SAMPLE,"mes:printing:manage");
        PrintingArrivalDispatchController.Dispatch request = new PrintingArrivalDispatchController.Dispatch();
        request.workorderId=order; request.stageId=sample; request.attemptNo=attempt;
        request.personId=insert("INSERT INTO mes_print_person(person_name) VALUES (?)",prefix + code);
        dispatch.assign(request);
        return request.personId;
    }

    private long insert(String sql,Object... values) {
        assertEquals(1,jdbc.update(sql,values));
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String,Object>> grouped(String status,String day) {
        PrintingTaskService.Query query = new PrintingTaskService.Query();
        query.setGroupByOrder(1);
        query.setSearch(code);
        query.setStatus(status);
        query.setActivityDate(day);
        return (List<Map<String,Object>>)tasks.tasks(query).get("rows");
    }

    @SuppressWarnings("unchecked")
    private Map<String,Object> queued() {
        List<Map<String,Object>> rows = (List<Map<String,Object>>)dispatch.myOrders().get("data");
        return rows.stream().filter(row -> String.valueOf(order).equals(String.valueOf(row.get("workorderId"))))
            .findFirst().orElse(Collections.emptyMap());
    }

    private static void login(long id,String... extra) {
        SysUser user = new SysUser();
        user.setUserId(id);
        user.setUserName("scope-" + id);
        Set<String> grants = new HashSet<>(Collections.singleton("mes:printing:work"));
        Collections.addAll(grants,extra);
        LoginUser principal = new LoginUser(id,1L,user,grants);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal,null,Collections.emptyList()));
    }
}
