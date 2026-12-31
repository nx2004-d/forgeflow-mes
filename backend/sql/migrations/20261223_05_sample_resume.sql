-- Preserve an unaffected bulk task when an approved downstream change requires new samples.
CREATE TABLE IF NOT EXISTS mes_sample_resume (
    workorder_id BIGINT PRIMARY KEY,
    first_seq INT NOT NULL,
    resume_stage_id BIGINT NULL,
    revision INT NOT NULL,
    FOREIGN KEY(workorder_id) REFERENCES mes_order_execution(workorder_id),
    FOREIGN KEY(resume_stage_id) REFERENCES badge_order_stage(stage_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
