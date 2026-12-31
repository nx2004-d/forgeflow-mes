-- Additive history import journal. No business rows are modified by this migration.
CREATE TABLE IF NOT EXISTS history_import_authority (
 db_principal VARCHAR(288) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL PRIMARY KEY,
 actor_user_id BIGINT NOT NULL, enabled TINYINT NOT NULL DEFAULT 0,
 CONSTRAINT fk_history_authority_user FOREIGN KEY(actor_user_id) REFERENCES sys_user(user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS history_import_batch (
 source_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
 archive_key VARCHAR(160) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 state VARCHAR(24) NOT NULL, quantity_policy VARCHAR(16) NOT NULL, started_by BIGINT NOT NULL, created_at DATETIME NOT NULL, updated_at DATETIME NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS history_import_auxiliary (
 source_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 source_sheet VARCHAR(128) NOT NULL, source_row INT NOT NULL, raw_record JSON NOT NULL,
 PRIMARY KEY(source_sha256,source_sheet,source_row),
 CONSTRAINT fk_history_aux_batch FOREIGN KEY(source_sha256) REFERENCES history_import_batch(source_sha256)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS history_import_asset (
 source_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 source_sheet VARCHAR(128) NOT NULL, anchor_index INT NOT NULL, source_row INT NOT NULL,
 asset_kind VARCHAR(16) NOT NULL, source_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 anchor_json JSON NOT NULL, workorder_id BIGINT NULL, artwork_id BIGINT NULL,
 reference_key VARCHAR(200) CHARACTER SET ascii COLLATE ascii_bin NULL,
 state VARCHAR(16) NOT NULL, error_code VARCHAR(128) NULL,
 PRIMARY KEY(source_sha256,source_sheet,anchor_index),
 UNIQUE KEY uk_history_asset_artwork(artwork_id),
 CONSTRAINT fk_history_asset_batch FOREIGN KEY(source_sha256) REFERENCES history_import_batch(source_sha256),
 CONSTRAINT fk_history_asset_order FOREIGN KEY(workorder_id) REFERENCES pro_workorder(workorder_id),
 CONSTRAINT fk_history_asset_artwork FOREIGN KEY(artwork_id) REFERENCES pro_workorder_artwork(artwork_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS history_import_audit (
 audit_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 source_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 actor_user_id BIGINT NOT NULL, action VARCHAR(32) NOT NULL, details_json JSON NOT NULL, created_at DATETIME NOT NULL,
 CONSTRAINT fk_history_audit_batch FOREIGN KEY(source_sha256) REFERENCES history_import_batch(source_sha256)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
-- Explicit role assignment required; no automatic grants.
INSERT INTO sys_menu(menu_name,parent_id,order_num,menu_type,visible,status,perms,create_by,create_time)
SELECT '历史订单导入',COALESCE((SELECT MIN(parent_id) FROM sys_menu WHERE perms='mes:pro:workorder:list'),0),95,'F','0','0','mes:order:history:import','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms='mes:order:history:import');
