package com.forgeflow.mes.order;

import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Single catalog of usable plating dispatch source batches.
 *
 * <p>It reuses the exact SQL of {@link PlatingMobileQueries#inputs} so the mobile workbench,
 * the dispatch source picker and {@code PlatingService.createDispatch} never disagree about
 * which source batches exist or how many pieces they can still send.
 */
final class PlatingSourceCatalog {
    static final String STAMPING_BATCH = "STAMPING_BATCH";
    static final String EXCEPTION = "EXCEPTION";
    static final String SYNTHETIC = "SYNTHETIC";

    private PlatingSourceCatalog() {}

    /** Raw shared source rows for the requested work orders, ordered by sourceId. */
    static List<Map<String,Object>> rowsForOrders(JdbcTemplate jdbc, Collection<Long> orderIds) {
        if (orderIds == null || orderIds.isEmpty()) return Collections.emptyList();
        StringBuilder where = new StringBuilder(" AND w.workorder_id IN (");
        List<Object> args = new ArrayList<>();
        boolean first = true;
        for (Long orderId : orderIds) {
            if (!first) where.append(',');
            where.append('?');
            args.add(orderId);
            first = false;
        }
        where.append(')');
        return PlatingMobileQueries.rawSourceRows(jdbc, where.toString(), args.toArray());
    }

    /** Public view of every currently selectable source for one work order stage attempt. */
    static List<Map<String,Object>> sources(JdbcTemplate jdbc, long orderId, long stageId, int attemptNo) {
        List<Map<String,Object>> result = new ArrayList<>();
        for (Map<String,Object> row : rowsForOrders(jdbc, Collections.singletonList(orderId))) {
            if (number(row.get("stageId")) != stageId || number(row.get("attemptNo")) != attemptNo) continue;
            result.add(sourceView(row));
        }
        return result;
    }

    /** Exact (trimmed by the caller) batch string match against the current catalog. */
    static List<Map<String,Object>> matches(JdbcTemplate jdbc, long orderId, long stageId, int attemptNo,
                                            String sourceBatch) {
        List<Map<String,Object>> matches = new ArrayList<>();
        for (Map<String,Object> source : sources(jdbc, orderId, stageId, attemptNo)) {
            if (sourceBatch != null && sourceBatch.equals(source.get("sourceBatch"))) matches.add(source);
        }
        return matches;
    }

    /** Canonical API shape of one source row; synthetic sources have no numeric record id. */
    static Map<String,Object> sourceView(Map<String,Object> row) {
        String kind = String.valueOf(row.get("sourceKind"));
        Map<String,Object> source = new LinkedHashMap<>();
        source.put("sourceBatch", row.get("sourceBatch"));
        source.put("sourceKind", kind);
        source.put("sourceId", SYNTHETIC.equals(kind) ? null : row.get("sourceId"));
        source.put("batchQuantity", number(row.get("batchQuantity")));
        source.put("remainingQuantity", number(row.get("quantity")));
        source.put("provisional", PlatingService.isSet(row.get("provisional")));
        source.put("releasedAt", row.get("releasedAt"));
        return source;
    }

    private static long number(Object value) {
        return value instanceof Number ? ((Number) value).longValue() : Long.parseLong(String.valueOf(value));
    }
}
