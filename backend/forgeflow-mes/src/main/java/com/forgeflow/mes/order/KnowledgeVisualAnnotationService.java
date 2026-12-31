package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.*;

/** Human annotations are evidence for a review, never permission to modify a production flow. */
@Service
public class KnowledgeVisualAnnotationService {
    private final JdbcTemplate jdbc;
    private final OrderAccess access;
    public KnowledgeVisualAnnotationService(JdbcTemplate jdbc, OrderAccess access){this.jdbc=jdbc;this.access=access;}

    /** Exact source image is required. An optional serial scope is intersected with the image. */
    public List<Map<String,Object>> findConfirmed(String sourceSha256,List<Long> serialNos) {
        access.permission("mes:pro:workorder:list");
        access.permission("mes:order:artwork:read");
        if(sourceSha256==null||!sourceSha256.matches("[a-fA-F0-9]{64}"))throw new ServiceException("请提供有效的原图校验值",400);
        List<Long> scope=serialNos==null?Collections.emptyList():serialNos;
        if(scope.size()>24||scope.stream().anyMatch(id->id==null||id<=0))throw new ServiceException("候选流水号范围无效",400);
        String filter=scope.isEmpty()?"":" AND a.serial_no IN ("+String.join(",",Collections.nCopies(scope.size(),"?"))+")";
        List<Object> params=new ArrayList<>();params.add(sourceSha256.toLowerCase(Locale.ROOT));params.addAll(scope);
        try {
            List<Map<String,Object>> rows=jdbc.queryForList("SELECT a.case_key AS caseKey,a.item_id AS itemId,a.label_scope AS labelScope,a.source_kind AS sourceKind,a.source_id AS sourceId,a.reference_kind AS referenceKind,a.reference_id AS referenceId,a.workorder_id AS workorderId,a.serial_no AS serialNo,a.source_sha256 AS sourceSha256,a.reference_sha256 AS referenceSha256,a.rationale,a.label_source AS labelSource,a.created_at AS createdAt FROM badge_visual_annotation a WHERE a.source_sha256=? AND a.review_status='CONFIRMED'"+filter+" AND NOT EXISTS (SELECT 1 FROM badge_visual_annotation newer WHERE newer.case_key=a.case_key AND newer.annotation_id>a.annotation_id) ORDER BY a.annotation_id DESC LIMIT 24",params.toArray());
            for(Map<String,Object> row:rows)access.read(((Number)row.get("workorderId")).longValue());
            return rows;
        } catch(DataAccessException missingOrUnavailable) {
            // An unavailable annotation store never changes the primary recognition result.
            return Collections.emptyList();
        }
    }
}
