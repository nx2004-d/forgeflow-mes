-- The last release binds the actual finished-product evidence. Never invent it on upgrade.
SET @ddl := IF(EXISTS(SELECT 1 FROM information_schema.columns
    WHERE table_schema=DATABASE() AND table_name='mes_packaging_qc_batch' AND column_name='final_photo_id'),
    'SELECT 1',
    'ALTER TABLE mes_packaging_qc_batch
        ADD COLUMN final_photo_id BIGINT NULL,
        ADD COLUMN review_version BIGINT NULL,
        ADD UNIQUE KEY uk_packaging_final_photo (final_photo_id)');
PREPARE packaging_ddl FROM @ddl;
EXECUTE packaging_ddl;
DEALLOCATE PREPARE packaging_ddl;
