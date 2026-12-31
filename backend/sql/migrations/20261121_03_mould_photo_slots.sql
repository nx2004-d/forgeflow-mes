-- Existing photographs keep their unclassified position.
SET @mould_slot_migration = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
            WHERE table_schema=DATABASE() AND table_name='badge_order_stage_photo' AND column_name='mould_slot'),
    'DO 0',
    'ALTER TABLE badge_order_stage_photo ADD COLUMN mould_slot VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL'
);
PREPARE mould_slot_migration FROM @mould_slot_migration;
EXECUTE mould_slot_migration;
DEALLOCATE PREPARE mould_slot_migration;

SET @mould_slot_index_migration = IF(
    EXISTS (SELECT 1 FROM information_schema.statistics
            WHERE table_schema=DATABASE() AND table_name='badge_order_stage_photo' AND index_name='idx_stage_photo_mould_slot'),
    'DO 0',
    'ALTER TABLE badge_order_stage_photo ADD INDEX idx_stage_photo_mould_slot(workorder_id,stage_id,attempt_no,mould_slot,photo_id)'
);
PREPARE mould_slot_index_migration FROM @mould_slot_index_migration;
EXECUTE mould_slot_index_migration;
DEALLOCATE PREPARE mould_slot_index_migration;
