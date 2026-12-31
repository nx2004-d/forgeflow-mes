-- Original packaging decisions remain immutable. Only approved receipts contribute to production.
SET @ddl := IF(EXISTS(SELECT 1 FROM information_schema.columns
    WHERE table_schema=DATABASE() AND table_name='mes_packaging_qc_batch' AND column_name='source_batch_id'),
    'SELECT 1',
    'ALTER TABLE mes_packaging_qc_batch
        ADD COLUMN rejected_quantity INT NULL,
        ADD COLUMN source_batch_id BIGINT NULL,
        ADD COLUMN release_kind VARCHAR(8) NULL,
        ADD UNIQUE KEY uk_packaging_qc_release (source_batch_id,release_kind),
        ADD CONSTRAINT fk_packaging_qc_source FOREIGN KEY (source_batch_id) REFERENCES mes_packaging_qc_batch(batch_id),
        ADD CONSTRAINT ck_packaging_qc_rejected CHECK (rejected_quantity IS NULL OR
            (rejected_quantity BETWEEN 0 AND actual_quantity AND (photo_pass=0 OR rejected_quantity=0))),
        ADD CONSTRAINT ck_packaging_qc_release CHECK (
            (source_batch_id IS NULL AND release_kind IS NULL) OR
            (source_batch_id IS NOT NULL AND release_kind IS NOT NULL AND release_kind IN (''INITIAL'',''RECHECK'')
              AND photo_pass=1 AND quantity_pass=1))');
PREPARE quality_lots_ddl FROM @ddl;
EXECUTE quality_lots_ddl;
DEALLOCATE PREPARE quality_lots_ddl;
