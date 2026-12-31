-- Additive metadata for imported source records. Production application requires separate approval.
CREATE TABLE IF NOT EXISTS history_order_source (
 workorder_id BIGINT NOT NULL,
 source_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 source_sheet VARCHAR(128) NOT NULL,
 source_row INT NOT NULL,
 raw_source JSON NOT NULL,
 original_progress_date TEXT NULL,
 original_progress_detail TEXT NULL,
 progress_date TEXT NULL,
 progress_detail TEXT NULL,
 progress_version BIGINT NOT NULL DEFAULT 0,
 artwork_missing TINYINT NOT NULL DEFAULT 0,
 PRIMARY KEY(workorder_id),
 UNIQUE KEY uk_history_source_row(source_sha256,source_sheet,source_row),
 CONSTRAINT fk_history_source_order FOREIGN KEY(workorder_id) REFERENCES pro_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
