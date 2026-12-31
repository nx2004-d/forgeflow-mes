-- Preserve the identity of each real workbench receipt linked to the stage ledger.
CREATE TABLE IF NOT EXISTS mes_stage_exception_native_receipt (
    native_type VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    native_id BIGINT NOT NULL,
    case_id BIGINT NOT NULL,
    PRIMARY KEY (native_type,native_id),
    UNIQUE KEY uk_stage_exception_native_case (case_id),
    CONSTRAINT fk_stage_exception_native_case FOREIGN KEY (case_id) REFERENCES mes_stage_exception_case(case_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

INSERT INTO sys_config(config_name,config_key,config_value,config_type,create_by,create_time)
SELECT '工序交接启用','forgeflow.flow.stageHandoffs.enabled','false','Y','migration',NOW()
WHERE NOT EXISTS(SELECT 1 FROM sys_config WHERE config_key='forgeflow.flow.stageHandoffs.enabled');
