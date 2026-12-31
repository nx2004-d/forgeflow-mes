-- Old reviews remain visible in history. Never infer their source from today's balances.
SET @ddl := IF(EXISTS(SELECT 1 FROM information_schema.columns
    WHERE table_schema=DATABASE() AND table_name='mes_ops_batch_review' AND column_name='basis_hash'),
    'SELECT 1',
    'ALTER TABLE mes_ops_batch_review ADD COLUMN basis_hash CHAR(64) NULL AFTER unresolved_qty');
PREPARE review_ddl FROM @ddl;
EXECUTE review_ddl;
DEALLOCATE PREPARE review_ddl;
