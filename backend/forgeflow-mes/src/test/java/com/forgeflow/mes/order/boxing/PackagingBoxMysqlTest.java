package com.forgeflow.mes.order.boxing;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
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

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

import static org.junit.Assert.*;

/** Synthetic pre-migration packaging rows, corrected split boxes and new releases. */
public class PackagingBoxMysqlTest {
    private JdbcTemplate db;

    @Test public void countReleasesOnceAndKeepTheLastBoxRevisionThroughRetry() {
        String url = System.getenv("FORGEFLOW_PACKAGING_HANDOFF_TEST_URL");
        Assume.assumeTrue("Requires disposable loopback MySQL",url!=null);
        assertTrue(url.matches("jdbc:mysql://127[.]0[.]0[.]1:[0-9]+/forgeflow_test([?].+)?"));
        DriverManagerDataSource source = new DriverManagerDataSource(url,
            System.getenv("FORGEFLOW_PACKAGING_HANDOFF_TEST_USER"),System.getenv("FORGEFLOW_PACKAGING_HANDOFF_TEST_PASSWORD"));
        db = new JdbcTemplate(source);
        assertEquals("forgeflow_test",db.queryForObject("SELECT DATABASE()",String.class));
        String code = UUID.randomUUID().toString();
        new TransactionTemplate(new DataSourceTransactionManager(source)).executeWithoutResult(status -> {
            status.setRollbackOnly();
            long order = insert("INSERT INTO pro_workorder(workorder_code,workorder_name,order_source,product_id,product_code,"
                + "product_name,unit_of_measure,quantity,quantity_specified,ancestors,serial_no,status)"
                + " VALUES (?,'Final','SELF',0,'FIXTURE','Final','EA',1000,1,'0',?,'CONFIRMED')",
                code,ThreadLocalRandom.current().nextInt(860000000,870000000));
            long flow = insert("INSERT INTO badge_order_flow(workorder_id,flow_status,qr_payload,create_operation_id,created_by,created_at,updated_at)"
                + " VALUES (?,'ACTIVE','Fixture',UUID(),1,NOW(),NOW())",order);
            String stageSql = "INSERT INTO badge_order_stage(workorder_id,flow_id,seq_no,workshop_id,workshop_code_snapshot,"
                + "workshop_name_snapshot,stage_status,attempt_no,updated_at) VALUES (?,?,?,1,?,'Fixture',?,?,NOW())";
            long stage = insert(stageSql,order,flow,1,"FORGEFLOW-N020","DONE",2);
            long next = insert(stageSql,order,flow,2,"FORGEFLOW-N021","WAIT_RECEIVE",1);
            db.update("UPDATE badge_order_flow SET current_stage_id=? WHERE flow_id=?",next,flow);
            batch(order,stage,1,"ACTUAL",1000,0,null,null);
            long first = batch(order,stage,2,"ACTUAL",900,0,null,null);
            long mixed = batch(order,stage,2,"MIXED",120,20,null,null);
            batch(order,stage,2,"QC-RELEASE-1",100,0,mixed,"INITIAL");
            long release = batch(order,stage,2,"QC-RELEASE-2",20,0,mixed,"RECHECK");
            Map<String,Object> missing = PackingTotals.read(db,order);
            assertEquals(1020L,missing.get("qualifiedQuantity"));
            assertEquals(true,missing.get("canAddFinalPhoto"));
            assertEquals(false,missing.get("canBox"));
            String op = UUID.randomUUID().toString();
            assertThrows(ServiceException.class,()->PackingTotals.box(db,order,73,2,0,op));
            rejectManualBox(order,first,5);
            long photo = insert("INSERT INTO mes_commerce_photo(workorder_id,stage_id,attempt_no,version,purpose,subject,"
                + "created_by,mime_type,storage_key,sha256,operation_id,request_hash)"
                + " VALUES (?,?,2,0,'PACKAGING','MIXED',73,'image/png',UUID(),SHA2(UUID(),256),UUID(),SHA2(UUID(),256))",order,stage);
            db.update("UPDATE mes_packaging_qc_batch SET final_photo_id=? WHERE batch_id=?",photo,release);
            db.update("UPDATE badge_order_stage SET stage_status='IN_PROGRESS' WHERE stage_id=?",stage);
            rejectManualBox(order,first,5);
            db.update("UPDATE badge_order_stage SET stage_status='DONE' WHERE stage_id=?",stage);
            // The current split box holds 600, its archived version held 700.
            split(order,first,1,700);
            split(order,first,2,600);
            assertEquals(600L,PackingTotals.read(db,order).get("boxedQuantity"));
            PackingTotals.box(db,order,73,2,0,op);
            PackingTotals.box(db,order,73,2,0,op);
            assertThrows(ServiceException.class,()->PackingTotals.box(db,order,74,2,0,op));
            assertThrows(ServiceException.class,()->PackingTotals.box(db,order,73,2,1,op));
            assertThrows(ServiceException.class,()->PackingTotals.box(db,order,73,2,1,UUID.randomUUID().toString()));
            Map<String,Object> packed = PackingTotals.read(db,order);
            assertEquals("",packed.get("blockedReason"));
            assertEquals(1000L,packed.get("boxedQuantity"));
            assertEquals(20L,packed.get("spareQuantity"));
            rejectManualBox(order,release,20);
            assertEquals(2,((List<?>)packed.get("boxes")).size());
            assertEquals(packed.get("boxes"),PackingTotals.read(db,order).get("boxes"));
            assertEquals(3,db.queryForObject("SELECT COUNT(*) FROM mes_box_revision WHERE workorder_id=?",Integer.class,order).intValue());
            db.update("UPDATE mes_commerce_photo SET attempt_no=1 WHERE photo_id=?",photo);
            assertTrue(PackingTotals.read(db,order).get("blockedReason").toString().contains("成品照片"));
            db.update("UPDATE badge_order_stage SET attempt_no=3 WHERE stage_id=?",stage);
            Map<String,Object> stale = PackingTotals.read(db,order);
            assertEquals(0L,stale.get("qualifiedQuantity"));
            assertEquals(0L,stale.get("boxedQuantity"));
            assertFalse(stale.get("blockedReason").toString().isEmpty());
        });
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM pro_workorder WHERE workorder_code=?",Integer.class,code).intValue());
    }

    private void rejectManualBox(long order,long batch,int quantity) {
        SysUser user = new SysUser();
        user.setUserId(1L);
        user.setUserName("box-admin-fixture");
        LoginUser actor = new LoginUser(1L,1L,user,Collections.singleton("*:*:*"));
        ObjectNode input = JsonNodeFactory.instance.objectNode().put("operationId",UUID.randomUUID().toString())
            .put("boxNo","EXTRA").put("revision",0);
        input.putArray("lines").addObject().put("batchId",batch).putNull("handoffLineId").put("quantity",quantity);
        try {
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(actor,null,Collections.emptyList()));
            assertEquals(Integer.valueOf(409),assertThrows(ServiceException.class,()->new BoxTraceController(db).save(order,input)).getCode());
        } finally {
            SecurityContextHolder.clearContext();
        }
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM mes_box_revision WHERE workorder_id=? AND box_no='EXTRA'",Integer.class,order).intValue());
    }

    private long batch(long order,long stage,int attempt,String name,int pieces,int rejects,Long source,String kind) {
        return insert("INSERT INTO mes_packaging_qc_batch(workorder_id,stage_id,attempt_no,batch_no,expected_quantity,actual_quantity,"
            + "photo_pass,quantity_pass,reason,reviewed_by,rejected_quantity,source_batch_id,release_kind)"
            + " VALUES (?,?,?,?,?,?,?,1,'Fixture',73,?,?,?)",order,stage,attempt,name,pieces,pieces,rejects==0,rejects,source,kind);
    }

    private void split(long order,long batch,int revision,int quantity) {
        long id = insert("INSERT INTO mes_box_revision(workorder_id,box_no,revision_no,operation_id,request_hash,reason,created_by,created_at)"
            + " VALUES (?,'ORIGINAL',?,UUID(),SHA2(UUID(),256),'Fixture',73,NOW())",order,revision);
        db.update("INSERT INTO mes_box_source(revision_id,line_no,batch_id,batch_label,quantity) VALUES (?,1,?,'ACTUAL',?)",id,batch,quantity);
    }

    private long insert(String sql,Object... args) {
        assertEquals(1,db.update(sql,args));
        return db.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}
