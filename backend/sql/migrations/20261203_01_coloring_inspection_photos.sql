SET NAMES utf8mb4;

-- Quality inspection owns new evidence photos. Existing report photos remain readable.
-- Every change is guarded so the script can run again on an installation that already
-- applied it; re-running must not fail on a duplicate column, index or constraint.
SET @coloring_photo_modify = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
            WHERE table_schema=DATABASE() AND table_name='mes_coloring_photo'
              AND column_name='report_action_id' AND is_nullable='NO'),
    'ALTER TABLE mes_coloring_photo MODIFY COLUMN report_action_id BIGINT NULL',
    'DO 0'
);
PREPARE coloring_photo_modify FROM @coloring_photo_modify;
EXECUTE coloring_photo_modify;
DEALLOCATE PREPARE coloring_photo_modify;

SET @coloring_photo_inspection_column = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
            WHERE table_schema=DATABASE() AND table_name='mes_coloring_photo'
              AND column_name='inspection_action_id'),
    'DO 0',
    'ALTER TABLE mes_coloring_photo ADD COLUMN inspection_action_id BIGINT NULL AFTER report_action_id'
);
PREPARE coloring_photo_inspection_column FROM @coloring_photo_inspection_column;
EXECUTE coloring_photo_inspection_column;
DEALLOCATE PREPARE coloring_photo_inspection_column;

SET @coloring_photo_inspection_index = IF(
    EXISTS (SELECT 1 FROM information_schema.statistics
            WHERE table_schema=DATABASE() AND table_name='mes_coloring_photo'
              AND index_name='idx_coloring_photo_inspection'),
    'DO 0',
    'ALTER TABLE mes_coloring_photo ADD KEY idx_coloring_photo_inspection (inspection_action_id, removed_at)'
);
PREPARE coloring_photo_inspection_index FROM @coloring_photo_inspection_index;
EXECUTE coloring_photo_inspection_index;
DEALLOCATE PREPARE coloring_photo_inspection_index;

SET @coloring_photo_inspection_fk = IF(
    EXISTS (SELECT 1 FROM information_schema.table_constraints
            WHERE constraint_schema=DATABASE() AND table_name='mes_coloring_photo'
              AND constraint_name='fk_coloring_photo_inspection'),
    'DO 0',
    'ALTER TABLE mes_coloring_photo ADD CONSTRAINT fk_coloring_photo_inspection FOREIGN KEY (inspection_action_id) REFERENCES mes_coloring_action(action_id)'
);
PREPARE coloring_photo_inspection_fk FROM @coloring_photo_inspection_fk;
EXECUTE coloring_photo_inspection_fk;
DEALLOCATE PREPARE coloring_photo_inspection_fk;

SET @coloring_photo_owner_check = IF(
    EXISTS (SELECT 1 FROM information_schema.table_constraints
            WHERE constraint_schema=DATABASE() AND table_name='mes_coloring_photo'
              AND constraint_name='ck_coloring_photo_owner'),
    'DO 0',
    'ALTER TABLE mes_coloring_photo ADD CONSTRAINT ck_coloring_photo_owner CHECK ((report_action_id IS NOT NULL) <> (inspection_action_id IS NOT NULL))'
);
PREPARE coloring_photo_owner_check FROM @coloring_photo_owner_check;
EXECUTE coloring_photo_owner_check;
DEALLOCATE PREPARE coloring_photo_owner_check;
