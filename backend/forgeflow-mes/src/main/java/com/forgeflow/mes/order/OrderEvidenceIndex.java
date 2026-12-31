package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.order.quality.QualityArtwork;
import com.forgeflow.mes.order.quality.QualityService;
import com.forgeflow.mes.order.routing.PartialRework;
import com.forgeflow.mes.printing.PartialPrintingMerge;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import static com.forgeflow.mes.order.ExecutionRegistry.*;

/** Per-request view of the original records. Never link orders by design number, filename or hash alone. */
final class OrderEvidenceIndex {
    private static final String VERSION_DESIGN="JSON_UNQUOTE(JSON_EXTRACT(v.snapshot_json,'$.productionSheet.designNo')) AS designNo,";
    private final JdbcTemplate db;
    private final OrderAccess access;
    private final long order;
    private final String requested;
    private final long record;
    private final List<Map<String,Object>> rows=new ArrayList<>();

    OrderEvidenceIndex(JdbcTemplate db,OrderAccess access,long order,String requested,long record) {
        this.db=db;
        this.access=access;
        this.order=order;
        this.requested=requested;
        this.record=record;
    }

    List<Map<String,Object>> read(StagePhotoService photos,QualityService quality) {
        access.permission("mes:order:artwork:read");
        access.readBusiness(order);
        if(wants("art")) artwork();
        if(wants("stage")) stage(photos);
        if(wants("sample")) sample();
        if(wants("lot") && RouteLotRules.canUse(SecurityUtils.getLoginUser())) lots();
        if(wants("quality")) checks(quality);
        if(wants("commerce")) commerce();
        if(access.has("mes:printing:work") || access.has("mes:printing:manage")) printing();
        QualityArtwork.bindEvidence(db,order,rows);
        return rows;
    }

    private boolean wants(String kind) {return requested==null || kind.equals(requested);}

    // Expressions are fixed by the source adapters below. Only the order, user and record values are parameters.
    private List<Map<String,Object>> select(String kind,String id,String user,String time,String fields,String from,Object... args) {
        String sql="SELECT CAST("+id+" AS CHAR) AS recordId,CAST("+user+" AS CHAR) AS userId,"+
            "(SELECT NULLIF(usr.nick_name,'') FROM sys_user usr WHERE usr.user_id="+user+") AS uploader,"+
            "DATE_FORMAT("+WorkshopTime.local(time)+",'%Y-%m-%d %H:%i:%s') AS atTime,"+fields+" "+from;
        if(requested!=null) {
            sql+=" AND ("+id+")=?";
            args=Arrays.copyOf(args,args.length+1);
            args[args.length-1]=record;
        }
        List<Map<String,Object>> result=db.queryForList(sql,args);
        for(Map<String,Object> row:result) row.put("kind",kind);
        return result;
    }

    private void artwork() {
        long root=PartialRework.rootId(db,order);
        rows.addAll(select("art","p.artwork_id","p.uploaded_by","p.created_at",
            "p.original_name AS name,p.sha256,p.size_bytes AS sizeBytes,v.revision,"+
            VERSION_DESIGN+
            "CASE WHEN TRIM(p.caption)='进度识别照片' THEN '进度识别照片' ELSE '黑白稿' END AS category,"+
            "CASE WHEN v.revision=e.revision AND p.artwork_id=e.artwork_id AND e.state='ACTIVE' THEN '核定图稿' "+
            "WHEN v.revision IS NOT NULL THEN '版本留档' ELSE '未绑定版本' END AS usageLabel",
            "FROM pro_workorder_artwork p LEFT JOIN mes_execution_version v "+
            "ON v.workorder_id=p.workorder_id AND v.artwork_id=p.artwork_id "+
            "LEFT JOIN mes_order_execution e ON e.workorder_id=p.workorder_id "+
            "WHERE p.workorder_id=? AND p.status='READY'",root));
    }

    private void stage(StagePhotoService photos) {
        Set<Long> visible=new HashSet<>();
        for(Map<String,Object> row:photos.list(order)) visible.add(number(row.get("photoId")));
        boolean manager=access.has("mes:route:manage");
        for(boolean legacy:new boolean[]{false,true}) {
            String key=legacy?"2*p.evidence_id-1":"2*p.photo_id";
            String category=legacy?"'工序证据' AS category":
                VERSION_DESIGN+"m.revision,m.set_no AS mouldSet,COALESCE(CAST(b.batch_no AS CHAR),CONCAT('回厂 ',ev.return_line_id)) AS batchNo,"+
                "CASE WHEN p.mould_slot IS NOT NULL THEN '模具' WHEN b.photo_id IS NOT NULL THEN '冲压质检' "+
                "WHEN ev.return_line_id IS NOT NULL THEN '电镀凭证' ELSE '工序照片' END AS category";
            String table=legacy?"badge_stage_evidence p ":
                "badge_order_stage_photo p LEFT JOIN mes_mould_report m ON m.photo_id=p.photo_id AND m.workorder_id=p.workorder_id "+
                "AND m.stage_id=p.stage_id AND m.attempt_no=p.attempt_no LEFT JOIN mes_execution_version v "+
                "ON v.workorder_id=p.workorder_id AND v.revision=m.revision AND v.artwork_id=m.artwork_id "+
                "LEFT JOIN mes_stamping_inspection_photo b ON b.photo_id=p.photo_id LEFT JOIN mes_coat_proof_photo proof ON proof.photo_id=p.photo_id "+
                "LEFT JOIN mes_coat_event ev ON ev.event_id=proof.event_id AND ev.event_type IN ('COAT_PROOF','PLATING_PHOTO') "+
                "AND EXISTS (SELECT 1 FROM mes_plating_return_line r JOIN mes_plating_dispatch_line d ON d.dispatch_line_id=r.dispatch_line_id "+
                "WHERE r.return_line_id=ev.return_line_id AND d.workorder_id=p.workorder_id AND d.stage_id=p.stage_id AND d.stage_attempt_no=p.attempt_no) ";
            List<Map<String,Object>> candidates=select("stage",key,"p.created_by","p.created_at",
                "p.original_name AS name,p.storage_key AS storageKey,p.sha256,p.size_bytes AS sizeBytes,"+
                "s.workshop_name_snapshot AS stageName,p.attempt_no AS attemptNo,s.attempt_no AS currentAttempt,"+category,
                "FROM "+table+"JOIN badge_order_stage s ON s.stage_id=p.stage_id AND s.workorder_id=p.workorder_id "+
                "WHERE p.workorder_id=?"+(legacy?"":" AND NOT EXISTS (SELECT 1 FROM badge_order_stage_photo_removal r WHERE r.photo_id=p.photo_id)"),order);
            for(Map<String,Object> row:candidates) {
                boolean listed=visible.contains(Long.parseLong((String)row.get("recordId")));
                if(!listed && !manager) continue;
                if(!listed || !row.get("attemptNo").equals(row.get("currentAttempt"))) row.put("usageLabel","历史留档");
                rows.add(row);
            }
        }
    }

    private void sample() {
        boolean sales=CommercePhotos.permission("mes:sales:work"), opener=access.has("mes:pro:workorder:add");
        if(!sales && !opener) return;
        rows.addAll(select("sample","p.photo_id","p.inspected_by","q.created_at",
            VERSION_DESIGN+"'样品专检' AS category,p.sha256,c.id AS checkpointId,c.sample_round AS sampleRound,c.revision,"+
            "q.id AS checkId,l.lot_id AS qualityLot,c.artwork_id AS versionArt,'SAMPLE' AS qualityPhase,"+
            "IF(e.revision=c.revision AND e.sample_round=c.sample_round AND s.attempt_no=c.attempt_no AND e.phase='SAMPLE' "+
            "AND e.state='ACTIVE' AND c.status NOT IN ('REJECTED','SUPERSEDED'),'样品留档','历史留档') AS usageLabel,"+
            "s.workshop_name_snapshot AS stageName,c.attempt_no AS attemptNo,q.batch_key AS batchNo,q.round_no AS roundNo",
            "FROM mes_sample_evidence p JOIN mes_sample_checkpoint c ON p.checkpoint_id=c.id "+
            "JOIN badge_order_stage s ON s.workorder_id=c.workorder_id AND s.stage_id=c.stage_id "+
            "JOIN mes_quality_check q ON q.id=p.inspection_id AND q.stage_id=c.stage_id AND q.attempt_no=c.attempt_no "+
            "AND q.actor=p.inspected_by AND q.photo_sha=p.sha256 AND q.photo_key=p.storage_key AND q.origin NOT IN ('CANCELED','PENDING','REQUEST') "+
            "LEFT JOIN mes_route_photo photo ON q.origin='LOT' AND photo.used_by=q.operation_id AND photo.workorder_id=c.workorder_id "+
            "AND photo.stage_id=c.stage_id AND photo.attempt_no=c.attempt_no AND photo.actor=q.actor AND photo.revision=c.revision "+
            "AND photo.storage_key=p.storage_key AND photo.sha256=p.sha256 AND photo.purpose IN ('INSPECT','DEFECT') "+
            "LEFT JOIN mes_route_lot l ON l.lot_id=photo.lot_id AND l.workorder_id=c.workorder_id AND l.phase='SAMPLE' "+
            "AND l.sample_round=c.sample_round AND l.stage_id=c.stage_id AND l.attempt_no=c.attempt_no AND l.revision=c.revision "+
            "AND q.round_no=l.round_no AND q.batch_key=CONCAT('B',l.lot_id) "+
            "JOIN mes_order_execution e ON e.workorder_id=c.workorder_id LEFT JOIN mes_execution_version v "+
            "ON v.workorder_id=c.workorder_id AND v.revision=c.revision AND v.artwork_id=c.artwork_id "+
            "LEFT JOIN mes_order_sales a ON a.workorder_id=c.workorder_id "+
            "WHERE c.workorder_id=? AND ((p.source_type='BATCH' AND l.lot_id IS NOT NULL) OR (p.source_type='QUALITY' AND q.origin<>'LOT')) "+
            "AND ((? AND a.sales_user_id=?) OR (? AND e.opened_by=?))",order,sales,actor(),opener,actor()));
    }

    private void lots() {
        RouteLotRules rules=new RouteLotRules(db);
        RouteLotSnapshot snapshot;
        try {snapshot=RouteLotSnapshot.one(db,rules,order,false);}
        catch(ServiceException e) {if(Integer.valueOf(403).equals(e.getCode())) return;throw e;}
        for(Map<String,Object> row:select("lot","p.photo_id","p.actor","p.created_at",
            VERSION_DESIGN+"CASE p.purpose WHEN 'INSPECT' THEN '批次质检' WHEN 'DEFECT' THEN '不良证据' ELSE '批次作业' END AS category,"+
            "s.workshop_name_snapshot AS stageName,s.workshop_code_snapshot AS code,p.attempt_no AS attemptNo,p.revision,p.sha256,"+
            "q.id AS checkId,l.lot_id AS qualityLot,l.phase AS qualityPhase,l.sample_round AS qualitySample,v.artwork_id AS versionArt,"+
            "IF(s.attempt_no=p.attempt_no AND e.revision=p.revision AND e.phase=l.phase AND e.sample_round=l.sample_round "+
            "AND e.state='ACTIVE' AND s.stage_status NOT IN ('SKIPPED','CANCELED'),NULL,'历史留档') AS usageLabel,"+
            "CONCAT('B',p.lot_id) AS batchNo,l.round_no AS roundNo,IF(l.phase='SAMPLE',l.sample_round,NULL) AS sampleRound",
            "FROM mes_route_photo p JOIN badge_order_stage s ON s.workorder_id=p.workorder_id AND s.stage_id=p.stage_id "+
            "JOIN mes_route_lot l ON l.lot_id=p.lot_id AND l.workorder_id=p.workorder_id AND l.stage_id=p.stage_id "+
            "AND l.attempt_no=p.attempt_no AND l.revision=p.revision LEFT JOIN mes_execution_version v "+
            "ON v.workorder_id=p.workorder_id AND v.revision=p.revision JOIN mes_order_execution e ON e.workorder_id=p.workorder_id "+
            "LEFT JOIN mes_quality_check q ON q.operation_id=p.used_by AND q.stage_id=p.stage_id AND q.attempt_no=p.attempt_no "+
            "AND q.origin='LOT' AND q.batch_key=CONCAT('B',l.lot_id) AND q.round_no=l.round_no AND q.actor=p.actor "+
            "AND q.photo_key=p.storage_key AND q.photo_sha=p.sha256 AND p.purpose IN ('INSPECT','DEFECT') "+
            "WHERE p.workorder_id=? AND p.used_by IS NOT NULL AND (p.purpose='WORK' OR q.id IS NOT NULL)",order)) {
            String code=(String)row.get("code");
            if(rules.inspect(code,snapshot.order) ||
                (String.valueOf(actor()).equals(row.get("userId")) && rules.produce(code,snapshot.order))) rows.add(row);
        }
    }

    private void checks(QualityService service) {
        List<Object> args=new ArrayList<>();
        args.add(order);
        String scope;
        try {scope=service.workshopScope(args);}
        catch(ServiceException e) {if(Integer.valueOf(403).equals(e.getCode())) return;throw e;}
        if(!access.has("mes:route:manage") && !access.has("badge:flow:rework:approve"))
            scope="("+scope+") AND hand.assignee_id IS NULL";
        rows.addAll(select("quality","c.id","COALESCE(p.created_by,c.actor)","COALESCE(p.created_at,c.created_at)",
            "'工序质检' AS category,s.workshop_name_snapshot AS stageName,c.attempt_no AS attemptNo,c.id AS checkId,"+
            "IF(p.photo_id IS NULL,c.batch_key,CONCAT('样品申请 ',r.id)) AS batchNo,c.round_no AS roundNo,c.photo_sha AS sha256,"+
            "IF(s.attempt_no=c.attempt_no AND s.seq_no>0 AND s.stage_status NOT IN ('SKIPPED','CANCELED') "+
            "AND f.flow_status IN ('ACTIVE','WAIT_CLOSE'),NULL,'历史留档') AS usageLabel",
            QualityService.FROM+"LEFT JOIN mes_route_request r ON r.quality_check_id=c.id AND c.photo_key IS NULL "+
            "LEFT JOIN badge_order_stage_photo p ON "+QualityService.SAMPLE_PHOTO_LINK+" "+
            "WHERE s.workorder_id=? AND (c.photo_key IS NOT NULL OR p.photo_id IS NOT NULL) AND c.photo_sha IS NOT NULL "+
            "AND c.origin NOT IN ('PENDING','REQUEST','CANCELED') AND ("+scope+")",args.toArray()));
    }

    private void commerce() {
        boolean admin=SecurityUtils.getLoginUser().getUser().isAdmin();
        boolean pack=CommercePhotos.permission("mes:packaging-qc:work"), ship=CommercePhotos.permission("mes:shipping:work");
        if(!admin && !pack && !ship) return;
        rows.addAll(select("commerce","p.photo_id","p.created_by","p.created_at",
            "IF(p.purpose='SHIPMENT','出货凭证','包装品检') AS category,p.sha256,s.workshop_name_snapshot AS stageName,"+
            "p.attempt_no AS attemptNo,IF(p.purpose='PACKAGING',p.subject,NULL) AS batchNo",
            "FROM mes_commerce_photo p JOIN badge_order_stage s ON s.stage_id=p.stage_id AND s.workorder_id=p.workorder_id "+
            "WHERE p.workorder_id=? AND p.subject IS NOT NULL AND (p.purpose='PACKAGING' OR "+
            "(p.purpose='SHIPMENT' AND EXISTS (SELECT 1 FROM mes_shipping_proof sp WHERE sp.workorder_id=p.workorder_id AND sp.photo_id=p.photo_id))) "+
            "AND (? OR (s.seq_no>0 AND s.stage_status NOT IN ('SKIPPED','CANCELED') AND EXISTS (SELECT 1 FROM badge_user_department b "+
            "JOIN md_workshop d USING(workshop_id) WHERE b.user_id=? AND b.workshop_id=s.workshop_id AND d.enable_flag='Y' "+
            "AND d.workshop_code=s.workshop_code_snapshot AND ((? AND p.purpose='PACKAGING' AND d.workshop_code='FORGEFLOW-N020') "+
            "OR (? AND p.purpose='SHIPMENT' AND d.workshop_code='FORGEFLOW-N021')))))",order,admin,actor(),pack,ship));
    }

    private void printing() {
        if(wants("print")) rows.addAll(select("print","p.photo_id","p.created_by","p.created_at",
            "'印刷照片' AS category,p.original_name AS name,COALESCE(t.design_no,p.design_no) AS designNo,"+
            "p.sha256,p.size_bytes AS sizeBytes,d.capture_batch_id AS batchNo",
            "FROM (SELECT photo_id FROM mes_print_order_photo WHERE workorder_id=? UNION "+
            "SELECT photo_id FROM mes_print_order_photo_target WHERE workorder_id=?) ids "+
            "JOIN mes_print_order_photo p ON p.photo_id=ids.photo_id JOIN pro_workorder w ON w.workorder_id=? "+
            "LEFT JOIN mes_print_order_photo_target t ON t.photo_id=p.photo_id AND t.workorder_id=w.workorder_id "+
            "LEFT JOIN mes_print_order_photo_detail d ON d.photo_id=p.photo_id WHERE "+PartialPrintingMerge.PRINT_ORDER,order,order,order));
        if(wants("screen")) rows.addAll(select("screen","s.screen_id","l.linked_by","l.linked_at",
            "'印刷网版' AS category,s.original_name AS name,s.design_no AS designNo,s.version_no AS screenVersion,"+
            "s.size_bytes AS sizeBytes,l.task_id AS taskId,a.batch AS batchNo,IF(s.preview_kind='ORIGINAL',0,s.page_count) AS pages",
            "FROM mes_print_assignment a JOIN mes_print_task t ON t.assignment_id=a.assignment_id "+
            "JOIN mes_print_task_screen l ON l.task_id=t.task_id JOIN mes_print_screen s ON s.screen_id=l.screen_id "+
            "WHERE a.workorder_id=?",order));
    }
}
