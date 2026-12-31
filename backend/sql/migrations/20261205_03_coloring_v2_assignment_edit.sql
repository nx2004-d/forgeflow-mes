-- Coloring workbench v2: editable assignment ledger and photo lifecycle.
--
-- Two additions to the v2 coloring tables:
--   mes_coloring_assignment    gains a void flag so a mis-entered split can be
--                              voided without losing the history row, and an
--                              update stamp for edited rows.
--   mes_coloring_assignment_log records every EDIT / VOID action with the
--                              before and after values, so the change stays
--                              traceable even though the row itself is updated.
--   mes_coloring_progress_photo gains the inspection it belongs to and the
--                              published badge_order_stage_photo id, so the
--                              report step can show the inspection photos and a
--                              removed photo also disappears from the admin
--                              progress board.
--
-- Run after 20261204_01_coloring_v2.sql, 20261205_01_production_nodes_13.sql
-- and 20261205_02_coloring_v2_progress.sql.
--
-- Every added column is guarded so the script can run again on an installation
-- that already applied it; re-running must not fail on a duplicate column.

SET @coloring_assignment_voided = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
            WHERE table_schema=DATABASE() AND table_name='mes_coloring_assignment' AND column_name='voided'),
    'DO 0',
    'ALTER TABLE mes_coloring_assignment ADD COLUMN voided TINYINT NOT NULL DEFAULT 0'
);
PREPARE coloring_assignment_voided FROM @coloring_assignment_voided;
EXECUTE coloring_assignment_voided;
DEALLOCATE PREPARE coloring_assignment_voided;

SET @coloring_assignment_voided_at = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
            WHERE table_schema=DATABASE() AND table_name='mes_coloring_assignment' AND column_name='voided_at'),
    'DO 0',
    'ALTER TABLE mes_coloring_assignment ADD COLUMN voided_at DATETIME NULL'
);
PREPARE coloring_assignment_voided_at FROM @coloring_assignment_voided_at;
EXECUTE coloring_assignment_voided_at;
DEALLOCATE PREPARE coloring_assignment_voided_at;

SET @coloring_assignment_voided_by = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
            WHERE table_schema=DATABASE() AND table_name='mes_coloring_assignment' AND column_name='voided_by'),
    'DO 0',
    'ALTER TABLE mes_coloring_assignment ADD COLUMN voided_by BIGINT NULL'
);
PREPARE coloring_assignment_voided_by FROM @coloring_assignment_voided_by;
EXECUTE coloring_assignment_voided_by;
DEALLOCATE PREPARE coloring_assignment_voided_by;

SET @coloring_assignment_updated_at = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
            WHERE table_schema=DATABASE() AND table_name='mes_coloring_assignment' AND column_name='updated_at'),
    'DO 0',
    'ALTER TABLE mes_coloring_assignment ADD COLUMN updated_at DATETIME NULL'
);
PREPARE coloring_assignment_updated_at FROM @coloring_assignment_updated_at;
EXECUTE coloring_assignment_updated_at;
DEALLOCATE PREPARE coloring_assignment_updated_at;

SET @coloring_assignment_updated_by = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
            WHERE table_schema=DATABASE() AND table_name='mes_coloring_assignment' AND column_name='updated_by'),
    'DO 0',
    'ALTER TABLE mes_coloring_assignment ADD COLUMN updated_by BIGINT NULL'
);
PREPARE coloring_assignment_updated_by FROM @coloring_assignment_updated_by;
EXECUTE coloring_assignment_updated_by;
DEALLOCATE PREPARE coloring_assignment_updated_by;

CREATE TABLE IF NOT EXISTS mes_coloring_assignment_log (
    log_id BIGINT NOT NULL AUTO_INCREMENT,
    job_id BIGINT NOT NULL,
    assignment_id BIGINT NOT NULL,
    operation_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    action VARCHAR(16) NOT NULL,
    before_worker_name VARCHAR(128) NULL,
    before_quantity INT NULL,
    after_worker_name VARCHAR(128) NULL,
    after_quantity INT NULL,
    actor_user_id BIGINT NOT NULL,
    actor_name VARCHAR(128) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (log_id),
    UNIQUE KEY uk_coloring_assign_log_op (operation_id),
    KEY idx_coloring_assign_log_job (job_id, log_id),
    CONSTRAINT fk_coloring_assign_log_job FOREIGN KEY (job_id) REFERENCES mes_coloring_job(job_id),
    CONSTRAINT ck_coloring_assign_log_action CHECK (action IN ('EDIT','VOID'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

SET @coloring_photo_inspection_id = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
            WHERE table_schema=DATABASE() AND table_name='mes_coloring_progress_photo' AND column_name='inspection_id'),
    'DO 0',
    'ALTER TABLE mes_coloring_progress_photo ADD COLUMN inspection_id BIGINT NULL'
);
PREPARE coloring_photo_inspection_id FROM @coloring_photo_inspection_id;
EXECUTE coloring_photo_inspection_id;
DEALLOCATE PREPARE coloring_photo_inspection_id;

SET @coloring_photo_stage_photo_id = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
            WHERE table_schema=DATABASE() AND table_name='mes_coloring_progress_photo' AND column_name='stage_photo_id'),
    'DO 0',
    'ALTER TABLE mes_coloring_progress_photo ADD COLUMN stage_photo_id BIGINT NULL'
);
PREPARE coloring_photo_stage_photo_id FROM @coloring_photo_stage_photo_id;
EXECUTE coloring_photo_stage_photo_id;
DEALLOCATE PREPARE coloring_photo_stage_photo_id;

SET @coloring_photo_replaced_by = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
            WHERE table_schema=DATABASE() AND table_name='mes_coloring_progress_photo' AND column_name='replaced_by'),
    'DO 0',
    'ALTER TABLE mes_coloring_progress_photo ADD COLUMN replaced_by BIGINT NULL'
);
PREPARE coloring_photo_replaced_by FROM @coloring_photo_replaced_by;
EXECUTE coloring_photo_replaced_by;
DEALLOCATE PREPARE coloring_photo_replaced_by;

SET @coloring_photo_inspection_index = IF(
    EXISTS (SELECT 1 FROM information_schema.statistics
            WHERE table_schema=DATABASE() AND table_name='mes_coloring_progress_photo'
              AND index_name='idx_coloring_photo_inspection'),
    'DO 0',
    'ALTER TABLE mes_coloring_progress_photo ADD KEY idx_coloring_photo_inspection (job_id, inspection_id)'
);
PREPARE coloring_photo_inspection_index FROM @coloring_photo_inspection_index;
EXECUTE coloring_photo_inspection_index;
DEALLOCATE PREPARE coloring_photo_inspection_index;

-- The production progress rows of the 上色打样样品 node are created on demand by
-- the service; seed the existing jobs so the node shows up with its photos.
INSERT INTO mes_coloring_progress (job_id, workshop_code, workshop_name)
SELECT j.job_id, 'FORGEFLOW-N014', '上色打样样品'
FROM mes_coloring_job j
WHERE EXISTS (SELECT 1 FROM mes_coloring_progress_photo p
              WHERE p.job_id = j.job_id AND p.workshop_code = 'FORGEFLOW-N014')
  AND NOT EXISTS (SELECT 1 FROM mes_coloring_progress pr
                  WHERE pr.job_id = j.job_id AND pr.workshop_code = 'FORGEFLOW-N014');

-- Bind the already published stage photos by operation id. The coloring service
-- publishes every progress photo with the same operation id it writes into
-- mes_coloring_progress_photo, and badge_order_stage_photo.operation_id is
-- unique, so the mapping is exact.
UPDATE mes_coloring_progress_photo p
JOIN badge_order_stage_photo s ON s.operation_id = p.operation_id
SET p.stage_photo_id = s.photo_id
WHERE p.stage_photo_id IS NULL;

-- Bind the already uploaded inspection photos to the inspection that was open
-- when they were taken: the latest inspection of the same job that was created
-- no later than the photo.
UPDATE mes_coloring_progress_photo p
JOIN mes_coloring_job j ON j.job_id = p.job_id
SET p.inspection_id = (
    SELECT i.inspection_id FROM mes_coloring_inspection i
    WHERE i.job_id = p.job_id AND i.created_at <= p.created_at
    ORDER BY i.created_at DESC, i.inspection_id DESC LIMIT 1)
WHERE p.inspection_id IS NULL
  AND p.workshop_code = 'FORGEFLOW-N014'
  AND EXISTS (SELECT 1 FROM mes_coloring_inspection i WHERE i.job_id = p.job_id);
