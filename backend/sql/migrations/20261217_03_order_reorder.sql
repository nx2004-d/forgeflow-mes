-- 20261217_03_order_reorder.sql
-- 已完成订单续订：记录续订来源订单（幂等，可重复执行）
SET NAMES utf8mb4;
DROP PROCEDURE IF EXISTS forgeflow_order_reorder_20261217;
DELIMITER $$
CREATE PROCEDURE forgeflow_order_reorder_20261217()
BEGIN
 IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pro_workorder' AND column_name='reorder_source_id') THEN
  ALTER TABLE pro_workorder ADD COLUMN reorder_source_id BIGINT NULL COMMENT '续订来源订单ID';
 END IF;
 IF NOT EXISTS (SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='pro_workorder' AND index_name='idx_workorder_reorder_source') THEN
  ALTER TABLE pro_workorder ADD KEY idx_workorder_reorder_source (reorder_source_id);
 END IF;
END$$
DELIMITER ;
CALL forgeflow_order_reorder_20261217();
DROP PROCEDURE IF EXISTS forgeflow_order_reorder_20261217;
