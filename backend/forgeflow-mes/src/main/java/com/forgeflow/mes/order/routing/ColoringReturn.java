package com.forgeflow.mes.order.routing;

import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Links a coloring round to the approved return that restarted the stage. */
public final class ColoringReturn {
    private ColoringReturn() {}

    // All stages reset by one physical return share a UUID in their REWORK_RESET operation IDs.
    // The individual stage attempt may differ from the target's attempt after several returns.
    private static final String ROUND="COALESCE(ce.attempt_no,IF(t.stage_id=c.stage_id,q.target_attempt_no,NULL))";
    private static final String CONTEXT=ReworkLifecycle.FROM+
        "JOIN badge_order_stage c ON c.flow_id=f.flow_id AND c.workshop_code_snapshot='FORGEFLOW-N011' "+
        "LEFT JOIN badge_order_flow_event te ON te.stage_id=t.stage_id AND te.attempt_no=q.target_attempt_no "+
        "AND te.event_type='REWORK_RESET' "+
        "LEFT JOIN badge_order_flow_event ce ON ce.flow_id=f.flow_id AND ce.stage_id=c.stage_id "+
        "AND ce.event_type='REWORK_RESET' AND SUBSTRING_INDEX(ce.operation_id,':',1)=SUBSTRING_INDEX(te.operation_id,':',1) "+
        "LEFT JOIN sys_user u ON u.user_id=q.receiver_id WHERE q.kind='REWORK' AND q.status='APPROVED' "+
        "AND q.returned_at IS NOT NULL AND (t.stage_id=c.stage_id OR ce.event_id IS NOT NULL) ";
    private static final String RETURN_INFO="SELECT q.id AS requestId,q.reason,q.work_instruction AS workInstruction,"+
        "IF(t.stage_id=c.stage_id,q.receiver_id,NULL) AS receiverId,"+
        "IF(t.stage_id=c.stage_id,COALESCE(NULLIF(u.nick_name,''),u.user_name),NULL) AS receiverName,"+
        ROUND+" AS round,q.returned_at AS returnedAt,w.quantity,q.return_quantity AS returnQuantity,q.return_note AS returnNote,"+
        "s.workshop_name_snapshot AS sourceName,t.workshop_name_snapshot AS targetName,"+
        "t.stage_id AS targetStageId,c.stage_id AS coloringStageId,"+ReworkLifecycle.STATUS+" AS status "+CONTEXT;

    // Auto-created plating jobs carry their own stable stage:attempt key. Scanned jobs are bound at intake.
    private static final String JOB_MATCH=" AND c.stage_id=j.stage_id AND (q.coloring_job_id=j.job_id OR "+
        "(j.source_type='STAGE_HANDOFF' AND j.source_record_id=CONCAT(c.stage_id,':',"+ROUND+"))) ";
    public static final String JOB_EXISTS="EXISTS (SELECT 1"+CONTEXT+JOB_MATCH+")";
    public static final String INTAKE_EXISTS="EXISTS (SELECT 1"+CONTEXT+
        " AND c.stage_id=pending.stageId AND "+ROUND+"=pending.attemptNo)";

    public static boolean canReceive(Map<String,Object> rework) {
        if(rework==null || rework.get("receiverId")==null) return true;
        return Objects.equals(((Number)rework.get("receiverId")).longValue(),SecurityUtils.getUserId());
    }

    public static boolean directReturn(Map<String,Object> rework) {
        return rework!=null && Objects.equals(rework.get("targetStageId"),rework.get("coloringStageId"));
    }

    public static void requireReceiver(JdbcTemplate jdbc,long stageId,int attempt) {
        requireReceiver(jdbc,stageId,attempt,SecurityUtils.getUserId());
    }

    public static void requireReceiver(JdbcTemplate jdbc,long stageId,int attempt,long receiver) {
        Map<String,Object> returned=current(jdbc,stageId,attempt);
        if(returned!=null && returned.get("receiverId")!=null && ((Number)returned.get("receiverId")).longValue()!=receiver)
            throw new ServiceException("请由指定上色人员 "+returned.get("receiverName")+" 确认返工收料",403);
        if(returned!=null && returned.get("receiverId")!=null && !Boolean.TRUE.equals(jdbc.queryForObject(
            "SELECT EXISTS(SELECT 1 FROM badge_user_department d JOIN badge_order_stage s USING(workshop_id) "+
            "JOIN md_workshop w USING(workshop_id) JOIN sys_user u ON u.user_id=d.user_id "+
            "WHERE d.user_id=? AND s.stage_id=? AND w.enable_flag='Y' AND u.status='0' AND u.del_flag='0' "+
            "AND EXISTS(SELECT 1 FROM sys_user_role ur JOIN sys_role r USING(role_id) WHERE ur.user_id=u.user_id "+
            "AND r.role_key='coloring_operator' AND r.status='0' AND r.del_flag='0') "+
            "AND EXISTS(SELECT 1 FROM sys_user_role ur JOIN sys_role r USING(role_id) JOIN sys_role_menu rm USING(role_id) "+
            "JOIN sys_menu m USING(menu_id) WHERE ur.user_id=u.user_id AND r.status='0' AND r.del_flag='0' AND m.status='0' "+
            "AND m.perms='mes:coloring:work'))",
            Boolean.class,receiver,stageId))) throw new ServiceException("指定人员已停用或失去上色岗位权限，请主管重新指定",403);
    }

    public static Map<String,Object> current(JdbcTemplate jdbc,long stageId,int attempt) {
        return first(jdbc.queryForList(RETURN_INFO+" AND c.stage_id=? AND "+ROUND+"=? ORDER BY q.id DESC LIMIT 1",stageId,attempt));
    }

    public static int pendingCount(JdbcTemplate jdbc,long actor,boolean admin) {
        return jdbc.queryForObject("SELECT COUNT(DISTINCT q.id)"+CONTEXT+
            " AND f.flow_status='ACTIVE' AND f.current_stage_id=c.stage_id AND c.stage_status='WAIT_RECEIVE' "+
            "AND c.attempt_no="+ROUND+" "+
            "AND (? OR EXISTS(SELECT 1 FROM badge_user_department d WHERE d.user_id=? AND d.workshop_id=c.workshop_id)) "+
            "AND (t.stage_id<>c.stage_id OR q.receiver_id IS NULL OR q.receiver_id=?)",Integer.class,admin,actor,actor);
    }

    public static Map<String,Object> job(JdbcTemplate jdbc,long stageId,long jobId,boolean history) {
        // Use a correlated EXISTS so the context query can also be reused by the task-board filter.
        String matchingJob= " AND EXISTS (SELECT 1 FROM mes_coloring_job j WHERE j.job_id=?"+JOB_MATCH+")";
        Map<String,Object> result=first(jdbc.queryForList(RETURN_INFO+" AND c.stage_id=?"+matchingJob+" ORDER BY q.id DESC LIMIT 1",stageId,jobId));
        if(result!=null && history) {
            result.put("history",jdbc.queryForList("SELECT j.job_id AS jobId,j.batch_no AS batchNo,j.status,"+
                "COALESCE(CASE WHEN j.source_type='STAGE_HANDOFF' THEN CAST(SUBSTRING_INDEX(j.source_record_id,':',-1) AS UNSIGNED) END,"+
                "(SELECT "+ROUND+CONTEXT+JOB_MATCH+" ORDER BY q.id DESC LIMIT 1)) AS round "+
                "FROM mes_coloring_job j WHERE j.stage_id=? AND j.job_id<? ORDER BY j.job_id DESC",stageId,jobId));
        }
        return result;
    }

    private static Map<String,Object> first(List<Map<String,Object>> rows) {
        if(rows.isEmpty()) return null;
        Map<String,Object> row=rows.get(0);
        row.put("directReturn",directReturn(row));
        row.put("canReceive",canReceive(row));
        row.put("history",Collections.emptyList());
        return row;
    }

    public static void bindJob(JdbcTemplate jdbc,long stageId,int attempt,long jobId) {
        Map<String,Object> context=current(jdbc,stageId,attempt);
        if(context!=null) jdbc.update("UPDATE mes_route_request SET coloring_job_id=? WHERE id=? AND coloring_job_id IS NULL",
            jobId,context.get("requestId"));
    }
}
