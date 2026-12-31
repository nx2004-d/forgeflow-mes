package com.forgeflow.mes.order.quality;

import com.forgeflow.common.exception.ServiceException;
import java.util.*;
import org.junit.Test;

import static org.junit.Assert.*;
import static com.forgeflow.mes.order.quality.QualityPolicy.map;
import static com.forgeflow.mes.order.quality.QualityArtwork.*;

public class QualityArtworkTest {
    private final Map<String,Object> color=map("name","颜色","standard","按核定图");
    private final Map<String,Object> size=map("name","尺寸","standard","5 mm");
    private final Map<String,Object> rule=map("contextHash","abc","ruleId",10L,"orderId",7L,"stageId",8L,
        "attemptNo",1,"sampleRound",2,"items",Arrays.asList(color,size));

    @Test public void rulesRequireNamedDistinctStandards() {
        assertEquals(2,QualityArtworkService.items(Arrays.asList(color,size),true).size());
        assertTrue(QualityArtworkService.items(Collections.emptyList(),false).isEmpty());
        assertThrows(ServiceException.class,()->QualityArtworkService.items(Arrays.asList(color,color),true));
        assertThrows(ServiceException.class,()->QualityArtworkService.items(Arrays.asList(color),false));
        assertThrows(ServiceException.class,()->QualityArtworkService.items(Collections.emptyList(),true));
        assertThrows(ServiceException.class,()->QualityArtworkService.items(Collections.nCopies(21,color),true));
        assertThrows(ServiceException.class,()->QualityArtworkService.items(Arrays.asList(map("name","大小","standard","  ")),true));
    }

    @Test public void scopeFollowsPhysicalIdentityAndRechecks() {
        Object first=scope(rule,"B3",3L,1).get("scope");
        assertEquals(first,scope(rule,"B3",3L,1).get("scope"));
        assertNotEquals(first,scope(rule,"B3",4L,1).get("scope"));
        assertNotEquals(first,scope(rule,"B4",3L,1).get("scope"));
        assertNotEquals(first,scope(rule,"B3",3L,2).get("scope"));
        for(String key:Arrays.asList("contextHash","orderId","stageId","ruleId","attemptNo","sampleRound")) {
            Map<String,Object> changed=new HashMap<>(rule);
            changed.put(key,21);
            assertNotEquals(key,first,scope(changed,"B3",3L,1).get("scope"));
        }
    }

    @Test public void productRevisionAndEligibleOriginalsMustMatch() {
        Map<String,Object> facts=map("orderId",11L,"revision",1,"phase","BULK","productName","徽章","designNo","D1",
            "craft","烤漆","processDetails","铜","originals",Collections.singletonList(map("artworkId",9,"sha256","old")));
        String original=context(facts,rule,9);
        for(String field:Arrays.asList("phase","revision","productName","designNo","craft","processDetails","originals")) {
            Map<String,Object> changed=new HashMap<>(facts);
            changed.put(field,"new");
            assertNotEquals(field,original,context(changed,rule,9));
        }
        assertNotEquals(original,context(facts,rule,10));
        facts.put("sampleRound",3);
        assertEquals(original,context(facts,rule,9));
    }

    @Test public void evidenceUsesTheSavedRuleVersionAndExactPhysicalCheck() {
        Map<String,Object> row=map("kind","lot","qualityLot",3L,"qualitySample",2,"qualityPhase","SAMPLE",
            "revision",5,"versionArt",17,"attemptNo",1,"roundNo",2);
        rule.putAll(map("lotId",3L,"batchKey","B3","phase","SAMPLE","revision",5,"artworkId",17,"designNo","X",
            "roundNo",2,"replaced",1,"scopeHash",scope(rule,"B3",3L,2).get("scope")));
        assertTrue(bindPhoto(7,row,rule));
        assertEquals("历史留档",row.get("usageLabel"));
        assertEquals(10L,row.get("ruleId"));
        assertEquals(17,row.get("artworkId"));
        assertFalse(bindPhoto(8,row,rule));
        for(String field:Arrays.asList("qualityLot","qualitySample","qualityPhase","revision","versionArt","attemptNo","roundNo")) {
            Map<String,Object> other=new HashMap<>(row);
            other.put(field,100);
            assertFalse(field,bindPhoto(7,other,rule));
        }
        row.putAll(map("kind","sample","sampleRound",2));
        assertTrue(bindPhoto(7,row,rule));
        rule.put("scopeHash","stale");
        assertFalse(bindPhoto(7,row,rule));
    }

    @Test public void legacyEvidenceKeepsOriginalIdentitySeparateFromExecutionRevision() {
        Map<String,Object> row=map("kind","quality","attemptNo",1,"roundNo",1);
        assertTrue(bindPhoto(7,row,null));
        assertFalse(row.containsKey("ruleId"));
        rule.putAll(map("batchKey","SAMPLE","phase","LEGACY","revision",12,"artworkId",12,"roundNo",1,"sampleRound",0));
        rule.put("scopeHash",scope(rule,"SAMPLE",null,1).get("scope"));
        assertTrue(bindPhoto(7,row,rule));
        assertEquals(12,row.get("artworkId"));
        assertFalse(row.containsKey("revision"));
        rule.put("artworkId",null);
        assertFalse(bindPhoto(7,row,rule));
    }

    @Test public void cannotSkipItemsReuseOtherBatchesOrSilentlyPass() {
        Map<String,Object> required=scope(rule,"B3",3L,1);
        Map<String,Object> passed=map("item",0,"pass",true);
        Map<String,Object> defect=map("item",1,"pass",false,"x",0,"y",10000,"note","宽度偏差");
        Map<String,Object> answers=map("scope",required.get("scope"),"verdicts",Arrays.asList(passed,defect));
        assertEquals(2,validate(required,answers,1,true).size());
        assertThrows(ServiceException.class,()->validate(required,null,0,false));
        assertThrows(ServiceException.class,()->validate(required,answers,0,true));
        assertThrows(ServiceException.class,()->validate(required,answers,1,false));
        assertThrows(ServiceException.class,()->validate(scope(rule,"B4",4L,1),answers,1,true));
        assertThrows(ServiceException.class,()->validate(null,answers,1,true));
        assertTrue(validate(null,null,1,false).isEmpty());
        for(Object bad:Arrays.asList(-1,10001,0.5,"10",null)) {
            defect.put("x",bad);
            assertThrows(ServiceException.class,()->validate(required,answers,1,true));
        }
        answers.put("verdicts",Collections.singletonList(passed));
        assertThrows(ServiceException.class,()->validate(required,answers,0,false));
        answers.put("verdicts",Arrays.asList(passed,passed));
        assertThrows(ServiceException.class,()->validate(required,answers,0,false));
        answers.put("verdicts",Arrays.asList(passed,map("item",1,"pass",true)));
        assertEquals(2,validate(required,answers,0,false).size());
        rule.put("issue",CHANGED);
        assertThrows(ServiceException.class,()->validate(scope(rule,"B3",3L,1),answers,0,false));
    }
}
