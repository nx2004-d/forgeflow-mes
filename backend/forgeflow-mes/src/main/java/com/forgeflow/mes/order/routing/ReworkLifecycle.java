package com.forgeflow.mes.order.routing;

/** Shared projection of the request lifecycle from the production route and its current attempts. */
public final class ReworkLifecycle {
    private ReworkLifecycle() {}

    public static final String FROM = " FROM mes_route_request q JOIN badge_order_flow f ON f.workorder_id=q.workorder_id "
        +"JOIN mes_order_route r ON r.workorder_id=q.workorder_id JOIN pro_workorder w ON w.workorder_id=q.workorder_id "
        +"JOIN badge_order_stage s ON s.stage_id=q.stage_id AND s.flow_id=f.flow_id "
        +"JOIN badge_order_stage t ON t.stage_id=q.target_stage_id AND t.flow_id=f.flow_id ";

    public static final String STATUS = "CASE WHEN q.status NOT IN ('PENDING','APPROVED') THEN 'REJECTED' "
        +"WHEN q.status='APPROVED' AND EXISTS(SELECT 1 FROM mes_partial_rework_batch split WHERE split.parent_order_id=q.workorder_id) THEN 'DONE' "
        +"WHEN q.status='APPROVED' AND s.attempt_no>q.attempt_no AND "
        +"(s.attempt_no>q.attempt_no+1 OR s.stage_status='DONE' OR f.flow_status='CLOSED') THEN 'DONE' "
        +"WHEN w.status='CANCELED' OR f.flow_status='CANCELED' THEN 'CANCELED' "
        +"WHEN q.status='PENDING' THEN 'PENDING' "
        +"WHEN s.attempt_no<=q.attempt_no THEN CASE WHEN r.return_stage_id=t.stage_id THEN 'WAIT_RETURN' ELSE 'REJECTED' END "
        +"WHEN t.stage_id=f.current_stage_id AND t.stage_status='WAIT_RECEIVE' THEN 'WAIT_RECEIVE' "
        +"WHEN s.stage_id=f.current_stage_id AND s.stage_id<>t.stage_id THEN 'WAIT_REINSPECT' "
        +"ELSE 'IN_PROGRESS' END";

    public static final String UNRESOLVED = "("+STATUS+") IN ('PENDING','WAIT_RETURN','WAIT_RECEIVE','IN_PROGRESS','WAIT_REINSPECT')";
}
