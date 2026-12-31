SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS badge_progress_upload (
 upload_id VARCHAR(36) NOT NULL PRIMARY KEY,
 actor_user_id BIGINT NOT NULL,
 request_hash CHAR(64) NOT NULL,
 source_kind VARCHAR(32) NOT NULL,
 original_name VARCHAR(255) NOT NULL,
 storage_key VARCHAR(255) NOT NULL,
 mime_type VARCHAR(64) NOT NULL,
 sha256 CHAR(64) NOT NULL,
 size_bytes BIGINT NOT NULL,
 width_px INT NOT NULL,
 height_px INT NOT NULL,
 external_processing_consent TINYINT(1) NOT NULL DEFAULT 0,
 analysis_state VARCHAR(32) NOT NULL DEFAULT 'STAGED',
 analysis_reason VARCHAR(1000) NULL,
 analysis_json MEDIUMTEXT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 KEY idx_progress_upload_actor(actor_user_id,created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS badge_progress_item (
 item_id VARCHAR(36) NOT NULL PRIMARY KEY,
 upload_id VARCHAR(36) NOT NULL,
 actor_user_id BIGINT NOT NULL,
 original_filename VARCHAR(255) NOT NULL,
 design_no VARCHAR(128) NULL,
 identification_source VARCHAR(32) NOT NULL,
 suggestion_json MEDIUMTEXT NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 KEY idx_progress_item_upload(upload_id),
 KEY idx_progress_item_design(design_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS badge_progress_operation (
 operation_id VARCHAR(36) NOT NULL PRIMARY KEY,
 actor_user_id BIGINT NOT NULL,
 item_id VARCHAR(36) NOT NULL,
 action_name VARCHAR(24) NOT NULL,
 request_hash CHAR(64) NOT NULL,
 workorder_id BIGINT NOT NULL,
 stage_id BIGINT NOT NULL,
 attempt_no INT NOT NULL,
 expected_version BIGINT NOT NULL,
 response_json MEDIUMTEXT NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 KEY idx_progress_operation_item(item_id,action_name),
 KEY idx_progress_operation_order(workorder_id,stage_id,attempt_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS badge_stage_evidence (
 evidence_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 item_id VARCHAR(36) NOT NULL,
 upload_id VARCHAR(36) NOT NULL,
 workorder_id BIGINT NOT NULL,
 stage_id BIGINT NOT NULL,
 attempt_no INT NOT NULL,
 kind VARCHAR(32) NOT NULL,
 reference_evidence_id BIGINT NULL,
 original_name VARCHAR(255) NOT NULL,
 storage_key VARCHAR(255) NOT NULL,
 mime_type VARCHAR(64) NOT NULL,
 sha256 CHAR(64) NOT NULL,
 size_bytes BIGINT NOT NULL,
 regions_json TEXT NULL,
 processing_method VARCHAR(32) NOT NULL,
 operation_id VARCHAR(36) NOT NULL,
 created_by BIGINT NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE KEY uk_stage_evidence_operation(operation_id),
 KEY idx_stage_evidence_order(workorder_id,stage_id,attempt_no,kind),
 KEY idx_stage_evidence_upload(upload_id),
 KEY idx_stage_evidence_reference(reference_evidence_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
