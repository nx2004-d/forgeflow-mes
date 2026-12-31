package com.forgeflow.mes.order.boxing;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.forgeflow.common.exception.ServiceException;
import org.junit.Test;
import static org.junit.Assert.*;

public class BoxTraceControllerTest {
    @Test public void normalizedBoxNumberAndStrictQuantities() {
        JsonNodeFactory json = JsonNodeFactory.instance;
        assertEquals("A-1", BoxTraceController.boxNo(" a-1 "));
        assertThrows(ServiceException.class, () -> BoxTraceController.boxNo("../a"));
        assertEquals(0, BoxTraceController.integer(json.numberNode(0), true));
        assertThrows(ServiceException.class, () -> BoxTraceController.integer(json.numberNode(0), false));
        assertThrows(ServiceException.class, () -> BoxTraceController.integer(json.numberNode(2.5), false));
        assertThrows(ServiceException.class, () -> BoxTraceController.integer(json.numberNode(4294967297L), false));
        assertThrows(ServiceException.class, () -> BoxTraceController.id(json.textNode("3")));
    }
}
