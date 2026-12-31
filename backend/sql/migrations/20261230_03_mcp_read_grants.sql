-- Read-only MES tool grants. No seed tokens, no existing account or menu changes.
CREATE TABLE IF NOT EXISTS mes_mcp_grant (
 grant_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 token_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 owner_id BIGINT NOT NULL,
 auth_version BIGINT NOT NULL,
 issued_by BIGINT NOT NULL,
 issuer_version BIGINT NOT NULL,
 tools VARCHAR(240) NOT NULL,
 created_at DATETIME(3) NOT NULL,
 expires_at DATETIME(3) NOT NULL,
 revoked_at DATETIME(3) NULL,
 revoked_by BIGINT NULL,
 minute_slot BIGINT NOT NULL DEFAULT 0,
 calls INT NOT NULL DEFAULT 0,
 UNIQUE KEY uk_mcp_digest(token_digest),
 KEY idx_mcp_owner(owner_id,expires_at),
 CHECK (expires_at>created_at AND calls>=0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_mcp_order (
 grant_id BIGINT NOT NULL,
 workorder_id BIGINT NOT NULL,
 serial_no BIGINT NOT NULL,
 PRIMARY KEY (grant_id,workorder_id),
 UNIQUE KEY uk_mcp_serial(grant_id,serial_no),
 FOREIGN KEY (grant_id) REFERENCES mes_mcp_grant(grant_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_mcp_audit (
 audit_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 grant_id BIGINT NULL,
 actor_id BIGINT NULL,
 operation VARCHAR(32) NOT NULL,
 outcome VARCHAR(32) NOT NULL,
 workorder_id BIGINT NULL,
 report_day DATE NULL,
 created_at DATETIME(3) NOT NULL,
 KEY idx_mcp_audit_grant(grant_id,audit_id),
 KEY idx_mcp_audit_time(created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
