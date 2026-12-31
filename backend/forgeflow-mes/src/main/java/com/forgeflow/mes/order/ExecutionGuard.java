package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;

/** Common last-line checks for specialized and historical entry points. Caller owns the flow lock. */
public final class ExecutionGuard {
    private ExecutionGuard() {}

    /** For legacy queues and row locks that join badge_order_flow as f. */
    public static final String LEGACY_FLOW="COALESCE(f.template_version,'')<>'explicit-v1'";
    /** Historical order lists can also contain orders without a flow (w is pro_workorder). */
    public static final String LEGACY_ORDER="NOT EXISTS(SELECT 1 FROM badge_order_flow f "+
        "WHERE f.workorder_id=w.workorder_id AND NOT ("+LEGACY_FLOW+"))";

    public static void requireLegacy(JdbcTemplate db,long orderId) {
        if(db.queryForObject("SELECT COUNT(*) FROM badge_order_flow f WHERE f.workorder_id=? AND NOT ("+LEGACY_FLOW+")",
                Integer.class,orderId)>0)
            throw new ServiceException("本单已按批次流转，请进入当前岗位批次待办，核对工序和实物数量",409);
    }

    public static void requireBulk(JdbcTemplate db,long orderId) {
        List<Map<String,Object>> rows=db.queryForList("SELECT e.state,e.phase,e.artwork_id,e.sample_quantity,"+
            "JSON_UNQUOTE(JSON_EXTRACT(e.spec_json,'$.sample')) AS sampleNeeded,"+
            "EXISTS(SELECT 1 FROM mes_sample_checkpoint cp JOIN badge_order_stage s ON s.stage_id=cp.stage_id "+
            "WHERE cp.workorder_id=e.workorder_id AND cp.artwork_id=e.artwork_id AND cp.final_stage=1 "+
            "AND cp.status='RELEASED' AND cp.released_by IS NOT NULL AND s.seq_no>0) AS sampleReleased "+
            "FROM mes_order_execution e WHERE e.workorder_id=?",orderId);
        if(rows.isEmpty()) return;
        Map<String,Object> r=rows.get(0);
        if(!"ACTIVE".equals(r.get("state")) || r.get("artwork_id")==null)
            throw new ServiceException("本单未核稿、变更待审或已撤销，请开单员核对有效版本",409);
        if(!"BULK".equals(r.get("phase")) || ("true".equals(r.get("sampleNeeded")) &&
            !Boolean.TRUE.equals(r.get("sampleReleased")) && !"1".equals(String.valueOf(r.get("sampleReleased")))))
            throw new ServiceException("本单尚无有效大货放行，请业务员核实最后必需的客户确认，再由开单员放行",409);
    }
}
