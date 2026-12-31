package com.forgeflow.web.core;

import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class LocalReadinessTest {
    @Test public void cachedSettingsCannotHideSqlFailure() {
        Map<String,Object> down=LocalReadiness.check(() -> {throw new IllegalStateException();},
            () -> {throw new AssertionError("orders require SQL");}, () -> true, () -> "https://example.test");
        assertEquals(false,down.get("database"));
        assertEquals(false,down.get("orders"));
        assertEquals(true,down.get("cache"));
    }

    @Test public void missingBusinessColumnCacheAndQrAreIndependent() {
        Map<String,Object> state=LocalReadiness.check(() -> true, () -> {throw new IllegalStateException();},
            () -> false, () -> {throw new IllegalStateException();});
        assertEquals(true,state.get("database"));
        assertEquals(false,state.get("orders"));
        assertEquals(false,state.get("cache"));
        assertEquals("",state.get("scanBase"));
        assertTrue((long)state.get("checkedAt") > 0);
    }
}
