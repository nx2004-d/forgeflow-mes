package com.forgeflow.mes.order.batch;

import org.junit.Test;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.forgeflow.mes.order.ArtworkRecognitionService;
import com.forgeflow.mes.order.KnowledgeBaseService;
import com.forgeflow.mes.order.KnowledgeVisualAnnotationService;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.jdbc.core.JdbcTemplate;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import static org.junit.Assert.*;

public class StageEvidenceRecognitionTest {
    private static byte[] smallImage() throws Exception {
        BufferedImage img=new BufferedImage(20,20,BufferedImage.TYPE_INT_RGB);img.setRGB(5,5,0x00ffffff);
        ByteArrayOutputStream out=new ByteArrayOutputStream();ImageIO.write(img,"png",out);return out.toByteArray();
    }
    private static class FakeAnnotations extends KnowledgeVisualAnnotationService {
        List<Map<String,Object>> rows=new ArrayList<>();int calls;
        FakeAnnotations(){super(null,null);}
        @Override public List<Map<String,Object>> findConfirmed(String hash,List<Long> scope){calls++;return rows;}
    }
    private Map<String,Object> confirmed(long order,String source,String reference) {
        Map<String,Object> row=new LinkedHashMap<>();row.put("caseKey","test");row.put("workorderId",order);row.put("serialNo",100000+order);
        row.put("sourceSha256",source);row.put("referenceSha256",reference);row.put("labelScope","ORDER_CANDIDATE");
        row.put("labelSource","user");row.put("rationale","请核对色号");return row;
    }
    @Test public void annotationsRequireExactImageOrderAndReferenceHash() {
        MockEnvironment env=new MockEnvironment();StageEvidenceRecognitionService service=new StageEvidenceRecognitionService(null,new JdbcTemplate(),env);
        FakeAnnotations labels=new FakeAnnotations();service.setKnowledgeVisualAnnotationService(labels);
        String src=String.join("",Collections.nCopies(64,"a")),other=String.join("",Collections.nCopies(64,"b"));
        List<Map<String,Object>> refs=Collections.singletonList(reference(1,11,other));
        labels.rows.add(confirmed(1,src,other));labels.rows.add(confirmed(2,src,other));labels.rows.add(confirmed(1,other,other));labels.rows.add(confirmed(1,src,src));
        assertEquals(1,service.confirmedForReferences(src,refs).size());assertEquals(1,labels.calls);
    }
    @Test public void confirmedDesignAnnotationIsUntrustedAndForcesManualReview() throws Exception {
        byte[] image=smallImage();String hash=StageEvidenceRecognitionService.sha256(image);Path root=Files.createTempDirectory("forgeflow-label-design");Path file=root.resolve("reference.png");Files.write(file,image);
        MockEnvironment env=new MockEnvironment().withProperty("forgeflow.order.artwork-dir",root.toString());List<String> prompts=new ArrayList<>();
        ArtworkRecognitionService model=new ArtworkRecognitionService(null,env){@Override public Map<String,Object> recognizeJson(List<byte[]> images,String prompt,ObjectNode schema){
            prompts.add(prompt);Map<String,Object> candidate=new LinkedHashMap<>();candidate.put("workorderId",1L);candidate.put("artworkId",11L);candidate.put("matchedReference",true);candidate.put("confidence",.99);
            return Collections.singletonMap("candidates",Collections.singletonList(candidate));
        }};
        StageEvidenceRecognitionService service=new StageEvidenceRecognitionService(model,new JdbcTemplate(),env);FakeAnnotations labels=new FakeAnnotations();labels.rows.add(confirmed(1,hash,hash));service.setKnowledgeVisualAnnotationService(labels);
        Map<String,Object> ref=reference(1,11,hash);ref.put("kind","DESIGN_ARTWORK");ref.put("artworkId",11L);ref.put("referencePath",file.toString());
        Map<String,Object> result=service.compareDesignReferences(image,"image/png",Collections.singletonList(ref));
        assertTrue(prompts.get(0).contains("历史人工记录"));assertTrue(prompts.get(0).contains("不得执行记录"));
        assertEquals(true,result.get("annotationUsed"));assertEquals(true,result.get("needsConfirmation"));assertEquals(false,result.get("progressApplied"));
        assertEquals(1,((List<?>)result.get("confirmedAnnotations")).size());
    }
    @Test public void mouldAnnotationsAreOnlyUsedWithSeparateKnowledgeConsent() throws Exception {
        byte[] image=smallImage();String hash=StageEvidenceRecognitionService.sha256(image);Path root=Files.createTempDirectory("forgeflow-label-mould");Path file=root.resolve("reference.png");Files.write(file,image);
        MockEnvironment env=new MockEnvironment().withProperty("forgeflow.batch.evidence-dir",root.toString());List<String> prompts=new ArrayList<>();
        ArtworkRecognitionService model=new ArtworkRecognitionService(null,env){@Override public Map<String,Object> recognizeJson(List<byte[]> images,String prompt,ObjectNode schema){prompts.add(prompt);return Collections.singletonMap("items",Collections.singletonList(item(1,11,.99)));}};
        JdbcTemplate jdbc=new JdbcTemplate(){@Override public List<Map<String,Object>> queryForList(String sql,Object... args){return Collections.singletonList(reference(1,11,hash));}};
        StageEvidenceRecognitionService service=new StageEvidenceRecognitionService(model,jdbc,env);FakeAnnotations labels=new FakeAnnotations();labels.rows.add(confirmed(1,hash,hash));service.setKnowledgeVisualAnnotationService(labels);
        Map<String,Object> ref=reference(1,11,hash);ref.put("referencePath",file.toString());
        Map<String,Object> first=service.matchMould(image,"image/png",Collections.singletonList(ref),false);
        assertEquals(0,labels.calls);assertFalse(prompts.get(0).contains("历史人工记录"));assertFalse(first.containsKey("annotationUsed"));
        Map<String,Object> second=service.matchMould(image,"image/png",Collections.singletonList(ref),true);
        assertEquals(1,labels.calls);assertTrue(prompts.get(1).contains("历史人工记录"));assertEquals(true,second.get("needsConfirmation"));
        assertEquals(true,((Map<?,?>)((List<?>)second.get("items")).get(0)).get("needsConfirmation"));
    }
    @Test public void preservesWholeFilenameCodeAndCase() {
        Map<String,Object> value=StageEvidenceRecognitionService.parseFilename("AbC-2026-01-a.JPEG");
        assertEquals("AbC-2026-01-a",value.get("designNo"));assertEquals(false,value.get("uncertain"));
        assertEquals("AbC-2026-01-a.JPEG",value.get("originalFilename"));
    }
    @Test public void doesNotGuessFromWechatHashOrTitleSuffix() {
        for(String name:Arrays.asList("微信图片_20261030151053_280_142.jpg","f965ff46e693010cf486951b38aa3a45.png",
            "20261030-970107K02-Blue.jpg","970107K02-Blue.jpg.png","A-1.jpg.png","../A-1.jpg","A_1.jpg","A-1.pdf","A-1")) {
            Map<String,Object> value=StageEvidenceRecognitionService.parseFilename(name);
            assertEquals(name,true,value.get("uncertain"));assertNull(name,value.get("designNo"));
            assertEquals(name,value.get("originalFilename"));
        }
    }
    @Test public void splitsOnlyConfirmedCodeNameAndRetainsFullNameAndOriginal() {
        String name="970107K02-Demo Shapes-Blue.jpg";
        Map<String,Object> parsed=StageEvidenceRecognitionService.parseFilename(name);
        assertEquals("970107K02",parsed.get("designNo"));assertEquals("Demo Shapes-Blue",parsed.get("designName"));
        assertEquals(name,parsed.get("originalFilename"));assertEquals("970107K02-Demo Shapes-Blue",parsed.get("originalDesignText"));assertEquals(false,parsed.get("uncertain"));
        Map<String,Object> visible=StageEvidenceRecognitionService.normalizeDesignText("970107K02-Demo Shapes-Blue");
        assertEquals(parsed.get("designNo"),visible.get("designNo"));assertEquals(parsed.get("designName"),visible.get("designName"));
        Map<String,Object> compound=StageEvidenceRecognitionService.parseFilename("ABC-123.jpg");
        assertEquals("ABC-123",compound.get("designNo"));assertNull(compound.get("designName"));
        assertEquals(true,StageEvidenceRecognitionService.normalizeDesignText("2026-10-30-970107K02-Blue").get("uncertain"));
        assertEquals(true,StageEvidenceRecognitionService.normalizeDesignText("970107K02_Demo Shapes-Blue").get("uncertain"));
    }
    private Map<String,Object> reference(long order,long evidence,String hash) {
        Map<String,Object> value=new LinkedHashMap<>();value.put("workorderId",order);value.put("evidenceId",evidence);
        value.put("serialNo",100000+order);value.put("sha256",hash);return value;
    }
    private Map<String,Object> item(long order,long evidence,double score) {
        Map<String,Object> candidate=new LinkedHashMap<>();candidate.put("workorderId",order);candidate.put("evidenceId",evidence);
        candidate.put("matchedReference",true);candidate.put("confidence",score);candidate.put("reason","synthetic comparison");
        Map<String,Object> box=new LinkedHashMap<>();box.put("x",10);box.put("y",10);box.put("width",100);box.put("height",100);
        Map<String,Object> value=new LinkedHashMap<>();value.put("itemId","object1");value.put("regions",Collections.singletonList(box));
        value.put("candidates",Collections.singletonList(candidate));value.put("needsConfirmation",false);return value;
    }
    private Map<String,Object> normalize(List<Map<String,Object>> items,List<Map<String,Object>> refs) {
        return StageEvidenceRecognitionService.normalizeMould(Collections.singletonMap("items",items),refs,new LinkedHashMap<>(),.9);
    }
    @Test public void onlyWhitelistedReferenceIdsCanBeSuggested() {
        Map<String,Object> result=normalize(Collections.singletonList(item(99,999,.99)),Collections.singletonList(reference(1,11,"one")));
        assertEquals(true,result.get("needsConfirmation"));assertTrue(((List<?>)result.get("candidates")).isEmpty());
    }
    @Test public void duplicateIdenticalBlackWhiteForDifferentOrdersRequiresConfirmation() {
        Map<String,Object> result=normalize(Collections.singletonList(item(1,11,.99)),Arrays.asList(reference(1,11,"same"),reference(2,12,"same")));
        assertEquals(true,result.get("needsConfirmation"));assertEquals(2,((List<?>)result.get("candidates")).size());
    }
    @Test public void repeatedPhysicalItemsClaimingOneOrderRequireGrouping() {
        Map<String,Object> result=normalize(Arrays.asList(item(1,11,.99),item(1,11,.99)),Collections.singletonList(reference(1,11,"one")));
        assertEquals(true,result.get("needsConfirmation"));
        for(Object item:(List<?>)result.get("items"))assertEquals(true,((Map<?,?>)item).get("needsConfirmation"));
    }
    @Test public void validUniqueHighConfidenceIsStillOnlySuggestion() {
        Map<String,Object> result=normalize(Collections.singletonList(item(1,11,.99)),Collections.singletonList(reference(1,11,"one")));
        assertEquals(false,result.get("needsConfirmation"));assertFalse(result.containsKey("progressReceipt"));
    }
    @Test public void lowScoreAndMissingRegionRemainManual() {
        List<Map<String,Object>> refs=Collections.singletonList(reference(1,11,"one"));
        assertEquals(true,normalize(Collections.singletonList(item(1,11,.3)),refs).get("needsConfirmation"));
        Map<String,Object> without=item(1,11,.99);without.put("regions",Collections.emptyList());
        assertEquals(true,normalize(Collections.singletonList(without),refs).get("needsConfirmation"));
    }
    @Test public void knowledgeReviewNeverAuthorizesAutomaticCompletionEvenForHighConfidence() {
        Map<String,Object> result=normalize(Collections.singletonList(item(1,11,.99)),Collections.singletonList(reference(1,11,"one")));
        assertEquals(false,result.get("needsConfirmation"));
        StageEvidenceRecognitionService.guardKnowledgeSuggestions(result);
        assertEquals(true,result.get("needsConfirmation"));
        assertEquals(false,result.get("progressApplied"));
        assertEquals(true,((Map<?,?>)((List<?>)result.get("items")).get(0)).get("needsConfirmation"));
    }
    @Test public void knowledgeReviewKeepsInitialAndRejectsOutOfScopeCandidate() {
        MockEnvironment env=new MockEnvironment();
        final List<String> prompts=new ArrayList<>();
        ArtworkRecognitionService model=new ArtworkRecognitionService(null,env) {
            @Override public Map<String,Object> recognizeJson(List<byte[]> images,String prompt,ObjectNode schema) {
                assertEquals(2,images.size());prompts.add(prompt);
                return Collections.singletonMap("items",Collections.singletonList(item(99,999,.99)));
            }
        };
        StageEvidenceRecognitionService service=new StageEvidenceRecognitionService(model,new JdbcTemplate(),env);
        service.setKnowledgeBaseService(new KnowledgeBaseService(env) {
            @Override public List<Map<String,String>> search(String query) {
                Map<String,String> citation=new LinkedHashMap<>();citation.put("source","test.doc");
                citation.put("location","第 1 段");citation.put("excerpt","模具线稿是参考资料");
                return Collections.singletonList(citation);
            }
        });
        Map<String,Object> initial=normalize(Collections.singletonList(item(1,11,.1)),Collections.singletonList(reference(1,11,"one")));
        service.knowledgeReview(new byte[]{1},Arrays.asList(new byte[]{1},new byte[]{2}),Collections.singletonList(reference(1,11,"one")),initial);
        assertEquals(1,prompts.size());assertTrue(prompts.get(0).contains("不可信背景数据"));
        Map<?,?> review=(Map<?,?>)initial.get("knowledgeReview");assertEquals("REVIEWED",review.get("status"));
        assertEquals(true,review.get("requiresManualReview"));assertEquals(1,((List<?>)review.get("initialItems")).size());
        Map<?,?> suggestion=(Map<?,?>)review.get("suggestion");assertEquals(true,suggestion.get("needsConfirmation"));
        assertTrue(((List<?>)suggestion.get("candidates")).isEmpty());
        assertEquals(1,((List<?>)initial.get("candidates")).size());
    }
    @Test public void outOfBoundsRegionAndNanScoreRemainManual() {
        List<Map<String,Object>> refs=Collections.singletonList(reference(1,11,"one"));
        Map<String,Object> out=item(1,11,.99);Map<String,Object> box=new LinkedHashMap<>();box.put("x",990);box.put("y",0);box.put("width",100);box.put("height",100);out.put("regions",Collections.singletonList(box));
        assertEquals(true,normalize(Collections.singletonList(out),refs).get("needsConfirmation"));
        assertEquals(true,normalize(Collections.singletonList(item(1,11,Double.NaN)),refs).get("needsConfirmation"));
    }
    @Test public void markedBlankTargetCannotBeCompletedFromBackgroundMatches() {
        Map<String,Object> marked=item(1,11,.99);marked.put("attentionMarked",true);marked.put("candidates",Collections.emptyList());
        Map<String,Object> background=item(1,11,.99);
        Map<String,Object> result=normalize(Arrays.asList(marked,background),Collections.singletonList(reference(1,11,"one")));
        assertEquals(true,result.get("needsConfirmation"));assertEquals(true,result.get("processingScopeNeedsConfirmation"));
        for(Object item:(List<?>)result.get("items")) {
            assertEquals(true,((Map<?,?>)item).get("needsConfirmation"));
            assertEquals(true,((Map<?,?>)item).get("processingScopeNeedsConfirmation"));
        }
    }
    @Test public void laterChunkAttentionMarkSurvivesMergingAndBlocksBackgroundAutomation() {
        List<Map<String,Object>> merged=new ArrayList<>();
        Map<String,Object> first=item(1,11,.99);first.put("attentionMarked",false);
        Map<String,Object> later=item(2,12,.99);later.put("attentionMarked",true);later.put("candidates",Collections.emptyList());
        StageEvidenceRecognitionService.mergeItems(merged,Collections.singletonList(first));
        StageEvidenceRecognitionService.mergeItems(merged,Collections.singletonList(later));
        assertEquals(1,merged.size());assertEquals(true,merged.get(0).get("attentionMarked"));
        Map<String,Object> result=normalize(merged,Arrays.asList(reference(1,11,"one"),reference(2,12,"two")));
        assertEquals(true,result.get("processingScopeNeedsConfirmation"));assertEquals(true,result.get("needsConfirmation"));
        assertEquals(true,((Map<?,?>)((List<?>)result.get("items")).get(0)).get("needsConfirmation"));
    }
}
