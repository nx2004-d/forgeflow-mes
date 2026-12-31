package com.forgeflow.mes.order;

import java.util.List;

/** Shared read-only status for the order list and progress board (workorder w, flow f). */
public final class OrderListStatus {
    static final String CURRENT = "COALESCE(f.flow_status,w.status)";
    private static final String OPEN = CURRENT + " NOT IN ('SHIPPED','CLOSED','FINISHED','CANCELED','HISTORICAL_UNACTIVATED')"
        + " AND NOT EXISTS (SELECT 1 FROM mes_shipping_dispatch dispatch WHERE dispatch.workorder_id=w.workorder_id)";
    private static final String OVERDUE = "(w.request_date IS NOT NULL AND w.request_date < " + WorkshopTime.TODAY
        + " AND " + OPEN + ")";

    // A completed production stage can still be waiting for dispatch. Use the factory calendar day.
    public static final String DUE_IN_DAYS = "CASE WHEN w.request_date IS NOT NULL AND " + OPEN
        + " THEN DATEDIFF(w.request_date," + WorkshopTime.TODAY + ") END";

    private OrderListStatus() { }

    public static String filter(String status, List<Object> params) {
        if (status == null || status.trim().isEmpty()) return "";
        if ("OVERDUE".equals(status)) return " AND " + OVERDUE;
        if ("COMPLETED".equals(status)) return " AND " + CURRENT + " IN ('CLOSED','FINISHED','HISTORICAL_UNACTIVATED')";
        params.add(status);
        return " AND " + CURRENT + "=? AND NOT " + OVERDUE;
    }
}
