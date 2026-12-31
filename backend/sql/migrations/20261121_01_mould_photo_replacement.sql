-- A replacement hides earlier photos for the same attempt without removing their evidence.
SET @mould_photo_replacement_migration = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
            WHERE table_schema=DATABASE() AND table_name='badge_order_stage_photo' AND column_name='replacement'),
    'DO 0',
    'ALTER TABLE badge_order_stage_photo ADD COLUMN replacement TINYINT NOT NULL DEFAULT 0'
);
PREPARE mould_photo_replacement_migration FROM @mould_photo_replacement_migration;
EXECUTE mould_photo_replacement_migration;
DEALLOCATE PREPARE mould_photo_replacement_migration;
