package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** The same source snapshot is used for the workbench, scan detail and the locked write. */
final class PlatingReview {
    private PlatingReview() {}

    static final String FLOW = " LEFT JOIN badge_order_stage s ON s.stage_id=l.stage_id AND s.workorder_id=l.workorder_id"
            + " LEFT JOIN badge_order_flow f ON f.flow_id=s.flow_id AND f.workorder_id=l.workorder_id";
    static final String SOURCE = " SHA2(JSON_ARRAY(w.workorder_id,w.serial_no,w.design_no,w.quantity,w.status,w.plating_requirements,"
            + " f.flow_id,f.version,f.current_stage_id,f.flow_status,s.stage_id,s.attempt_no,s.stage_status,s.workshop_code_snapshot,"
            + " d.dispatch_id,d.dispatch_no,d.stage_key,d.supplier_name,l.dispatch_line_id,l.stage_attempt_no,l.stage_version,"
            + " l.sent_quantity,l.source_batch,l.source_batch_kind,l.source_batch_id,l.plating_color,l.batch_kind,l.outbound_seq,"
            + " CAST(l.is_remake AS UNSIGNED),l.remake_parent_line_id),256) AS reviewSource,";
    private static final String CHANGED = "电镀工单、图稿、批次或余量已变化，请刷新后重新核对";

    static void attach(JdbcTemplate jdbc, Map<String,Object> row, String pending, String lot) {
        String source = (String) row.remove("reviewSource");
        long available = ((Number)row.get(pending)).longValue();
        if (available <= 0) return;
        long order = ((Number)row.get("workorderId")).longValue();
        List<Map<String,Object>> originals = ReviewArtwork.originals(jdbc,order);
        row.put("reviewArtworkCount", artworkIds(originals).size());
        row.put("reviewVersion", version(OrderFields.hash(originals), source, available, lot, row.get(lot),
                row.get("sourceReturnLineId"), row.get("supplierName")));
    }

    private static Set<Long> artworkIds(List<Map<String,Object>> originals) {
        return originals.stream().map(item -> item.get("artworkId")).filter(Number.class::isInstance)
                .map(id -> ((Number)id).longValue()).collect(Collectors.toSet());
    }

    static List<Map<String,Object>> artworkList(JdbcTemplate jdbc, OrderArtworkService artwork, long order) {
        Set<Long> ids = artworkIds(ReviewArtwork.originals(jdbc,order));
        return artwork.queueArtworkList(order).stream()
                .filter(row -> ids.contains(((Number)row.get("artworkId")).longValue())).collect(Collectors.toList());
    }

    static OrderArtworkService.Content artwork(JdbcTemplate jdbc, OrderArtworkService artwork, long order, Long id, boolean full) {
        Set<Long> ids = artworkIds(ReviewArtwork.originals(jdbc,order));
        if (id==null && ids.size()==1) id=ids.iterator().next();
        if (!ids.contains(id)) throw new ServiceException("无唯一有效图稿，请核对工单及图稿列表",404);
        return artwork.queueArtwork(order,id,full);
    }

    private static String version(String artworkVersion, String source, long available, String lot, Object id,
                                  Object parent, Object supplier) {
        boolean replate = "replateDispatchId".equals(lot);
        return OrderFields.hash(Arrays.asList(source, artworkVersion, available, lot, id,
                replate ? parent : null, replate ? supplier : null));
    }

    static void require(JdbcTemplate jdbc, String expected, long line, long available, String lot, long id,
                        Long parent, String supplier) {
        List<Map<String,Object>> current = jdbc.queryForList("SELECT " + SOURCE + " w.workorder_id AS workorderId"
                + " FROM mes_plating_dispatch_line l JOIN mes_plating_dispatch d ON d.dispatch_id=l.dispatch_id"
                + " JOIN pro_workorder w ON w.workorder_id=l.workorder_id" + FLOW
                + " WHERE l.dispatch_line_id=? AND w.status NOT IN ('CANCELED','FINISHED') AND f.flow_status='ACTIVE'"
                + " AND s.attempt_no=l.stage_attempt_no AND s.stage_status='IN_PROGRESS'"
                + " AND ((d.stage_key='BEFORE' AND s.workshop_code_snapshot='FORGEFLOW-N008')"
                + " OR (d.stage_key='AFTER' AND s.workshop_code_snapshot='FORGEFLOW-N009')) FOR UPDATE",line);
        if (expected == null || current.size()!=1) throw new ServiceException(CHANGED,409);
        Map<String,Object> row = current.get(0);
        if (!expected.equals(version(ReviewArtwork.version(jdbc,((Number)row.get("workorderId")).longValue()),
                (String)row.get("reviewSource"),
                available,lot,id,parent,supplier))) throw new ServiceException(CHANGED,409);
    }
}
