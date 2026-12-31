package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.badge.domain.BadgeFlowActionRequest;
import com.forgeflow.mes.badge.domain.BadgeFlowOrder;
import com.forgeflow.mes.badge.service.BadgeFlowActionService;
import com.forgeflow.mes.badge.service.BadgeOrderFlowService;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import java.nio.charset.StandardCharsets;
import java.util.*;

@Service
public class ProgressImageService {
    private final JdbcTemplate jdbc;
    private final OrderArtworkService artwork;
    private final ArtworkRecognitionService recognition;
    private final BadgeOrderFlowService flows;
    private final BadgeFlowActionService actions;
    private final double threshold;
    public ProgressImageService(JdbcTemplate jdbc,OrderArtworkService artwork,ArtworkRecognitionService recognition,
            BadgeOrderFlowService flows,BadgeFlowActionService actions,Environment environment) {
        this.jdbc=jdbc;this.artwork=artwork;this.recognition=recognition;this.flows=flows;this.actions=actions;
        this.threshold=environment.getProperty("forgeflow.progress.compare.auto-threshold",Double.class,0.85D);
    }
    public Map<String,Object> compare(Long id,String operationId,MultipartFile file) {
        String op=BadgeOrderFlowService.normalizeOperation(operationId);
        if(file==null||file.isEmpty()) throw new ServiceException("请选择现场图片",400);
        if(file.getSize()>10L*1024*1024) throw new ServiceException("现场图片不能超过10 MB",413);
        BadgeFlowOrder order=flows.detail(id);
        OrderArtworkService.Reference reference=artwork.reference(id);
        List<Map<String,Object>> nodes=jdbc.queryForList("SELECT workshop_code,workshop_name FROM md_workshop WHERE workshop_code LIKE 'FORGEFLOW-N%' AND enable_flag='Y' ORDER BY attr3,workshop_id");
        Map<String,Object> result=recognition.compareProgress(order.getOrderNo(),reference.bytes,read(file),nodes);
        Map<String,Object> response=new LinkedHashMap<>();response.putAll(result);response.put("workorderId",id);response.put("orderNo",order.getOrderNo());response.put("referenceArtworkId",reference.artworkId);response.put("referenceArtworkName",reference.name);response.put("autoThreshold",threshold);
        Map<String,Object> saved=artwork.upload(id,op,"进度识别照片",file);response.put("uploadedArtwork",saved);
        response.putAll(applyIfCurrent(id,op,result));return response;
    }
    private byte[] read(MultipartFile file) {
        try { return file.getBytes(); } catch(Exception e) { throw new ServiceException("现场图片读取失败",400); }
    }
    private Map<String,Object> applyIfCurrent(Long id,String op,Map<String,Object> result) {
        Map<String,Object> update=new LinkedHashMap<>();update.put("progressApplied",false);
        Object matched=result.get("matchedReference"),code=result.get("stageCode"),confidence=result.get("confidence");
        double score=confidence instanceof Number?((Number)confidence).doubleValue():0;
        if(!Boolean.TRUE.equals(matched)||code==null||score<threshold){update.put("progressApplyReason","图片匹配或置信度未达到自动更新条件");return update;}
        BadgeFlowOrder order=flows.detail(id);BadgeFlowOrder.Stage current=order.getCurrentStage();
        if(current==null||!String.valueOf(code).equals(current.getWorkshopCodeSnapshot())){update.put("progressApplyReason","识别节点不是当前待处理节点，已保留为待确认结果");return update;}
        Map<String,Object> receipt=null;
        if("WAIT_RECEIVE".equals(current.getStageStatus())) {
            receipt=actions.stageAction(current.getStageId(),BadgeFlowActionService.Action.RECEIVE_START,request(uuid(op+":receive"),order.getVersion(),"图片识别自动接单"));
            order=flows.detail(id);current=order.getCurrentStage();
        }
        if("IN_PROGRESS".equals(current.getStageStatus())) {
            receipt=actions.stageAction(current.getStageId(),BadgeFlowActionService.Action.COMPLETE,request(uuid(op+":complete"),order.getVersion(),"图片识别自动完成"));
            update.put("progressApplied",true);update.put("progressReceipt",receipt);
        } else update.put("progressApplyReason","当前阶段状态不允许自动完工");
        return update;
    }
    private BadgeFlowActionRequest request(String operation,long version,String remark) {
        BadgeFlowActionRequest r=new BadgeFlowActionRequest();r.setOperationId(operation);r.setExpectedVersion(version);r.setRemark(remark);return r;
    }
    private String uuid(String value) { return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8)).toString(); }
}
