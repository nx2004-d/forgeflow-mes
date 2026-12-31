package com.forgeflow.mes.order;

import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;

/** Match quality inspection's eligible originals. Never guess among multiple unbound designs. */
public final class ReviewArtwork {
    private ReviewArtwork() {}

    public static String version(JdbcTemplate db, Long orderId) {
        return OrderFields.hash(originals(db, orderId));
    }

    public static List<Map<String,Object>> originals(JdbcTemplate db, Long orderId) {
        return db.queryForList("SELECT w.workorder_id orderId,w.design_no designNo,w.process_requirements craft,"+
            "w.plating_requirements plating,w.production_instructions instructions,w.serial_no serialNo,"+
            "e.revision,e.phase,e.sample_round sampleRound,e.state,e.content_hash contentHash,"+
            "b.batch_code batchCode,a.artwork_id artworkId,a.sha256,a.workorder_id artworkOrderId "+
            "FROM pro_workorder w LEFT JOIN mes_partial_rework_batch b USING(workorder_id) "+
            "LEFT JOIN mes_order_execution e USING(workorder_id) "+
            "LEFT JOIN pro_workorder_artwork a ON a.workorder_id=IF(e.workorder_id IS NULL,"+
            "COALESCE(b.root_order_id,w.workorder_id),w.workorder_id) AND a.status='READY' "+
            "AND (a.caption IS NULL OR a.caption<>'进度识别照片') AND (e.workorder_id IS NULL OR "+
            "(a.artwork_id=e.artwork_id AND a.sha256=JSON_UNQUOTE(JSON_EXTRACT(e.spec_json,'$.artworkSha256')))) "+
            "WHERE w.workorder_id=? ORDER BY a.artwork_id",orderId);
    }
}
