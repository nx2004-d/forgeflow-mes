CREATE TABLE IF NOT EXISTS mes_coloring_design_snapshot (
    snapshot_id TINYINT NOT NULL,
    range_start DATE NOT NULL,
    range_end DATE NOT NULL,
    captured_at DATETIME NOT NULL,
    rows_json JSON NOT NULL,
    PRIMARY KEY (snapshot_id),
    CONSTRAINT ck_coloring_design_snapshot_id CHECK (snapshot_id = 1),
    CONSTRAINT ck_coloring_design_snapshot_range CHECK (range_start <= range_end),
    CONSTRAINT ck_coloring_design_snapshot_rows CHECK (JSON_TYPE(rows_json) = 'ARRAY')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
