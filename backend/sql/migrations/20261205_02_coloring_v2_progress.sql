-- Coloring workbench v2: production progress stage with per-node photo evidence.
--
-- Adds two tables so the coloring workstation can record the progress photos of the
-- production nodes and publish them to the progress board gallery:
--   mes_coloring_progress  one row per production node of a job (上色过程 / 上色打样过程)
--   mes_coloring_progress_photo the uploaded image, bound to a progress row and to the
--                            matching badge_order_stage so the administrator sees it
--
-- The progress rows are keyed by workshop code, not by stage id, so the same job
-- works whether the production flow uses five or thirteen nodes.
--
-- Run after 20261204_01_coloring_v2.sql and 20261205_01_production_nodes_13.sql.

CREATE TABLE IF NOT EXISTS mes_coloring_progress (
    progress_id BIGINT NOT NULL AUTO_INCREMENT,
    job_id BIGINT NOT NULL,
    workshop_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    workshop_name VARCHAR(255) NOT NULL,
    stage_id BIGINT NULL,
    completed TINYINT NOT NULL DEFAULT 0,
    completed_at DATETIME NULL,
    completed_by BIGINT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (progress_id),
    UNIQUE KEY uk_coloring_progress_node (job_id, workshop_code),
    KEY idx_coloring_progress_job (job_id),
    CONSTRAINT fk_coloring_progress_job FOREIGN KEY (job_id) REFERENCES mes_coloring_job(job_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_coloring_progress_photo (
    photo_id BIGINT NOT NULL AUTO_INCREMENT,
    job_id BIGINT NOT NULL,
    progress_id BIGINT NULL,
    workshop_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    original_name VARCHAR(255) NOT NULL,
    storage_key VARCHAR(255) NOT NULL,
    mime_type VARCHAR(64) NOT NULL,
    sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    size_bytes BIGINT NOT NULL,
    width_px INT NOT NULL,
    height_px INT NOT NULL,
    operation_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_by BIGINT NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    removed_at DATETIME NULL,
    removed_by BIGINT NULL,
    PRIMARY KEY (photo_id),
    UNIQUE KEY uk_coloring_photo_operation (operation_id),
    KEY idx_coloring_photo_job (job_id, workshop_code),
    CONSTRAINT fk_coloring_photo_job FOREIGN KEY (job_id) REFERENCES mes_coloring_job(job_id),
    CONSTRAINT fk_coloring_photo_progress FOREIGN KEY (progress_id) REFERENCES mes_coloring_progress(progress_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
