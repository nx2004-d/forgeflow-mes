package com.forgeflow.mes.badge;

import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.badge.domain.BadgeFlowOrder;
import com.forgeflow.mes.badge.mapper.BadgeOrderFlowMapper;
import com.forgeflow.mes.badge.service.BadgeOrderFlowService;
import com.forgeflow.system.strategy.*;
import com.forgeflow.system.service.impl.*;
import org.junit.Test;
import org.junit.Assume;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.*;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import javax.sql.DataSource;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.Assert.*;

/** Requires a disposable schema initialized by scripts/test-order-flow-mysql.sh. Never points at application config. */
public class BadgeOrderFlowMysqlTest {
    @Configuration
    @org.springframework.security.config.annotation.method.configuration.EnableGlobalMethodSecurity(prePostEnabled=true)
    @EnableTransactionManagement
    @MapperScan("com.forgeflow.system.mapper")
    @Import({AutoCodeUtil.class,PartTypeHandler.class,PartTypeFixCharHandler.class,PartTypeInputCharHandler.class,
        PartTypeNowDateHandler.class,PartTypeSerialNoHandler.class,SysAutoCodeRuleServiceImpl.class,
        SysAutoCodePartServiceImpl.class,SysAutoCodeResultServiceImpl.class})
    public static class Config {
        @Bean(name="ss") public com.forgeflow.framework.web.service.PermissionService permissions() {
            return new com.forgeflow.framework.web.service.PermissionService();
        }
        @Bean public com.forgeflow.mes.badge.controller.BadgeOrderFlowController flowController(BadgeOrderFlowService service) {
            return new com.forgeflow.mes.badge.controller.BadgeOrderFlowController(service);
        }
        @Bean public DataSource dataSource() {
            String url=System.getenv("FORGEFLOW_FLOW_TEST_URL");
            if(System.getenv("FORGEFLOW_TEST_SERVER_UUID")!=null) return isolatedCompose(url,"FORGEFLOW_FLOW_TEST_PASSWORD");
            if(url==null || !(url.startsWith("jdbc:mysql://127.0.0.1:3307/forgeflow_flow_test?") || url.startsWith("jdbc:mysql://127.0.0.1:33079/forgeflow_flow_test?")))
                throw new IllegalStateException("Only the disposable loopback forgeflow_flow_test schema is allowed");
            return new DriverManagerDataSource(url,"root",System.getenv("FORGEFLOW_FLOW_TEST_PASSWORD"));
        }
        // Parallel developer instances can use different loopback ports. Pin to the preflighted test server.
        protected DataSource isolatedCompose(String url,String passwordKey) {
            if(url==null || !url.matches("jdbc:mysql://127[.]0[.]0[.]1:[0-9]{1,5}/forgeflow_test[?][^#\\s]+"))
                throw new IllegalStateException("Dedicated loopback forgeflow_test required");
            DataSource source=new DriverManagerDataSource(url,"forgeflow_local",System.getenv(passwordKey));
            if(!Boolean.TRUE.equals(new JdbcTemplate(source).queryForObject(
                    "SELECT (DATABASE()='forgeflow_test' AND @@server_uuid=?)",Boolean.class,System.getenv("FORGEFLOW_TEST_SERVER_UUID"))))
                throw new IllegalStateException("Test server identity changed");
            return source;
        }
        @Bean public JdbcTemplate jdbcTemplate(DataSource ds) { return new JdbcTemplate(ds); }
        @Bean public PlatformTransactionManager transactionManager(DataSource ds) { return new DataSourceTransactionManager(ds); }
        @Bean public SqlSessionFactoryBean sqlSessionFactory(DataSource ds) throws Exception {
            SqlSessionFactoryBean bean=new SqlSessionFactoryBean();
            bean.setDataSource(ds);
            bean.setTypeAliasesPackage("com.forgeflow.common.core.domain.entity");
            bean.setMapperLocations(new PathMatchingResourcePatternResolver().getResources("classpath*:mapper/system/SysAutoCode*Mapper.xml"));
            return bean;
        }
        @Bean public BadgeOrderFlowMapper flowMapper(JdbcTemplate jdbc) { return new BadgeOrderFlowMapper(jdbc); }
        @Bean public BadgeOrderFlowService flowService(BadgeOrderFlowMapper mapper,AutoCodeUtil codes,PlatformTransactionManager tx) {
            return new BadgeOrderFlowService(mapper,codes,tx,"https://example.test",true);
        }
    }
    @Test public void realMysqlConcurrencyIdempotencySnapshotsAndRollback() throws Exception {
        Assume.assumeTrue("MySQL integration requires FORGEFLOW_FLOW_TEST_URL (CI runs it explicitly)",
            System.getenv("FORGEFLOW_FLOW_TEST_URL")!=null);
        try(AnnotationConfigApplicationContext a=new AnnotationConfigApplicationContext(Config.class);
            AnnotationConfigApplicationContext b=new AnnotationConfigApplicationContext(Config.class)) {
            BadgeOrderFlowService one=a.getBean(BadgeOrderFlowService.class), two=b.getBean(BadgeOrderFlowService.class);
            JdbcTemplate jdbc=a.getBean(JdbcTemplate.class);
            BadgeOrderFlowMapper mapper=a.getBean(BadgeOrderFlowMapper.class);
            jdbc.update("UPDATE md_workshop SET enable_flag='Y',attr3=CASE workshop_id WHEN 211 THEN 10 WHEN 212 THEN 20 WHEN 213 THEN 30 WHEN 216 THEN 40 ELSE attr3 END");
            long before=jdbc.queryForObject("SELECT COUNT(*) FROM pro_workorder",Long.class);
            // Use the five departments in this snapshot, then restore the route used by current workbenches.
            List<Map<String,Object>> route=jdbc.queryForList("SELECT workshop_id,attr1 FROM md_workshop");
            ExecutorService pool=Executors.newFixedThreadPool(12);
            List<Callable<BadgeFlowOrder>> requests=new ArrayList<>();
            for(int i=0;i<100;i++) {
                final BadgeOrderFlowService service=i%2==0?one:two;
                requests.add(()->service.create(UUID.randomUUID().toString(),1L,"test"));
            }
            Set<String> codes=new HashSet<>();
            List<BadgeFlowOrder> created=new ArrayList<>();
            try {
                jdbc.update("UPDATE md_workshop SET attr1=CASE WHEN workshop_id IN (217,211,212,213,216) THEN NULL ELSE 'RETIRED_FLOW' END");
                for(Future<BadgeFlowOrder> result:pool.invokeAll(requests)) {
                    BadgeFlowOrder order=result.get(60,TimeUnit.SECONDS);
                    assertTrue(codes.add(order.getOrderNo())); created.add(order);
                    assertEquals(5,order.getStages().size());
                    assertEquals("FORGEFLOW-N001",order.getStages().get(0).getWorkshopCodeSnapshot());
                    assertEquals("FORGEFLOW-N002",order.getStages().get(1).getWorkshopCodeSnapshot());
                    assertEquals("WAIT_RECEIVE",order.getStages().get(0).getStageStatus());
                    for(int s=1;s<5;s++) assertEquals("BLOCKED",order.getStages().get(s).getStageStatus());
                    assertEquals(0,order.getProgressPercent()); assertFalse(order.isQuantitySpecified());
                    assertEquals(Arrays.asList(217L,211L,212L,213L,216L),Arrays.asList(
                        order.getStages().get(0).getWorkshopId(),order.getStages().get(1).getWorkshopId(),
                        order.getStages().get(2).getWorkshopId(),order.getStages().get(3).getWorkshopId(),order.getStages().get(4).getWorkshopId()));
                    assertEquals(3,one.timeline(order.getWorkorderId()).size());
                }
                assertEquals(before+100,jdbc.queryForObject("SELECT COUNT(*) FROM pro_workorder",Long.class).longValue());
                String key=UUID.randomUUID().toString();
                requests.clear();
                for(int i=0;i<50;i++) {
                    final BadgeOrderFlowService service=i%2==0?one:two;
                    requests.add(()->service.create(key,1L,"test"));
                }
                Set<Long> ids=new HashSet<>();
                for(Future<BadgeFlowOrder> result:pool.invokeAll(requests)) ids.add(result.get(60,TimeUnit.SECONDS).getWorkorderId());
                assertEquals(1,ids.size());
                assertEquals(before+101,jdbc.queryForObject("SELECT COUNT(*) FROM pro_workorder",Long.class).longValue());
                assertThrows(ServiceException.class,()->two.create(key,2L,"other"));
                BadgeFlowOrder first=created.get(0);
                assertNull(jdbc.queryForObject("SELECT request_date FROM pro_workorder WHERE workorder_id=?",java.sql.Timestamp.class,first.getWorkorderId()));
                assertThrows(ServiceException.class,()->mapper.requireLegacyOrder(first.getWorkorderId()));
                assertEquals(0L,jdbc.queryForObject("SELECT COUNT(*) FROM pro_feedback WHERE workorder_id=?",Long.class,first.getWorkorderId()).longValue());
                assertEquals(0L,jdbc.queryForObject("SELECT COUNT(*) FROM pro_workorder w LEFT JOIN badge_order_flow f " +
                    "ON f.workorder_id=w.workorder_id WHERE w.create_by='test' AND f.flow_id IS NULL",Long.class).longValue());
                assertEquals(0L,jdbc.queryForObject("SELECT COUNT(*) FROM (SELECT workorder_code FROM pro_workorder " +
                    "GROUP BY workorder_code HAVING COUNT(*)>1) d",Long.class).longValue());

                // Method-security proxies enforce add permission independently of board read.
                com.forgeflow.mes.badge.controller.BadgeOrderFlowController controller =
                    a.getBean(com.forgeflow.mes.badge.controller.BadgeOrderFlowController.class);
                com.forgeflow.common.core.domain.entity.SysUser user = new com.forgeflow.common.core.domain.entity.SysUser();
                user.setUserId(987655L); user.setUserName("read-only");
                com.forgeflow.common.core.domain.model.LoginUser principal = new com.forgeflow.common.core.domain.model.LoginUser(
                    987655L,1L,user,new HashSet<>(Collections.singletonList("badge:progress:board")));
                org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                    new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(principal,null,Collections.emptyList()));
                try {
                    com.forgeflow.mes.badge.domain.BadgeFlowCreateRequest body=new com.forgeflow.mes.badge.domain.BadgeFlowCreateRequest();
                    body.setCreateOperationId(UUID.randomUUID().toString());
                    assertThrows(org.springframework.security.access.AccessDeniedException.class,()->controller.create(body));
                    assertNotNull(controller.board(1,20,null,null,null,null));
                    jdbc.update("UPDATE pro_workorder SET order_date='2098-06-30' WHERE workorder_id=?",first.getWorkorderId());
                    // The disposable database may already contain orders from a previous reactor run.
                    Map<?,?> dated=(Map<?,?>) controller.board(1,1,first.getOrderNo(),"2098-06-30","2098-06-30",null).get("data");
                    assertEquals(1L,((Number)dated.get("total")).longValue());
                    assertEquals(first.getWorkorderId(),((BadgeFlowOrder)((List<?>)dated.get("rows")).get(0)).getWorkorderId());
                    for(String otherDay:Arrays.asList("2098-06-29","2098-07-01")) {
                        Map<?,?> excluded=(Map<?,?>)controller.board(1,1,first.getOrderNo(),otherDay,otherDay,null).get("data");
                        assertEquals(0L,((Number)excluded.get("total")).longValue());
                    }
                    assertEquals(0L,((Number)((Map<?,?>)controller.queue(1,20).get("data")).get("total")).longValue());
                    principal.setPermissions(Collections.emptySet());
                    assertThrows(ServiceException.class,()->controller.detail(first.getWorkorderId()));
                    assertEquals(Integer.valueOf(403), assertThrows(ServiceException.class,()->controller.timeline(first.getWorkorderId())).getCode());
                    principal.setUserId(1L);
                    user.setUserId(1L);
                    assertNotNull(controller.detail(first.getWorkorderId()));
                    assertNotNull(controller.timeline(first.getWorkorderId()));
                    Map<?,?> queue=(Map<?,?>)controller.queue(1,20).get("data");
                    assertTrue(((Number)queue.get("total")).longValue()>=created.size());
                    assertEquals(20,((List<?>)queue.get("rows")).size());
                } finally { org.springframework.security.core.context.SecurityContextHolder.clearContext(); }

                // Legacy write methods must reject before touching their other collaborators.
                com.forgeflow.mes.pro.service.impl.ProWorkorderServiceImpl legacy = new com.forgeflow.mes.pro.service.impl.ProWorkorderServiceImpl();
                org.springframework.test.util.ReflectionTestUtils.setField(legacy,"orderFlowMapper",mapper);
                com.forgeflow.mes.pro.domain.ProWorkorder oldRequest = new com.forgeflow.mes.pro.domain.ProWorkorder();
                oldRequest.setWorkorderId(first.getWorkorderId());
                assertThrows(ServiceException.class,()->legacy.updateProWorkorder(oldRequest));
                assertThrows(ServiceException.class,()->legacy.deleteProWorkorderByWorkorderId(first.getWorkorderId()));
                com.forgeflow.mes.pro.controller.ProWorkorderController oldController = new com.forgeflow.mes.pro.controller.ProWorkorderController();
                org.springframework.test.util.ReflectionTestUtils.setField(oldController,"orderFlowMapper",mapper);
                assertThrows(ServiceException.class,()->oldController.dofinish(first.getWorkorderId()));
                assertThrows(ServiceException.class,()->oldController.doCancel(first.getWorkorderId()));
                com.forgeflow.mes.badge.service.BadgeScanReportService reports = new com.forgeflow.mes.badge.service.BadgeScanReportService();
                org.springframework.test.util.ReflectionTestUtils.setField(reports,"orderFlowMapper",mapper);
                Object orderMapper = java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[]{com.forgeflow.mes.pro.mapper.ProWorkorderMapper.class},
                    (proxy,method,args)->{ if(method.getName().equals("toString")) return "test order mapper";
                        if(method.getName().equals("hashCode")) return System.identityHashCode(proxy);
                        if(method.getName().equals("equals")) return proxy==args[0];
                        if(method.getName().equals("selectProWorkorderByWorkorderId")) return oldRequest;
                        throw new AssertionError("Unexpected legacy mapper access: "+method.getName()); });
                org.springframework.test.util.ReflectionTestUtils.setField(reports,"workorderMapper",orderMapper);
                com.forgeflow.mes.badge.domain.BadgeScanReportRequest report = new com.forgeflow.mes.badge.domain.BadgeScanReportRequest();
                report.setWorkorderId(first.getWorkorderId());
                assertThrows(ServiceException.class,()->reports.report(report,
                    new com.forgeflow.mes.badge.service.BadgeScanReportService.Reporter("legacy","legacy","PUBLIC","")));

                // Department edits affect only later orders; snapshots and qr survive configuration changes.
                jdbc.update("UPDATE md_workshop SET attr3=1 WHERE workshop_id=216");
                jdbc.update("UPDATE md_workshop SET enable_flag='N' WHERE workshop_id=212");
                BadgeFlowOrder newer=one.create(UUID.randomUUID().toString(),1L,"test");
                assertEquals(4,newer.getStages().size());
                assertEquals("FORGEFLOW-N001",newer.getCurrentStage().getWorkshopCodeSnapshot());
                assertEquals("FORGEFLOW-N002",newer.getStages().get(1).getWorkshopCodeSnapshot());
                assertEquals(Long.valueOf(216),newer.getStages().get(2).getWorkshopId());
                assertEquals(5,one.detail(first.getWorkorderId()).getStages().size());
                BadgeOrderFlowService otherDomain=new BadgeOrderFlowService(mapper,a.getBean(AutoCodeUtil.class),
                    a.getBean(PlatformTransactionManager.class),"https://changed.test",true);
                assertEquals(first.getQrPayload(),otherDomain.create(first.getCreateOperationId(),1L,"test").getQrPayload());
                jdbc.update("INSERT INTO badge_user_department(user_id,workshop_id) VALUES (987654,?)",first.getCurrentStage().getWorkshopId());
                assertTrue(mapper.assigned(first.getWorkorderId(),987654L));
                assertFalse(mapper.assigned(first.getWorkorderId(),987655L));
                assertEquals(0L,((Number)one.page(987655L,true,1,20).get("total")).longValue());
                assertTrue(((Number)one.page(987654L,true,1,20).get("total")).longValue()>0);

                // Force an exception after order, flow and stages have been inserted.
                long count=jdbc.queryForObject("SELECT COUNT(*) FROM pro_workorder",Long.class);
                BadgeOrderFlowMapper failing=new BadgeOrderFlowMapper(jdbc) {
                    @Override public void event(Long f,Long o,Long s,String t,String state,String op,Long actor) {
                        throw new IllegalStateException("test failure after stages");
                    }
                };
                BadgeOrderFlowService broken=new BadgeOrderFlowService(failing,a.getBean(AutoCodeUtil.class),
                    a.getBean(PlatformTransactionManager.class),"https://example.test",true);
                String retry=UUID.randomUUID().toString();
                assertThrows(IllegalStateException.class,()->broken.create(retry,1L,"test"));
                assertNull(mapper.byOperation(retry));
                assertEquals(count,jdbc.queryForObject("SELECT COUNT(*) FROM pro_workorder",Long.class).longValue());
                assertNotNull(one.create(retry,1L,"test"));
                jdbc.update("UPDATE md_workshop SET enable_flag='N'");
                assertEquals(0L,mapper.count(1L,true));
                assertTrue(mapper.page(1L,true,0,20).isEmpty());
                long after=jdbc.queryForObject("SELECT COUNT(*) FROM pro_workorder",Long.class);
                assertThrows(ServiceException.class,()->one.create(UUID.randomUUID().toString(),1L,"test"));
                assertEquals(after,jdbc.queryForObject("SELECT COUNT(*) FROM pro_workorder",Long.class).longValue());
            } finally {
                pool.shutdownNow();
                for(Map<String,Object> row:route)
                    jdbc.update("UPDATE md_workshop SET attr1=? WHERE workshop_id=?",row.get("attr1"),row.get("workshop_id"));
                jdbc.update("UPDATE md_workshop SET enable_flag='Y',attr3=CASE workshop_id WHEN 211 THEN 10 WHEN 212 THEN 20 WHEN 213 THEN 30 WHEN 216 THEN 40 ELSE attr3 END");
                jdbc.update("DELETE FROM badge_user_department WHERE user_id=987654");
            }
        }
    }
}
