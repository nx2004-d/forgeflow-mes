package com.forgeflow.mes.printing;

/** Selects uploaded bytes linked to the 图稿 cell of the exact imported XLSX order row. */
public final class PrintingOpeningArtwork {
    public static final String READY_XLSX_ARTWORK = " FROM pro_workorder_artwork artwork"
        + " JOIN history_import_asset embedded ON embedded.artwork_id=artwork.artwork_id"
        + " AND embedded.workorder_id=artwork.workorder_id"
        + " JOIN history_order_source source ON source.workorder_id=embedded.workorder_id"
        + " AND source.source_sha256=embedded.source_sha256 AND source.source_sheet=embedded.source_sheet"
        + " AND source.source_row=embedded.source_row"
        + " JOIN history_import_batch batch ON batch.source_sha256=source.source_sha256"
        + " AND batch.archive_key=CONCAT(source.source_sha256,'/source.xlsx')"
        + " WHERE artwork.status='READY' AND artwork.mime_type IN ('image/png','image/jpeg')"
        + " AND embedded.asset_kind='ARTWORK' AND embedded.state='READY'"
        + " AND JSON_EXTRACT(embedded.anchor_json,'$.column')=11"
        + " AND (artwork.sha256=embedded.source_hash"
        + " OR artwork.sha256=JSON_UNQUOTE(JSON_EXTRACT(embedded.anchor_json,'$.stored_sha256')))";

    static final String ORDER_ARTWORK_COUNT =
        "(SELECT COUNT(*)" + READY_XLSX_ARTWORK + " AND artwork.workorder_id=COALESCE("
        + "(SELECT b.root_order_id FROM mes_partial_rework_batch b WHERE b.workorder_id=w.workorder_id),w.workorder_id))";

    private PrintingOpeningArtwork() { }
}
