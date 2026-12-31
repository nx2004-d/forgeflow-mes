SET NAMES utf8mb4;

-- Existing registrations enter the pending review queue.
SET @mould_intake_review_migration = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
            WHERE table_schema=DATABASE() AND table_name='mes_mould_intake' AND column_name='review_status'),
    'DO 0',
    'ALTER TABLE mes_mould_intake
        ADD COLUMN serial_no VARCHAR(18) NULL,
        ADD COLUMN design_no VARCHAR(128) NULL,
        ADD COLUMN review_status VARCHAR(12) NOT NULL DEFAULT ''PENDING'',
        ADD COLUMN reviewed_by BIGINT NULL,
        ADD COLUMN reviewer VARCHAR(64) NULL,
        ADD COLUMN reviewed_at DATETIME NULL,
        ADD COLUMN review_note VARCHAR(500) NULL,
        ADD KEY idx_mould_intake_review(review_status,intake_id)'
);
PREPARE mould_intake_review_migration FROM @mould_intake_review_migration;
EXECUTE mould_intake_review_migration;
DEALLOCATE PREPARE mould_intake_review_migration;
