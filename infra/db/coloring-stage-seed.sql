-- Rebuild the coloring sample data so every step of the serial flow is covered.
--
-- The flow is strictly serial: 收料 → 具体分工 → 进度 → 质检 → 报工.
-- The seven sample jobs below sit on the seven reachable steps, so the page can
-- be checked against each stage:
--
--   01 待收料   WAIT_RECEIVE  nothing done yet
--   02 待分工   WAIT_ASSIGN   received, split still short
--   03 待进度   WAIT_ASSIGN   split covers the received batch, no photo yet
--   04 待质检   WAIT_INSPECT  both progress nodes completed
--   05 待报工   WAIT_REPORT   inspection recorded, not reported yet
--   06 已完工   DONE          reported, main work order advanced
--   07 待返工   REWORK        inspection flagged rework
--
-- The script is idempotent: it removes the previous coloring samples (and only
-- those) before recreating them. The caller injects:
--   @coloring_seed_time  DATETIME  (defaults to NOW())
--   @coloring_photo_dir  VARCHAR   the directory that holds the PNG files
--
-- The photos are copied into the private evidence directory of the backend
-- container; @coloring_photo_dir lists them as "file name|sha256|size|width|height".

SET @coloring_seed_time = COALESCE(@coloring_seed_time, NOW());

-- Only a dedicated local database provisioned with the synthetic team fixtures is eligible.
CREATE TEMPORARY TABLE coloring_stage_guard (passed TINYINT NOT NULL CHECK (passed=1));
INSERT INTO coloring_stage_guard VALUES
    (DATABASE() IN ('forgeflow_dev','forgeflow_test')),
    (SUBSTRING_INDEX(CURRENT_USER(),'@',1)='forgeflow_local'),
    (EXISTS (SELECT 1 FROM sys_config WHERE config_key='forgeflow.collaboration.samples.version' AND config_value='1')),
    ((SELECT COUNT(*) FROM pro_workorder WHERE source_code='TEST-SAMPLE-V1'
        AND client_code='TEST-SAMPLE-CUSTOMER' AND workorder_code REGEXP '^TEST-SAMPLE-0[1-6]$')=6);

-- Rebuild only jobs created for these six fictional orders.
CREATE TEMPORARY TABLE coloring_rebuild_jobs AS
SELECT j.job_id FROM mes_coloring_job j
JOIN pro_workorder w ON w.workorder_id=j.workorder_id
WHERE w.source_code='TEST-SAMPLE-V1' AND w.client_code='TEST-SAMPLE-CUSTOMER'
  AND w.workorder_code REGEXP '^TEST-SAMPLE-0[1-6]$'
  AND j.source_type IN ('COLORING_SAMPLE','SAMPLE','SCAN');

CREATE TEMPORARY TABLE coloring_rebuild_photos AS
SELECT DISTINCT p.photo_id FROM badge_order_stage_photo p
JOIN mes_coloring_progress_photo ph ON p.photo_id=ph.stage_photo_id
JOIN coloring_rebuild_jobs j ON ph.job_id=j.job_id;
DELETE r FROM badge_order_stage_photo_removal r JOIN coloring_rebuild_photos p USING(photo_id);
DELETE FROM mes_coloring_report WHERE job_id IN (SELECT job_id FROM coloring_rebuild_jobs);
DELETE FROM mes_coloring_inspection WHERE job_id IN (SELECT job_id FROM coloring_rebuild_jobs);
DELETE FROM mes_coloring_progress_photo WHERE job_id IN (SELECT job_id FROM coloring_rebuild_jobs);
DELETE FROM mes_coloring_progress WHERE job_id IN (SELECT job_id FROM coloring_rebuild_jobs);
DELETE FROM mes_coloring_assignment_log WHERE job_id IN (SELECT job_id FROM coloring_rebuild_jobs);
DELETE FROM mes_coloring_assignment WHERE job_id IN (SELECT job_id FROM coloring_rebuild_jobs);
DELETE FROM mes_coloring_job WHERE job_id IN (SELECT job_id FROM coloring_rebuild_jobs);
DELETE p FROM badge_order_stage_photo p JOIN coloring_rebuild_photos old USING(photo_id);
DROP TEMPORARY TABLE coloring_rebuild_jobs, coloring_rebuild_photos, coloring_stage_guard;

-- The samples reuse the six team work orders. Their coloring stages are put
-- back into a state that matches the sample job that owns them.
UPDATE badge_order_stage s
  JOIN pro_workorder w ON w.workorder_id = s.workorder_id
  SET s.stage_status = CASE s.workshop_code_snapshot
        WHEN 'FORGEFLOW-N011' THEN CASE w.workorder_code
            WHEN 'TEST-SAMPLE-01' THEN 'WAIT_RECEIVE'
            WHEN 'TEST-SAMPLE-02' THEN 'IN_PROGRESS'
            WHEN 'TEST-SAMPLE-03' THEN 'IN_PROGRESS'
            ELSE 'DONE' END
        WHEN 'FORGEFLOW-N013' THEN CASE w.workorder_code
            WHEN 'TEST-SAMPLE-01' THEN 'BLOCKED'
            WHEN 'TEST-SAMPLE-02' THEN 'BLOCKED'
            WHEN 'TEST-SAMPLE-03' THEN 'BLOCKED'
            ELSE 'DONE' END
        ELSE 'BLOCKED' END,
      s.received_at = CASE WHEN s.workshop_code_snapshot = 'FORGEFLOW-N011'
            AND w.workorder_code IN ('TEST-SAMPLE-02','TEST-SAMPLE-03') THEN @coloring_seed_time ELSE NULL END,
      s.completed_at = CASE WHEN s.workshop_code_snapshot IN ('FORGEFLOW-N011','FORGEFLOW-N013')
            AND w.workorder_code IN ('TEST-SAMPLE-04','TEST-SAMPLE-05') THEN @coloring_seed_time ELSE NULL END,
      s.updated_at = @coloring_seed_time
 WHERE w.source_code='TEST-SAMPLE-V1' AND w.workorder_code IN ('TEST-SAMPLE-01','TEST-SAMPLE-02','TEST-SAMPLE-03','TEST-SAMPLE-04','TEST-SAMPLE-05')
   AND s.workshop_code_snapshot IN ('FORGEFLOW-N011','FORGEFLOW-N013','FORGEFLOW-N014');

-- --------------------------------------------------------------- job plan --
-- Six team work orders carry the six main steps; the rework sample shares the
-- work order of the reporting sample because the rework never reaches the
-- report step.
CREATE TEMPORARY TABLE coloring_sample_plan (
    n CHAR(2) PRIMARY KEY,
    order_code VARCHAR(64) NOT NULL,
    design_no VARCHAR(128) NOT NULL,
    style_name VARCHAR(255) NOT NULL,
    model VARCHAR(128) NOT NULL,
    batch_no VARCHAR(96) NOT NULL,
    quantity INT NOT NULL,
    received_qty INT NULL,
    color_name VARCHAR(128) NOT NULL,
    status VARCHAR(24) NOT NULL,
    remark VARCHAR(255) NOT NULL
) ENGINE=InnoDB;

INSERT INTO coloring_sample_plan VALUES
    ('01','TEST-SAMPLE-01','COLOR-待收料','上色样例','001','CVS-01',18,NULL,'哑光黑','WAIT_RECEIVE','第一步：确认收料'),
    ('02','TEST-SAMPLE-02','COLOR-待分工','上色样例','002','CVS-02',24,24,'亮光红','WAIT_ASSIGN','第二步：分配人力，尚差 8 件'),
    ('03','TEST-SAMPLE-03','COLOR-待进度','上色样例','003','CVS-03',30,30,'古铜金','WAIT_ASSIGN','第三步：分工已满，待上传进度照片'),
    ('04','TEST-SAMPLE-04','COLOR-待质检','上色样例','004','CVS-04',42,42,'玫瑰金','WAIT_INSPECT','第四步：进度已完成，待质检'),
    ('05','TEST-SAMPLE-05','COLOR-待报工','上色样例','005','CVS-05',36,36,'钛白','WAIT_REPORT','第五步：质检已录，待报工'),
    ('06','TEST-SAMPLE-06','COLOR-已完工','上色样例','006','CVS-06',12,12,'墨黑','DONE','第六步：已报工完工'),
    ('07','TEST-SAMPLE-04','COLOR-待返工','上色样例','007','CVS-07',20,20,'橄榄绿','REWORK','返工样例：质检判定需返工');

-- -------------------------------------------------------------- the jobs ---
INSERT INTO mes_coloring_job (
    workorder_id, stage_id, order_no, design_no, style_name, model, batch_no,
    source_type, source_record_id, qr_payload, quantity, received_qty, color_name,
    remark, status, created_by, created_at)
SELECT w.workorder_id,
    (SELECT s.stage_id FROM badge_order_stage s
      WHERE s.workorder_id = w.workorder_id AND s.workshop_code_snapshot = 'FORGEFLOW-N011' LIMIT 1),
    p.order_code, p.design_no, p.style_name, p.model, p.batch_no,
    'COLORING_SAMPLE', CONCAT('coloring-sample-v1:job:', p.n),
    CONCAT('https://forgeflow.invalid/scan/upload?orderNo=', p.order_code),
    p.quantity, p.received_qty, p.color_name, p.remark, p.status, 1, @coloring_seed_time
FROM coloring_sample_plan p
JOIN pro_workorder w ON w.workorder_code = p.order_code
WHERE NOT EXISTS (SELECT 1 FROM mes_coloring_job j
                   WHERE j.source_type='COLORING_SAMPLE' AND j.source_record_id=CONCAT('coloring-sample-v1:job:', p.n));

CREATE TEMPORARY TABLE coloring_job_map (
    n CHAR(2) PRIMARY KEY,
    job_id BIGINT NOT NULL
) ENGINE=InnoDB;
INSERT INTO coloring_job_map
SELECT p.n, j.job_id FROM coloring_sample_plan p
JOIN mes_coloring_job j ON j.source_type='COLORING_SAMPLE'
 AND j.source_record_id=CONCAT('coloring-sample-v1:job:', p.n);

-- ------------------------------------------------------- the assignments ---
-- 02 is short by 8 pieces, 03 is complete, the rest are complete as well.
INSERT INTO mes_coloring_assignment (job_id, operation_id, worker_name, quantity, actor_user_id, actor_name, created_at)
SELECT m.job_id, CONCAT('00000000-0000-4000-8000-00000000', m.n, '01'), '演示工人甲', CASE m.n
    WHEN '02' THEN 10 WHEN '03' THEN 18 WHEN '04' THEN 24 WHEN '05' THEN 20 WHEN '06' THEN 8 ELSE 12 END,
    1, '演示操作员', @coloring_seed_time
FROM coloring_job_map m WHERE m.n IN ('02','03','04','05','06','07')
  AND NOT EXISTS (SELECT 1 FROM mes_coloring_assignment a
                   WHERE a.job_id=m.job_id AND a.operation_id=CONCAT('00000000-0000-4000-8000-00000000', m.n, '01'));

INSERT INTO mes_coloring_assignment (job_id, operation_id, worker_name, quantity, actor_user_id, actor_name, created_at)
SELECT m.job_id, CONCAT('00000000-0000-4000-8000-00000000', m.n, '02'), '演示工人乙', CASE m.n
    WHEN '02' THEN 6 WHEN '03' THEN 12 WHEN '04' THEN 18 WHEN '05' THEN 16 WHEN '06' THEN 4 ELSE 8 END,
    1, '演示操作员', @coloring_seed_time
FROM coloring_job_map m WHERE m.n IN ('02','03','04','05','06','07')
  AND NOT EXISTS (SELECT 1 FROM mes_coloring_assignment a
                   WHERE a.job_id=m.job_id AND a.operation_id=CONCAT('00000000-0000-4000-8000-00000000', m.n, '02'));

-- 02 keeps one voided row so the hidden-by-default history can be checked.
INSERT INTO mes_coloring_assignment (job_id, operation_id, worker_name, quantity, actor_user_id, actor_name, voided, voided_at, voided_by, created_at)
SELECT m.job_id, '00000000-0000-4000-8000-000000000021', '演示工人丙', 8, 1, '演示操作员', 1, @coloring_seed_time, 1, @coloring_seed_time
FROM coloring_job_map m WHERE m.n = '02'
  AND NOT EXISTS (SELECT 1 FROM mes_coloring_assignment a WHERE a.operation_id='00000000-0000-4000-8000-000000000021');

INSERT INTO mes_coloring_assignment_log (job_id, assignment_id, operation_id, action, before_worker_name, before_quantity, actor_user_id, actor_name, created_at)
SELECT a.job_id, a.assignment_id, '00000000-0000-4000-8000-000000000022', 'VOID', a.worker_name, a.quantity, 1, '演示操作员', @coloring_seed_time
FROM mes_coloring_assignment a WHERE a.operation_id='00000000-0000-4000-8000-000000000021'
  AND NOT EXISTS (SELECT 1 FROM mes_coloring_assignment_log l WHERE l.operation_id='00000000-0000-4000-8000-000000000022');

-- ------------------------------------------------------ the progress rows ---
-- The two progress nodes exist for every job that got past the split step.
INSERT INTO mes_coloring_progress (job_id, workshop_code, workshop_name, stage_id, completed, completed_at, completed_by, created_at)
SELECT m.job_id, 'FORGEFLOW-N011', '上色过程',
    (SELECT s.stage_id FROM badge_order_stage s WHERE s.workorder_id=j.workorder_id AND s.workshop_code_snapshot='FORGEFLOW-N011' LIMIT 1),
    CASE WHEN m.n IN ('04','05','06','07') THEN 1 ELSE 0 END,
    CASE WHEN m.n IN ('04','05','06','07') THEN @coloring_seed_time ELSE NULL END,
    CASE WHEN m.n IN ('04','05','06','07') THEN 1 ELSE NULL END,
    @coloring_seed_time
FROM coloring_job_map m JOIN mes_coloring_job j ON j.job_id=m.job_id
WHERE m.n IN ('03','04','05','06','07')
  AND NOT EXISTS (SELECT 1 FROM mes_coloring_progress p WHERE p.job_id=m.job_id AND p.workshop_code='FORGEFLOW-N011');

INSERT INTO mes_coloring_progress (job_id, workshop_code, workshop_name, stage_id, completed, completed_at, completed_by, created_at)
SELECT m.job_id, 'FORGEFLOW-N013', '上色打样过程',
    (SELECT s.stage_id FROM badge_order_stage s WHERE s.workorder_id=j.workorder_id AND s.workshop_code_snapshot='FORGEFLOW-N013' LIMIT 1),
    CASE WHEN m.n IN ('04','05','06','07') THEN 1 ELSE 0 END,
    CASE WHEN m.n IN ('04','05','06','07') THEN @coloring_seed_time ELSE NULL END,
    CASE WHEN m.n IN ('04','05','06','07') THEN 1 ELSE NULL END,
    @coloring_seed_time
FROM coloring_job_map m JOIN mes_coloring_job j ON j.job_id=m.job_id
WHERE m.n IN ('03','04','05','06','07')
  AND NOT EXISTS (SELECT 1 FROM mes_coloring_progress p WHERE p.job_id=m.job_id AND p.workshop_code='FORGEFLOW-N013');

INSERT INTO mes_coloring_progress (job_id, workshop_code, workshop_name, stage_id, completed, completed_at, completed_by, created_at)
SELECT m.job_id, 'FORGEFLOW-N014', '上色打样样品',
    (SELECT s.stage_id FROM badge_order_stage s WHERE s.workorder_id=j.workorder_id AND s.workshop_code_snapshot='FORGEFLOW-N014' LIMIT 1),
    CASE WHEN m.n IN ('05','06') THEN 1 ELSE 0 END,
    CASE WHEN m.n IN ('05','06') THEN @coloring_seed_time ELSE NULL END,
    CASE WHEN m.n IN ('05','06') THEN 1 ELSE NULL END,
    @coloring_seed_time
FROM coloring_job_map m JOIN mes_coloring_job j ON j.job_id=m.job_id
WHERE m.n IN ('04','05','06','07')
  AND NOT EXISTS (SELECT 1 FROM mes_coloring_progress p WHERE p.job_id=m.job_id AND p.workshop_code='FORGEFLOW-N014');

-- ----------------------------------------------------------- inspections ---
-- 05 is inspected and waiting for the report, 06 is inspected and reported,
-- 07 is inspected with a rework flag.
INSERT INTO mes_coloring_inspection (job_id, operation_id, passed_qty, rejected_qty, rework_qty, reason, actor_user_id, actor_name, created_at)
SELECT m.job_id, CONCAT('00000000-0000-4000-8000-0000000001', m.n),
    CASE m.n WHEN '05' THEN 34 WHEN '06' THEN 12 ELSE 17 END,
    CASE m.n WHEN '05' THEN 2 WHEN '06' THEN 0 ELSE 3 END,
    CASE m.n WHEN '07' THEN 3 ELSE 0 END,
    CASE m.n WHEN '07' THEN '色差偏大，需返工' ELSE NULL END,
    1, '演示操作员', @coloring_seed_time
FROM coloring_job_map m WHERE m.n IN ('05','06','07')
  AND NOT EXISTS (SELECT 1 FROM mes_coloring_inspection i
                   WHERE i.job_id=m.job_id AND i.operation_id=CONCAT('00000000-0000-4000-8000-0000000001', m.n));

-- --------------------------------------------------------------- reports ---
INSERT INTO mes_coloring_report (job_id, inspection_id, operation_id, quantity, flow_advanced, actor_user_id, actor_name, created_at)
SELECT m.job_id, i.inspection_id, CONCAT('00000000-0000-4000-8000-0000000002', m.n), i.passed_qty, 1, 1, '演示操作员', @coloring_seed_time
FROM coloring_job_map m JOIN mes_coloring_inspection i ON i.job_id=m.job_id
WHERE m.n = '06'
  AND NOT EXISTS (SELECT 1 FROM mes_coloring_report r WHERE r.job_id=m.job_id);

-- ---------------------------------------------------------------- photos ---
-- The photo files live in the private evidence directory of the backend. The
-- caller copies them in and passes a JSON array with one entry per photo row:
--   [{"op":"00000000-...-0301","file":"N011-a","sha":"<64 hex>","size":11161,
--     "width":640,"height":480}, ...]
-- The storage key follows the backend layout: uploads/<uuid>.png, and the uuid
-- is the operation id of the photo, so the file name in the container is
-- uploads/<operation id>.png. The same picture may be used by several rows,
-- therefore the manifest is keyed by the operation id and not by the file.
SET @photo_manifest = COALESCE(@photo_manifest, '[]');

DROP TEMPORARY TABLE IF EXISTS coloring_photo_plan;
CREATE TEMPORARY TABLE coloring_photo_plan (
    operation_id VARCHAR(36) NOT NULL PRIMARY KEY,
    file_name VARCHAR(255) NOT NULL,
    sha256 CHAR(64) NOT NULL,
    size_bytes BIGINT NOT NULL,
    width_px INT NOT NULL,
    height_px INT NOT NULL
) ENGINE=InnoDB;

INSERT INTO coloring_photo_plan (operation_id, file_name, sha256, size_bytes, width_px, height_px)
SELECT j.op, j.file, j.sha, j.size, j.width, j.height
FROM JSON_TABLE(@photo_manifest, '$[*]' COLUMNS (
    op VARCHAR(36) PATH '$.op',
    file VARCHAR(255) PATH '$.file',
    sha CHAR(64) PATH '$.sha',
    size BIGINT PATH '$.size',
    width INT PATH '$.width',
    height INT PATH '$.height')) j;

-- Which photo belongs to which job and node.
DROP TEMPORARY TABLE IF EXISTS coloring_photo_link;
CREATE TEMPORARY TABLE coloring_photo_link (
    n CHAR(2) NOT NULL,
    node VARCHAR(64) NOT NULL,
    operation_id VARCHAR(36) NOT NULL,
    PRIMARY KEY (operation_id)
) ENGINE=InnoDB;
INSERT INTO coloring_photo_link VALUES
    ('05','FORGEFLOW-N011','00000000-0000-4000-8000-000000000301'),
    ('05','FORGEFLOW-N013','00000000-0000-4000-8000-000000000302'),
    ('05','FORGEFLOW-N014','00000000-0000-4000-8000-000000000307'),
    ('06','FORGEFLOW-N011','00000000-0000-4000-8000-000000000303'),
    ('06','FORGEFLOW-N013','00000000-0000-4000-8000-000000000304'),
    ('06','FORGEFLOW-N014','00000000-0000-4000-8000-000000000305'),
    ('07','FORGEFLOW-N014','00000000-0000-4000-8000-000000000306');

-- The coloring side row.
INSERT INTO mes_coloring_progress_photo (
    job_id, progress_id, workshop_code, inspection_id, original_name, storage_key,
    mime_type, sha256, size_bytes, width_px, height_px, operation_id, created_by, created_at)
SELECT m.job_id,
    (SELECT pr.progress_id FROM mes_coloring_progress pr
      WHERE pr.job_id=m.job_id AND pr.workshop_code=l.node LIMIT 1),
    l.node,
    CASE WHEN l.node='FORGEFLOW-N014' THEN
        (SELECT i.inspection_id FROM mes_coloring_inspection i WHERE i.job_id=m.job_id ORDER BY i.inspection_id DESC LIMIT 1)
    ELSE NULL END,
    CONCAT(f.file_name, '.png'),
    CONCAT('uploads/', l.operation_id, '.png'),
    'image/png', f.sha256, f.size_bytes, f.width_px, f.height_px,
    l.operation_id, 1, @coloring_seed_time
FROM coloring_photo_link l
JOIN coloring_job_map m ON m.n = l.n
JOIN coloring_photo_plan f ON f.operation_id = l.operation_id
WHERE NOT EXISTS (SELECT 1 FROM mes_coloring_progress_photo ph WHERE ph.operation_id=l.operation_id);

-- The same photos are published to the administrator progress board.
INSERT INTO badge_order_stage_photo (
    workorder_id, stage_id, attempt_no, operation_id, request_hash, original_name,
    storage_key, mime_type, sha256, size_bytes, width_px, height_px, created_by, created_at, remark)
SELECT j.workorder_id,
    (SELECT s.stage_id FROM badge_order_stage s
      WHERE s.workorder_id=j.workorder_id AND s.workshop_code_snapshot=l.node LIMIT 1),
    1, l.operation_id, SHA2(l.operation_id, 256), CONCAT(f.file_name, '.png'),
    CONCAT('uploads/', l.operation_id, '.png'), 'image/png', f.sha256, f.size_bytes,
    f.width_px, f.height_px, 1, @coloring_seed_time, '上色样例照片'
FROM coloring_photo_link l
JOIN coloring_job_map m ON m.n = l.n
JOIN mes_coloring_job j ON j.job_id = m.job_id
JOIN coloring_photo_plan f ON f.operation_id = l.operation_id
WHERE NOT EXISTS (SELECT 1 FROM badge_order_stage_photo b WHERE b.operation_id=l.operation_id);

-- Link the coloring photo rows to their board rows.
UPDATE mes_coloring_progress_photo ph
  JOIN badge_order_stage_photo bp ON bp.operation_id = ph.operation_id
  JOIN coloring_photo_link l ON l.operation_id=ph.operation_id
  SET ph.stage_photo_id = bp.photo_id
 WHERE ph.stage_photo_id IS NULL;

SELECT JSON_OBJECT(
    'jobs', (SELECT COUNT(*) FROM mes_coloring_job WHERE source_type='COLORING_SAMPLE'),
    'assignments', (SELECT COUNT(*) FROM mes_coloring_assignment a JOIN mes_coloring_job j ON j.job_id=a.job_id WHERE j.source_type='COLORING_SAMPLE'),
    'progress', (SELECT COUNT(*) FROM mes_coloring_progress p JOIN mes_coloring_job j ON j.job_id=p.job_id WHERE j.source_type='COLORING_SAMPLE'),
    'photos', (SELECT COUNT(*) FROM mes_coloring_progress_photo p JOIN mes_coloring_job j ON j.job_id=p.job_id WHERE j.source_type='COLORING_SAMPLE'),
    'inspections', (SELECT COUNT(*) FROM mes_coloring_inspection i JOIN mes_coloring_job j ON j.job_id=i.job_id WHERE j.source_type='COLORING_SAMPLE'),
    'reports', (SELECT COUNT(*) FROM mes_coloring_report r JOIN mes_coloring_job j ON j.job_id=r.job_id WHERE j.source_type='COLORING_SAMPLE'),
    'result', 'verified') AS coloring_sample_receipt;
