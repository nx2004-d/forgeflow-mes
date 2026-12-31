package com.forgeflow.mes.order;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class GlobalProgressImageTest {
    @Test
    public void selectsTheOnlyVisibleCandidate() {
        Map<String,Object> candidate = new LinkedHashMap<>();
        candidate.put("workorderId", 101L);
        candidate.put("serialNo", "101001");

        GlobalProgressImageService.CandidateDecision decision =
            GlobalProgressImageService.chooseCandidate(Collections.singletonList(candidate));

        assertFalse(decision.manualConfirmation);
        assertSame(candidate, decision.candidate);
    }

    @Test
    public void requiresConfirmationWhenMultipleCandidatesMatch() {
        Map<String,Object> first = Collections.singletonMap("workorderId", 101L);
        Map<String,Object> second = Collections.singletonMap("workorderId", 102L);

        GlobalProgressImageService.CandidateDecision decision =
            GlobalProgressImageService.chooseCandidate(Arrays.asList(first, second));

        assertTrue(decision.manualConfirmation);
        assertNull(decision.candidate);
        assertEquals(2, decision.candidates.size());
    }
}
