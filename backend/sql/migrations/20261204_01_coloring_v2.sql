-- Coloring workbench v2: independent data source with a dedicated /api/coloring namespace.
-- The job table keeps workorder_id so a completed report can advance the main work order
-- and the progress board, but all coloring business data lives in these new tables.
-- Apply to an existing installation before starting the updated backend. Fresh installs
-- use forgeflow_schema.sql, which contains the same structures.

CREATE TABLE IF NOT EXISTS mes_coloring_job (
    job_id BIGINT NOT NULL AUTO_INCREMENT,
    workorder_id BIGINT NOT NULL,
    stage_id BIGINT NULL,
    order_no VARCHAR(64) NOT NULL,
    design_no VARCHAR(128) NULL,
    style_name VARCHAR(255) NULL,
    model VARCHAR(128) NULL,
    batch_no VARCHAR(96) NOT NULL,
    source_type VARCHAR(24) NOT NULL DEFAULT 'SCAN',
    source_record_id VARCHAR(128) NOT NULL,
    qr_payload VARCHAR(2000) NULL,
    quantity INT NOT NULL,
    received_qty INT NULL,
    color_name VARCHAR(128) NULL,
    color_code VARCHAR(128) NULL,
    remark VARCHAR(1000) NULL,
    status VARCHAR(24) NOT NULL DEFAULT 'WAIT_RECEIVE',
    created_by BIGINT NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (job_id),
    UNIQUE KEY uk_coloring_job_source (source_type, source_record_id),
    KEY idx_coloring_job_order (workorder_id),
    KEY idx_coloring_job_status (status, created_at),
    CONSTRAINT fk_coloring_job_workorder FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id),
    CONSTRAINT ck_coloring_job_qty CHECK (quantity > 0 AND (received_qty IS NULL OR received_qty > 0)),
    CONSTRAINT ck_coloring_job_status CHECK (status IN ('WAIT_RECEIVE','WAIT_ASSIGN','WAIT_INSPECT','WAIT_REPORT','REWORK','DONE'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- One row per add/append action. Never overwrite: history is append-only for traceability.
CREATE TABLE IF NOT EXISTS mes_coloring_assignment (
    assignment_id BIGINT NOT NULL AUTO_INCREMENT,
    job_id BIGINT NOT NULL,
    operation_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    worker_name VARCHAR(128) NOT NULL,
    quantity INT NOT NULL,
    actor_user_id BIGINT NOT NULL,
    actor_name VARCHAR(128) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (assignment_id),
    UNIQUE KEY uk_coloring_assign_op (operation_id),
    KEY idx_coloring_assign_job (job_id, assignment_id),
    CONSTRAINT fk_coloring_assign_job FOREIGN KEY (job_id) REFERENCES mes_coloring_job(job_id),
    CONSTRAINT ck_coloring_assign_qty CHECK (quantity > 0),
    CONSTRAINT ck_coloring_assign_name CHECK (CHAR_LENGTH(worker_name) BETWEEN 1 AND 128)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_coloring_inspection (
    inspection_id BIGINT NOT NULL AUTO_INCREMENT,
    job_id BIGINT NOT NULL,
    operation_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    passed_qty INT NOT NULL,
    rejected_qty INT NOT NULL DEFAULT 0,
    rework_qty INT NOT NULL DEFAULT 0,
    reason VARCHAR(1000) NULL,
    actor_user_id BIGINT NOT NULL,
    actor_name VARCHAR(128) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (inspection_id),
    UNIQUE KEY uk_coloring_inspect_op (operation_id),
    KEY idx_coloring_inspect_job (job_id, inspection_id),
    CONSTRAINT fk_coloring_inspect_job FOREIGN KEY (job_id) REFERENCES mes_coloring_job(job_id),
    CONSTRAINT ck_coloring_inspect_qty CHECK (passed_qty >= 0 AND rejected_qty >= 0 AND rework_qty >= 0
        AND rework_qty <= rejected_qty)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_coloring_report (
    report_id BIGINT NOT NULL AUTO_INCREMENT,
    job_id BIGINT NOT NULL,
    inspection_id BIGINT NOT NULL,
    operation_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    quantity INT NOT NULL,
    flow_advanced TINYINT(1) NOT NULL DEFAULT 0,
    actor_user_id BIGINT NOT NULL,
    actor_name VARCHAR(128) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (report_id),
    UNIQUE KEY uk_coloring_report_op (operation_id),
    UNIQUE KEY uk_coloring_report_inspect (inspection_id),
    KEY idx_coloring_report_job (job_id),
    CONSTRAINT fk_coloring_report_job FOREIGN KEY (job_id) REFERENCES mes_coloring_job(job_id),
    CONSTRAINT fk_coloring_report_inspect FOREIGN KEY (inspection_id) REFERENCES mes_coloring_inspection(inspection_id),
    CONSTRAINT ck_coloring_report_qty CHECK (quantity > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- The coloring workstation account is intentionally NOT created here. Shipping a
-- fixed account would publish a known credential to every installation, so the
-- operator account is provisioned after deployment instead:
--   scripts/provision-coloring-account.ps1 (creates it through the standard
--   /system/user endpoint and grants the coloring_operator role), or manually in
--   the system user management screen by assigning the 上色作业员 role.
-- The role and the mes:coloring:work permission are created by
-- 20261201_01_coloring_work.sql, so authorization works as soon as an operator
-- account holds that role.
