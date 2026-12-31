package com.forgeflow.mes.order.quality;

import com.forgeflow.mes.order.BusinessDateRange;

import com.forgeflow.mes.order.PlatingService;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.forgeflow.mes.order.quality.QualityPolicy.*;

/** Links native receipts without changing the inspection result or releasing any goods. */
public final class QualityLots {
    private QualityLots() {}

    private static final Pattern RETURN = Pattern.compile("RETURN-([1-9][0-9]{0,18})-[0-9]+");
    private static final String RECORDED = "q.origin NOT IN ('PENDING','CANCELED','REQUEST')";
    // A return line can have multiple inspection offsets. Its native parent, not the offset, determines the round.
    private static final String LINE_ID = "CAST(IF(q.batch_key REGEXP '^RETURN-[1-9][0-9]{0,18}-[0-9]+$',"
            +"SUBSTRING_INDEX(SUBSTRING_INDEX(q.batch_key,'-',2),'-',-1),NULL) AS UNSIGNED)";
    private static final String REPLATE = "(q.batch_key LIKE 'RETURN-%' AND EXISTS (SELECT 1"
            +" FROM mes_plating_return_line qr JOIN mes_plating_dispatch_line qd ON qd.dispatch_line_id=qr.dispatch_line_id"
            +" JOIN badge_order_stage qs ON qs.workorder_id=qd.workorder_id AND qs.workshop_code_snapshot='FORGEFLOW-N009'"
            +" WHERE qs.stage_id=q.stage_id AND qr.return_line_id="+LINE_ID+" AND qr.is_replate=1))";
    private static final String RECEIPT = "EXISTS(SELECT 1 FROM mes_packaging_qc_batch receipt"
            +" WHERE receipt.stage_id=q.stage_id AND receipt.attempt_no=q.attempt_no"
            +" AND receipt.batch_no=BINARY q.batch_key AND receipt.source_batch_id IS NOT NULL)";

    // ASSIGN ends in a previous inspection id, including ordinary partial inspections.
    private static final String COLOR_PRIOR = "(q.batch_key LIKE 'ASSIGN-%' AND EXISTS (SELECT 1"
            +" FROM mes_coloring_inspection prev JOIN mes_coloring_assignment share"
            +" ON share.assignment_id=prev.assignment_id AND share.job_id=prev.job_id"
            +" JOIN mes_coloring_job job ON job.job_id=prev.job_id JOIN badge_order_stage sample"
            +" ON sample.workorder_id=job.workorder_id AND sample.workshop_code_snapshot='FORGEFLOW-N014'"
            +" WHERE sample.stage_id=q.stage_id AND prev.inspection_id=CAST(IF("
            +" q.batch_key REGEXP '^ASSIGN-[1-9][0-9]{0,18}-[1-9][0-9]{0,18}$',SUBSTRING_INDEX(q.batch_key,'-',-1),NULL) AS UNSIGNED)"
            +" AND q.batch_key=CONCAT('ASSIGN-',prev.assignment_id,'-',prev.inspection_id)";
    private static final String PRIOR_REWORK = " AND EXISTS(SELECT 1 FROM mes_coloring_inspection issue"
            +" WHERE issue.assignment_id=prev.assignment_id AND issue.inspection_id<=prev.inspection_id AND issue.rework_qty>0";
    private static final String SETTLED = "(SELECT SUM(item.passed_qty+item.rejected_qty-item.rework_qty)"
            +" FROM mes_coloring_inspection item WHERE item.assignment_id=prev.assignment_id AND item.inspection_id<=";
    // After all assigned pieces have been inspected, only the unresolved rework can return.
    private static final String COLOR_RECHECK = COLOR_PRIOR
            +" AND q.quantity+"+SETTLED+"prev.inspection_id)<=share.quantity"
            +PRIOR_REWORK+" AND issue.rework_qty+"+SETTLED+"issue.inspection_id)=share.quantity)))";
    private static final String COLOR_AFTER_REWORK = COLOR_PRIOR+PRIOR_REWORK+")))";

    // New routing attempts are additional inspections of the same pieces, including copied partial batches.
    private static final String ROUTE_COLOR_RECHECK = "(q.attempt_no>1 AND EXISTS(SELECT 1 FROM badge_order_stage stage "
            +"WHERE stage.stage_id=q.stage_id AND stage.workshop_code_snapshot IN ('FORGEFLOW-N014','FORGEFLOW-N026')))";

    public static String initialSql(String alias) {
        return condition(alias,RECORDED+" AND q.round_no=1 AND NOT "+REPLATE+" AND NOT "+COLOR_RECHECK+" AND NOT "+ROUTE_COLOR_RECHECK+" AND NOT "+RECEIPT);
    }

    public static String recheckSql(String alias) {
        return condition(alias,RECORDED+" AND (q.round_no>1 OR "+REPLATE+" OR "+COLOR_RECHECK+" OR "+ROUTE_COLOR_RECHECK+") AND NOT "+RECEIPT);
    }

    /** The entire inspected lot went back, so its earlier qualified pieces are superseded. */
    public static String wholeSampleReturnedSql(String alias) {
        return condition(alias,"EXISTS(SELECT 1 FROM mes_route_request r WHERE r.quality_check_id=q.id "+
            "AND r.rework_mode='WHOLE' AND r.status='APPROVED' AND r.returned_at IS NOT NULL)");
    }

    /** A new route attempt at rough QC repeats checks of pieces that had already passed rough QC. */
    public static String repeatedRoughPassSql(String alias) {
        return condition(alias,"(q.attempt_no>1 AND EXISTS(SELECT 1 FROM badge_order_stage stage "+
            "WHERE stage.stage_id=q.stage_id AND stage.workshop_code_snapshot='FORGEFLOW-N014'))");
    }

    // Unlinked packaging passes and mixed coloring lots can include new goods. Do not guess their origin.
    public static String legacyUnverifiedSql(String alias) {
        return condition(alias,initialSql("q")+" AND ("+COLOR_AFTER_REWORK+" OR (q.status='PASS' AND EXISTS (SELECT 1"
            +" FROM mes_packaging_qc_batch pkg JOIN mes_packaging_qc_batch prior"
            +" ON prior.stage_id=pkg.stage_id AND prior.attempt_no=pkg.attempt_no AND prior.batch_id<pkg.batch_id"
            +" AND prior.source_batch_id IS NULL AND prior.rejected_quantity IS NULL"
            +" AND prior.photo_pass=0 AND prior.quantity_pass=1"
            +" JOIN mes_quality_check retry ON retry.stage_id=prior.stage_id AND retry.attempt_no=prior.attempt_no"
            +" AND retry.batch_key=BINARY prior.batch_no AND retry.origin='RECHECK' AND retry.status='PASS' AND retry.id<q.id"
            +" WHERE pkg.stage_id=q.stage_id AND pkg.attempt_no=q.attempt_no AND pkg.batch_no=BINARY q.batch_key"
            +" AND pkg.source_batch_id IS NULL AND pkg.rejected_quantity IS NULL AND pkg.photo_pass=1 AND pkg.quantity_pass=1"
            +" AND NOT EXISTS (SELECT 1 FROM mes_packaging_qc_batch done WHERE done.source_batch_id=prior.batch_id"
            +" AND done.release_kind='RECHECK'))))");
    }

    private static String condition(String alias,String sql) {
        if(alias==null||!alias.matches("[a-zA-Z][a-zA-Z0-9_]*"))throw new IllegalArgumentException("Invalid query alias");
        return "("+sql.replace("q.",alias+".")+")";
    }

    /** Call only with records already filtered to the viewer's access. */
    public static void enrich(JdbcTemplate db,List<Map<String,Object>> rows) {
        List<Map<String,Object>> plating=new ArrayList<>();
        Map<Long,Map<String,Object>> batches=new LinkedHashMap<>();
        for(Map<String,Object> row:rows) {
            if("PENDING".equals(row.get("origin"))||"CANCELED".equals(row.get("origin")))continue;
            if("FORGEFLOW-N009".equals(row.get("sourceCode"))) {
                Matcher match=RETURN.matcher(String.valueOf(row.get("batchKey")));
                if(match.matches()) {
                    try { row.put("returnLineId",Long.valueOf(match.group(1))); }
                    catch(NumberFormatException invalid) { continue; }
                    plating.add(row);
                }
            }
            if("FORGEFLOW-N020".equals(row.get("sourceCode"))||"FORGEFLOW-N014".equals(row.get("sourceCode")))
                batches.put(num(row,"id"),row);
        }
        addProgress(db,plating);
        if(!batches.isEmpty())addBatchStatus(db,batches);
    }

    private static void addBatchStatus(JdbcTemplate db,Map<Long,Map<String,Object>> rows) {
        for(Map<String,Object> batch:db.queryForList("SELECT c.id,b.actual_quantity AS actual,"
                +" COALESCE(b.rejected_quantity,b.actual_quantity) AS badQty,r.actual_quantity AS released,"
                +" b.photo_pass=0 AND EXISTS(SELECT 1 FROM mes_quality_check accepted WHERE accepted.check_key=c.check_key"
                +" AND accepted.origin='RECHECK' AND accepted.status='PASS') AS rechecked,"
                +condition("c",COLOR_RECHECK)+" AS colorRecheck,"+legacyUnverifiedSql("c")+" AS unverified"
                +" FROM mes_quality_check c LEFT JOIN mes_packaging_qc_batch b ON b.stage_id=c.stage_id"
                +" AND b.attempt_no=c.attempt_no AND b.batch_no=BINARY c.batch_key"
                +" AND b.quantity_pass=1 AND b.source_batch_id IS NULL"
                +" LEFT JOIN mes_packaging_qc_batch r ON r.source_batch_id=b.batch_id AND r.release_kind='RECHECK'"
                +" WHERE c.id IN ("+String.join(",",Collections.nCopies(rows.size(),"?"))+")",rows.keySet().toArray())) {
            Map<String,Object> row=rows.get(num(batch,"id"));
            if(yes(batch.get("unverified"))) {
                row.put("legacyUnverified",true);
                row.put("lotStatus","FORGEFLOW-N014".equals(row.get("sourceCode"))?"上色初检与返工件来源待核对":"旧批次来源待核对");
            } else if(yes(batch.get("colorRecheck"))) {
                row.put("lotStatus","上色返工复检 · "+(num(row,"rejected")==0?"已通过":"已转上色工作台"));
            } else if(batch.get("released")!=null) {
                row.put("recheckReleased",num(batch,"released"));
                row.put("lotStatus","复检已放行 "+num(batch,"released")+" 件 · 本批共放行 "+num(batch,"actual")+" 件");
            } else if(yes(batch.get("rechecked"))&&yes(row.get("currentAttempt"))) {
                row.put("lotStatus","复检通过 · 待包装确认放行 "+num(batch,"badQty")+" 件");
            }
        }
    }

    /** Supervisor-only inbox. One entry per original return, even across split or repeated replating. */
    public static List<Map<String,Object>> pendingPlating(JdbcTemplate db,String search) {
        return pendingPlating(db,search,BusinessDateRange.UNFILTERED,true);
    }

    public static List<Map<String,Object>> pendingPlating(JdbcTemplate db,String search,BusinessDateRange dates,boolean byOrderDate) {
        String term=search==null?"":search.trim();
        List<Object> binds=new ArrayList<>();
        Collections.addAll(binds,term,term);
        String dateFilter=byOrderDate?dates.dates("w.order_date",binds)
            :dates.beijingTimes("CASE WHEN proof.stage_id IS NULL THEN "+BusinessDateRange.stageArrivalTime("s")
                +" ELSE "+BusinessDateRange.stageArrivalTime("proof")+" END",binds);
        List<Map<String,Object>> rows=db.queryForList("SELECT q.id AS checkId,COALESCE(q.batch_key,CONCAT('R-',r.return_line_id)) AS batchKey,"
                +" COALESCE(proof.stage_id,s.stage_id) AS stageId,COALESCE(proof.attempt_no,s.attempt_no) AS attemptNo,"
                +" COALESCE(proof.workshop_code_snapshot,s.workshop_code_snapshot) AS code,"
                +" COALESCE(proof.workshop_name_snapshot,s.workshop_name_snapshot) AS stageName,"
                +" w.workorder_id AS orderId,w.workorder_code AS orderNo,CAST(w.serial_no AS CHAR) AS serialNo,"
                +" COALESCE(NULLIF(u.nick_name,''),u.user_name) AS actor,i.created_at AS createdAt,"
                +" GREATEST(0,TIMESTAMPDIFF(MINUTE,i.created_at,NOW())) AS waitingMinutes,r.return_line_id AS returnLineId,"
                +" (SELECT SUM(x.replate_quantity+x.defect_quantity) FROM mes_plating_inspection x"
                +" WHERE x.return_line_id=r.return_line_id) AS rejected"
                +" FROM mes_plating_return_line r JOIN mes_plating_dispatch_line d ON d.dispatch_line_id=r.dispatch_line_id"
                +" JOIN badge_order_stage s ON s.stage_id=d.stage_id AND s.attempt_no=d.stage_attempt_no AND s.workorder_id=d.workorder_id"
                +" JOIN md_workshop dept ON dept.workshop_id=s.workshop_id AND dept.enable_flag='Y'"
                +" JOIN badge_order_flow f ON f.flow_id=s.flow_id AND f.workorder_id=d.workorder_id AND f.flow_status='ACTIVE'"
                +" JOIN pro_workorder w ON w.workorder_id=d.workorder_id AND w.status NOT IN ('CANCELED','FINISHED')"
                +" JOIN mes_plating_inspection i ON i.inspection_id=(SELECT MIN(first_i.inspection_id)"
                +" FROM mes_plating_inspection first_i WHERE first_i.return_line_id=r.return_line_id"
                +" AND (first_i.replate_quantity>0 OR first_i.defect_quantity>0))"
                +" LEFT JOIN badge_order_stage proof ON proof.flow_id=s.flow_id AND proof.seq_no=s.seq_no+1"
                +" AND proof.workshop_code_snapshot='FORGEFLOW-N009' AND proof.stage_status NOT IN ('CANCELED','SKIPPED','DONE')"
                +" LEFT JOIN mes_quality_check q ON q.id=(SELECT MIN(c.id) FROM mes_quality_check c"
                +" WHERE c.stage_id=COALESCE(proof.stage_id,s.stage_id) AND c.attempt_no=COALESCE(proof.attempt_no,s.attempt_no)"
                +" AND c.round_no=1 AND c.origin='NATIVE' AND c.rejected>0 AND c.batch_key LIKE CONCAT('RETURN-',r.return_line_id,'-%'))"
                +" LEFT JOIN sys_user u ON u.user_id=COALESCE(q.actor,i.created_by)"
                +" WHERE r.is_replate=0 AND s.workshop_code_snapshot IN ('FORGEFLOW-N008','FORGEFLOW-N009')"
                +" AND s.stage_status NOT IN ('DONE','CANCELED','SKIPPED','ROUTE_HOLD')"
                +" AND (LOCATE(?,w.workorder_code)>0 OR LOCATE(?,CAST(w.serial_no AS CHAR))>0)"
                +dateFilter+" ORDER BY i.inspection_id",binds.toArray());
        addProgress(db,rows);
        rows.removeIf(row->row.get("remaining")==null||num(row,"remaining")==0);
        return rows;
    }

    private static void addProgress(JdbcTemplate db,List<Map<String,Object>> rows) {
        if(rows.isEmpty())return;
        Set<Long> orders=new LinkedHashSet<>();
        for(Map<String,Object> row:rows)orders.add(num(row,"orderId"));
        applyProgress(rows,PlatingService.qualityReturnProgress(db,orders));
    }

    static void applyProgress(List<Map<String,Object>> rows,List<Map<String,Object>> lines) {
        // Parents are inserted before their children. Share their accumulator through every generation.
        Map<Long,Progress> lots=new HashMap<>();
        for(Map<String,Object> line:lines) {
            long id=num(line,"lineId");
            Progress lot=line.get("parentId")==null?null:lots.get(num(line,"parentId"));
            if(lot==null||lot.dispatchLine!=num(line,"dispatchLineId"))lot=new Progress(line);
            lots.put(id,lot);
            if(num(line,"pendingSend")>0||num(line,"pendingReturn")>0||num(line,"pendingRecheck")>0)
                lot.activeLines.add(id);
            lot.send+=num(line,"pendingSend");
            lot.back+=num(line,"pendingReturn");
            lot.check+=num(line,"pendingRecheck");
            lot.decision+=num(line,"pendingDecision");
        }
        for(Map<String,Object> row:rows) {
            long id=num(row,"returnLineId");
            Progress lot=lots.get(id);
            if(lot==null||lot.order!=num(row,"orderId"))continue;
            boolean recheck=lot.original!=id||lot.replate;
            if(!recheck&&num(row,"rejected")==0)continue;
            row.put("originalReturnLineId",lot.original);
            row.put("replateRecheck",recheck);
            row.put("pendingSend",lot.send);
            row.put("pendingReturn",lot.back);
            row.put("pendingRecheck",lot.check);
            row.put("pendingDecision",lot.decision);
            row.put("activeReturnLines",lot.activeLines);
            row.put("remaining",lot.send+lot.back+lot.check+lot.decision);
            row.put("lotStatus",lot.status(recheck,true));
            if(lot.decision>0&&!lot.activeLines.isEmpty())row.put("replateStatus",lot.status(recheck,false));
        }
    }

    private static final class Progress {
        final long original,dispatchLine,order;
        final boolean replate;
        final List<Long> activeLines=new ArrayList<>();
        long send,back,check,decision;
        Progress(Map<String,Object> line) {
            original=num(line,"lineId");
            dispatchLine=num(line,"dispatchLineId");
            order=num(line,"orderId");
            replate=yes(line.get("isReplate"));
        }
        String status(boolean recheck,boolean includeDecisions) {
            List<String> parts=new ArrayList<>();
            if(send>0)parts.add("待送返镀 "+send+" 件");
            if(back>0)parts.add("待回厂 "+back+" 件");
            if(check>0)parts.add("待复检 "+check+" 件");
            if(includeDecisions&&decision>0)parts.add("待主管处置 "+decision+" 件");
            return (recheck?"返镀复检":"转电镀处理")+" · "+(parts.isEmpty()?"已办结":String.join(" · ",parts));
        }
    }
}
