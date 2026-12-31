-- Supplemental records only. Existing orders, equipment and shipment state are unchanged.
CREATE TABLE IF NOT EXISTS mes_ops_resource (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 code VARCHAR(48) NOT NULL UNIQUE,
 name VARCHAR(100) NOT NULL,
 minutes_per_day INT NOT NULL,
 owner_name VARCHAR(60) NOT NULL,
 created_by BIGINT NOT NULL,
 created_at DATETIME NOT NULL,
 operation_id CHAR(36) NOT NULL UNIQUE,
 request_hash CHAR(64) NOT NULL,
 CHECK (minutes_per_day BETWEEN 1 AND 1440)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_ops_booking (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 resource_id BIGINT NOT NULL,
 work_day DATE NOT NULL,
 minutes_used INT NOT NULL,
 workorder_id BIGINT NULL,
 stage_id BIGINT NULL,
 attempt_no INT NULL,
 quantity INT NULL,
 note VARCHAR(255) NOT NULL,
 created_by BIGINT NOT NULL,
 created_at DATETIME NOT NULL,
 operation_id CHAR(36) NOT NULL UNIQUE,
 request_hash CHAR(64) NOT NULL,
 void_reason VARCHAR(255) NULL,
 void_by BIGINT NULL,
 void_at DATETIME NULL,
 void_operation CHAR(36) NULL UNIQUE,
 KEY idx_ops_day(resource_id,work_day),
 KEY idx_ops_stage(workorder_id,stage_id,attempt_no),
 CHECK (minutes_used BETWEEN 1 AND 1440),
 CONSTRAINT fk_ops_resource FOREIGN KEY(resource_id) REFERENCES mes_ops_resource(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_ops_cost (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 workorder_id BIGINT NOT NULL,
 kind VARCHAR(20) NOT NULL,
 units DECIMAL(13,4) NOT NULL,
 unit_price DECIMAL(13,4) NOT NULL,
 note VARCHAR(255) NOT NULL,
 created_by BIGINT NOT NULL,
 created_at DATETIME NOT NULL,
 operation_id CHAR(36) NOT NULL UNIQUE,
 request_hash CHAR(64) NOT NULL,
 void_reason VARCHAR(255) NULL,
 void_by BIGINT NULL,
 void_at DATETIME NULL,
 void_operation CHAR(36) NULL UNIQUE,
 KEY idx_ops_cost_order(workorder_id),
 CHECK (units>0 AND unit_price>=0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_ops_version (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 workorder_id BIGINT NOT NULL,
 kind VARCHAR(12) NOT NULL,
 file_id BIGINT NOT NULL,
 sha256 CHAR(64) NOT NULL,
 batch_scope VARCHAR(100) NOT NULL,
 note VARCHAR(255) NOT NULL,
 created_by BIGINT NOT NULL,
 created_at DATETIME NOT NULL,
 operation_id CHAR(36) NOT NULL UNIQUE,
 request_hash CHAR(64) NOT NULL,
 KEY idx_ops_version_order(workorder_id,kind,batch_scope,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
