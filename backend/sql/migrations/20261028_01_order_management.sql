-- Order management v1. Apply after all 20261024 migrations, during an approved maintenance window.
-- Additive/repeatable; does not assign serials to existing orders or grant roles.
SET NAMES utf8mb4;
DROP PROCEDURE IF EXISTS forgeflow_order_management_20261028;
DELIMITER $$
CREATE PROCEDURE forgeflow_order_management_20261028()
BEGIN
 IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pro_workorder' AND column_name='serial_no') THEN
  ALTER TABLE pro_workorder ADD COLUMN serial_no BIGINT NULL;
 END IF;
 IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pro_workorder' AND column_name='serial_origin') THEN
  ALTER TABLE pro_workorder ADD COLUMN serial_origin VARCHAR(16) NULL;
 END IF;
 IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pro_workorder' AND column_name='design_no') THEN
  ALTER TABLE pro_workorder ADD COLUMN design_no VARCHAR(128) NULL;
 END IF;
 IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pro_workorder' AND column_name='data_version') THEN
  ALTER TABLE pro_workorder ADD COLUMN data_version BIGINT NOT NULL DEFAULT 0;
 END IF;
 IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pro_workorder' AND column_name='production_sheet_version') THEN
  ALTER TABLE pro_workorder ADD COLUMN production_sheet_version VARCHAR(32) NULL;
 END IF;
 IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pro_workorder' AND column_name='business_order_type') THEN
  ALTER TABLE pro_workorder ADD COLUMN business_order_type VARCHAR(32) NULL;
 END IF;
 IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pro_workorder' AND column_name='order_date') THEN
  ALTER TABLE pro_workorder ADD COLUMN order_date DATE NULL;
 END IF;
 IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pro_workorder' AND column_name='purchase_order_no') THEN
  ALTER TABLE pro_workorder ADD COLUMN purchase_order_no VARCHAR(128) NULL;
 END IF;
 IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pro_workorder' AND column_name='delivery_note') THEN
  ALTER TABLE pro_workorder ADD COLUMN delivery_note VARCHAR(128) NULL;
 END IF;
 IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pro_workorder' AND column_name='business_process_note') THEN
  ALTER TABLE pro_workorder ADD COLUMN business_process_note VARCHAR(128) NULL;
 END IF;
 IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pro_workorder' AND column_name='packaging_requirements') THEN
  ALTER TABLE pro_workorder ADD COLUMN packaging_requirements VARCHAR(500) NULL;
 END IF;
 IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pro_workorder' AND column_name='process_requirements') THEN
  ALTER TABLE pro_workorder ADD COLUMN process_requirements VARCHAR(500) NULL;
 END IF;
 IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pro_workorder' AND column_name='polishing_requirements') THEN
  ALTER TABLE pro_workorder ADD COLUMN polishing_requirements VARCHAR(500) NULL;
 END IF;
 IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pro_workorder' AND column_name='plating_requirements') THEN
  ALTER TABLE pro_workorder ADD COLUMN plating_requirements VARCHAR(500) NULL;
 END IF;
 IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pro_workorder' AND column_name='accessory_requirements') THEN
  ALTER TABLE pro_workorder ADD COLUMN accessory_requirements VARCHAR(500) NULL;
 END IF;
 IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pro_workorder' AND column_name='back_requirements') THEN
  ALTER TABLE pro_workorder ADD COLUMN back_requirements VARCHAR(500) NULL;
 END IF;
 IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pro_workorder' AND column_name='size_description') THEN
  ALTER TABLE pro_workorder ADD COLUMN size_description VARCHAR(255) NULL;
 END IF;
 IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pro_workorder' AND column_name='material_description') THEN
  ALTER TABLE pro_workorder ADD COLUMN material_description VARCHAR(255) NULL;
 END IF;
 IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pro_workorder' AND column_name='thickness_description') THEN
  ALTER TABLE pro_workorder ADD COLUMN thickness_description VARCHAR(255) NULL;
 END IF;
 IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pro_workorder' AND column_name='production_instructions') THEN
  ALTER TABLE pro_workorder ADD COLUMN production_instructions TEXT NULL;
 END IF;
 IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pro_workorder' AND column_name='quantity_specified') THEN
  ALTER TABLE pro_workorder ADD COLUMN quantity_specified TINYINT NULL;
 END IF;
 IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='badge_order_flow' AND column_name='create_request_hash') THEN
  ALTER TABLE badge_order_flow ADD COLUMN create_request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL;
 END IF;
 IF NOT EXISTS (SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='pro_workorder' AND index_name='uk_workorder_serial') THEN
  ALTER TABLE pro_workorder ADD UNIQUE KEY uk_workorder_serial (serial_no);
 END IF;
 IF NOT EXISTS (SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='pro_workorder' AND index_name='idx_workorder_design') THEN
  ALTER TABLE pro_workorder ADD KEY idx_workorder_design (design_no);
 END IF;
 IF NOT EXISTS (SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='pro_workorder' AND index_name='idx_workorder_client_date') THEN
  ALTER TABLE pro_workorder ADD KEY idx_workorder_client_date (client_code,order_date);
 END IF;
 IF NOT EXISTS (SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='pro_workorder' AND index_name='idx_workorder_due') THEN
  ALTER TABLE pro_workorder ADD KEY idx_workorder_due (request_date);
 END IF;
END$$
DELIMITER ;
CALL forgeflow_order_management_20261028();
DROP PROCEDURE forgeflow_order_management_20261028;

CREATE TABLE IF NOT EXISTS pro_workorder_serial_sequence (
 sequence_key VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
 current_value BIGINT NOT NULL,
 CONSTRAINT ck_order_sequence CHECK (current_value>=100000)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
-- A counter, not 100000 empty orders. Never reset an existing counter.
INSERT IGNORE INTO pro_workorder_serial_sequence(sequence_key,current_value) VALUES ('ORDER',100000);

CREATE TABLE IF NOT EXISTS pro_workorder_finance (
 workorder_id BIGINT NOT NULL PRIMARY KEY,
 unit_price DECIMAL(18,4) NULL,
 mold_fee DECIMAL(18,2) NULL,
 sample_amount DECIMAL(18,2) NULL COMMENT 'Excel 打样: independent entered value; no inferred calculation',
 freight DECIMAL(18,2) NULL,
 amount DECIMAL(18,2) NULL,
 amount_with_sample_freight DECIMAL(18,2) NULL,
 paid_amount DECIMAL(18,2) NULL,
 payment_reference VARCHAR(512) NULL,
 currency_code CHAR(3) NULL,
 finance_note VARCHAR(2000) NULL,
 finance_version BIGINT NOT NULL DEFAULT 0,
 updated_by BIGINT NULL,
 updated_at DATETIME NULL,
 CONSTRAINT fk_order_finance_workorder FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS pro_workorder_change_operation (
 workorder_id BIGINT NOT NULL,
 operation_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 actor_user_id BIGINT NOT NULL,
 action_name VARCHAR(32) NOT NULL,
 request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 result_version BIGINT NOT NULL,
 before_json JSON NULL,
 after_json JSON NULL,
 reason VARCHAR(1000) NULL,
 created_at DATETIME NOT NULL,
 PRIMARY KEY (workorder_id,operation_id),
 CONSTRAINT fk_order_change_workorder FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS pro_workorder_artwork (
 artwork_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 workorder_id BIGINT NOT NULL,
 upload_operation_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 uploaded_by BIGINT NOT NULL,
 original_name VARCHAR(255) NOT NULL,
 storage_key VARCHAR(160) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 mime_type VARCHAR(32) NOT NULL,
 size_bytes BIGINT NOT NULL,
 sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 width_px INT NOT NULL,
 height_px INT NOT NULL,
 sort_order INT NOT NULL DEFAULT 0,
 caption VARCHAR(500) NULL,
 status VARCHAR(16) NOT NULL,
 created_at DATETIME NOT NULL,
 deleted_at DATETIME NULL,
 deleted_by BIGINT NULL,
 UNIQUE KEY uk_order_artwork_upload (workorder_id,upload_operation_id),
 UNIQUE KEY uk_order_artwork_storage (storage_key),
 KEY idx_order_artwork_ready (workorder_id,status,sort_order,artwork_id),
 CONSTRAINT fk_order_artwork_workorder FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Explicit role assignment required; no automatic grants.
INSERT INTO sys_menu(menu_name,parent_id,order_num,menu_type,visible,status,perms,create_by,create_time)
SELECT '生产中修改生产单',COALESCE((SELECT MIN(parent_id) FROM sys_menu WHERE perms='mes:pro:workorder:list'),0),95,'F','0','0','mes:order:edit:production','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms='mes:order:edit:production');
INSERT INTO sys_menu(menu_name,parent_id,order_num,menu_type,visible,status,perms,create_by,create_time)
SELECT '查看订单财务',COALESCE((SELECT MIN(parent_id) FROM sys_menu WHERE perms='mes:pro:workorder:list'),0),95,'F','0','0','mes:order:finance:read','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms='mes:order:finance:read');
INSERT INTO sys_menu(menu_name,parent_id,order_num,menu_type,visible,status,perms,create_by,create_time)
SELECT '修改订单财务',COALESCE((SELECT MIN(parent_id) FROM sys_menu WHERE perms='mes:pro:workorder:list'),0),95,'F','0','0','mes:order:finance:edit','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms='mes:order:finance:edit');
INSERT INTO sys_menu(menu_name,parent_id,order_num,menu_type,visible,status,perms,create_by,create_time)
SELECT '打印生产单',COALESCE((SELECT MIN(parent_id) FROM sys_menu WHERE perms='mes:pro:workorder:list'),0),95,'F','0','0','mes:order:print','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms='mes:order:print');
INSERT INTO sys_menu(menu_name,parent_id,order_num,menu_type,visible,status,perms,create_by,create_time)
SELECT '查看订单图稿',COALESCE((SELECT MIN(parent_id) FROM sys_menu WHERE perms='mes:pro:workorder:list'),0),95,'F','0','0','mes:order:artwork:read','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms='mes:order:artwork:read');
INSERT INTO sys_menu(menu_name,parent_id,order_num,menu_type,visible,status,perms,create_by,create_time)
SELECT '上传订单图稿',COALESCE((SELECT MIN(parent_id) FROM sys_menu WHERE perms='mes:pro:workorder:list'),0),95,'F','0','0','mes:order:artwork:upload','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms='mes:order:artwork:upload');
INSERT INTO sys_menu(menu_name,parent_id,order_num,menu_type,visible,status,perms,create_by,create_time)
SELECT '下载订单图稿',COALESCE((SELECT MIN(parent_id) FROM sys_menu WHERE perms='mes:pro:workorder:list'),0),95,'F','0','0','mes:order:artwork:download','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms='mes:order:artwork:download');
INSERT INTO sys_menu(menu_name,parent_id,order_num,menu_type,visible,status,perms,create_by,create_time)
SELECT '删除订单图稿',COALESCE((SELECT MIN(parent_id) FROM sys_menu WHERE perms='mes:pro:workorder:list'),0),95,'F','0','0','mes:order:artwork:remove','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms='mes:order:artwork:remove');
