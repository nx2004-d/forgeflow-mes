package com.forgeflow.mes.order;

import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.common.core.domain.entity.SysRole;
import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import org.junit.After;
import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static com.forgeflow.mes.order.PlatingMobileService.map;
import static org.junit.Assert.*;

public class PlatingMobileServiceTest {
    @After public void logout() { SecurityContextHolder.clearContext(); }

    @Test public void overrideRequiresExplicitBooleanAndKeepsOrdinaryReceiptHash() throws Exception {
        ObjectMapper mapper=new ObjectMapper();
        Class<PlatingService.ConfirmHandoffInput> type=PlatingService.ConfirmHandoffInput.class;
        String original="{\"operationId\":\"op\",\"lines\":[]}";
        PlatingService.ConfirmHandoffInput ordinary=mapper.readValue(original,type);
        assertFalse(ordinary.adminOverride);
        assertEquals(original,mapper.writeValueAsString(ordinary));
        PlatingService.ConfirmHandoffInput override=mapper.readValue("{\"adminOverride\":true}",type);
        assertTrue(override.adminOverride);
        assertTrue(mapper.valueToTree(override).path("adminOverride").asBoolean());
        assertThrows(JsonMappingException.class,()->mapper.readValue("{\"adminOverride\":1}",type));
        assertThrows(JsonMappingException.class,()->mapper.readValue("{\"adminOverride\":\"true\"}",type));
    }

    private static void login(String roleKey) {
        SysRole role = new SysRole();
        role.setRoleKey(roleKey);
        SysUser user = new SysUser();
        user.setUserId(23L);
        user.setRoles(Collections.singletonList(role));
        LoginUser principal = new LoginUser(23L,1L,user,Collections.singleton("mes:plating:manage"));
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(principal,null,Collections.emptyList()));
    }

    private static JdbcTemplate source(String firstDecision) {
        return new JdbcTemplate() {
            @Override public List<Map<String,Object>> queryForList(String query,Object... args) {
                // The SQL layer now returns the next outbound batch number directly.
                return Arrays.asList(
                    map("workorderId",7L,"stageId",4L,"sourceBatch","A","batchNo",2L,
                        "decision",firstDecision,"supplierName","厂甲","quantity",60,"acceptedQuantity",120,"provisional",0),
                    map("workorderId",7L,"stageId",4L,"sourceBatch","B","batchNo",3L,"decision","HOLD"));
            }
        };
    }

    @Test public void onlySupervisorCanReleaseHeldLots() {
        login("plating_operator");
        List<Map<String,Object>> lots=PlatingMobileQueries.inputs(source(null),7L);
        assertEquals(2L,lots.get(0).get("batchNo"));
        assertEquals(3L,lots.get(1).get("batchNo"));
        assertEquals("RECEIVE",lots.get(0).get("lane"));
        assertEquals("HOLD",lots.get(1).get("lane"));
        assertEquals(false,lots.get(1).get("canRelease"));
        login("plating_manager");
        List<Map<String,Object>> reviewed=PlatingMobileQueries.inputs(source("RELEASE"),7L);
        assertEquals("SEND",reviewed.get(0).get("lane"));
        assertEquals(false,reviewed.get(0).get("canRelease"));
        assertEquals(true,reviewed.get(1).get("canRelease"));
    }

    private static void dispatch(String decision,String supplier,String color,long qty) {
        PlatingService.DispatchLineInput line=new PlatingService.DispatchLineInput();
        line.workorderId=7L;
        line.stageId=4L;
        line.sourceBatch="A";
        line.quantity=qty;
        PlatingMobileService.validateDispatch(source(decision),line,supplier,color,map("platingRequirements","亮银"));
    }

    private static void conflict(Runnable operation) {
        try {
            operation.run();
            fail("Expected a dispatch conflict");
        } catch (ServiceException rejection) {
            assertEquals(Integer.valueOf(409),rejection.getCode());
        }
    }

    @Test public void dispatchRequiresAReleasedSourceAndKeepsSupplierColorAndCapacity() {
        login("plating_operator");
        conflict(()->dispatch(null,"厂甲","亮银",60));
        conflict(()->dispatch("HOLD","厂甲","亮银",60));
        conflict(()->dispatch("RELEASE","厂乙","亮银",60));
        conflict(()->dispatch("RELEASE","厂甲","亮金",60));
        conflict(()->dispatch("RELEASE","厂甲","亮银",61));
        dispatch("RELEASE","厂甲","亮银",60);
        dispatch("ACCEPT","厂甲","亮银",30);
    }

    @Test public void progressKeepsHandedQuantitiesAlongsideReworkAndPartialReturns() {
        Map<String,Object> batch=map("quantity",60,"handed",57,"signed",0,"awaitingReceipt",57);
        assertEquals("57 件合格待派单 · 3 件待返镀",PlatingMobileHistory.progress(
            map("quantity",60,"handed",0,"signed",0,"awaitingReceipt",0),
            Arrays.asList(map("quantity",57,"lane","HANDOFF"),map("quantity",3,"lane","REPLATE"))));
        assertEquals("合格 57 件已发起交接 · 3 件待返镀",PlatingMobileHistory.progress(batch,
            Collections.singletonList(map("quantity",3,"lane","REPLATE"))));
        batch.put("signed",57);
        batch.put("awaitingReceipt",0);
        assertEquals("57 件已签收 · 2 件返镀回货，待复检 · 1 件返镀中",PlatingMobileHistory.progress(batch,
            Arrays.asList(map("quantity",2,"lane","REINSPECTION"),map("quantity",1,"lane","REPLATE_RETURN"))));
        assertEquals("20 件待质检 · 40 件待回货",PlatingMobileHistory.progress(
            map("quantity",60,"handed",0,"signed",0,"awaitingReceipt",0),
            Arrays.asList(map("quantity",20,"lane","INSPECTION"),map("quantity",40,"lane","RETURN"))));
    }
}
