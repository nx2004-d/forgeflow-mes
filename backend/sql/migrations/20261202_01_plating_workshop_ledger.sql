SET NAMES utf8mb4;

SET @ddl := IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='mes_plating_dispatch_line' AND column_name='plating_color'),
    'SELECT 1','ALTER TABLE mes_plating_dispatch_line ADD COLUMN plating_color VARCHAR(120) NULL AFTER source_batch, ADD COLUMN batch_kind VARCHAR(12) NULL AFTER plating_color');
PREPARE plating_ddl FROM @ddl;
EXECUTE plating_ddl;
DEALLOCATE PREPARE plating_ddl;

SET @ddl := IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='mes_plating_return_line' AND column_name='replate_dispatch_id'),
    'SELECT 1','ALTER TABLE mes_plating_return_line ADD COLUMN replate_dispatch_id BIGINT NULL AFTER source_return_line_id, ADD KEY idx_plating_replate_return (replate_dispatch_id)');
PREPARE plating_ddl FROM @ddl;
EXECUTE plating_ddl;
DEALLOCATE PREPARE plating_ddl;

SET @ddl := IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='mes_plating_handoff' AND column_name='next_receiver_id'),
    'SELECT 1','ALTER TABLE mes_plating_handoff ADD COLUMN next_receiver_id BIGINT NULL AFTER next_stage_name');
PREPARE plating_ddl FROM @ddl;
EXECUTE plating_ddl;
DEALLOCATE PREPARE plating_ddl;

CREATE TABLE IF NOT EXISTS mes_plating_replate_dispatch (
 replate_dispatch_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 source_return_line_id BIGINT NOT NULL,
 target_type VARCHAR(24) NOT NULL,
 supplier_name VARCHAR(120) NULL,
 quantity BIGINT NOT NULL,
 sent_at DATETIME NOT NULL,
 expected_return_at DATETIME NULL,
 actor_id BIGINT NOT NULL,
 operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE KEY uk_plating_replate_dispatch_op (operation_id),
 KEY idx_plating_replate_dispatch_source (source_return_line_id,replate_dispatch_id),
 CONSTRAINT fk_plating_replate_dispatch_source FOREIGN KEY (source_return_line_id) REFERENCES mes_plating_return_line(return_line_id),
 CONSTRAINT chk_plating_replate_target CHECK ((target_type='INTERNAL' AND supplier_name IS NULL) OR
     (target_type IN ('ORIGINAL_SUPPLIER','OTHER_SUPPLIER') AND supplier_name IS NOT NULL)),
 CONSTRAINT chk_plating_replate_qty CHECK (quantity>0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_plating_handoff_review (
 review_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 handoff_line_id BIGINT NOT NULL,
 discrepancy_quantity BIGINT NOT NULL,
 note VARCHAR(500) NOT NULL,
 actor_id BIGINT NOT NULL,
 operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE KEY uk_plating_handoff_review_op (operation_id),
 KEY idx_plating_handoff_review_line (handoff_line_id,review_id),
 CONSTRAINT fk_plating_handoff_review_line FOREIGN KEY (handoff_line_id) REFERENCES mes_plating_handoff_line(handoff_line_id),
 CONSTRAINT chk_plating_handoff_review_qty CHECK (discrepancy_quantity>0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_plating_route_confirmation (
 stage_id BIGINT NOT NULL PRIMARY KEY,
 next_stage_id BIGINT NOT NULL,
 actor_id BIGINT NOT NULL,
 note VARCHAR(500) NOT NULL,
 confirmed_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 CONSTRAINT fk_plating_confirmed_route_stage FOREIGN KEY (stage_id) REFERENCES badge_order_stage(stage_id),
 CONSTRAINT fk_plating_confirmed_route_next FOREIGN KEY (next_stage_id) REFERENCES badge_order_stage(stage_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
