package com.forgeflow.mes.badge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.mes.badge.domain.BadgeFlowOrder;
import com.forgeflow.mes.badge.domain.BadgeOrderProgressBoard;
import com.forgeflow.mes.badge.domain.BadgePublicOrder;
import com.forgeflow.mes.badge.domain.BadgePublicToken;
import com.forgeflow.mes.badge.mapper.BadgeOrderFlowMapper;
import com.forgeflow.mes.badge.mapper.BadgePublicTokenMapper;
import com.forgeflow.mes.badge.service.IBadgeOrderProgressService;
import com.forgeflow.mes.badge.service.impl.BadgePublicServiceImpl;
import com.forgeflow.mes.pro.domain.ProCard;
import com.forgeflow.mes.pro.domain.ProCardProcess;
import com.forgeflow.mes.pro.domain.ProWorkorder;
import com.forgeflow.mes.pro.mapper.ProCardMapper;
import com.forgeflow.mes.pro.mapper.ProCardProcessMapper;
import com.forgeflow.mes.pro.mapper.ProWorkorderMapper;
import org.junit.Before;
import org.junit.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.util.Collections;

import static org.junit.Assert.*;

public class BadgePublicOrderTest {
    private final BadgePublicServiceImpl service = new BadgePublicServiceImpl();
    private final BadgeOrderProgressBoard.OrderRow row = new BadgeOrderProgressBoard.OrderRow();
    private final BadgePublicToken token = new BadgePublicToken();
    private boolean historical;

    @Before public void fixture() {
        token.setWorkorderId(17L);
        token.setScope("ORDER");
        ProWorkorder order = new ProWorkorder();
        order.setWorkorderId(17L);
        order.setWorkorderCode("MO-17");
        order.setClientName("private");
        ReflectionTestUtils.setField(service, "badgePublicTokenMapper", Proxy.newProxyInstance(
            getClass().getClassLoader(), new Class<?>[]{BadgePublicTokenMapper.class},
            (proxy, method, args) -> args != null && "valid".equals(args[0]) ? token : null));
        ReflectionTestUtils.setField(service, "proWorkorderMapper", Proxy.newProxyInstance(
            getClass().getClassLoader(), new Class<?>[]{ProWorkorderMapper.class},
            (proxy, method, args) -> order));
        ReflectionTestUtils.setField(service, "orderFlowMapper", new BadgeOrderFlowMapper(null) {
            @Override public boolean isHistorical(Long id) { return historical; }
            @Override public BadgeFlowOrder byOrder(Long id) { return null; }
        });
        row.setWorkorderId(17L);
        row.setOrderNo("MO-17");
        row.setCurrentDepartment("Coloring");
        BadgeOrderProgressBoard.DepartmentProgress step = new BadgeOrderProgressBoard.DepartmentProgress();
        step.setDepartmentName("Coloring");
        step.setStatus("IN_PROGRESS");
        row.getDepartmentProgress().put("C", step);
        BadgeOrderProgressBoard board = new BadgeOrderProgressBoard();
        board.setRows(Collections.singletonList(row));
        ReflectionTestUtils.setField(service, "badgeOrderProgressService", (IBadgeOrderProgressService) query -> board);
    }

    @Test public void inactiveLinksAndOrdersMovedToHistoryAreUnavailable() {
        assertNull(service.selectPublicOrderByToken("revoked"));
        historical = true;
        assertNull(service.selectPublicOrderByToken("valid"));
    }

    @Test public void inconsistentSharingScopeIsNeverTreatedAsAnOrderLink() {
        token.setScope("CARD");
        assertNull(service.selectPublicOrderByToken("valid"));
        token.setScope("OTHER");
        assertNull(service.selectPublicOrderByToken("valid"));
        token.setScope("ORDER");
        token.setCardId(8L);
        assertNull(service.selectPublicOrderByToken("valid"));
    }

    @Test public void cardLinkOnlyShowsItsOwnQuantityAndStepsUntilReassigned() {
        token.setScope("CARD");
        token.setCardId(8L);
        ProCard card = new ProCard();
        card.setCardId(8L);
        card.setWorkorderId(17L);
        card.setBatchCode("B-8");
        card.setQuantityTransfered(BigDecimal.TEN);
        ReflectionTestUtils.setField(service, "proCardMapper", Proxy.newProxyInstance(
            getClass().getClassLoader(), new Class<?>[]{ProCardMapper.class},
            (proxy, method, args) -> {
                if (args == null) return "card fixture";
                assertEquals(8L, args[0]);
                return card;
            }));
        ReflectionTestUtils.setField(service, "proCardProcessMapper", Proxy.newProxyInstance(
            getClass().getClassLoader(), new Class<?>[]{ProCardProcessMapper.class},
            (proxy, method, args) -> {
                if (args == null) return "process fixture";
                assertEquals(Long.valueOf(8), ((ProCardProcess)args[0]).getCardId());
                ProCardProcess process = new ProCardProcess();
                process.setProcessName("Press");
                process.setInputTime(new java.util.Date());
                return Collections.singletonList(process);
            }));
        BadgePublicOrder order = service.selectPublicOrderByToken("valid");
        assertEquals(BigDecimal.TEN, order.getQuantity());
        assertEquals(1, order.getBatches().size());
        assertEquals("B-8", order.getBatches().get(0).getBatchNo());
        assertEquals("Press", order.getBatches().get(0).getCurrentStep());
        card.setWorkorderId(18L);
        assertNull(service.selectPublicOrderByToken("valid"));
    }

    @Test public void partialCodeMatchCannotSubstituteAnotherOrdersProgress() {
        row.setWorkorderId(170L);
        row.setOrderNo("MO-170");
        row.setProgressPercent(100);
        BadgePublicOrder order = service.selectPublicOrderByToken("valid");
        assertEquals("MO-17", order.getOrderNo());
        assertTrue(order.getBatches().isEmpty());
        assertNotEquals("Finished", order.getPublicStatus());
    }

    @Test public void responseContainsOnlyCustomerProgressFields() {
        BadgePublicOrder order = service.selectPublicOrderByToken("valid");
        assertNull(order.getCustomerName());
        order.setCustomerName("private");
        order.setContactEmail("private");
        order.setInternalStatus("private");
        order.setLogisticsNo("private");
        BadgePublicOrder.Batch batch = order.getBatches().get(0);
        batch.setCardId(99L);
        batch.setStatus("private");
        batch.getSteps().get(0).setStepCode("private");
        JsonNode result = new ObjectMapper().valueToTree(order);
        assertEquals("MO-17", result.get("orderNo").asText());
        assertFalse(result.toString().contains("private"));
        JsonNode progress = result.get("batches").get(0);
        assertFalse(progress.has("cardId"));
        assertEquals("Coloring", progress.get("currentStep").asText());
        assertEquals("IN_PROGRESS", progress.get("steps").get(0).get("status").asText());
        assertFalse(progress.get("steps").get(0).has("defectQty"));
    }
}
