-- Optional operator note stored with each current-round mould photograph.
SET @mould_photo_remark_migration = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
            WHERE table_schema=DATABASE() AND table_name='badge_order_stage_photo' AND column_name='remark'),
    'DO 0',
    'ALTER TABLE badge_order_stage_photo ADD COLUMN remark VARCHAR(500) NULL'
);
PREPARE mould_photo_remark_migration FROM @mould_photo_remark_migration;
EXECUTE mould_photo_remark_migration;
DEALLOCATE PREPARE mould_photo_remark_migration;
