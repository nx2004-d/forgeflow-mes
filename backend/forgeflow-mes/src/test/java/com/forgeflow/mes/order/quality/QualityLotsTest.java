package com.forgeflow.mes.order.quality;

import java.util.*;
import org.junit.Test;
import static com.forgeflow.mes.order.quality.QualityPolicy.map;
import static org.junit.Assert.*;

public class QualityLotsTest {
    private Map<String,Object> line(long id, Long parent, int send, int back, int check, int decision) {
        return map("lineId",id,"dispatchLineId",19L,"orderId",7L,"parentId",parent,"isReplate",parent!=null,
            "pendingSend",send,"pendingReturn",back,"pendingRecheck",check,"pendingDecision",decision);
    }

    @Test public void originalLotFollowsSplitSendsReturnsAndFurtherReplatingWithoutCountingSiblings() {
        Map<String,Object> original=map("orderId",7L,"returnLineId",10L,"rejected",3);
        Map<String,Object> second=map("orderId",7L,"returnLineId",13L,"rejected",1);
        List<Map<String,Object>> rows=Arrays.asList(original,second);
        QualityLots.applyProgress(rows,Collections.singletonList(line(10,null,3,0,0,0)));
        assertEquals("转电镀处理 · 待送返镀 3 件",original.get("lotStatus"));
        QualityLots.applyProgress(rows,Arrays.asList(line(10,null,1,1,0,0),line(11,null,9,0,0,0),
            line(12,10L,0,0,1,0)));
        assertEquals("转电镀处理 · 待送返镀 1 件 · 待回厂 1 件 · 待复检 1 件",original.get("lotStatus"));
        assertEquals(3L,original.get("remaining"));
        assertEquals(Arrays.asList(10L,12L),original.get("activeReturnLines"));
        QualityLots.applyProgress(rows,Arrays.asList(line(10,null,0,0,0,0),line(12,10L,0,0,0,0),
            line(13,10L,0,0,0,0),line(14,13L,0,0,1,0)));
        assertEquals("转电镀处理 · 待复检 1 件",original.get("lotStatus"));
        assertEquals(Collections.singletonList(14L),original.get("activeReturnLines"));
        assertEquals(10L,second.get("originalReturnLineId"));
        assertEquals(true,second.get("replateRecheck"));
        QualityLots.applyProgress(rows,Arrays.asList(line(10,null,0,0,0,0),line(12,10L,0,0,0,0),
            line(13,10L,0,0,0,0),line(14,13L,0,0,0,0)));
        assertEquals(0L,original.get("remaining"));
        assertEquals("转电镀处理 · 已办结",original.get("lotStatus"));
    }

    @Test public void pendingDecisionIsNotCompletionAndAnotherOrdersLineIsNeverLinked() {
        Map<String,Object> own=map("orderId",7L,"returnLineId",10L,"rejected",3);
        Map<String,Object> other=map("orderId",8L,"returnLineId",10L,"rejected",3);
        QualityLots.applyProgress(Arrays.asList(own,other),Collections.singletonList(line(10,null,0,0,0,2)));
        assertEquals("转电镀处理 · 待主管处置 2 件",own.get("lotStatus"));
        assertFalse(other.containsKey("lotStatus"));
    }

    @Test public void metricsOnlyAcceptSqlIdentifiers() {
        assertTrue(QualityLots.initialSql("c").contains("c.round_no=1"));
        assertTrue(QualityLots.recheckSql("s").contains("s.round_no>1"));
        assertTrue(QualityLots.legacyUnverifiedSql("qc").contains("qc.status='PASS'"));
        assertThrows(IllegalArgumentException.class,()->QualityLots.initialSql("c.x"));
        assertThrows(IllegalArgumentException.class,()->QualityLots.recheckSql("a b"));
    }
}
