package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import org.junit.Test;
import java.util.Map;
import static org.junit.Assert.*;

public class ProgressImageSearchScopeTest {
    @Test public void scopeDefaultsToAllAndRejectsUnknown() {
        assertEquals("ALL", ProgressImagePreviewService.normalizeSearchScope(null));
        assertEquals("ALL", ProgressImagePreviewService.normalizeSearchScope("ALL"));
        assertEquals("RECENT", ProgressImagePreviewService.normalizeSearchScope("recent"));
        try { ProgressImagePreviewService.normalizeSearchScope("INVALID"); fail("invalid scope accepted"); }
        catch (ServiceException expected) { assertEquals(400, expected.getCode().intValue()); }
    }
    @Test public void imageShortlistSearchesOnlyBlackWhiteArchiveInBothScopes() {
        Map<String,Object> recent=ProgressImagePreviewService.indexRequest("shortlist", "imageBase64", "fixture", true);
        assertEquals(Boolean.TRUE, recent.get("recent"));
        assertEquals(Boolean.TRUE, recent.get("blackWhiteOnly"));
        assertEquals(Boolean.TRUE, recent.get("orderCandidates"));
        Map<String,Object> all=ProgressImagePreviewService.indexRequest("shortlist", "imageBase64", "fixture", false);
        assertFalse(all.containsKey("recent"));
        assertEquals(Boolean.TRUE, all.get("blackWhiteOnly"));
        assertEquals(Boolean.TRUE, all.get("orderCandidates"));
        Map<String,Object> filenameLookup=ProgressImagePreviewService.indexRequest("search", "query", "970106V01", true);
        assertFalse(filenameLookup.containsKey("recent"));
        assertEquals(Boolean.TRUE, filenameLookup.get("blackWhiteOnly"));
        assertFalse(filenameLookup.containsKey("orderCandidates"));
    }
}
