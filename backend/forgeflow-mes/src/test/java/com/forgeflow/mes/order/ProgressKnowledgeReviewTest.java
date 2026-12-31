package com.forgeflow.mes.order;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.forgeflow.common.exception.ServiceException;
import org.junit.Test;
import org.springframework.mock.env.MockEnvironment;
import java.util.*;
import static org.junit.Assert.*;

public class ProgressKnowledgeReviewTest {
    private static final byte[] IMAGE={1};
    private static final List<Map<String,Object>> NODES=Collections.singletonList(node());
    private static Map<String,Object> node(){Map<String,Object> n=new HashMap<>();n.put("workshop_code","FORGEFLOW-N002");n.put("workshop_name","模具");return n;}
    private static class FakeModel extends ArtworkRecognitionService {
        Map<String,Object> first=new HashMap<>(),answer=new HashMap<>();int secondCalls;boolean fail;
        FakeModel(){super(null,new MockEnvironment());}
        @Override public Map<String,Object> compareProgress(String no,byte[] a,byte[] b,List<Map<String,Object>> n){return first;}
        @Override public Map<String,Object> recognizeJson(List<byte[]> images,String prompt,ObjectNode schema){
            secondCalls++;assertEquals(2,images.size());assertTrue(prompt.contains("资料仅供理解工艺"));
            if(fail)throw new ServiceException("failed",503);return answer;
        }
    }
    private static class FakeKnowledge extends KnowledgeBaseService {
        List<Map<String,String>> sources=new ArrayList<>();int calls;
        FakeKnowledge(){super(new MockEnvironment());}
        @Override public List<Map<String,String>> search(String q){calls++;return sources;}
    }
    private static void addSource(FakeKnowledge knowledge){Map<String,String> row=new HashMap<>();row.put("source","培训.doc");row.put("location","第 1 段");row.put("excerpt","模具与图稿比较");knowledge.sources.add(row);}

    @Test public void uncertainStageGetsSeparateAdviceWithoutChangingOriginal(){
        FakeModel model=new FakeModel();FakeKnowledge knowledge=new FakeKnowledge();addSource(knowledge);
        model.first.put("matchedReference",true);model.first.put("confidence",0.2D);model.first.put("stageCode",null);
        model.answer.put("matchedReference",true);model.answer.put("stageCode","FORGEFLOW-N002");model.answer.put("stageName","伪造工序");model.answer.put("confidence",0.97D);model.answer.put("reason","存在模具轮廓");
        Map<String,Object> result=model.compareProgressWithKnowledge("X",IMAGE,IMAGE,NODES,knowledge);
        assertEquals("REVIEW_REQUIRED",result.get("knowledgeReviewStatus"));assertEquals(true,result.get("manualConfirmation"));assertEquals(false,result.get("progressApplied"));
        assertSame(model.first,result.get("initialRecognition"));assertNull(model.first.get("stageCode"));assertEquals(1,model.secondCalls);
        Map<?,?> suggestion=(Map<?,?>)result.get("knowledgeSuggestion");assertEquals("模具",suggestion.get("stageName"));assertEquals(knowledge.sources,result.get("knowledgeSources"));
    }
    @Test public void disallowedStageCodeCannotEnterSuggestion(){
        FakeModel model=new FakeModel();FakeKnowledge knowledge=new FakeKnowledge();addSource(knowledge);
        model.answer.put("stageCode","FORGEFLOW-INVALID");model.answer.put("confidence",Double.NaN);
        Map<?,?> result=(Map<?,?>)model.compareProgressWithKnowledge("X",IMAGE,IMAGE,NODES,knowledge).get("knowledgeSuggestion");
        assertNull(result.get("stageCode"));assertNull(result.get("stageName"));assertEquals(0D,result.get("confidence"));
    }
    @Test public void knownResultDoesNotSendReferencesAgain(){
        FakeModel model=new FakeModel();FakeKnowledge knowledge=new FakeKnowledge();addSource(knowledge);
        model.first.put("matchedReference",true);model.first.put("stageCode","FORGEFLOW-N002");model.first.put("confidence",0.99D);
        Map<String,Object> result=model.compareProgressWithKnowledge("X",IMAGE,IMAGE,NODES,knowledge);
        assertEquals("NOT_NEEDED",result.get("knowledgeReviewStatus"));assertEquals(0,model.secondCalls);assertEquals(0,knowledge.calls);assertEquals(false,result.get("progressApplied"));
    }
    @Test public void missingKnowledgeOrModelFailureRetainsFirstResult(){
        FakeModel model=new FakeModel();FakeKnowledge knowledge=new FakeKnowledge();
        Map<String,Object> result=model.compareProgressWithKnowledge("X",IMAGE,IMAGE,NODES,knowledge);
        assertEquals("UNAVAILABLE",result.get("knowledgeReviewStatus"));assertSame(model.first,result.get("initialRecognition"));assertEquals(0,model.secondCalls);
        addSource(knowledge);model.fail=true;result=model.compareProgressWithKnowledge("X",IMAGE,IMAGE,NODES,knowledge);
        assertEquals("FAILED",result.get("knowledgeReviewStatus"));assertSame(model.first,result.get("initialRecognition"));assertEquals(false,result.get("progressApplied"));
    }
}
