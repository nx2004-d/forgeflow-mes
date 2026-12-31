package com.forgeflow.mes.order.boxing;

import com.forgeflow.common.exception.ServiceException;
import java.util.*;
import org.junit.Test;

import static org.junit.Assert.*;

public class PackingTotalsTest {
    @Test public void onlyCurrentBoxRevisionsConsumePassedGoodsAndExcessStaysAtFactory() {
        List<BoxTraceController.Source> lots = Arrays.asList(
            new BoxTraceController.Source(41, "初检", 1000),
            new BoxTraceController.Source(42, "复检", 20));
        lots.get(0).remaining -= 600;
        List<BoxTraceController.Line> lines = PackingTotals.allocate(lots, 400);
        assertEquals(1, lines.size());
        assertEquals(41, lines.get(0).batchId);
        assertEquals(400, lines.get(0).quantity);
        assertEquals(20, lots.get(1).remaining);
        assertEquals(2, PackingTotals.allocate(lots, 420).size());
        assertThrows(ServiceException.class, () -> PackingTotals.allocate(lots, 421));
        assertThrows(ServiceException.class, () -> PackingTotals.allocate(lots, 0));
    }

    @Test public void orderAndPhotoAreRequiredEvenWithEnoughQualifiedQuantity() {
        assertEquals("", PackingTotals.unavailable(1000,1020,1000,true));
        assertTrue(PackingTotals.unavailable(1000,980,980,true).contains("20"));
        assertTrue(PackingTotals.unavailable(1000,1020,1020,true).contains("备用"));
        assertTrue(PackingTotals.unavailable(1000,1000,1000,false).contains("成品照片"));
        assertTrue(PackingTotals.unavailable(0,1020,0,true).contains("订购"));
    }
}
