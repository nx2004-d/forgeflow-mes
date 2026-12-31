SET NAMES utf8mb4;

-- Private review queue only. No changes to order, stage or flow state.
CREATE TABLE IF NOT EXISTS badge_recognition_review_task (
 task_id CHAR(36) NOT NULL PRIMARY KEY,
 created_by BIGINT NOT NULL,
 create_operation_id CHAR(36) NOT NULL,
 request_hash CHAR(64) NOT NULL,
 source_sha256 CHAR(64) NOT NULL,
 analysis_sha256 CHAR(64) NOT NULL,
 source_storage_key VARCHAR(80) NOT NULL,
 mime_type VARCHAR(32) NOT NULL,
 scene VARCHAR(60) NOT NULL,
 reason VARCHAR(500) NOT NULL,
 roi_json TEXT NULL,
 original_media_sha256 CHAR(64) NULL,
 frame_time_ms BIGINT NULL,
 status VARCHAR(24) NOT NULL DEFAULT 'PENDING',
 version BIGINT NOT NULL DEFAULT 0,
 resolution_operation_id CHAR(36) NULL,
 resolution_request_hash CHAR(64) NULL,
 resolution_by BIGINT NULL,
 resolution_outcome VARCHAR(24) NULL,
 resolution_annotation_id BIGINT NULL,
 resolution_reason VARCHAR(500) NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 resolved_at DATETIME NULL,
 UNIQUE KEY uk_recognition_task_create(created_by,create_operation_id),
 UNIQUE KEY uk_recognition_task_resolve(resolution_by,resolution_operation_id),
 KEY idx_recognition_task_owner_status(created_by,status,created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
