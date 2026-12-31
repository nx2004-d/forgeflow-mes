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
public class GlobalProgressImageService {
    private final JdbcTemplate jdbc;
    private final OrderAccess access;
    private final OrderArtworkService artwork;
    private final ArtworkRecognitionService recognition;
    private final BadgeOrderFlowService flows;
    private final BadgeFlowActionService actions;
    private final OrderImageSearch imageSearch;
    private final double threshold;

    public GlobalProgressImageService(JdbcTemplate jdbc, OrderAccess access, OrderArtworkService artwork,
            ArtworkRecognitionService recognition, BadgeOrderFlowService flows,
            BadgeFlowActionService actions, OrderImageSearch imageSearch, Environment environment) {
        this.jdbc=jdbc; this.access=access; this.artwork=artwork; this.recognition=recognition;
        this.flows=flows; this.actions=actions;
        this.imageSearch=imageSearch;
        this.threshold=environment.getProperty("forgeflow.progress.compare.auto-threshold",Double.class,0.85D);
    }

    public Map<String,Object> process(String operationId, MultipartFile file) {
        String op=BadgeOrderFlowService.normalizeOperation(operationId);
        access.permission("mes:pro:workorder:list");
        access.permission("mes:order:artwork:upload");
        validateFile(file);

        Map<String,Object> fields=recognition.recognizeOrder(file);
        List<Map<String,Object>> candidates=findCandidates(fields);
        if(candidates.isEmpty()) candidates=imageSearch.find(read(file));
        if(!candidates.isEmpty()&&candidates.get(0).containsKey("referencePath")) {
            List<Map<String,Object>> verified=new ArrayList<>();
            for(Map<String,Object> candidate:candidates) {
                Map<String,Object> comparison=recognition.compareProgress(String.valueOf(candidate.get("orderNo")),
                    imageSearch.reference(candidate),read(file),enabledNodes());
                candidate.put("comparison",comparison);
                if(Boolean.TRUE.equals(comparison.get("matchedReference"))) verified.add(candidate);
            }
            candidates=verified;
        }
        CandidateDecision decision=chooseCandidate(candidates);
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("recognizedFields",fields); result.put("candidates",publicCandidates(decision.candidates));
        result.put("manualConfirmation",decision.manualConfirmation);
        result.put("progressApplied",false); result.put("autoThreshold",threshold);
        if(decision.manualConfirmation) {
            result.put("progressApplyReason",candidates.isEmpty()?"已检索订单图稿，暂未找到足够可靠的图案匹配，请补充清晰全图或订单图号":"识别到多个候选订单，请人工确认");
            return result;
        }

        Map<String,Object> candidate=decision.candidate;
        Long orderId=((Number)candidate.get("workorderId")).longValue();
        result.put("order",publicCandidate(candidate));
        if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM mes_order_execution WHERE workorder_id=?)",Boolean.class,orderId))) {
            result.put("manualConfirmation",true);
            result.put("progressApplyReason","请人工确认候选，并在当前岗位核实图稿、批次及样品轮次");
            return result;
        }
        Map<String,Object> comparison;
        if(candidate.containsKey("comparison")) comparison=(Map<String,Object>)candidate.get("comparison");
        else {
            OrderArtworkService.Reference reference=artwork.reference(orderId);
            comparison=recognition.compareProgress(String.valueOf(candidate.get("orderNo")),reference.bytes,read(file),enabledNodes());
        }
        result.putAll(comparison);
        result.put("matchMethod",candidate.getOrDefault("matchMethod","IDENTIFIER"));
        if(Boolean.TRUE.equals(comparison.get("matchedReference"))
                && ("FINISHED".equals(candidate.get("status"))||"CLOSED".equals(candidate.get("flowStatus")))) {
            result.put("alreadyCompleted",true);
            result.put("progressApplyReason","已匹配订单，该订单当前已完成");return result;
        }
        BadgeFlowOrder order;
        try { order=flows.detail(orderId); }
        catch(ServiceException ex) {result.put("progressApplyReason","已匹配订单，该订单尚未启用生产流转");return result;}
        Object code=comparison.get("stageCode");
        double confidence=comparison.get("confidence") instanceof Number?((Number)comparison.get("confidence")).doubleValue():0D;
        BadgeFlowOrder.Stage current=order.getCurrentStage();
        if(!Boolean.TRUE.equals(comparison.get("matchedReference")) || code==null || confidence<threshold) {
            result.put("progressApplyReason","已定位订单，工序证据或比对置信度尚不足。"+String.valueOf(comparison.getOrDefault("reason","请人工确认")));
            return result;
        }
        if(current==null || !String.valueOf(code).equals(current.getWorkshopCodeSnapshot())) {
            result.put("progressApplyReason","识别节点不是当前待处理节点，请人工确认");
            return result;
        }

        artwork.upload(orderId,op,"进度识别照片",file);
        Map<String,Object> receipt=null;
        if("WAIT_RECEIVE".equals(current.getStageStatus())) {
            receipt=actions.stageAction(current.getStageId(),BadgeFlowActionService.Action.RECEIVE_START,
                request(uuid(op+":receive"),order.getVersion(),"图片识别自动接单"));
            order=flows.detail(orderId); current=order.getCurrentStage();
        }
        if("IN_PROGRESS".equals(current.getStageStatus())) {
            receipt=actions.stageAction(current.getStageId(),BadgeFlowActionService.Action.COMPLETE,
                request(uuid(op+":complete"),order.getVersion(),"图片识别自动完成"));
            result.put("progressApplied",true); result.put("progressReceipt",receipt);
        } else {
            result.put("progressApplyReason","当前阶段状态不允许自动完工");
        }
        return result;
    }

    private List<Map<String,Object>> publicCandidates(List<Map<String,Object>> candidates) {
        List<Map<String,Object>> result=new ArrayList<>();
        for(Map<String,Object> candidate:candidates) result.add(publicCandidate(candidate));return result;
    }
    private Map<String,Object> publicCandidate(Map<String,Object> candidate) {
        Map<String,Object> result=new LinkedHashMap<>(candidate);result.remove("referencePath");result.remove("comparison");return result;
    }

    static CandidateDecision chooseCandidate(List<Map<String,Object>> candidates) {
        if(candidates.size()==1) return new CandidateDecision(candidates.get(0),candidates,false);
        return new CandidateDecision(null,candidates,true);
    }

    private List<Map<String,Object>> findCandidates(Map<String,Object> fields) {
        Object value=fields.get("designNo");
        if(value==null || String.valueOf(value).trim().isEmpty()) return Collections.emptyList();
        String token=String.valueOf(value).trim();
        List<Map<String,Object>> rows=new ArrayList<>();
        if(token.matches("[0-9]{1,19}")) {
            rows.addAll(jdbc.queryForList("SELECT w.workorder_id AS workorderId,w.serial_no AS serialNo,w.workorder_code AS orderNo,w.design_no AS designNo,w.product_name AS productName,w.status,f.flow_status AS flowStatus FROM pro_workorder w LEFT JOIN badge_order_flow f ON f.workorder_id=w.workorder_id WHERE w.serial_no=? LIMIT 20",Long.parseLong(token)));
        }
        rows.addAll(jdbc.queryForList("SELECT w.workorder_id AS workorderId,w.serial_no AS serialNo,w.workorder_code AS orderNo,w.design_no AS designNo,w.product_name AS productName,w.status,f.flow_status AS flowStatus FROM pro_workorder w LEFT JOIN badge_order_flow f ON f.workorder_id=w.workorder_id WHERE w.design_no=? OR w.workorder_code=? OR w.purchase_order_no=? LIMIT 20",token,token,token));
        Map<Long,Map<String,Object>> unique=new LinkedHashMap<>();
        for(Map<String,Object> row:rows) unique.put(((Number)row.get("workorderId")).longValue(),row);
        return new ArrayList<>(unique.values());
    }

    private List<Map<String,Object>> enabledNodes() {
        return jdbc.queryForList("SELECT workshop_code,workshop_name FROM md_workshop WHERE workshop_code LIKE 'FORGEFLOW-N%' AND enable_flag='Y' ORDER BY attr3,workshop_id");
    }

    private BadgeFlowActionRequest request(String operation,long version,String remark) {
        BadgeFlowActionRequest request=new BadgeFlowActionRequest(); request.setOperationId(operation);
        request.setExpectedVersion(version); request.setRemark(remark); return request;
    }

    private String uuid(String value) { return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8)).toString(); }
    private byte[] read(MultipartFile file) { try { return file.getBytes(); } catch(Exception ex) { throw new ServiceException("现场图片读取失败",400); } }
    private void validateFile(MultipartFile file) {
        if(file==null||file.isEmpty()) throw new ServiceException("请选择现场图片",400);
        if(file.getSize()>10L*1024*1024) throw new ServiceException("现场图片不能超过10 MB",413);
    }

    static final class CandidateDecision {
        final Map<String,Object> candidate;
        final List<Map<String,Object>> candidates;
        final boolean manualConfirmation;
        CandidateDecision(Map<String,Object> candidate,List<Map<String,Object>> candidates,boolean manualConfirmation) {
            this.candidate=candidate; this.candidates=candidates; this.manualConfirmation=manualConfirmation;
        }
    }
}
