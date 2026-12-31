-- Preserve historical reviews and allow actual counts above the planned batch quantity.
SET @stamping_quantity_change = IF(
    EXISTS (
        SELECT 1 FROM information_schema.TABLE_CONSTRAINTS
        WHERE CONSTRAINT_SCHEMA = DATABASE()
          AND TABLE_NAME = 'mes_stamping_batch'
          AND CONSTRAINT_NAME = 'ck_stamping_batch_quantity_match'
    ),
    'DO 0',
    'ALTER TABLE mes_stamping_batch
        DROP CHECK ck_stamping_batch_quantity,
        ADD CONSTRAINT ck_stamping_batch_quantity_match CHECK (
            expected_quantity > 0 AND actual_quantity >= 0
            AND shortage_quantity = GREATEST(expected_quantity - actual_quantity, 0)
            AND quantity_pass = (expected_quantity = actual_quantity)
        )'
);
PREPARE stamping_quantity_change FROM @stamping_quantity_change;
EXECUTE stamping_quantity_change;
DEALLOCATE PREPARE stamping_quantity_change;
