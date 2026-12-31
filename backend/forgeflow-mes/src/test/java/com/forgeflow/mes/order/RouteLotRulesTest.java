package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class RouteLotRulesTest {
    @Test public void receivedMouldSetsArePositiveAndSeparateFromPieces() {
        assertEquals(1,RouteLotRules.receivedSets(1));
        assertEquals(2,RouteLotRules.receivedSets(2L));
        for(Object value:Arrays.asList(-1,0,1.5,"1",null,Long.MAX_VALUE))
            assertThrows(ServiceException.class,()->RouteLotRules.receivedSets(value));
    }
    @Test public void checkedPartsPartitionTheActualInspection() {
        RouteLotRules.balance(600,580,20);
        assertThrows(ServiceException.class,()->RouteLotRules.balance(600,580,0));
        assertThrows(ServiceException.class,()->RouteLotRules.balance(600,620,-20));
        assertThrows(ServiceException.class,()->RouteLotRules.balance(0,0,0));
    }
    @Test public void orderQuantityDoesNotCapActualProduction() {
        assertEquals(1100,RouteLotRules.pieces(1100));
        for(Object input:Arrays.asList(-1,1.1,"",0,null,Long.MAX_VALUE," 20","1e3"))
            assertThrows(ServiceException.class,()->RouteLotRules.pieces(input));
    }
    @Test public void specializedDefectDecisionsOutrankSurplus() {
        RouteLotRules.disposition("FORGEFLOW-N009","RETURN",590,580);
        RouteLotRules.disposition("FORGEFLOW-N017","LOSS",590,580);
        RouteLotRules.disposition("FORGEFLOW-N025","REPAIR",590,580);
        assertThrows(ServiceException.class,()->RouteLotRules.disposition("FORGEFLOW-N009","LOSS",590,580));
        assertThrows(ServiceException.class,()->RouteLotRules.disposition("FORGEFLOW-N025","LOSS",590,580));
        assertThrows(ServiceException.class,()->RouteLotRules.disposition("FORGEFLOW-N017","LOSS",590,600));
        assertThrows(ServiceException.class,()->RouteLotRules.disposition("FORGEFLOW-N005","RETURN",590,600));
    }
    @Test public void photographicProofFollowsInspectorAndPhase() {
        for(String code:Arrays.asList("005","025","017"))
            assertTrue(RouteLotRules.photo("FORGEFLOW-N"+code,false,0));
        assertTrue(RouteLotRules.photo("FORGEFLOW-N026",true,0));
        assertFalse(RouteLotRules.photo("FORGEFLOW-N020",false,5));
    }
}
