package com.forgeflow.mes.printing;

import org.springframework.jdbc.core.JdbcTemplate;

final class PrintingPhotoFacts {
    private static final String LINKED_ORDER = " WHERE (p.workorder_id=? OR EXISTS (SELECT 1 FROM mes_print_order_photo_target target"
        + " WHERE target.photo_id=p.photo_id AND target.workorder_id=?))";
    static final String TYPED_PHOTOS = " FROM mes_print_order_photo p"
        + " JOIN mes_print_order_photo_detail d ON d.photo_id=p.photo_id" + LINKED_ORDER;

    // Photo DATETIME defaults to the database session time. The workshop uses China Standard Time.
    private static final String LOCAL_MAX = "CAST(TIMESTAMPADD(SECOND,"
        + "28800+TIMESTAMPDIFF(SECOND,CURRENT_TIMESTAMP(),UTC_TIMESTAMP()),MAX(p.created_at)) AS CHAR)";
    static final String LATEST_PHOTO_AT = "NULLIF(GREATEST("
        + "COALESCE((SELECT " + LOCAL_MAX + " FROM mes_print_order_photo p"
        + " WHERE p.workorder_id=w.workorder_id),''),"
        + "COALESCE((SELECT " + LOCAL_MAX + " FROM mes_print_order_photo_target target"
        + " JOIN mes_print_order_photo p ON p.photo_id=target.photo_id WHERE target.workorder_id=w.workorder_id),'')),'')";

    private PrintingPhotoFacts() { }

    static boolean hasSavedPhotos(JdbcTemplate jdbc, long orderId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM mes_print_order_photo p"
            + LINKED_ORDER + ")", Boolean.class, orderId, orderId));
    }
}
