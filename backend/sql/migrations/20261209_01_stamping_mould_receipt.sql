CREATE TABLE IF NOT EXISTS mes_stamping_mould_receipt (
    receipt_id BIGINT NOT NULL AUTO_INCREMENT,
    workorder_id BIGINT NOT NULL,
    stage_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    received_sets INT NOT NULL,
    appearance_passed TINYINT NOT NULL,
    reason VARCHAR(500) NOT NULL,
    received_by BIGINT NOT NULL,
    received_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (receipt_id),
    UNIQUE KEY uk_stamping_mould_operation (workorder_id, operation_id),
    KEY idx_stamping_mould_attempt (stage_id, attempt_no, receipt_id),
    CONSTRAINT fk_stamping_mould_order FOREIGN KEY (workorder_id) REFERENCES mes_stamping_order(workorder_id),
    CONSTRAINT fk_stamping_mould_stage FOREIGN KEY (stage_id) REFERENCES badge_order_stage(stage_id),
    CONSTRAINT ck_stamping_mould_receipt CHECK (
        attempt_no > 0 AND received_sets > 0 AND appearance_passed IN (0, 1)
        AND (appearance_passed = 1 OR CHAR_LENGTH(TRIM(reason)) > 0)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
