package com.forgeflow.web;

import com.forgeflow.mes.order.*;
import com.forgeflow.mes.badge.service.BadgeFlowActionService;
import com.forgeflow.mes.badge.service.BadgeOrderFlowService;
import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockMultipartFile;
import java.util.*;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class GlobalProgressRecognitionTest {
    @Test public void finishedVisualMatchDoesNotChangeFlowOrUploadAgain() {
        runVisualMatch(true, true);
    }
    @Test public void rejectedVisualCandidateCannotUpdateProduction() {
        runVisualMatch(false, false);
    }
    private void runVisualMatch(boolean matches, boolean completed) {
        JdbcTemplate jdbc=mock(JdbcTemplate.class);
        OrderAccess access=mock(OrderAccess.class);
        OrderArtworkService artwork=mock(OrderArtworkService.class);
        ArtworkRecognitionService recognition=mock(ArtworkRecognitionService.class);
        BadgeOrderFlowService flows=mock(BadgeOrderFlowService.class);
        BadgeFlowActionService actions=mock(BadgeFlowActionService.class);
        OrderImageSearch search=mock(OrderImageSearch.class);
        MockMultipartFile file=new MockMultipartFile("file","mould.jpg","image/jpeg",new byte[]{1});
        when(recognition.recognizeOrder(file)).thenReturn(Collections.emptyMap());
        Map<String,Object> candidate=new LinkedHashMap<>();
        candidate.put("workorderId",994L);candidate.put("orderNo","WO-994");
        candidate.put("status","FINISHED");candidate.put("referencePath","private/local/reference.jpg");
        when(search.find(any(byte[].class))).thenReturn(Collections.singletonList(candidate));
        when(search.reference(anyMap())).thenReturn(new byte[]{2});
        Map<String,Object> comparison=new LinkedHashMap<>();
        comparison.put("matchedReference",matches);comparison.put("confidence",.98);
        when(recognition.compareProgress(anyString(),any(byte[].class),any(byte[].class),anyList())).thenReturn(comparison);
        GlobalProgressImageService service=new GlobalProgressImageService(jdbc,access,artwork,recognition,flows,actions,search,new MockEnvironment());
        Map<String,Object> result=service.process(UUID.randomUUID().toString(),file);
        assertEquals(false,result.get("progressApplied"));
        assertEquals(completed,Boolean.TRUE.equals(result.get("alreadyCompleted")));
        assertEquals(!matches,result.get("manualConfirmation"));
        if(matches) assertFalse(((Map<?,?>)result.get("order")).containsKey("referencePath"));
        verifyZeroInteractions(flows,actions,artwork);
    }
}
