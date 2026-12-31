-- 20261218_04_plating_source_batch.sql
-- 电镀外发来源批次改为系统目录来源：记录来源类型与来源记录ID（幂等，可重复执行）。
-- 历史行的 source_batch_kind / source_batch_id 保持 NULL，不回填、不改动 source_batch 字符串。
SET NAMES utf8mb4;
DROP PROCEDURE IF EXISTS forgeflow_plating_source_batch_20261218;
DELIMITER $$
CREATE PROCEDURE forgeflow_plating_source_batch_20261218()
BEGIN
 IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='mes_plating_dispatch_line' AND column_name='source_batch_kind') THEN
  ALTER TABLE mes_plating_dispatch_line ADD COLUMN source_batch_kind VARCHAR(16) NULL COMMENT '来源批次类型：STAMPING_BATCH/EXCEPTION/SYNTHETIC' AFTER source_batch;
 END IF;
 IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='mes_plating_dispatch_line' AND column_name='source_batch_id') THEN
  ALTER TABLE mes_plating_dispatch_line ADD COLUMN source_batch_id BIGINT NULL COMMENT '来源记录ID：冲压批次ID或异常实收case_id，合成来源为NULL' AFTER source_batch_kind;
 END IF;
 IF NOT EXISTS (SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='mes_plating_dispatch_line' AND index_name='idx_plating_line_source') THEN
  ALTER TABLE mes_plating_dispatch_line ADD KEY idx_plating_line_source (source_batch_kind,source_batch_id);
 END IF;
END$$
DELIMITER ;
CALL forgeflow_plating_source_batch_20261218();
DROP PROCEDURE IF EXISTS forgeflow_plating_source_batch_20261218;
