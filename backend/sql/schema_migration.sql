-- 迁移台账：记录 backend/sql/migrations/*.sql 的执行情况。
--
-- 仅协作库。首次基线用一条 INSERT 登记。执行前占用文件名，防止并发或中断后重放。
--
-- 幂等，可重复执行；空库结构见 backend/sql/forgeflow_schema.sql。

CREATE TABLE IF NOT EXISTS schema_migration (
  filename   VARCHAR(200) NOT NULL COMMENT '迁移文件名，按文件名排序执行',
  checksum   CHAR(64)     NOT NULL COMMENT '执行时的内容摘要，用于发现历史脚本被改动',
  status     VARCHAR(16)  NOT NULL DEFAULT 'applied' COMMENT 'baseline=已核对基线，running=执行中或中断，failed=失败待核对，applied=已执行',
  applied_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  applied_by VARCHAR(100) NOT NULL DEFAULT 'db-migrate',
  PRIMARY KEY (filename)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='数据库迁移台账';
