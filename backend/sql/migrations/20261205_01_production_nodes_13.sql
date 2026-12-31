-- Production flow: enable the thirteen production nodes and extend existing order stages.
--
-- Background: the empty-database seed only enables five coarse workshops
-- (FORGEFLOW-N001/N002 plus FORGEFLOW-D002/D003/D004), so locally created orders show five
-- stages while the deployed system shows thirteen. The fine-grained node set is
-- defined in migrations/20261105_02_replace_production_nodes.sql, which is a
-- destructive cut-over that requires every order to be untouched. This migration
-- performs the same node catalogue without the destructive part:
--   1. inserts the thirteen enabled production nodes idempotently;
--   2. disables the four coarse workshops (rows are kept for history);
--   3. extends existing order stages to the thirteen-node sequence in place.
--
-- Stage rows are never deleted, so stage_id references from badge_order_stage_photo,
-- badge_order_flow_event, mes_coloring_batch and mes_coloring_job stay valid. The
-- two leading nodes keep their rows; the three coarse nodes are re-labelled onto the
-- production nodes that replace them, and the remaining production nodes are
-- inserted around them. Progress is carried over unchanged.

SET @now = NOW();

-- 1. Thirteen enabled production nodes, ordered by attr3 (the production sequence).
INSERT INTO md_workshop(workshop_code,workshop_name,enable_flag,attr3,remark,create_by,create_time)
SELECT * FROM (
 SELECT 'FORGEFLOW-N001' AS workshop_code,'黑白稿' AS workshop_name,'Y' AS enable_flag,10 AS attr3,'生产订单首工序' AS remark,'migration' AS create_by,@now AS create_time
 UNION ALL SELECT 'FORGEFLOW-N002','模具照片','Y',20,'徽章订单设计确认、制版、开模前准备','migration',@now
 UNION ALL SELECT 'FORGEFLOW-N005','冲压品检','Y',50,'上线优先级 1','migration',@now
 UNION ALL SELECT 'FORGEFLOW-N008','电镀前','Y',80,'上线优先级 1','migration',@now
 UNION ALL SELECT 'FORGEFLOW-N009','电镀后','Y',90,'上线优先级 1','migration',@now
 UNION ALL SELECT 'FORGEFLOW-N011','上色过程','Y',110,'上线优先级 1','migration',@now
 UNION ALL SELECT 'FORGEFLOW-N013','上色打样过程','Y',130,'上线优先级 1','migration',@now
 UNION ALL SELECT 'FORGEFLOW-N014','上色打样样品','Y',140,'上线优先级 1','migration',@now
 UNION ALL SELECT 'FORGEFLOW-N015','印刷样品','Y',150,'上线优先级 1','migration',@now
 UNION ALL SELECT 'FORGEFLOW-N016','去印刷','Y',160,'上线优先级 1','migration',@now
 UNION ALL SELECT 'FORGEFLOW-N017','印刷回','Y',170,'上线优先级 1','migration',@now
 UNION ALL SELECT 'FORGEFLOW-N018','大货照片','Y',180,'上线优先级 1','migration',@now
 UNION ALL SELECT 'FORGEFLOW-N020','包装品检','Y',200,'上线优先级 1','migration',@now
) AS nodes
WHERE NOT EXISTS (
  SELECT 1 FROM md_workshop w WHERE w.workshop_code = nodes.workshop_code
);

-- 1b. Keep the documented order of the two leading nodes.
UPDATE md_workshop SET attr3 = 10 WHERE workshop_code='FORGEFLOW-N001';
UPDATE md_workshop SET attr3 = 20 WHERE workshop_code='FORGEFLOW-N002';

-- 2. Disable the four coarse workshops. Rows are kept so historical stages and
--    photos keep resolving their workshop reference.
UPDATE md_workshop
SET enable_flag='N', attr1='RETIRED_FLOW', update_by='migration', update_time=@now
WHERE workshop_code IN ('FORGEFLOW-D002','FORGEFLOW-D003','FORGEFLOW-D004');

-- 3. Extend existing order stages to the thirteen-node sequence.
--
-- Mapping of the previous five-stage sequence onto the new one:
--   FORGEFLOW-N001 黑白稿     -> stays at position 1
--   FORGEFLOW-N002 模具照片   -> stays at position 2
--   FORGEFLOW-D002 胚件生产   -> becomes FORGEFLOW-N005 冲压品检   (position 3)
--   FORGEFLOW-D003 表面处理   -> becomes FORGEFLOW-N011 上色过程   (position 6)
--   FORGEFLOW-D004 质检包装   -> becomes FORGEFLOW-N020 包装品检   (position 13)
--
-- The nodes in between (电镀前, 电镀后, 上色打样过程, 上色打样样品, 印刷样品,
-- 去印刷, 印刷回, 大货照片) are inserted with the status of the stage they follow,
-- so a finished order stays finished and the open stage stays open.

-- 3a. Record the status of the open stage per flow before the sequence changes.
--     A permanent helper table is used because MySQL forbids referencing a
--     temporary table from a subquery of the same statement.
DROP TABLE IF EXISTS forgeflow_tmp_flow_stage;
CREATE TABLE forgeflow_tmp_flow_stage (
  flow_id BIGINT NOT NULL PRIMARY KEY,
  workorder_id BIGINT NOT NULL,
  open_code VARCHAR(64) NOT NULL,
  open_status VARCHAR(32) NOT NULL,
  open_attempt INT NOT NULL
);

-- The open stage is the first stage that was not finished yet. Its workshop code
-- identifies it after the sequence is rebuilt.
INSERT INTO forgeflow_tmp_flow_stage(flow_id,workorder_id,open_code,open_status,open_attempt)
SELECT s.flow_id, s.workorder_id, s.workshop_code_snapshot, s.stage_status, s.attempt_no
FROM badge_order_stage s
JOIN (
  SELECT flow_id, MIN(seq_no) AS open_seq
  FROM badge_order_stage
  WHERE seq_no > 0 AND stage_status <> 'DONE'
  GROUP BY flow_id
) x ON x.flow_id = s.flow_id AND x.open_seq = s.seq_no;

-- Orders whose stages are all finished keep the last stage as the open one.
INSERT INTO forgeflow_tmp_flow_stage(flow_id,workorder_id,open_code,open_status,open_attempt)
SELECT s.flow_id, s.workorder_id, s.workshop_code_snapshot, s.stage_status, s.attempt_no
FROM badge_order_stage s
JOIN (
  SELECT flow_id, MAX(seq_no) AS last_seq
  FROM badge_order_stage
  WHERE seq_no > 0
  GROUP BY flow_id
) x ON x.flow_id = s.flow_id AND x.last_seq = s.seq_no
LEFT JOIN forgeflow_tmp_flow_stage t ON t.flow_id = s.flow_id
WHERE t.flow_id IS NULL;

-- 3b-1. Move the existing stages aside so the new sequence can use seq_no 1..13
--       without violating uk_stage_sequence (flow_id, seq_no). The original
--       status is kept in the helper table so it can be restored afterwards.
--       seq_no is unsigned, so the parked rows move to 1000+ instead of negative
--       numbers; the application only reads seq_no between 1 and 13.
DROP TABLE IF EXISTS forgeflow_tmp_old_stage;
CREATE TABLE forgeflow_tmp_old_stage (
  stage_id BIGINT NOT NULL PRIMARY KEY,
  flow_id BIGINT NOT NULL,
  workorder_id BIGINT NOT NULL,
  workshop_code VARCHAR(64) NOT NULL,
  stage_status VARCHAR(32) NOT NULL,
  attempt_no INT NOT NULL,
  received_at DATETIME NULL,
  completed_at DATETIME NULL,
  handed_off_at DATETIME NULL
);

INSERT INTO forgeflow_tmp_old_stage(stage_id,flow_id,workorder_id,workshop_code,stage_status,attempt_no,received_at,completed_at,handed_off_at)
SELECT stage_id, flow_id, workorder_id, workshop_code_snapshot, stage_status, attempt_no, received_at, completed_at, handed_off_at
FROM badge_order_stage WHERE seq_no > 0;

UPDATE badge_order_stage SET seq_no = 1000 + seq_no, updated_at = @now WHERE seq_no > 0;

-- 3b-2. Re-label the three coarse stages onto the production nodes replacing them.
--       The stage rows keep their ids, so photos, events and coloring records stay
--       attached to the same stage.
UPDATE badge_order_stage s
JOIN md_workshop w ON w.workshop_code = 'FORGEFLOW-N005'
SET s.workshop_id = w.workshop_id, s.workshop_code_snapshot = w.workshop_code,
    s.workshop_name_snapshot = w.workshop_name, s.updated_at = @now
WHERE s.workshop_code_snapshot = 'FORGEFLOW-D002';

UPDATE badge_order_stage s
JOIN md_workshop w ON w.workshop_code = 'FORGEFLOW-N011'
SET s.workshop_id = w.workshop_id, s.workshop_code_snapshot = w.workshop_code,
    s.workshop_name_snapshot = w.workshop_name, s.updated_at = @now
WHERE s.workshop_code_snapshot = 'FORGEFLOW-D003';

UPDATE badge_order_stage s
JOIN md_workshop w ON w.workshop_code = 'FORGEFLOW-N020'
SET s.workshop_id = w.workshop_id, s.workshop_code_snapshot = w.workshop_code,
    s.workshop_name_snapshot = w.workshop_name, s.updated_at = @now
WHERE s.workshop_code_snapshot = 'FORGEFLOW-D004';

-- 3b-3. Resolve the new sequence number of the open node. The open node was
--       recorded under its previous workshop code, so the coarse codes are mapped
--       onto the production nodes that replace them.
ALTER TABLE forgeflow_tmp_flow_stage ADD COLUMN open_target INT NULL;

UPDATE forgeflow_tmp_flow_stage t
JOIN (
  SELECT w2.workshop_code,
         ROW_NUMBER() OVER (ORDER BY w2.attr3, w2.workshop_id) AS seq_no
  FROM md_workshop w2
  WHERE w2.enable_flag='Y'
    AND (w2.workshop_code IN ('FORGEFLOW-N001','FORGEFLOW-N002')
      OR (COALESCE(w2.attr1,'')<>'RETIRED_FLOW'
        AND w2.workshop_name NOT IN ('待接单','黑白稿','圆模比对','圆模对比')))
) n ON n.workshop_code = CASE t.open_code
      WHEN 'FORGEFLOW-D002' THEN 'FORGEFLOW-N005'
      WHEN 'FORGEFLOW-D003' THEN 'FORGEFLOW-N011'
      WHEN 'FORGEFLOW-D004' THEN 'FORGEFLOW-N020'
      ELSE t.open_code END
SET t.open_target = n.seq_no;

-- 3c. Insert the production nodes that are missing from each flow. A node that
--     precedes the open node is finished, the open node keeps its status, and
--     every later node stays blocked.
INSERT INTO badge_order_stage(flow_id,workorder_id,seq_no,workshop_id,workshop_code_snapshot,workshop_name_snapshot,stage_status,attempt_no,received_at,completed_at,handed_off_at,updated_at)
SELECT f.flow_id, f.workorder_id, 2000 + ROW_NUMBER() OVER (PARTITION BY f.flow_id ORDER BY n.seq_no), n.workshop_id, n.workshop_code, n.workshop_name,
  CASE
    WHEN t.open_code IS NOT NULL AND n.seq_no < t.open_target THEN 'DONE'
    WHEN t.open_code IS NOT NULL AND n.seq_no = t.open_target THEN t.open_status
    ELSE 'BLOCKED' END,
  CASE WHEN t.open_code IS NOT NULL AND n.seq_no <= t.open_target THEN t.open_attempt ELSE 1 END,
  CASE WHEN t.open_code IS NOT NULL AND n.seq_no <= t.open_target THEN @now ELSE NULL END,
  CASE WHEN t.open_code IS NOT NULL AND n.seq_no < t.open_target THEN @now ELSE NULL END,
  CASE WHEN t.open_code IS NOT NULL AND n.seq_no <= t.open_target THEN @now ELSE NULL END,
  @now
FROM badge_order_flow f
JOIN forgeflow_tmp_flow_stage t ON t.flow_id = f.flow_id
CROSS JOIN (
  SELECT w2.workshop_code, w2.workshop_name, w2.workshop_id,
         ROW_NUMBER() OVER (ORDER BY w2.attr3, w2.workshop_id) AS seq_no
  FROM md_workshop w2
  WHERE w2.enable_flag='Y'
    AND (w2.workshop_code IN ('FORGEFLOW-N001','FORGEFLOW-N002')
      OR (COALESCE(w2.attr1,'')<>'RETIRED_FLOW'
        AND w2.workshop_name NOT IN ('待接单','黑白稿','圆模比对','圆模对比')))
) n
WHERE NOT EXISTS (
  SELECT 1 FROM badge_order_stage s WHERE s.flow_id = f.flow_id AND s.workshop_code_snapshot = n.workshop_code
);

-- 3d. Renumber the sequence so it matches the production order, then restore the
--     status of the stages that existed before the rebuild. A pre-existing stage
--     keeps its own status; only the stages that were already finished before the
--     open node stay finished.
UPDATE badge_order_stage s
JOIN (
  SELECT s2.stage_id, ROW_NUMBER() OVER (PARTITION BY s2.flow_id ORDER BY w2.attr3, w2.workshop_id) AS rn
  FROM badge_order_stage s2
  JOIN md_workshop w2 ON w2.workshop_code = s2.workshop_code_snapshot
  WHERE w2.enable_flag='Y'
) x ON x.stage_id = s.stage_id
SET s.seq_no = x.rn, s.updated_at = @now;

-- 3d-2. Restore the original status and timestamps of the stages that existed
--       before the rebuild, so no progress is lost.
UPDATE badge_order_stage s
JOIN forgeflow_tmp_old_stage o ON o.stage_id = s.stage_id
SET s.stage_status = o.stage_status,
    s.attempt_no = o.attempt_no,
    s.received_at = o.received_at,
    s.completed_at = o.completed_at,
    s.handed_off_at = o.handed_off_at,
    s.updated_at = @now;

-- 3d-3. Apply the rebuilt sequence to every stage, so the status follows the
--       production order: a node before the open node is finished, the open node
--       keeps its status and every later node stays blocked.
UPDATE badge_order_stage s
JOIN forgeflow_tmp_flow_stage t ON t.flow_id = s.flow_id
SET s.stage_status = CASE
      WHEN s.seq_no < t.open_target THEN 'DONE'
      WHEN s.seq_no = t.open_target THEN t.open_status
      ELSE 'BLOCKED' END,
    s.attempt_no = CASE WHEN s.seq_no <= t.open_target THEN t.open_attempt ELSE 1 END,
    s.updated_at = @now;

-- 3d-4. The stage that was open keeps its original timestamps; finished stages
--       keep their completion time.
UPDATE badge_order_stage s
JOIN forgeflow_tmp_flow_stage t ON t.flow_id = s.flow_id
JOIN forgeflow_tmp_old_stage o ON o.stage_id = s.stage_id
SET s.received_at = o.received_at,
    s.completed_at = o.completed_at,
    s.handed_off_at = o.handed_off_at
WHERE s.seq_no < t.open_target;

-- 3d-5. A stage that still carries an unfinished coloring job is in progress, not
--       finished. Without this the report of a running coloring job would be
--       rejected because the stage was already marked DONE by the rebuild.
UPDATE badge_order_stage s
JOIN mes_coloring_job j ON j.stage_id = s.stage_id
SET s.stage_status='IN_PROGRESS', s.completed_at=NULL, s.updated_at=@now
WHERE s.stage_status='DONE' AND j.status <> 'DONE';

-- 3d-6. The flow follows the stage that is actually in progress.
UPDATE badge_order_flow f
JOIN badge_order_stage s ON s.workorder_id = f.workorder_id AND s.stage_status='IN_PROGRESS'
SET f.current_stage_id = s.stage_id, f.updated_at=@now
WHERE f.flow_status='ACTIVE'
  AND NOT EXISTS (SELECT 1 FROM badge_order_stage s2 WHERE s2.workorder_id=f.workorder_id AND s2.seq_no > s.seq_no AND s2.stage_status <> 'BLOCKED');

-- 3e. Point the flow at its current stage again and refresh the version counter.
UPDATE badge_order_flow f
JOIN forgeflow_tmp_flow_stage t ON t.flow_id = f.flow_id
JOIN badge_order_stage s ON s.flow_id = f.flow_id AND s.seq_no = t.open_target
SET f.current_stage_id = s.stage_id,
    f.version = f.version + 1,
    f.updated_at = @now;

-- Closed flows keep their last stage as the current stage.
UPDATE badge_order_flow f
JOIN (SELECT flow_id, MAX(seq_no) AS last_seq FROM badge_order_stage WHERE seq_no>0 GROUP BY flow_id) x
  ON x.flow_id = f.flow_id
JOIN badge_order_stage s ON s.flow_id = f.flow_id AND s.seq_no = x.last_seq
SET f.current_stage_id = s.stage_id, f.updated_at = @now
WHERE f.current_stage_id IS NULL;

DROP TABLE IF EXISTS forgeflow_tmp_flow_stage;
DROP TABLE IF EXISTS forgeflow_tmp_old_stage;
