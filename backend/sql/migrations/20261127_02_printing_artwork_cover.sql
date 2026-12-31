CREATE TABLE IF NOT EXISTS mes_print_artwork_cover (
    workorder_id BIGINT NOT NULL PRIMARY KEY,
    artwork_id BIGINT NOT NULL,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT fk_print_cover_workorder FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id),
    CONSTRAINT fk_print_cover_artwork FOREIGN KEY (artwork_id) REFERENCES pro_workorder_artwork(artwork_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
