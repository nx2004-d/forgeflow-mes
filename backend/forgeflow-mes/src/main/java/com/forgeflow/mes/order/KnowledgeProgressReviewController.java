package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.order.batch.BatchProgressService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.nio.file.Files;
import java.util.*;

/** Explicit, read-only review of one chosen order and one authorised image. */
@RestController
@RequestMapping("/mes/orders")
@PreAuthorize("isAuthenticated()")
public class KnowledgeProgressReviewController {
    private final OrderAccess access;
    private final JdbcTemplate jdbc;
    private final BatchProgressService evidence;
    private final ProgressImagePreviewService previews;
    private final ArtworkRecognitionService recognition;
    private final KnowledgeBaseService knowledge;

    public KnowledgeProgressReviewController(OrderAccess access, JdbcTemplate jdbc, BatchProgressService evidence,
            ProgressImagePreviewService previews, ArtworkRecognitionService recognition, KnowledgeBaseService knowledge) {
        this.access=access;this.jdbc=jdbc;this.evidence=evidence;this.previews=previews;this.recognition=recognition;this.knowledge=knowledge;
    }

    @PostMapping(value="/{id}/progress-image/knowledge-review",consumes="multipart/form-data")
    public AjaxResult review(@PathVariable Long id,@RequestParam MultipartFile file,
            @RequestParam(defaultValue="false") boolean externalProcessingConsent,
            @RequestParam(required=false) Long referenceEvidenceId,
            @RequestParam(required=false) String archiveReferenceId) {
        access.permission("mes:pro:workorder:list");access.permission("mes:order:artwork:read");
        access.permission("mes:order:artwork:upload");access.read(id);
        if(!externalProcessingConsent)throw new ServiceException("请先授权将图片和相关工艺资料发送至识别服务",428);
        if(file==null||file.isEmpty()||file.getSize()>10L*1024*1024)throw new ServiceException("请选择10MB以内的现场照片",400);
        byte[] reference;
        try {
            if(referenceEvidenceId!=null) {
                Integer count=jdbc.queryForObject("SELECT COUNT(*) FROM badge_stage_evidence e JOIN badge_order_stage s ON s.stage_id=e.stage_id AND s.workorder_id=e.workorder_id WHERE e.evidence_id=? AND e.workorder_id=? AND e.kind='BLACK_WHITE_FULL' AND s.workshop_code_snapshot='FORGEFLOW-N001' AND s.stage_status='DONE' AND e.attempt_no=s.attempt_no",Integer.class,referenceEvidenceId,id);
                if(count==null||count!=1)throw new ServiceException("该订单没有对应的当前有效黑白稿",404);
                reference=(byte[])evidence.evidenceContent(referenceEvidenceId).get("bytes");
            } else if(archiveReferenceId!=null&&!archiveReferenceId.isEmpty()) {
                reference=Files.readAllBytes(previews.archiveReference(id,archiveReferenceId));
            } else throw new ServiceException("请先选择可核对的订单黑白稿",400);
            List<String> orders=jdbc.queryForList("SELECT workorder_code FROM pro_workorder WHERE workorder_id=?",String.class,id);
            if(orders.isEmpty())throw new ServiceException("订单不存在",404);
            List<Map<String,Object>> nodes=jdbc.queryForList("SELECT workshop_code,workshop_name FROM md_workshop WHERE workshop_code LIKE 'FORGEFLOW-N%' AND enable_flag='Y' ORDER BY attr3,workshop_id");
            Map<String,Object> result=recognition.compareProgressWithKnowledge(orders.get(0),reference,file.getBytes(),nodes,knowledge);
            result.put("workorderId",id);result.put("progressApplied",false);result.put("manualConfirmation",true);
            return AjaxResult.success(result);
        } catch(ServiceException ex){throw ex;} catch(Exception ex){throw new ServiceException("图片复核暂不可用，请人工核对",503);}
    }
}
