SET NAMES utf8mb4;
-- No historical dispatch is evidence of customer receipt.
CREATE TABLE IF NOT EXISTS mes_order_sales (
  workorder_id BIGINT PRIMARY KEY,
  sales_user_id BIGINT NOT NULL,
  assigned_by BIGINT NULL,
  assigned_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_sales_owner(sales_user_id,workorder_id),
  FOREIGN KEY(workorder_id) REFERENCES pro_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_commerce_photo (
  photo_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  workorder_id BIGINT NOT NULL,
  stage_id BIGINT NOT NULL,
  attempt_no INT NOT NULL,
  version BIGINT NOT NULL,
  purpose VARCHAR(16) NOT NULL,
  subject VARCHAR(128) NULL,
  created_by BIGINT NOT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  mime_type VARCHAR(32) NOT NULL,
  storage_key VARCHAR(120) NOT NULL UNIQUE,
  sha256 CHAR(64) NOT NULL,
  operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
  request_hash CHAR(64) NOT NULL,
  KEY idx_commerce_photo_stage(workorder_id,stage_id,attempt_no,purpose),
  FOREIGN KEY(workorder_id) REFERENCES pro_workorder(workorder_id),
  FOREIGN KEY(stage_id) REFERENCES badge_order_stage(stage_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_shipping_proof (
  workorder_id BIGINT PRIMARY KEY,
  photo_id BIGINT NOT NULL UNIQUE,
  shipped_quantity INT NOT NULL,
  recipient VARCHAR(100) NOT NULL,
  address VARCHAR(500) NOT NULL,
  request_hash CHAR(64) NOT NULL,
  FOREIGN KEY(workorder_id) REFERENCES mes_shipping_dispatch(workorder_id),
  FOREIGN KEY(photo_id) REFERENCES mes_commerce_photo(photo_id),
  CHECK(shipped_quantity>0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_customer_confirmation (
  workorder_id BIGINT PRIMARY KEY,
  confirmed_by BIGINT NOT NULL,
  confirmed_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  operation_id CHAR(36) NOT NULL,
  FOREIGN KEY(workorder_id) REFERENCES mes_shipping_dispatch(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_after_sales_case (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  workorder_id BIGINT NOT NULL,
  feedback VARCHAR(1000) NOT NULL,
  photo_id BIGINT NOT NULL UNIQUE,
  batch_ref VARCHAR(80) NULL,
  created_by BIGINT NOT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  responsibility VARCHAR(80) NULL,
  decision VARCHAR(500) NULL,
  judged_by BIGINT NULL,
  judged_at DATETIME NULL,
  result VARCHAR(1000) NULL,
  resolved_by BIGINT NULL,
  resolved_at DATETIME NULL,
  KEY idx_after_sales_order(workorder_id,resolved_at),
  FOREIGN KEY(workorder_id) REFERENCES mes_shipping_dispatch(workorder_id),
  FOREIGN KEY(photo_id) REFERENCES mes_commerce_photo(photo_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Separate grants. No default assignment to shippers, administrators or workshop roles.
INSERT INTO sys_menu(menu_name,parent_id,order_num,path,menu_type,visible,status,perms,create_by,create_time)
SELECT '客户收货及售后',0,95,'','F','0','0','mes:sales:work','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms='mes:sales:work');
INSERT INTO sys_menu(menu_name,parent_id,order_num,path,menu_type,visible,status,perms,create_by,create_time)
SELECT '主管售后判责',0,96,'','F','0','0','mes:service:judge','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms='mes:service:judge');
