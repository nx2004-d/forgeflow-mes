package com.forgeflow.mes.order.batch;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.badge.domain.BadgeFlowOrder;
import com.forgeflow.mes.badge.service.BadgeFlowActionService;
import com.forgeflow.mes.badge.service.BadgeOrderFlowService;
import com.forgeflow.mes.order.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import java.nio.file.*;
import java.util.*;

/** Plans never mutate production. Each confirmed item has its own locked transaction and receipt. */
@Service
public class BatchProgressService {
    private static final ObjectMapper JSON=new ObjectMapper();
    private final JdbcTemplate jdbc;
    private final OrderAccess access;
    private final BatchEvidenceStore files;
    private final StageEvidenceRecognitionService visual;
    private final ArtworkRecognitionService fields;
    private final BadgeFlowActionService actions;
    private final String artworkRoot;
    private final org.springframework.transaction.support.TransactionTemplate metadataTx;
    private KnowledgeVisualAnnotationService annotations;
    @Autowired(required=false)
    public void setVisualAnnotations(KnowledgeVisualAnnotationService annotations){this.annotations=annotations;}
    public BatchProgressService(JdbcTemplate jdbc,OrderAccess access,BatchEvidenceStore files,
            StageEvidenceRecognitionService visual,ArtworkRecognitionService fields,
            BadgeFlowActionService actions,org.springframework.core.env.Environment env,org.springframework.transaction.PlatformTransactionManager manager) {
        this.jdbc=jdbc;this.access=access;this.files=files;this.visual=visual;this.fields=fields;this.actions=actions;
        artworkRoot=env.getProperty("forgeflow.order.artwork-dir","");
        metadataTx=new org.springframework.transaction.support.TransactionTemplate(manager);
    }

    public Map<String,Object> upload(String operation,String kind,boolean consent,MultipartFile file) {
        return upload(operation,kind,consent,file,"");
    }

    public Map<String,Object> upload(String operation,String kind,boolean consent,MultipartFile file,String candidateSerialNos) {
        return upload(operation,kind,consent,file,candidateSerialNos,false);
    }

    public Map<String,Object> upload(String operation,String kind,boolean consent,MultipartFile file,String candidateSerialNos,boolean knowledgeConsent) {
        permission();String id=BadgeOrderFlowService.normalizeOperation(operation);
        if(knowledgeConsent&&(!consent||!"MOULD_PHOTO".equals(kind)))throw bad("知识复核仅适用于已授权的模具照片",400);
        if(!"BLACK_WHITE_FULL".equals(kind)&&!"FILENAME_SCREENSHOT".equals(kind)&&!"MOULD_PHOTO".equals(kind))
            throw bad("请指定完整黑白稿、文件名截图或模具照片",400);
        List<Long> scope=parseCandidateScope(candidateSerialNos);
        if(!scope.isEmpty()&&!"MOULD_PHOTO".equals(kind))throw bad("候选流水号范围只适用于模具照片",400);
        if(file==null||file.isEmpty()||file.getSize()>10L*1024*1024)throw bad("请选择10MB以内的PNG/JPEG证据",400);
        String name=file.getOriginalFilename();
        if(name==null||name.length()>255||name.contains("/")||name.contains("\\")||name.chars().anyMatch(c->c<32))throw bad("原始文件名无效",400);
        byte[] raw=bytes(file);ImageCanonicalizer.ImageData image=ImageCanonicalizer.canonicalize(raw);
        String mime=raw[0]==(byte)0x89?"image/png":"image/jpeg";
        String sha=OrderFields.sha(raw);Map<String,Object> requestIdentity=map("kind",kind,"name",name,"sha256",sha,"consent",consent);
        if(!scope.isEmpty())requestIdentity.put("candidateSerialNos",scope);
        if(knowledgeConsent)requestIdentity.put("knowledgeConsent",true);
        String hash=OrderFields.hash(requestIdentity);
        List<Map<String,Object>> old=jdbc.queryForList("SELECT * FROM badge_progress_upload WHERE upload_id=?",id);
        if(!old.isEmpty()){owned(old.get(0));if(!hash.equals(old.get(0).get("request_hash")))throw bad("同一上传编号的文件或请求已改变",409);recoverInterruptedUpload(id);return detail(id);}
        String key=files.save(id,raw,mime);
        Map<String,Object> initialAnalysis=new LinkedHashMap<>();
        if(knowledgeConsent)initialAnalysis.put("knowledgeProcessingConsent",true);
        if(!scope.isEmpty())initialAnalysis.put("explicitCandidateScope",map("serialNos",scope,"exhaustive",false,"automaticCompletionAllowed",false));
        try {jdbc.update("INSERT INTO badge_progress_upload(upload_id,actor_user_id,request_hash,source_kind,original_name,storage_key,mime_type,sha256,size_bytes,width_px,height_px,external_processing_consent,analysis_state,analysis_json) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,'PROCESSING',?)",
            id,SecurityUtils.getUserId(),hash,kind,name,key,mime,sha,raw.length,image.width,image.height,consent,OrderFields.json(initialAnalysis));}
        catch(DuplicateKeyException duplicate){return upload(operation,kind,consent,file,candidateSerialNos,knowledgeConsent);}
        Map<String,Object> analysis=new LinkedHashMap<>(initialAnalysis);List<Map<String,Object>> suggestions=new ArrayList<>();
        String state="READY",reason="";
        try {
            if("MOULD_PHOTO".equals(kind)) {
                if(!consent)throw bad("未授权图片外发；可人工填写图号并核对关联黑白稿",428);
                List<Map<String,Object>> references=blackWhiteReferences(scope);
                if(!scope.isEmpty())analysis.put("excludedReferenceCount",jdbc.queryForObject("SELECT COUNT(*) "+blackWhiteReferenceFrom(),Integer.class)-references.size());
                analysis.putAll(knowledgeConsent?visual.matchMould(raw,mime,references,true):visual.matchMould(raw,mime,references));
                if(maps(analysis.get("items")).isEmpty()&&!text(analysis.get("reason")).isEmpty()){state="MANUAL_REQUIRED";reason=text(analysis.get("reason"));}
                for(Map<String,Object> item:maps(analysis.get("items"))){item.put("identificationSource","ASSOCIATED_BW");item.put("originalFilename",name);suggestions.add(item);}
            } else if("FILENAME_SCREENSHOT".equals(kind)) {
                if(!consent)throw bad("文件名截图需OCR外发授权；可改传完整文件或人工填写",428);
                for(Map<String,Object> item:visual.recognizeFilenames(raw,mime)){item.put("identificationSource","SCREENSHOT_OCR");suggestions.add(item);}
            } else {
                Map<String,Object> item=StageEvidenceRecognitionService.parseFilename(name);
                item.put("identificationSource","FILENAME");
                if(item.get("designNo")==null||orders(String.valueOf(item.get("designNo"))).isEmpty()) {
                    if(consent) {
                        Map<String,Object> header=visual.recognizeHeader(raw,mime);analysis.put("recognizedFields",header);
                        if(header.get("designNo")!=null){item.put("designNo",header.get("designNo"));item.put("identificationSource","HEADER_OCR");item.put("uncertain",true);item.put("reason","顶部单号仅为识别建议，请人工确认，未按文件名猜测");}
                    }
                }
                String design=text(item.get("designNo"));
                if(!design.isEmpty()&&orders(design).size()>1&&consent) {
                    List<Map<String,Object>> candidates=orders(design),refs=designReferences(candidates);
                    Map<String,Object> comparison=visual.compareDesignReferences(raw,mime,refs);
                    item.put("visualComparison",comparison);item.put("candidates",comparison.get("candidates"));
                    Set<Long> covered=new HashSet<>();for(Map<String,Object> ref:refs)covered.add(number(ref.get("workorderId")));
                    item.put("allDuplicateCandidatesCompared",covered.size()==candidates.size());
                }
                suggestions.add(item);
            }
        } catch(ServiceException modelFailure) {state="MANUAL_REQUIRED";reason=modelFailure.getMessage();analysis.put("recognitionFailed",true);}
        catch(Exception unavailable){state="MANUAL_REQUIRED";reason="识别暂不可用，原图已保留，可人工填写图号";analysis.put("recognitionFailed",true);}
        if(suggestions.isEmpty())suggestions.add(map("originalFilename",name,"designNo",null,"identificationSource","MANUAL_REQUIRED","uncertain",true,"reason",reason.isEmpty()?"没有足够识别证据，请人工核对图号":reason));
        if(!scope.isEmpty())for(Map<String,Object> suggestion:suggestions){suggestion.put("needsConfirmation",true);suggestion.put("candidateScopeLimited",true);suggestion.put("reason","本次仅核对员工指定流水号，范围外订单未比较，不能认定全库唯一；请人工确认。"+text(suggestion.get("reason")));}
        if(suggestions.size()>20){suggestions=suggestions.subList(0,20);state="MANUAL_REQUIRED";reason="单图超过20项，请拆分并核对遗漏项";}
        final List<Map<String,Object>> completedSuggestions=suggestions;
        final Map<String,Object> completedAnalysis=analysis;
        final String completedState=state,completedReason=reason;
        metadataTx.execute(status->{
        List<Map<String,Object>> locked=jdbc.queryForList("SELECT * FROM badge_progress_upload WHERE upload_id=? FOR UPDATE",id);
        // A timed-out request may have been explicitly recovered to the manual path.
        // Never publish late model output or a partial set of items over that recovery.
        if(locked.isEmpty()||!"PROCESSING".equals(locked.get(0).get("analysis_state")))return null;
        int sourceIndex=0;
        for(Map<String,Object> suggestion:completedSuggestions) {
            String itemId=UUID.randomUUID().toString();String design=text(suggestion.get("designNo"));
            if(design.length()>128)design="";
            suggestion.put("sourceIndex",sourceIndex++);
            suggestion.put("capturedCandidates",captureCandidates(suggestion,design,kind));
            jdbc.update("INSERT INTO badge_progress_item(item_id,upload_id,actor_user_id,original_filename,design_no,identification_source,suggestion_json) VALUES (?,?,?,?,?,?,?)",
                itemId,id,SecurityUtils.getUserId(),text(suggestion.getOrDefault("originalFilename",name)),design.isEmpty()?null:design,text(suggestion.getOrDefault("identificationSource","MANUAL_REQUIRED")),OrderFields.json(suggestion));
        }
        jdbc.update("UPDATE badge_progress_upload SET analysis_state=?,analysis_reason=?,analysis_json=?,updated_at=NOW() WHERE upload_id=?",completedState,completedReason,OrderFields.json(completedAnalysis),id);
        return null;
        });
        return detail(id);
    }

    /** Recover the original upload after a crashed/overdue recognition, without another paid call. */
    private void recoverInterruptedUpload(String id) {
        metadataTx.execute(status->{
            List<Map<String,Object>> locked=jdbc.queryForList("SELECT * FROM badge_progress_upload WHERE upload_id=? FOR UPDATE",id);
            if(locked.isEmpty())return null;
            Map<String,Object> row=locked.get(0);owned(row);
            if(!"PROCESSING".equals(row.get("analysis_state")))return null;
            Integer overdue=jdbc.queryForObject("SELECT COUNT(*) FROM badge_progress_upload WHERE upload_id=? AND updated_at<DATE_SUB(NOW(),INTERVAL 10 MINUTE)",Integer.class,id);
            if(overdue==null||overdue==0)return null;
            String reason="上次识别中断或超时，已恢复原上传；未重复调用模型，请手工核对图号";
            if(jdbc.queryForObject("SELECT COUNT(*) FROM badge_progress_item WHERE upload_id=?",Integer.class,id)==0){
                Map<String,Object> suggestion=map("originalFilename",row.get("original_name"),"designNo",null,"identificationSource","MANUAL_REQUIRED","uncertain",true,"reason",reason);
                jdbc.update("INSERT INTO badge_progress_item(item_id,upload_id,actor_user_id,original_filename,design_no,identification_source,suggestion_json) VALUES (?,?,?,?,NULL,'MANUAL_REQUIRED',?)",UUID.randomUUID().toString(),id,row.get("actor_user_id"),row.get("original_name"),OrderFields.json(suggestion));
            }
            Map<String,Object> recovered=parse(row.get("analysis_json"));recovered.put("recognitionInterrupted",true);recovered.put("modelRetried",false);
            jdbc.update("UPDATE badge_progress_upload SET analysis_state='MANUAL_REQUIRED',analysis_reason=?,analysis_json=?,updated_at=NOW() WHERE upload_id=?",reason,OrderFields.json(recovered),id);
            return null;
        });
    }

    public Map<String,Object> detail(String uploadId) {
        permission();Map<String,Object> upload=uploadRow(uploadId);owned(upload);
        Map<String,Object> result=map("uploadId",uploadId,"sourceKind",upload.get("source_kind"),"originalFilename",upload.get("original_name"),"sourceSha256",upload.get("sha256"),
            "analysisState",upload.get("analysis_state"),"analysisReason",upload.get("analysis_reason"),"externalProcessingConsent",truth(upload.get("external_processing_consent")),"contentUrl","/mes/batch-progress/uploads/"+uploadId+"/content");
        List<Map<String,Object>> items=new ArrayList<>();
        for(Map<String,Object> row:jdbc.queryForList("SELECT * FROM badge_progress_item WHERE upload_id=? ORDER BY CAST(JSON_UNQUOTE(JSON_EXTRACT(suggestion_json,'$.sourceIndex')) AS UNSIGNED),created_at,item_id",uploadId))items.add(plan(row,upload));
        Map<String,Object> analysis=parse(upload.get("analysis_json"));
        analysis.remove("confirmedAnnotations");
        if(annotations!=null) try {
            List<Map<String,Object>> confirmed=annotations.findConfirmed(text(upload.get("sha256")),Collections.emptyList());
            if(!confirmed.isEmpty())analysis.put("confirmedAnnotations",confirmed);
        } catch(ServiceException denied){ /* Preserve the original review if annotation access is unavailable. */ }
        result.put("items",items);result.put("recognitionMetadata",analysis);result.put("candidateSerialNos",asMap(analysis.get("explicitCandidateScope")).getOrDefault("serialNos",Collections.emptyList()));return result;
    }

    /** Pending work is scoped to the uploader, just like detail and image access. */
    public List<Map<String,Object>> todos() {
        permission();
        List<Map<String,Object>> result=new ArrayList<>();
        List<Map<String,Object>> uploads=jdbc.queryForList("SELECT u.upload_id FROM badge_progress_upload u JOIN badge_progress_item i ON i.upload_id=u.upload_id WHERE u.actor_user_id=? AND u.analysis_state<>'RETIRED' AND NOT EXISTS (SELECT 1 FROM badge_progress_operation o WHERE o.item_id=i.item_id AND o.action_name='COMPLETE') GROUP BY u.upload_id ORDER BY MAX(u.created_at) DESC,u.upload_id DESC LIMIT 100",SecurityUtils.getUserId());
        for(Map<String,Object> row:uploads) {
            Map<String,Object> detail=detail(String.valueOf(row.get("upload_id")));
            List<Map<String,Object>> pending=new ArrayList<>();
            for(Map<String,Object> item:maps(detail.get("items"))) {
                boolean completed=false;
                for(Map<String,Object> receipt:maps(item.get("receipts")))if("COMPLETE".equals(receipt.get("action")))completed=true;
                if(!completed)pending.add(item);
            }
            if(!pending.isEmpty()){detail.put("items",pending);result.add(detail);}
        }
        return result;
    }

    public Map<String,Object> identify(String itemId,Map<String,Object> request) {
        permission();OrderFields.keys(request,"designNo","serialNo");
        String design=text(request.get("designNo")),serial=text(request.get("serialNo"));
        if((design.isEmpty()==serial.isEmpty())||design.length()>128||design.indexOf('\0')>=0||(!serial.isEmpty()&&!serial.matches("[0-9]{1,18}")))throw bad("请填写一个明确的生产单单号或流水号",400);
        return metadataTx.execute(status->{
        Map<String,Object> item=lockedItem(itemId);owned(item);
        uploadRow(String.valueOf(item.get("upload_id")));
        if(jdbc.queryForObject("SELECT COUNT(*) FROM badge_progress_operation WHERE item_id=?",Integer.class,itemId)>0)throw bad("该识别项已执行，不能改写原图号",409);
        if(!serial.isEmpty()) {
            List<Map<String,Object>> matches=jdbc.queryForList(orderSql()+" WHERE w.serial_no=? ORDER BY w.workorder_id LIMIT 2",Long.parseLong(serial));
            if(matches.size()!=1)throw bad("流水号不存在或不唯一，请人工核对",404);
            access.read(number(matches.get(0).get("workorderId")));
        }
        Map<String,Object> suggestion=map("designNo",design,"identificationSource","MANUAL","uncertain",false,"reason","员工手工核对单号；未声称执行图案比对");
        if(!serial.isEmpty())suggestion.put("manualSerialNo",serial);
        Map<String,Object> originalSuggestion=parse(item.get("suggestion_json"));
        for(String preserved:Arrays.asList("regions","attentionMarked","processingScopeNeedsConfirmation","candidateScopeLimited","sourceIndex"))if(originalSuggestion.containsKey(preserved))suggestion.put(preserved,originalSuggestion.get(preserved));
        jdbc.update("UPDATE badge_progress_item SET design_no=?,identification_source='MANUAL',suggestion_json=?,updated_at=NOW() WHERE item_id=?",design.isEmpty()?null:design,OrderFields.json(suggestion),itemId);
        return plan(itemRow(itemId),uploadRow(String.valueOf(item.get("upload_id"))));
        });
    }

    public Map<String,Object> complete(String itemId,Map<String,Object> request) {
        permission();OrderFields.keys(request,"operationId","workorderId","stageId","attemptNo","expectedVersion","manualConfirmed","referenceEvidenceId","processingScopeConfirmed");
        String operation=BadgeOrderFlowService.normalizeOperation((String)request.get("operationId"));long orderId=required(request,"workorderId");
        long stageId=required(request,"stageId"),attempt=required(request,"attemptNo"),version=required(request,"expectedVersion");
        String requestHash=OrderFields.hash(map("itemId",itemId,"action","COMPLETE","request",request));
        access.read(orderId);
        return actions.batchTransaction(orderId,context->{
            Map<String,Object> replay=replay(operation,requestHash);if(replay!=null)return replay;
            Map<String,Object> item=lockedItem(itemId);owned(item);Map<String,Object> upload=uploadRow(String.valueOf(item.get("upload_id")));
            if(jdbc.queryForObject("SELECT COUNT(*) FROM badge_progress_operation WHERE item_id=? AND action_name='COMPLETE'",Integer.class,itemId)>0)throw bad("本识别项已绑定另一笔完成回执，请恢复原操作",409);
            Map<String,Object> planned=plan(item,upload),candidate=null;
            for(Map<String,Object> value:maps(planned.get("candidates")))if(number(value.get("workorderId"))==orderId)candidate=value;
            if(candidate==null)throw bad("该订单不是此识别项的候选，请重新识别或人工核对单号",409);
            boolean manual=Boolean.TRUE.equals(request.get("manualConfirmed"));
            if(!"AUTO_READY".equals(planned.get("decision"))&&!manual)throw bad("此项需员工明确确认候选后才能报工",428);
            if(!Boolean.TRUE.equals(candidate.get("eligible")))throw bad(String.valueOf(candidate.get("reason")),409);
            String kind=String.valueOf(upload.get("source_kind"));Long reference=null;
            if("MOULD_PHOTO".equals(kind)) {
                if(Boolean.TRUE.equals(parse(item.get("suggestion_json")).get("processingScopeNeedsConfirmation"))&&!Boolean.TRUE.equals(request.get("processingScopeConfirmed")))throw bad("请先明确核对圈选范围及本次处理的模具，普通候选确认不能代替范围确认",428);
                reference=request.containsKey("referenceEvidenceId")?Long.valueOf(required(request,"referenceEvidenceId")):nullableNumber(candidate.get("referenceEvidenceId"));
                if(reference==null&&!manual)throw bad("缺少关联黑白稿时须人工确认订单与模具",428);
                if(reference!=null&&jdbc.queryForObject("SELECT COUNT(*) FROM badge_stage_evidence e JOIN badge_order_stage s ON s.stage_id=e.stage_id WHERE e.evidence_id=? AND e.workorder_id=? AND e.kind='BLACK_WHITE_FULL' AND s.workshop_code_snapshot='FORGEFLOW-N001' AND s.stage_status='DONE' AND e.attempt_no=s.attempt_no",Integer.class,reference,orderId)!=1)
                    throw bad("关联黑白稿不属于本订单当前有效轮次",409);
            }
            byte[] evidence=files.read(String.valueOf(upload.get("storage_key")));
            if(!OrderFields.sha(evidence).equals(upload.get("sha256")))throw bad("工序证据校验失败",503);
            Map<String,Object> result=context.completeCaptured(stageId,(int)attempt,version,operation,!"MOULD_PHOTO".equals(kind),(manual?"人工确认":"唯一匹配自动处理")+("MOULD_PHOTO".equals(kind)&&reference==null?"；未关联黑白稿":"")+"；工序证据上传 "+upload.get("upload_id"));
            jdbc.update("INSERT INTO badge_stage_evidence(item_id,upload_id,workorder_id,stage_id,attempt_no,kind,reference_evidence_id,original_name,storage_key,mime_type,sha256,size_bytes,regions_json,processing_method,operation_id,created_by) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                itemId,item.get("upload_id"),orderId,stageId,attempt,kind,reference,upload.get("original_name"),upload.get("storage_key"),upload.get("mime_type"),upload.get("sha256"),upload.get("size_bytes"),OrderFields.json(parse(item.get("suggestion_json")).get("regions")),manual?"MANUAL_CONFIRMED":"AUTO_MATCH",operation,SecurityUtils.getUserId());
            result.put("status","SUCCESS");result.put("serialNo",candidate.get("serialNo"));result.put("designNo",candidate.get("designNo"));result.put("itemId",itemId);result.put("replayed",false);
            result.put("evidenceId",jdbc.queryForObject("SELECT evidence_id FROM badge_stage_evidence WHERE operation_id=?",Long.class,operation));
            result.put("recognitionMetadata",map("upload",parse(upload.get("analysis_json")),"item",parse(item.get("suggestion_json"))));
            result.put("actorUserId",SecurityUtils.getUserId());result.put("actorName",SecurityUtils.getUsername());
            result.put("processingMethod",manual?"MANUAL_CONFIRMED":"AUTO_MATCH");
            result.put("stageName",context.order().getCurrentStage().getWorkshopNameSnapshot());
            result.put("workshopCode",context.order().getCurrentStage().getWorkshopCodeSnapshot());
            List<Map<String,Object>> currentRows=jdbc.queryForList(orderSql()+" WHERE w.workorder_id=?",orderId);
            if(!currentRows.isEmpty()){String nextReason=receiveReason(currentRows.get(0));result.put("nextEligible",nextReason.isEmpty());result.put("nextReason",nextReason);}
            saveReceipt(operation,itemId,"COMPLETE",requestHash,orderId,stageId,(int)attempt,version,result);
            return result;
        });
    }

    public Map<String,Object> next(String itemId,Map<String,Object> request) {
        permission();OrderFields.keys(request,"operationId","workorderId","nextStageId","attemptNo","expectedVersion");
        String operation=BadgeOrderFlowService.normalizeOperation((String)request.get("operationId"));long orderId=required(request,"workorderId"),next=required(request,"nextStageId"),attempt=required(request,"attemptNo"),version=required(request,"expectedVersion");
        String hash=OrderFields.hash(map("itemId",itemId,"action","NEXT","request",request));access.read(orderId);
        return actions.batchTransaction(orderId,context->{
            Map<String,Object> old=replay(operation,hash);if(old!=null)return old;
            Map<String,Object> item=lockedItem(itemId);owned(item);
            List<Map<String,Object>> completed=jdbc.queryForList("SELECT * FROM badge_progress_operation WHERE item_id=? AND workorder_id=? AND action_name='COMPLETE' ORDER BY created_at DESC",itemId,orderId);
            if(completed.size()!=1)throw bad("请先恢复本项成功的完成回执，再确认紧邻下一工序",409);
            Map<String,Object> previous=completed.get(0);
            if(number(parse(previous.get("response_json")).get("version"))!=version)throw bad("完成后的流程版本已变化，请转当前工序重新确认，不能重用旧识别项推进返工轮次",409);
            Map<String,Object> result=context.receiveAdjacent(number(previous.get("stage_id")),next,(int)attempt,version,operation,"批量入口确认紧邻下一工序；来源识别项 "+itemId);
            result.put("status","SUCCESS");result.put("itemId",itemId);result.put("replayed",false);result.put("actorUserId",SecurityUtils.getUserId());result.put("actorName",SecurityUtils.getUsername());result.put("processingMethod","EXPLICIT_ADJACENT_RECEIVE");saveReceipt(operation,itemId,"NEXT",hash,orderId,next,(int)attempt,version,result);return result;
        });
    }

    public Map<String,Object> operation(String operation) {
        permission();List<Map<String,Object>> rows=jdbc.queryForList("SELECT * FROM badge_progress_operation WHERE operation_id=?",BadgeOrderFlowService.normalizeOperation(operation));
        if(rows.isEmpty())throw bad("没有该操作回执；请保留原请求编号核对，勿盲目重建请求",404);
        owned(rows.get(0));Map<String,Object> result=parse(rows.get(0).get("response_json"));result.put("replayed",true);return result;
    }

    public Map<String,Object> content(String uploadId){permission();Map<String,Object> row=uploadRow(uploadId);owned(row);return row;}
    public Path contentPath(String key){return files.path(key);}
    public Map<String,Object> evidenceContent(Long evidenceId){
        access.permission("mes:order:artwork:read");
        List<Map<String,Object>> rows=jdbc.queryForList("SELECT e.* FROM badge_stage_evidence e JOIN badge_order_stage s ON s.stage_id=e.stage_id AND s.workorder_id=e.workorder_id WHERE e.evidence_id=? AND e.kind='BLACK_WHITE_FULL' AND s.workshop_code_snapshot='FORGEFLOW-N001'",evidenceId);
        if(rows.isEmpty())throw bad("关联黑白稿证据不存在",404);
        Map<String,Object> row=rows.get(0);access.read(number(row.get("workorder_id")));
        byte[] bytes=files.read(String.valueOf(row.get("storage_key")));
        if(!OrderFields.sha(bytes).equals(row.get("sha256"))||bytes.length!=number(row.get("size_bytes")))throw bad("关联黑白稿证据校验失败",503);
        String mime=String.valueOf(row.get("mime_type"));if(!"image/png".equals(mime)&&!"image/jpeg".equals(mime))throw bad("关联黑白稿格式无效",503);
        return map("bytes",bytes,"mimeType",mime,"originalFilename",row.get("original_name"));
    }

    private Map<String,Object> plan(Map<String,Object> item,Map<String,Object> upload) {
        String kind=String.valueOf(upload.get("source_kind")),source=String.valueOf(item.get("identification_source")),design=text(item.get("design_no"));
        Map<String,Object> suggestion=parse(item.get("suggestion_json"));List<Map<String,Object>> rows=new ArrayList<>();
        List<Map<String,Object>> visualCandidates=maps(suggestion.get("candidates"));
        if("MOULD_PHOTO".equals(kind)&&!"MANUAL".equals(source)) {
            for(Map<String,Object> value:visualCandidates)if(Boolean.TRUE.equals(value.get("matchedReference"))||score(value.get("confidence"))>0){List<Map<String,Object>> found=jdbc.queryForList(orderSql()+" WHERE w.workorder_id=?",value.get("workorderId"));if(!found.isEmpty()){Map<String,Object> row=found.get(0);row.put("referenceEvidenceId",value.get("evidenceId"));row.put("matchConfidence",value.get("confidence"));row.put("matchedReference",Boolean.TRUE.equals(value.get("matchedReference")));rows.add(row);}}
        } else if("MANUAL".equals(source)&&!text(suggestion.get("manualSerialNo")).isEmpty())rows=jdbc.queryForList(orderSql()+" WHERE w.serial_no=? ORDER BY w.workorder_id LIMIT 2",Long.parseLong(text(suggestion.get("manualSerialNo"))));
        else if(!design.isEmpty())rows=orders(design);
        Map<Long,Map<String,Object>> unique=new LinkedHashMap<>();for(Map<String,Object> row:rows)unique.put(number(row.get("workorderId")),row);rows=new ArrayList<>(unique.values());
        List<Map<String,Object>> candidates=new ArrayList<>();
        for(Map<String,Object> row:rows) {
            access.read(number(row.get("workorderId")));
            String why=eligibility(row,kind);Map<String,Object> candidate=new LinkedHashMap<>(row);candidate.put("eligible",why.isEmpty());candidate.put("reason",why);
            candidate.put("version",row.get("flowVersion"));candidate.put("stageId",row.get("currentStageId"));candidate.remove("workshopId");
            if("MOULD_PHOTO".equals(kind)&&!candidate.containsKey("referenceEvidenceId")) {
                List<Long> refs=jdbc.queryForList("SELECT e.evidence_id FROM badge_stage_evidence e JOIN badge_order_stage s ON s.stage_id=e.stage_id WHERE e.workorder_id=? AND e.kind='BLACK_WHITE_FULL' AND s.workshop_code_snapshot='FORGEFLOW-N001' AND s.stage_status='DONE' AND e.attempt_no=s.attempt_no ORDER BY e.evidence_id DESC",Long.class,row.get("workorderId"));
                if(!refs.isEmpty())candidate.put("referenceEvidenceId",refs.get(0));else candidate.put("referenceWarning","未关联本订单本轮黑白稿，需人工确认订单与模具");
            }
            if(candidate.get("referenceEvidenceId")!=null)candidate.put("referenceContentUrl","/mes/batch-progress/evidence/"+number(candidate.get("referenceEvidenceId"))+"/content");
            candidates.add(candidate);
        }
        boolean identified=("FILENAME".equals(source)||"SCREENSHOT_OCR".equals(source))&&!Boolean.TRUE.equals(suggestion.get("uncertain"));
        if("MOULD_PHOTO".equals(kind))identified=!Boolean.TRUE.equals(suggestion.get("needsConfirmation"))&&candidates.size()==1&&Boolean.TRUE.equals(candidates.get(0).get("matchedReference"))&&score(candidates.get(0).get("matchConfidence"))>=.9;
        if(candidates.size()>1&&Boolean.TRUE.equals(suggestion.get("allDuplicateCandidatesCompared"))) {
            List<Map<String,Object>> matched=new ArrayList<>();for(Map<String,Object> candidate:candidates)for(Map<String,Object> value:visualCandidates)if(number(candidate.get("workorderId"))==number(value.get("workorderId"))&&Boolean.TRUE.equals(value.get("matchedReference"))&&score(value.get("confidence"))>=.9)matched.add(candidate);
            Map<String,Object> comparison=asMap(suggestion.get("visualComparison"));
            if(matched.size()==1&&!Boolean.TRUE.equals(comparison.get("needsConfirmation"))){candidates=matched;identified="FILENAME".equals(source)&&!Boolean.TRUE.equals(suggestion.get("uncertain"));}
        }
        boolean changed=false;
        if(suggestion.containsKey("capturedCandidates"))for(Map<String,Object> candidate:candidates){boolean same=false;for(Map<String,Object> captured:maps(suggestion.get("capturedCandidates")))if(OrderFields.hash(snapshot(candidate)).equals(OrderFields.hash(captured)))same=true;if(!same)changed=true;}
        if(changed)identified=false;
        if(Boolean.TRUE.equals(suggestion.get("candidateScopeLimited")))identified=false;
        if(Boolean.TRUE.equals(asMap(suggestion.get("visualComparison")).get("annotationUsed")))identified=false;
        String decision=candidates.isEmpty()?"NOT_FOUND":candidates.size()==1&&!Boolean.TRUE.equals(candidates.get(0).get("eligible"))?"STATE_MISMATCH":candidates.size()==1&&identified&&Boolean.TRUE.equals(candidates.get(0).get("eligible"))?"AUTO_READY":"CONFIRM";
        Map<String,Object> result=map("itemId",item.get("item_id"),"uploadId",item.get("upload_id"),"originalFilename",item.get("original_filename"),"designNo",design.isEmpty()?null:design,"identificationSource",source,"hasFullArtwork","BLACK_WHITE_FULL".equals(kind),"decision",decision,"candidates",candidates,"suggestion",publicSuggestion(suggestion));
        result.put("matchingMethod",kind.equals("FILENAME_SCREENSHOT")?"VISIBLE_FILENAME_ONLY":source.equals("MANUAL")?"MANUAL_SELECTION_NO_AUTOMATCH":source.equals("HEADER_OCR")?"VISIBLE_HEADER_SUGGESTION_ONLY":suggestion.containsKey("visualComparison")?"FULL_ARTWORK_VISUAL":kind.equals("MOULD_PHOTO")?"ASSOCIATED_BLACK_WHITE_VISUAL":"EXACT_ORIGINAL_FILENAME");
        result.put("requiresReconfirmation",changed);if(changed)result.put("reason","识别后订单状态、工序、版本或轮次已变化，请员工重新确认，不能自动重试推进");
        result.put("receipts",jdbc.queryForList("SELECT operation_id AS operationId,action_name AS action,workorder_id AS workorderId,stage_id AS stageId,attempt_no AS attemptNo,created_at AS createdAt FROM badge_progress_operation WHERE item_id=? ORDER BY created_at",item.get("item_id")));return result;
    }

    private String eligibility(Map<String,Object> row,String kind) {
        if("explicit-v1".equals(row.get("templateVersion"))) return "请进入本单指定岗位，核对有效图稿和批次后报工";
        if("FINISHED".equals(row.get("status"))||"CLOSED".equals(row.get("flowStatus")))return "订单已完成，不重复推进";
        if("CANCELED".equals(row.get("status"))||"CANCELED".equals(row.get("flowStatus")))return "订单已取消";
        if(!"ACTIVE".equals(row.get("flowStatus")))return "订单未启用流转或正在返工暂停";
        String expected="MOULD_PHOTO".equals(kind)?"FORGEFLOW-N002":"FORGEFLOW-N001";
        if(!expected.equals(row.get("stageCode"))||!"MOULD_PHOTO".equals(kind)&&number(row.get("seqNo"))!=1)return "当前工序与本入口不符";
        boolean waiting="WAIT_RECEIVE".equals(row.get("stageStatus"));
        if(!"IN_PROGRESS".equals(row.get("stageStatus"))&&(!waiting||"MOULD_PHOTO".equals(kind)))return "模具须已接收生产中；黑白稿须待接收或生产中";
        if(!access.has("badge:flow:complete")||waiting&&!access.has("badge:flow:receive"))return "当前账号缺少接收或完成权限";
        if(!"Y".equals(row.get("departmentEnabled")))return "生产部门已停用";
        if(!access.has("badge:progress:report:any")&&jdbc.queryForObject("SELECT COUNT(*) FROM badge_user_department WHERE user_id=? AND workshop_id=?",Integer.class,SecurityUtils.getUserId(),row.get("workshopId"))==0)return "当前账号不属于该生产部门";
        return "";
    }
    private String receiveReason(Map<String,Object> row) {
        if(!"ACTIVE".equals(row.get("flowStatus"))||!"WAIT_RECEIVE".equals(row.get("stageStatus")))return "没有待接收的紧邻下一工序";
        if(!access.has("badge:flow:receive"))return "当前账号没有接收权限";
        if(!"Y".equals(row.get("departmentEnabled")))return "下一生产部门已停用";
        if(!access.has("badge:progress:report:any")&&jdbc.queryForObject("SELECT COUNT(*) FROM badge_user_department WHERE user_id=? AND workshop_id=?",Integer.class,SecurityUtils.getUserId(),row.get("workshopId"))==0)return "请由下一部门员工接收，不能越权自动接单";
        return "";
    }
    private List<Map<String,Object>> captureCandidates(Map<String,Object> suggestion,String design,String kind) {
        List<Map<String,Object>> result=new ArrayList<>();
        if("MOULD_PHOTO".equals(kind))for(Map<String,Object> candidate:maps(suggestion.get("candidates"))){for(Map<String,Object> row:jdbc.queryForList(orderSql()+" WHERE w.workorder_id=?",candidate.get("workorderId")))result.add(snapshot(row));}
        else if(!design.isEmpty())for(Map<String,Object> row:orders(design))result.add(snapshot(row));
        return result;
    }
    private Map<String,Object> snapshot(Map<String,Object> row){return map("workorderId",row.get("workorderId"),"stageId",row.get("currentStageId"),"attemptNo",row.get("attemptNo"),"version",row.get("flowVersion"),"status",row.get("status"),"flowStatus",row.get("flowStatus"));}
    private List<Map<String,Object>> orders(String design){return jdbc.queryForList(orderSql()+" WHERE BINARY w.design_no=BINARY ? ORDER BY w.serial_no,w.workorder_id LIMIT 100",design);}
    private String orderSql(){return "SELECT w.workorder_id AS workorderId,w.serial_no AS serialNo,w.design_no AS designNo,w.status,f.template_version AS templateVersion,f.flow_status AS flowStatus,f.version AS flowVersion,f.current_stage_id AS currentStageId,s.attempt_no AS attemptNo,s.stage_status AS stageStatus,s.workshop_code_snapshot AS stageCode,s.workshop_name_snapshot AS stageName,s.seq_no AS seqNo,s.workshop_id AS workshopId,d.enable_flag AS departmentEnabled FROM pro_workorder w LEFT JOIN badge_order_flow f ON f.workorder_id=w.workorder_id LEFT JOIN badge_order_stage s ON s.stage_id=f.current_stage_id LEFT JOIN md_workshop d ON d.workshop_id=s.workshop_id";}
    private String blackWhiteReferenceFrom(){return "FROM badge_stage_evidence e JOIN badge_order_stage s ON s.stage_id=e.stage_id JOIN pro_workorder w ON w.workorder_id=e.workorder_id WHERE e.kind='BLACK_WHITE_FULL' AND s.workshop_code_snapshot='FORGEFLOW-N001' AND s.stage_status='DONE' AND e.attempt_no=s.attempt_no";}
    private List<Map<String,Object>> blackWhiteReferences(List<Long> scope) {
        String filter=scope.isEmpty()?"":" AND w.serial_no IN ("+String.join(",",Collections.nCopies(scope.size(),"?"))+")";
        List<Map<String,Object>> rows=jdbc.queryForList("SELECT e.evidence_id AS evidenceId,e.workorder_id AS workorderId,e.stage_id AS stageId,e.attempt_no AS attemptNo,e.kind,e.original_name AS originalName,e.storage_key AS storageKey,e.mime_type AS mimeType,e.sha256,w.design_no AS designNo,w.serial_no AS serialNo "+blackWhiteReferenceFrom()+filter+" ORDER BY e.evidence_id DESC LIMIT 300",scope.toArray());
        for(Map<String,Object> row:rows){access.read(number(row.get("workorderId")));row.put("referencePath",files.path(String.valueOf(row.get("storageKey"))).toString());}return rows;
    }
    private List<Map<String,Object>> designReferences(List<Map<String,Object>> candidates) {
        List<Map<String,Object>> result=new ArrayList<>();if(artworkRoot.isEmpty())return result;Path root=Paths.get(artworkRoot).toAbsolutePath().normalize();
        for(Map<String,Object> candidate:candidates){Long id=number(candidate.get("workorderId"));access.read(id);
            for(Map<String,Object> row:jdbc.queryForList("SELECT artwork_id AS artworkId,artwork_id AS evidenceId,workorder_id AS workorderId,storage_key AS storageKey,mime_type AS mimeType,sha256,original_name AS originalName FROM pro_workorder_artwork WHERE workorder_id=? AND status='READY' AND (caption IS NULL OR caption<>'进度识别照片') ORDER BY sort_order,artwork_id LIMIT 8",id)){
                Path path=root.resolve(String.valueOf(row.get("storageKey"))).normalize();if(!path.startsWith(root)||!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS))continue;
                row.put("referencePath",path.toString());row.put("kind","DESIGN_ARTWORK");row.put("designNo",candidate.get("designNo"));row.put("serialNo",candidate.get("serialNo"));result.add(row);
            }
        }return result;
    }

    private Map<String,Object> replay(String operation,String hash){List<Map<String,Object>> rows=jdbc.queryForList("SELECT * FROM badge_progress_operation WHERE operation_id=?",operation);if(rows.isEmpty())return null;owned(rows.get(0));if(!hash.equals(rows.get(0).get("request_hash")))throw bad("操作编号已绑定其他订单、工序、轮次、版本或请求",409);Map<String,Object> result=parse(rows.get(0).get("response_json"));result.put("replayed",true);return result;}
    private void saveReceipt(String operation,String item,String action,String hash,long order,long stage,int attempt,long expected,Map<String,Object> result){jdbc.update("INSERT INTO badge_progress_operation(operation_id,actor_user_id,item_id,action_name,request_hash,workorder_id,stage_id,attempt_no,expected_version,response_json) VALUES (?,?,?,?,?,?,?,?,?,?)",operation,SecurityUtils.getUserId(),item,action,hash,order,stage,attempt,expected,OrderFields.json(result));}
    private Map<String,Object> lockedItem(String id){List<Map<String,Object>> rows=jdbc.queryForList("SELECT * FROM badge_progress_item WHERE item_id=? FOR UPDATE",id);if(rows.isEmpty())throw bad("识别项不存在",404);return rows.get(0);}
    private Map<String,Object> itemRow(String id){List<Map<String,Object>> rows=jdbc.queryForList("SELECT * FROM badge_progress_item WHERE item_id=?",id);if(rows.isEmpty())throw bad("识别项不存在",404);return rows.get(0);}
    private Map<String,Object> uploadRow(String id){List<Map<String,Object>> rows=jdbc.queryForList("SELECT * FROM badge_progress_upload WHERE upload_id=? AND analysis_state<>'RETIRED'",id);if(rows.isEmpty())throw bad("上传记录不存在",404);return rows.get(0);}
    private void permission(){access.permission("mes:pro:workorder:list");access.permission("mes:order:artwork:read");access.permission("mes:order:artwork:upload");}
    private static List<Long> parseCandidateScope(String value){
        if(value==null||value.trim().isEmpty())return Collections.emptyList();
        if(value.length()>4096)throw bad("候选流水号范围过长",400);
        SortedSet<Long> serials=new TreeSet<>();
        for(String part:value.trim().split(",",-1)){
            String token=part.trim();if(!token.matches("[0-9]+"))throw bad("候选流水号须为逗号分隔的正整数",400);
            try{long serial=Long.parseLong(token);if(serial<1)throw new NumberFormatException();serials.add(serial);}catch(NumberFormatException invalid){throw bad("候选流水号超出有效范围",400);}
            if(serials.size()>24)throw bad("一次最多明确选择24个候选流水号",400);
        }
        return new ArrayList<>(serials);
    }
    private void owned(Map<String,Object> row){if(number(row.get("actor_user_id"))!=SecurityUtils.getUserId())throw bad("该识别请求或回执不属于当前账号",403);}
    private static byte[] bytes(MultipartFile file){try{return file.getBytes();}catch(Exception ex){throw bad("证据图片读取失败",400);}}
    private static long required(Map<String,Object> values,String key){return OrderFields.version(values.get(key));}
    private static long number(Object value){return value instanceof Number?((Number)value).longValue():value==null?0:Long.parseLong(String.valueOf(value));}
    private static Long nullableNumber(Object value){return value==null?null:number(value);}
    private static String text(Object value){return value==null?"":String.valueOf(value).trim();}
    private static boolean truth(Object value){return Boolean.TRUE.equals(value)||value instanceof Number&&((Number)value).intValue()!=0;}
    private static double score(Object value){return value instanceof Number?((Number)value).doubleValue():0;}
    private static ServiceException bad(String reason,int code){return new ServiceException(reason,code);}
    private static Map<String,Object> map(Object... fields){Map<String,Object> result=new LinkedHashMap<>();for(int i=0;i<fields.length;i+=2)result.put(String.valueOf(fields[i]),fields[i+1]);return result;}
    @SuppressWarnings("unchecked") private static List<Map<String,Object>> maps(Object value){List<Map<String,Object>> result=new ArrayList<>();if(value instanceof List)for(Object item:(List<?>)value)if(item instanceof Map)result.add((Map<String,Object>)item);return result;}
    @SuppressWarnings("unchecked") private static Map<String,Object> asMap(Object value){return value instanceof Map?(Map<String,Object>)value:new LinkedHashMap<>();}
    private static Map<String,Object> parse(Object value){if(value==null)return new LinkedHashMap<>();try{return JSON.readValue(String.valueOf(value),new TypeReference<LinkedHashMap<String,Object>>(){});}catch(Exception ex){throw bad("识别回执数据暂不可读，请联系管理员",503);}}
    private static Map<String,Object> publicSuggestion(Map<String,Object> suggestion){Map<String,Object> result=new LinkedHashMap<>(suggestion);result.remove("referencePath");result.remove("storageKey");return result;}
}
