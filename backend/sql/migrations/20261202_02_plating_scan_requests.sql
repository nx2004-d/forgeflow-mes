SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS mes_plating_request (
    request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
    actor_id BIGINT NOT NULL,
    request_route VARCHAR(160) NOT NULL,
    payload_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    receipt_json MEDIUMTEXT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_plating_scan_review (
    review_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    stage_key VARCHAR(12) NOT NULL,
    lane VARCHAR(16) NOT NULL,
    batch_code VARCHAR(120) NOT NULL,
    plating_color VARCHAR(120) NOT NULL DEFAULT '',
    reason VARCHAR(500) NOT NULL,
    actor_id BIGINT NOT NULL,
    actor_name VARCHAR(64) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_plating_scan_review_stage (stage_key, review_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
