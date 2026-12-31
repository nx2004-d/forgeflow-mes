-- 20261218_05_plating_outbound_batch.sql
-- 电镀外发批次序号正式落库：同订单 + 同电镀工序的正常外发从 1 递增，补做行保持 NULL 不占号。
-- 幂等，可重复执行；历史正常明细按 dispatch_id 顺序回填（同一外发单算同一批）。
SET NAMES utf8mb4;
DROP PROCEDURE IF EXISTS forgeflow_plating_outbound_batch_20261218;
DELIMITER $$
CREATE PROCEDURE forgeflow_plating_outbound_batch_20261218()
BEGIN
 IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='mes_plating_dispatch_line' AND column_name='outbound_seq') THEN
  ALTER TABLE mes_plating_dispatch_line ADD COLUMN outbound_seq INT NULL COMMENT '外发批次序号：同订单同电镀工序正常外发从1递增，补做为NULL不占号' AFTER batch_kind;
 END IF;
 IF NOT EXISTS (SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='mes_plating_dispatch_line' AND index_name='idx_plating_line_outbound') THEN
  ALTER TABLE mes_plating_dispatch_line ADD KEY idx_plating_line_outbound (workorder_id,stage_id,outbound_seq);
 END IF;
 UPDATE mes_plating_dispatch_line l
 JOIN (SELECT dispatch_line_id,
              DENSE_RANK() OVER (PARTITION BY workorder_id, stage_id ORDER BY dispatch_id) AS seq
       FROM mes_plating_dispatch_line WHERE is_remake=0) x ON x.dispatch_line_id=l.dispatch_line_id
 SET l.outbound_seq=x.seq
 WHERE l.outbound_seq IS NULL AND l.is_remake=0;
 UPDATE mes_plating_dispatch_line SET outbound_seq=NULL WHERE is_remake=1 AND outbound_seq IS NOT NULL;
END$$
DELIMITER ;
CALL forgeflow_plating_outbound_batch_20261218();
DROP PROCEDURE IF EXISTS forgeflow_plating_outbound_batch_20261218;
