package com.forgeflow.mes.order.kitting;

import com.forgeflow.common.exception.ServiceException;
import org.junit.Test;
import java.math.BigDecimal;
import java.util.Collections;
import static com.forgeflow.mes.order.kitting.OrderKittingService.*;
import static org.junit.Assert.*;

public class OrderKittingServiceTest {
    @Test public void inactiveOrdersCanOnlyBeViewed() {
        assertTrue(readOnly("HISTORICAL_UNACTIVATED"));
        assertTrue(readOnly("CANCELED"));
        assertFalse(readOnly("ACTIVE"));
    }

    @Test public void onlySuperAdmin() {
        assertEquals(1L,OrderKittingController.admin(1L));
        assertEquals(Integer.valueOf(403),assertThrows(ServiceException.class,
            () -> OrderKittingController.admin(2L)).getCode());
        assertThrows(ServiceException.class,() -> OrderKittingController.admin(null));
    }

    @Test public void zeroIsAMeasurementAndCostsMayBeUnknown() {
        assertEquals(BigDecimal.ZERO,amount("0",false,false));
        assertNull(amount("",false,true));
        assertEquals(new BigDecimal("14.25"),amount("14.25",false,true));
        assertThrows(ServiceException.class,() -> amount("0",true,false));
        assertThrows(ServiceException.class,() -> amount(null,false,false));
        assertThrows(ServiceException.class,() -> amount("12.005",false,true));
        assertThrows(ServiceException.class,() -> amount("-2",false,false));
        assertThrows(ServiceException.class,() -> amount("1e3",true,false));
        assertThrows(ServiceException.class,() -> field(Collections.singletonMap("evidence","　"),"evidence",500,false));
    }

    @Test public void pendingSubstitutionRequiresAnExplicitDecision() {
        checkState("apply","NONE");
        checkState("approve","PENDING");
        checkState("reject","PENDING");
        checkState("verify","APPROVED");
        assertThrows(ServiceException.class,() -> checkState("approve","NONE"));
        assertThrows(ServiceException.class,() -> checkState("approve","APPROVED"));
        assertThrows(ServiceException.class,() -> checkState("verify","PENDING"));
        assertThrows(ServiceException.class,() -> checkState("apply","PENDING"));
    }
}
