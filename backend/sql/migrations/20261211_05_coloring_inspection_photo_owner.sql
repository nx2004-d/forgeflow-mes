-- 质检照片按人归属：一张质检照片要能回答"这是谁验的那批货"。
--
-- 背景：分人质检已把质检记录挂到 mes_coloring_assignment，但照片只挂在
-- 整次质检动作上（mes_coloring_progress_photo.inspection_id），一次提交里
-- 张三和李四的照片混在一起，事后分不清归属。现在给照片加 assignment_id：
--   assignment_id 为空 = 历史的任务级照片，接口按旧口径继续展示，不挡老数据。
--
-- 每一步都有守卫，可重复执行；空库结构见 backend/sql/forgeflow_schema.sql。

SET @coloring_photo_assignment_id = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
            WHERE table_schema=DATABASE() AND table_name='mes_coloring_progress_photo'
              AND column_name='assignment_id'),
    'DO 0',
    'ALTER TABLE mes_coloring_progress_photo ADD COLUMN assignment_id BIGINT NULL COMMENT ''所属分工，空表示任务级照片'' AFTER inspection_id'
);
PREPARE coloring_photo_assignment_id FROM @coloring_photo_assignment_id;
EXECUTE coloring_photo_assignment_id;
DEALLOCATE PREPARE coloring_photo_assignment_id;

-- 详情页按 (质检动作, 分工) 取某个人的照片，索引按这两列建。
SET @coloring_photo_assignment_index = IF(
    EXISTS (SELECT 1 FROM information_schema.statistics
            WHERE table_schema=DATABASE() AND table_name='mes_coloring_progress_photo'
              AND index_name='idx_coloring_photo_assignment'),
    'DO 0',
    'ALTER TABLE mes_coloring_progress_photo ADD KEY idx_coloring_photo_assignment (inspection_id, assignment_id)'
);
PREPARE coloring_photo_assignment_index FROM @coloring_photo_assignment_index;
EXECUTE coloring_photo_assignment_index;
DEALLOCATE PREPARE coloring_photo_assignment_index;

SET @coloring_photo_assignment_fk = IF(
    EXISTS (SELECT 1 FROM information_schema.table_constraints
            WHERE constraint_schema=DATABASE() AND table_name='mes_coloring_progress_photo'
              AND constraint_name='fk_coloring_photo_assignment'),
    'DO 0',
    'ALTER TABLE mes_coloring_progress_photo ADD CONSTRAINT fk_coloring_photo_assignment FOREIGN KEY (assignment_id) REFERENCES mes_coloring_assignment(assignment_id)'
);
PREPARE coloring_photo_assignment_fk FROM @coloring_photo_assignment_fk;
EXECUTE coloring_photo_assignment_fk;
DEALLOCATE PREPARE coloring_photo_assignment_fk;
