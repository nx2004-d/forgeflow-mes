SET NAMES utf8mb4;

-- Append-only review events; no production-flow changes or image storage.
CREATE TABLE IF NOT EXISTS badge_visual_annotation (
 annotation_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 event_key CHAR(64) NOT NULL,
 case_key CHAR(64) NOT NULL,
 item_id VARCHAR(36) NULL,
 label_scope VARCHAR(24) NOT NULL,
 source_kind VARCHAR(32) NOT NULL,
 source_id VARCHAR(80) NOT NULL,
 reference_kind VARCHAR(32) NOT NULL,
 reference_id VARCHAR(80) NOT NULL,
 workorder_id BIGINT NOT NULL,
 serial_no BIGINT NOT NULL,
 source_sha256 CHAR(64) NOT NULL,
 reference_sha256 CHAR(64) NOT NULL,
 review_status VARCHAR(24) NOT NULL,
 rationale TEXT NULL,
 label_source VARCHAR(32) NOT NULL,
 actor_user_id BIGINT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE KEY uk_visual_annotation_event(event_key),
 KEY idx_visual_annotation_source(source_sha256,serial_no),
 KEY idx_visual_annotation_case(case_key,annotation_id),
 KEY idx_visual_annotation_order(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
