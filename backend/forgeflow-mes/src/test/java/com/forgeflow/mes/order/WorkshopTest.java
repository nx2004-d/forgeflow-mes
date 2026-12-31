package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.order.quality.QualityService;
import java.time.LocalDate;
import java.time.Instant;
import java.util.*;
import org.junit.After;
import org.junit.Assume;
import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import static org.junit.Assert.*;

public class WorkshopTest {
    @After public void clear(){SecurityContextHolder.clearContext();}
    private static void login(String... permissions) {
        SysUser user=new SysUser();
        user.setUserId(6543L); user.setUserName("workshop-test");user.setRoles(Collections.emptyList());
        LoginUser actor=new LoginUser(6543L,1L,user,new HashSet<>(Arrays.asList(permissions)));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(actor,null,Collections.emptyList()));
    }

    @Test public void calendarRejectsImpossibleDayAndFutureDay() {
        LocalDate now=LocalDate.of(2026,3,1);
        assertEquals(now,WorkshopOverview.day("",now));
        assertEquals(now.minusDays(1),WorkshopOverview.day("2026-02-28",now));
        for(String invalid:Arrays.asList("2026-02-29","2026-03-02","3/1","2026-3-01"))
            assertThrows(ServiceException.class,()->WorkshopOverview.day(invalid,now));
    }

    @Test public void businessDateBoundsValidateAndKeepTheLastDay() {
        for(String invalid:Arrays.asList("2026-02-29","2026-3-01","2026-01-01 ","0999-12-31","1/2"))
            assertThrows(ServiceException.class,()->BusinessDateRange.parse(invalid,""));
        assertThrows(ServiceException.class,()->BusinessDateRange.parse("2027-01-01","2026-12-31"));

        List<Object> binds=new ArrayList<>();
        BusinessDateRange dates=BusinessDateRange.parse("2026-12-31","2026-12-31");
        assertEquals(" AND w.order_date>=? AND w.order_date<=?",dates.dates("w.order_date",binds));
        assertEquals(Arrays.asList("2026-12-31","2026-12-31"),binds);
        binds.clear();
        assertEquals(" AND created_at>="+WorkshopTime.MIDNIGHT+" AND created_at<"+WorkshopTime.MIDNIGHT,
            dates.sessionTimes("created_at",binds));
        assertEquals(Arrays.asList("2026-12-31","2027-01-01"),binds);
        binds.clear();
        assertEquals("",BusinessDateRange.parse("",null).stageArrivals("s",binds));
        assertTrue(binds.isEmpty());
    }

    @Test public void queueRejectsUnknownTabsAndUnboundedPages() {
        for(int page:Arrays.asList(0,-1,10001,Integer.MAX_VALUE))
            assertThrows(ServiceException.class,()->new WorkshopQueue.Page(null,"WAIT","",page,"WAIT"));
        assertThrows(ServiceException.class,()->new WorkshopQueue.Page(null,"SHIFT","",1,"WAIT"));
        assertThrows(ServiceException.class,()->new WorkshopQueue.Page(null,"WAIT",String.join("",Collections.nCopies(81,"a")),1,"WAIT"));
    }

    @Test @SuppressWarnings("unchecked") public void issueFiltersApplyToComputedRowsBeforePaginationAndCounts() {
        WorkshopQueue.IssueFilter filter=new WorkshopQueue.IssueFilter("REPLATE","FORGEFLOW-N009","");
        WorkshopQueue.Page page=new WorkshopQueue.Page(null,"ISSUE","ab",2,filter,"ISSUE","TRACK");
        for(int id=0;id<60;id++) {
            Map<String,Object> row=new HashMap<>();
            row.put("kind",id%2==0?"REPLATE":"DEFECT");row.put("orderNo","AB"+id);
            row.put("code","FORGEFLOW-N009");row.put("orderId",id);
            page.add("ISSUE",row);
        }
        Map<String,Object> result=page.result();
        assertEquals(30,result.get("total"));
        List<Map<String,Object>> rows=(List<Map<String,Object>>)result.get("rows");
        assertEquals(5,rows.size());
        assertEquals(50,rows.get(0).get("orderId"));
        assertThrows(ServiceException.class,()->new WorkshopQueue.IssueFilter("BAD","",""));
        assertThrows(ServiceException.class,()->new WorkshopQueue.IssueFilter("ROUTE","","DONE"));
    }

    @Test @SuppressWarnings("unchecked") public void pagingMergesNumericIdsWithoutSkippingTies() {
        List<Long> ids=new ArrayList<>();
        for(int n=1;n<=2;n++) {
            WorkshopQueue.Page page=new WorkshopQueue.Page(null,"WAIT","ab",n,"WAIT","SEND");
            for(long id=31;id>0;id--) {
                Map<String,Object> row=new HashMap<>();
                row.put("orderNo",id==1?"ignored":"AB"+id);
                row.put("sinceAt",id==2?null:"2026-12-15 08:00:00");
                row.put("orderId",id);
                page.add("WAIT",row);
            }
            assertEquals(30,page.result().get("total"));
            for(Map<String,Object> row:(List<Map<String,Object>>)page.result().get("rows"))ids.add((Long)row.get("orderId"));
        }
        assertEquals(30,new HashSet<>(ids).size());
        assertEquals(Long.valueOf(3),ids.get(0));
        assertEquals(Long.valueOf(2),ids.get(29));
    }

    @Test public void receiptPermissionCannotAppointPeopleOrReadAggregates() {
        login("badge:flow:receive");
        OrderAccess access=new OrderAccess(null,null);
        assertEquals(Integer.valueOf(403),assertThrows(ServiceException.class,()->new WorkshopShift(null,access)
            .candidates("RECEIPT",1)).getCode());
        assertThrows(ServiceException.class,()->new WorkshopOverview(null,access,null).view("ISSUE","",1,24,"",""));
        assertThrows(ServiceException.class,()->new WorkshopTrace(null,access,null).read(1));
    }

    private static JdbcTemplate testDatabase() {
        String url=System.getenv("FORGEFLOW_WORKSHOP_TEST_URL");
        Assume.assumeTrue("Requires the isolated local test schema",url!=null);
        assertTrue(url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/forgeflow_test\\?.+"));
        JdbcTemplate db=new JdbcTemplate(new DriverManagerDataSource(url,System.getenv("FORGEFLOW_WORKSHOP_TEST_USER"),
            System.getenv("FORGEFLOW_WORKSHOP_TEST_PASSWORD")));
        assertEquals("forgeflow_test",db.queryForObject("SELECT DATABASE()",String.class));
        return db;
    }

    @Test public void beijingDayAndTraceDoNotDependOnSessionZone() throws Exception {
        SingleConnectionDataSource source=new SingleConnectionDataSource(testDatabase().getDataSource().getConnection(),true);
        try {
            JdbcTemplate db=new JdbcTemplate(source);
            login("mes:route:manage","badge:flow:rework:approve");
            OrderAccess access=new OrderAccess(db,null);
            WorkshopOverview dashboard=new WorkshopOverview(db,access,
                new WorkshopQueue(db,access,new QualityService(db,access,null,null),null));
            for(String zone:Arrays.asList("+00:00","+08:00")) {
                db.execute("SET SESSION time_zone='"+zone+"'");
                db.execute("SET timestamp="+Instant.parse("2026-12-15T16:00:12Z").getEpochSecond());
                Map<String,Object> view=dashboard.view("DUE","NO-MATCH-WORKSHOP",1,24,"","");
                assertEquals("2026-12-16",view.get("today"));
                assertEquals("2026-12-16 00:00:12",view.get("asOf"));
                assertEquals("2026-12-16 00:00:12",db.queryForObject("SELECT DATE_FORMAT("
                    +WorkshopTime.local("NOW()")+",'%Y-%m-%d %H:%i:%s')",String.class));
                String span="SELECT TIMESTAMPDIFF(SECOND,"+WorkshopTime.MIDNIGHT+",NOW())";
                assertEquals(Integer.valueOf(12),db.queryForObject(span,Integer.class,"2026-12-16"));
                assertEquals(Integer.valueOf(-86388),db.queryForObject(span,Integer.class,"2026-12-17"));
                List<Map<String,Object>> photos=db.queryForList("SELECT CAST(NOW() AS DATETIME) AS createdAt");
                WorkshopTime.localCreatedAt(db,photos);
                assertTrue(photos.get(0).get("createdAt").toString().replace(' ','T').startsWith("2026-12-16T00:00:12"));
                db.execute("SET timestamp="+Instant.parse("2026-12-15T15:59:59Z").getEpochSecond());
                assertEquals("2026-12-15",dashboard.view("ISSUE","NO-MATCH-WORKSHOP",1,24,"","").get("today"));
            }
        } finally {
            source.destroy();
        }
    }

    @Test public void linkedPhysicalArrivalAndAutomaticReceiptShareOneClock() throws Exception {
        SingleConnectionDataSource source=new SingleConnectionDataSource(testDatabase().getDataSource().getConnection(),true);
        try {
            JdbcTemplate db=new JdbcTemplate(source);
            db.execute("SET SESSION time_zone='+00:00'");
            // Session-local tables isolate this case from any existing handoffs.
            db.execute("CREATE TEMPORARY TABLE mes_coat_route AS SELECT 11 source_stage_id,12 target_stage_id,0 arrival_only");
            db.execute("CREATE TEMPORARY TABLE mes_plating_dispatch_line AS SELECT 11 stage_id,1 workorder_id,21 dispatch_line_id");
            db.execute("CREATE TEMPORARY TABLE mes_plating_return_line AS SELECT 21 dispatch_line_id,22 return_line_id");
            db.execute("CREATE TEMPORARY TABLE mes_coat_allocation AS SELECT 3 receipt_id,4 handoff_line_id");
            db.execute("CREATE TEMPORARY TABLE mes_coat_receipt AS SELECT 3 receipt_id,22 return_line_id,9 actor_id,"
                +"'abc' operation_id,CAST('2026-12-16 01:30:10' AS DATETIME) actual_at");
            db.execute("CREATE TEMPORARY TABLE mes_plating_request AS SELECT 9 actor_id,'abc' request_id,'coating/22/receive' request_route");
            String row=" FROM (SELECT 12 stage_id,1 workorder_id,9 received_by,4 handoff_line_id,"
                +"CAST('2026-12-16 01:30:10' AS DATETIME) received_at) s";
            for(String projection:Arrays.asList(WorkshopTime.STAGE_RECEIPT,WorkshopTime.receipt("s"))) {
                String query="SELECT DATE_FORMAT("+projection+",'%H:%i:%s')"+row;
                assertEquals("01:30:10",db.queryForObject(query,String.class));
                db.update("UPDATE mes_plating_request SET actor_id=8");
                assertEquals("09:30:10",db.queryForObject(query,String.class));
                db.update("UPDATE mes_plating_request SET actor_id=9");
            }
        } finally {
            source.destroy();
        }
    }

    @Test public void managerQueriesAgainstMigratedMysqlSchema() {
        JdbcTemplate db=testDatabase();
        login("mes:route:manage","badge:flow:rework:approve");
        OrderAccess access=new OrderAccess(db,null);
        QualityService qc=new QualityService(db,access,null,null);
        WorkshopQueue queue=new WorkshopQueue(db,access,qc,null);
        WorkshopOverview dashboard=new WorkshopOverview(db,access,queue);
        for(String lane:Arrays.asList("ISSUE","DUE","LATE","SHIFT","TRACK")) {
            Map<String,Object> view=dashboard.view(lane,"NO-MATCH-WORKSHOP",1,24,"","");
            assertEquals(0,view.get("total"));
            for(String key:Arrays.asList("backlog","packed","shipped","quality","today","day"))assertNotNull(view.get(key));
            Map<String,Object> dated=dashboard.view(lane,"NO-MATCH-WORKSHOP",1,24,"","","","","","2026-12-22","2026-12-24");
            assertEquals(0,dated.get("total"));
            for(String key:Arrays.asList("day","received","packed","shipped","quality"))assertEquals(view.get(key),dated.get(key));
        }
        assertThrows(ServiceException.class,()->dashboard.view("SHIFT","",1,721,"",""));
    }

    @Test public void workshopDateFiltersRespectStageArrivalAndOrderDateBeforePaging() throws Exception {
        SingleConnectionDataSource source=new SingleConnectionDataSource(testDatabase().getDataSource().getConnection(),true);
        try {
            JdbcTemplate db=new JdbcTemplate(source);
            // Both date bounds read mes_coat_route. MySQL cannot reopen a temporary table in the
            // same query. The migrated test table is safe because fixture order ids are negative.
            assertEquals(Integer.valueOf(0),db.queryForObject(
                "SELECT COUNT(*) FROM mes_plating_dispatch_line WHERE workorder_id BETWEEN -31 AND -1",Integer.class));
            db.execute("CREATE TEMPORARY TABLE workshop_date_fixture (workorder_id BIGINT,stage_id BIGINT,"
                +"workorder_code VARCHAR(80),serial_no BIGINT,order_date DATE,"
                +"handed_off_at DATETIME(6),received_at DATETIME(6),received_by BIGINT)");
            db.execute("CREATE TEMPORARY TABLE workshop_order_fixture (workorder_id BIGINT,workorder_code VARCHAR(80),"
                +"serial_no BIGINT,order_date DATE)");
            String sql="SELECT w.workorder_id AS orderId,s.stage_id AS stageId,s.stage_id AS refId,"
                +"w.workorder_code AS orderNo,s.handed_off_at AS sinceAt FROM workshop_order_fixture w"
                +" JOIN workshop_date_fixture s USING(workorder_id) WHERE 1=1";
            BusinessDateRange dates=BusinessDateRange.parse("2026-12-22","2026-12-22");
            WorkshopQueue.IssueFilter issueFilter=new WorkshopQueue.IssueFilter("","","");
            for(int offset:Arrays.asList(0,8)) {
                db.execute("SET SESSION time_zone='"+(offset==0?"+00:00":"+08:00")+"'");
                db.update("DELETE FROM workshop_date_fixture");
                db.update("DELETE FROM workshop_order_fixture");
                String insert="INSERT INTO workshop_date_fixture VALUES (?,?,?,?,?,"
                    +"TIMESTAMPADD(HOUR,?,CAST(? AS DATETIME(6))),TIMESTAMPADD(HOUR,?,CAST(? AS DATETIME(6))),1)";
                for(long id=1;id<=26;id++) {
                    db.update(insert,-id,id,"TARGET-"+id,id,"2026-12-21",offset,"2026-12-21 16:00:00",
                        offset,"2026-12-22 16:00:00");
                }
                db.update(insert,-27,27,"TARGET-27",27,"2026-12-22",offset,"2026-12-21 15:59:59.999999",
                    offset,"2026-12-21 16:00:00");
                db.update(insert,-28,28,"TARGET-28",28,"2026-12-22",offset,"2026-12-22 16:00:00",
                    offset,"2026-12-22 15:59:59.999999");
                db.update(insert,-29,29,"TARGET-29",29,"2026-12-21",offset,null,
                    offset,"2026-12-22 15:59:59.999999");
                db.update(insert,-30,30,"TARGET-30",30,"2026-12-21",offset,null,offset,null);
                db.update(insert,-31,31,"OTHER",31,"2026-12-22",offset,"2026-12-21 16:00:00",offset,null);
                db.update("INSERT INTO workshop_order_fixture SELECT workorder_id,workorder_code,serial_no,order_date"
                    +" FROM workshop_date_fixture");
                WorkshopQueue.Page arrival=new WorkshopQueue.Page(db,"WAIT","TARGET",2,issueFilter,dates,false,"WAIT","WORK");
                arrival.query("WAIT",sql);
                arrival.query("WORK",sql);
                Map<String,Object> worker=arrival.result();
                assertEquals(27,worker.get("total"));
                assertEquals(27,((Map<?,?>)worker.get("counts")).get("WORK"));
                List<?> rows=(List<?>)worker.get("rows");
                assertEquals(2,rows.size());
                assertEquals(-29L,((Map<?,?>)rows.get(1)).get("orderId"));

                WorkshopQueue.Page ordered=new WorkshopQueue.Page(db,"TRACK","TARGET",1,issueFilter,dates,true,"TRACK");
                ordered.query("TRACK",sql);
                Map<String,Object> supervisor=ordered.result();
                assertEquals(2,supervisor.get("total"));
                List<?> matches=(List<?>)supervisor.get("rows");
                assertEquals(-27L,((Map<?,?>)matches.get(0)).get("orderId"));
                assertEquals(-28L,((Map<?,?>)matches.get(1)).get("orderId"));
            }
        } finally {
            source.destroy();
        }
    }
}
