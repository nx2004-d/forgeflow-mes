package com.forgeflow.mes.badge.service.impl;

import com.forgeflow.mes.badge.domain.BadgeMiniManagerSummary;
import com.forgeflow.mes.badge.domain.BadgeOrderProgressBoard;
import com.forgeflow.mes.badge.domain.BadgeOrderProgressBoard.DepartmentProgress;
import com.forgeflow.mes.badge.domain.BadgeOrderProgressBoard.OrderRow;
import com.forgeflow.mes.badge.mapper.BadgeMiniManagerMapper;
import com.forgeflow.mes.md.mapper.MdWorkshopMapper;
import com.forgeflow.mes.pro.domain.ProWorkorder;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.session.Configuration;
import org.junit.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.Assert.*;

public class BadgeOrderProgressServiceImplTest {
    @Test public void productionDayChangesAtBeijingMidnightIncludingYearEnd() {
        assertEquals("2026-12-25", BadgeOrderProgressServiceImpl.factoryDay(Instant.parse("2026-12-25T15:59:59.999Z")));
        assertEquals("2026-12-26", BadgeOrderProgressServiceImpl.factoryDay(Instant.parse("2026-12-25T16:00:00Z")));
        assertEquals("2027-01-01", BadgeOrderProgressServiceImpl.factoryDay(Instant.parse("2026-12-31T16:00:00Z")));
    }

    @Test public void newFlowsUseOnlyTheirOrderedStagesAndPreserveZeroAndUnknown() {
        OrderRow row = new OrderRow();
        row.setWorkorderId(7L);
        row.setCurrentStageId(6L);
        row.setFlowStatus("ACTIVE");
        row.setProductionStatus("IN_PROGRESS");
        row.setQuantity(BigDecimal.valueOf(1000));
        BadgeOrderProgressServiceImpl service = new BadgeOrderProgressServiceImpl();
        ReflectionTestUtils.setField(service, "mdWorkshopMapper",
            Proxy.newProxyInstance(MdWorkshopMapper.class.getClassLoader(), new Class<?>[]{MdWorkshopMapper.class},
                (p, method, args) -> Collections.emptyList()));
        ReflectionTestUtils.setField(service, "managerMapper", new BadgeMiniManagerMapper() {
            public List<OrderRow> selectBoardOrders(ProWorkorder query) {
                assertNotNull(query.getParams().get("factoryDate"));
                return Collections.singletonList(row);
            }
            public BadgeMiniManagerSummary selectOrderSummary(ProWorkorder query) { throw new AssertionError(); }
            public List<DepartmentProgress> selectStageProgress(List<Long> ids) {
                assertEquals(Collections.singletonList(7L), ids);
                return Arrays.asList(stage(1,"DONE",null), stage(2,"DONE",BigDecimal.ZERO),
                    stage(3,"DONE",BigDecimal.TEN), stage(4,"DONE",null), stage(5,"SKIPPED",null),
                    stage(6,"IN_PROGRESS",null), stage(7,"BLOCKED",null));
            }
        });
        BadgeOrderProgressBoard board = service.selectBoard(new ProWorkorder());
        assertEquals(1, board.getTotal());
        assertEquals("包装品检 · 进行中", row.getCurrentDepartment());
        assertEquals(Integer.valueOf(71), row.getProgressPercent());
        assertEquals(BigDecimal.valueOf(1000), row.getQuantity());
        assertEquals(7, row.getDepartmentProgress().size());
        assertNull(row.getDepartmentProgress().get("1").getQuantityReported());
        assertEquals(BigDecimal.ZERO, row.getDepartmentProgress().get("2").getQuantityReported());
        assertEquals(BigDecimal.TEN, row.getDepartmentProgress().get("3").getQuantityReported());
    }

    private static DepartmentProgress stage(int number, String status, BigDecimal reported) {
        DepartmentProgress stage = new DepartmentProgress();
        stage.setWorkorderId(7L);
        stage.setStageId((long) number);
        stage.setDepartmentId(number == 6 ? 5L : (long) number);
        stage.setDepartmentName("包装品检");
        stage.setStatus(status);
        stage.setQuantityReported(reported);
        return stage;
    }

    @Test public void finishedAndCanceledOverrideTheMissingCurrentStage() {
        for (String flow : Arrays.asList("SHIPPED","CLOSED","CANCELED")) {
            OrderRow row = new OrderRow();
            row.setFlowStatus(flow);
            row.setProductionStatus("CANCELED".equals(flow) ? flow : "FINISHED");
            BadgeOrderProgressServiceImpl.finalizeRow(row);
            assertEquals("SHIPPED".equals(flow) ? "已发货" : "CLOSED".equals(flow) ? "已关单" : "已取消", row.getCurrentDepartment());
            assertEquals(Integer.valueOf("CANCELED".equals(flow) ? 0 : 100), row.getProgressPercent());
            assertNull(row.getQuantity());
        }
    }

    @Test public void summaryAndPagedListUseTheSameBoundFiltersAndExcludedChildren() throws Exception {
        Configuration config = new Configuration();
        config.getTypeAliasRegistry().registerAlias(ProWorkorder.class);
        for (String name : Arrays.asList("pro/ProWorkorderMapper", "badge/BadgeMiniManagerMapper")) {
            String resource = "/mapper/" + name + ".xml";
            try (InputStream data = getClass().getResourceAsStream(resource)) {
                assertNotNull(resource, data);
                new XMLMapperBuilder(data, config, resource, config.getSqlFragments()).parse();
            }
        }
        ProWorkorder query = new ProWorkorder();
        query.setClientName("合成客户");
        query.setWorkorderCode("SYN-001");
        query.setStatus("CONFIRMED");
        query.getParams().put("excludeStatus", "CANCELED");
        query.getParams().put("factoryDate", "2026-12-26");
        String prefix = BadgeMiniManagerMapper.class.getName() + ".";
        String rows = config.getMappedStatement(prefix + "selectBoardOrders").getBoundSql(query).getSql();
        String summary = config.getMappedStatement(prefix + "selectOrderSummary").getBoundSql(query).getSql();
        assertTrue(summary.contains(rows.substring(0, rows.lastIndexOf("order by")).trim()));
        assertTrue(rows.contains("client_name like concat('%', ?, '%')"));
        assertTrue(rows.contains("workorder_code = ?"));
        assertTrue(rows.contains("b.parent_order_id IS NOT NULL"));
        assertTrue(rows.contains("date(w.request_date) < ?"));
        assertFalse(rows.contains("SYN-001"));
        String stages = config.getMappedStatement(prefix + "selectStageProgress")
            .getBoundSql(Collections.singletonMap("orderIds", Arrays.asList(1L,2L))).getSql();
        assertTrue(stages.contains("m.attempt_no=s.attempt_no"));
        assertTrue(stages.contains("m.phase=x.phase and m.sample_round=x.sample_round"));
    }
}
