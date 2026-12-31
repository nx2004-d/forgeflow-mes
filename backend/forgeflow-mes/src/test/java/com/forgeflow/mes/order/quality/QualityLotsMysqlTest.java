package com.forgeflow.mes.order.quality;

import java.util.Arrays;
import org.junit.Assume;
import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.Assert.*;

/** The fixture shadows the source tables, so this test only issues one SELECT. */
public class QualityLotsMysqlTest {
    @Test public void metricsSeparateOrdinaryPortionsFromProvenRechecksAndFlagAmbiguousLots() {
        String url = System.getenv("FORGEFLOW_PLATING_TASK_TEST_URL");
        Assume.assumeNotNull(url);
        assertTrue(url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/forgeflow_test\\?.+"));
        JdbcTemplate db = new JdbcTemplate(new DriverManagerDataSource(url,
            System.getenv("FORGEFLOW_PLATING_TASK_TEST_USER"), System.getenv("FORGEFLOW_PLATING_TASK_TEST_PASSWORD")));
        assertEquals(Arrays.asList("1:I","2:R","3:R","4:I","5:I","6:I","7:I?","8:I","9:R","10:R",
            "11:I","12:R","13:","14:I","15:R","16:I?","17:","18:"),db.queryForList(sampleSql(),String.class));
    }

    static String sampleSql() {
        // Connector/J needs a leading SELECT to recognize CTEs that declare their column names.
        return "SELECT result FROM (WITH badge_order_stage(stage_id,workorder_id,workshop_code_snapshot) AS ("
            +"SELECT 1,20,'FORGEFLOW-N014' UNION ALL SELECT 2,20,'FORGEFLOW-N009' UNION ALL SELECT 3,20,'FORGEFLOW-N020'),"
            +"mes_coloring_job(job_id,workorder_id) AS (SELECT 4,20),"
            +"mes_coloring_assignment(assignment_id,job_id,quantity) AS ("
            +"SELECT 10,4,50 UNION ALL SELECT 20,4,50 UNION ALL SELECT 30,4,50),"
            +"mes_coloring_inspection(inspection_id,assignment_id,job_id,passed_qty,rejected_qty,rework_qty) AS ("
            +"SELECT 100,10,4,47,3,3 UNION ALL SELECT 101,10,4,1,1,1 UNION ALL SELECT 102,10,4,2,0,0"
            +" UNION ALL SELECT 200,20,4,20,0,0 UNION ALL SELECT 201,20,4,25,0,0"
            +" UNION ALL SELECT 300,30,4,17,3,3 UNION ALL SELECT 301,30,4,3,0,0),"
            +"mes_plating_dispatch_line(dispatch_line_id,workorder_id) AS (SELECT 5,20),"
            +"mes_plating_return_line(return_line_id,dispatch_line_id,is_replate) AS ("
            +"SELECT 40,5,0 UNION ALL SELECT 41,5,1 UNION ALL SELECT 42,5,1),"
            +"mes_packaging_qc_batch(batch_id,stage_id,attempt_no,batch_no,source_batch_id,release_kind,"
            +"rejected_quantity,photo_pass,quantity_pass) AS ("
            +"SELECT 51,3,1,'BULK',NULL,NULL,3,0,1 UNION ALL SELECT 52,3,1,'QC-RELEASE-1',51,'RECHECK',NULL,1,1"
            +" UNION ALL SELECT 53,3,1,'BAD3',NULL,NULL,NULL,0,1 UNION ALL SELECT 54,3,1,'AFTER3',NULL,NULL,NULL,1,1),"
            +"mes_quality_check(id,stage_id,attempt_no,origin,batch_key,quantity,round_no,status) AS ("
            +"SELECT 1,1,1,'NATIVE','ASSIGN-10-0',50,1,'CLOSED'"
            +" UNION ALL SELECT 2,1,1,'NATIVE','ASSIGN-10-100',2,1,'CLOSED'"
            +" UNION ALL SELECT 3,1,1,'NATIVE','ASSIGN-10-101',2,1,'PASS'"
            +" UNION ALL SELECT 4,1,1,'NATIVE','ASSIGN-20-0',20,1,'PASS'"
            +" UNION ALL SELECT 5,1,1,'NATIVE','ASSIGN-20-200',25,1,'PASS'"
            +" UNION ALL SELECT 6,1,1,'NATIVE','ASSIGN-30-0',20,1,'CLOSED'"
            +" UNION ALL SELECT 7,1,1,'NATIVE','ASSIGN-30-300',3,1,'PASS'"
            +" UNION ALL SELECT 8,2,1,'NATIVE','RETURN-40-0',30,1,'CLOSED'"
            +" UNION ALL SELECT 9,2,1,'NATIVE','RETURN-41-0',3,1,'CLOSED'"
            +" UNION ALL SELECT 10,2,1,'NATIVE','RETURN-42-0',1,1,'PASS'"
            +" UNION ALL SELECT 11,3,1,'NATIVE','BULK',50,1,'CLOSED'"
            +" UNION ALL SELECT 12,3,1,'RECHECK','BULK',3,2,'PASS'"
            +" UNION ALL SELECT 13,3,1,'NATIVE','QC-RELEASE-1',3,1,'PASS'"
            +" UNION ALL SELECT 14,3,1,'NATIVE','BAD3',3,1,'CLOSED'"
            +" UNION ALL SELECT 15,3,1,'RECHECK','BAD3',3,2,'PASS'"
            +" UNION ALL SELECT 16,3,1,'INLINE','AFTER3',3,1,'PASS'"
            +" UNION ALL SELECT 17,3,1,'PENDING','WAIT',4,1,'CLOSED'"
            +" UNION ALL SELECT 18,3,1,'CANCELED','VOID',4,1,'CLOSED')"
            +" SELECT c.id,CONCAT(c.id,':',IF("+QualityLots.initialSql("c")+",'I',''),"
            +" IF("+QualityLots.recheckSql("c")+",'R',''),IF("+QualityLots.legacyUnverifiedSql("c")+",'?','')) AS result"
            +" FROM mes_quality_check c) checks ORDER BY id";
    }
}
