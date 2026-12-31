-- 分人质检：上色质检按分工到人，每人分到的数量单独质检、单独记录合格数。
--
-- 背景：原来的质检是任务级的一张单子（整单合格/不合格/待返工），
-- 无法回答"张三做了多少、其中合格多少"。现在质检记录挂到具体分工上：
--   mes_coloring_inspection.assignment_id 指向 mes_coloring_assignment，
--   一次提交按人分项写入多行，共用同一个 operation_id 作为幂等键。
--
-- 为了让同一 operation_id 能落多行，唯一键从 (operation_id) 改为
-- (operation_id, assignment_id)。历史数据 assignment_id 为空，
-- 仍然是任务级的旧记录，接口按旧口径继续处理，不会被新规则挡住。
--
-- 先加列，再换唯一键，最后补索引与外键；每一步都有守卫，可重复执行。

SET @coloring_inspect_assignment_id = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
            WHERE table_schema=DATABASE() AND table_name='mes_coloring_inspection' AND column_name='assignment_id'),
    'DO 0',
    'ALTER TABLE mes_coloring_inspection ADD COLUMN assignment_id BIGINT NULL COMMENT ''对应的分工记录，空表示任务级旧记录'' AFTER job_id'
);
PREPARE coloring_inspect_assignment_id FROM @coloring_inspect_assignment_id;
EXECUTE coloring_inspect_assignment_id;
DEALLOCATE PREPARE coloring_inspect_assignment_id;

-- 旧的 operation_id 唯一键必须先去掉，否则同一次提交的多行会撞唯一键。
SET @coloring_inspect_drop_old_key = IF(
    EXISTS (SELECT 1 FROM information_schema.statistics
            WHERE table_schema=DATABASE() AND table_name='mes_coloring_inspection'
              AND index_name='uk_coloring_inspect_op'),
    'ALTER TABLE mes_coloring_inspection DROP INDEX uk_coloring_inspect_op',
    'DO 0'
);
PREPARE coloring_inspect_drop_old_key FROM @coloring_inspect_drop_old_key;
EXECUTE coloring_inspect_drop_old_key;
DEALLOCATE PREPARE coloring_inspect_drop_old_key;

SET @coloring_inspect_new_key = IF(
    EXISTS (SELECT 1 FROM information_schema.statistics
            WHERE table_schema=DATABASE() AND table_name='mes_coloring_inspection'
              AND index_name='uk_coloring_inspect_op_assignment'),
    'DO 0',
    'ALTER TABLE mes_coloring_inspection ADD UNIQUE KEY uk_coloring_inspect_op_assignment (operation_id, assignment_id)'
);
PREPARE coloring_inspect_new_key FROM @coloring_inspect_new_key;
EXECUTE coloring_inspect_new_key;
DEALLOCATE PREPARE coloring_inspect_new_key;

SET @coloring_inspect_assignment_index = IF(
    EXISTS (SELECT 1 FROM information_schema.statistics
            WHERE table_schema=DATABASE() AND table_name='mes_coloring_inspection'
              AND index_name='idx_coloring_inspect_assignment'),
    'DO 0',
    'ALTER TABLE mes_coloring_inspection ADD KEY idx_coloring_inspect_assignment (assignment_id, inspection_id)'
);
PREPARE coloring_inspect_assignment_index FROM @coloring_inspect_assignment_index;
EXECUTE coloring_inspect_assignment_index;
DEALLOCATE PREPARE coloring_inspect_assignment_index;

-- 外键只在还没有时补一次；重复执行时先删再建，保证与最新结构一致。
SET @coloring_inspect_assignment_fk = IF(
    EXISTS (SELECT 1 FROM information_schema.table_constraints
            WHERE constraint_schema=DATABASE() AND table_name='mes_coloring_inspection'
              AND constraint_name='fk_coloring_inspect_assignment'),
    'DO 0',
    'ALTER TABLE mes_coloring_inspection ADD CONSTRAINT fk_coloring_inspect_assignment
        FOREIGN KEY (assignment_id) REFERENCES mes_coloring_assignment(assignment_id)'
);
PREPARE coloring_inspect_assignment_fk FROM @coloring_inspect_assignment_fk;
EXECUTE coloring_inspect_assignment_fk;
DEALLOCATE PREPARE coloring_inspect_assignment_fk;
