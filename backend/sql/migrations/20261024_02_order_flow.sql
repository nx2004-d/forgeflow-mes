-- MySQL 8. Maintenance window, backup first. Run the read-only preflight first.
-- The procedure aborts BEFORE DDL when history contains duplicate order numbers.
-- MySQL DDL auto-commits: retain completed additive changes on failure and rerun after review.
DROP PROCEDURE IF EXISTS forgeflow_migrate_order_flow_20261024;
DELIMITER $
CREATE PROCEDURE forgeflow_migrate_order_flow_20261024()
BEGIN
 IF EXISTS (SELECT 1 FROM pro_workorder GROUP BY workorder_code HAVING COUNT(*) > 1) THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Duplicate workorder codes: review preflight; no history was modified';
 END IF;
 IF (SELECT COUNT(*) FROM sys_auto_code_rule WHERE rule_code = 'WORKORDER_CODE') <> 1 THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'WORKORDER_CODE rule must exist exactly once';
 END IF;
 IF NOT EXISTS (SELECT 1 FROM md_item WHERE item_id = 10022 AND item_code = 'CUSTOM-ORDER' AND unit_of_measure = 'PCS' AND enable_flag = 'Y') THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Verify standard CUSTOM-ORDER product 10022 before migration';
 END IF;
 IF NOT EXISTS (SELECT 1 FROM information_schema.statistics WHERE table_schema = DATABASE() AND table_name = 'pro_workorder' AND index_name = 'uk_workorder_code') THEN
  ALTER TABLE pro_workorder ADD UNIQUE KEY uk_workorder_code(workorder_code);
 END IF;
 ALTER TABLE pro_workorder MODIFY request_date DATETIME NULL COMMENT '需求日期，NULL 表示尚未填写';
END$$
DELIMITER ;
CALL forgeflow_migrate_order_flow_20261024();
DROP PROCEDURE forgeflow_migrate_order_flow_20261024;
-- Additive Phase 1 tables. Never import a clean-install dump into an existing database.
CREATE TABLE IF NOT EXISTS badge_order_flow (
 flow_id BIGINT NOT NULL AUTO_INCREMENT,
 workorder_id BIGINT NOT NULL,
 flow_status VARCHAR(32) NOT NULL,
 current_stage_id BIGINT NULL,
 qr_payload VARCHAR(512) NOT NULL,
 create_operation_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 created_by BIGINT NOT NULL,
 version BIGINT NOT NULL DEFAULT 0,
 created_at DATETIME NOT NULL,
 started_at DATETIME NULL,
 closed_at DATETIME NULL,
 updated_at DATETIME NOT NULL,
 template_version VARCHAR(32) NULL,
 PRIMARY KEY (flow_id),
 UNIQUE KEY uk_flow_workorder (workorder_id),
 UNIQUE KEY uk_flow_create_operation (create_operation_id),
 KEY idx_flow_status_updated (flow_status, updated_at),
 CONSTRAINT fk_flow_workorder FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS badge_order_stage (
 stage_id BIGINT NOT NULL AUTO_INCREMENT,
 flow_id BIGINT NOT NULL,
 workorder_id BIGINT NOT NULL,
 seq_no INT NOT NULL,
 workshop_id BIGINT NOT NULL,
 workshop_code_snapshot VARCHAR(64) NOT NULL,
 workshop_name_snapshot VARCHAR(255) NOT NULL,
 workstation_id BIGINT NULL,
 stage_status VARCHAR(32) NOT NULL,
 attempt_no INT NOT NULL DEFAULT 1,
 handed_off_at DATETIME NULL,
 received_at DATETIME NULL,
 completed_at DATETIME NULL,
 received_by BIGINT NULL,
 completed_by BIGINT NULL,
 updated_at DATETIME NOT NULL,
 PRIMARY KEY (stage_id),
 UNIQUE KEY uk_stage_sequence (flow_id, seq_no),
 KEY idx_stage_department_status (workshop_id, stage_status),
 KEY idx_stage_workorder (workorder_id),
 CONSTRAINT fk_stage_flow FOREIGN KEY (flow_id) REFERENCES badge_order_flow(flow_id),
 CONSTRAINT fk_stage_workorder FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS badge_order_flow_event (
 event_id BIGINT NOT NULL AUTO_INCREMENT,
 flow_id BIGINT NOT NULL,
 workorder_id BIGINT NOT NULL,
 stage_id BIGINT NULL,
 event_type VARCHAR(40) NOT NULL,
 attempt_no INT NULL,
 from_status VARCHAR(32) NULL,
 to_status VARCHAR(32) NULL,
 actor_user_id BIGINT NULL,
 actor_workshop_id BIGINT NULL,
 remark VARCHAR(1000) NULL,
 operation_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 source VARCHAR(24) NOT NULL,
 created_at DATETIME NOT NULL,
 PRIMARY KEY (event_id),
 UNIQUE KEY uk_flow_event_operation (workorder_id, operation_id),
 KEY idx_event_order (workorder_id, event_id),
 KEY idx_event_stage_time (stage_id, created_at),
 CONSTRAINT fk_event_flow FOREIGN KEY (flow_id) REFERENCES badge_order_flow(flow_id),
 CONSTRAINT fk_event_stage FOREIGN KEY (stage_id) REFERENCES badge_order_stage(stage_id),
 CONSTRAINT fk_event_workorder FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
