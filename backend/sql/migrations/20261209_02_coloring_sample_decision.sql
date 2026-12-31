-- 打样决策：客户确认做大货只记录决定并保留原订单/任务状态（支持重新启用）；
-- 客户放弃则记录归档原因。全部落在上色模块，不改动主工单流程，供后续全流程联通读取。
-- operation_id 是幂等键：同一操作编号重复提交不会产生第二条决策记录。
CREATE TABLE IF NOT EXISTS mes_coloring_sample_decision (
    decision_id BIGINT NOT NULL AUTO_INCREMENT,
    job_id BIGINT NOT NULL,
    workorder_id BIGINT NOT NULL,
    operation_id VARCHAR(64) NOT NULL COMMENT '幂等键(操作ID)，重复提交不产生新决策',
    decision VARCHAR(24) NOT NULL COMMENT 'BULK=客户确认做大货, ABANDON=客户放弃归档',
    reason VARCHAR(1000) NULL COMMENT '放弃原因/备注',
    created_by BIGINT NOT NULL,
    created_name VARCHAR(128) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (decision_id),
    UNIQUE KEY uk_coloring_sample_decision_operation (operation_id),
    KEY idx_coloring_sample_decision_job (job_id, decision_id),
    KEY idx_coloring_sample_decision_order (workorder_id, decision_id),
    CONSTRAINT fk_coloring_sample_decision_job FOREIGN KEY (job_id) REFERENCES mes_coloring_job(job_id),
    CONSTRAINT ck_coloring_sample_decision CHECK (decision IN ('BULK','ABANDON'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 已经建过表的环境补上幂等列；每个语句都先判断是否已存在，可以重复执行。
SET @coloring_sample_decision_operation = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
            WHERE table_schema=DATABASE() AND table_name='mes_coloring_sample_decision' AND column_name='operation_id'),
    'DO 0',
    'ALTER TABLE mes_coloring_sample_decision ADD COLUMN operation_id VARCHAR(64) NULL COMMENT ''幂等键(操作ID)，重复提交不产生新决策'''
);
PREPARE coloring_sample_decision_operation FROM @coloring_sample_decision_operation;
EXECUTE coloring_sample_decision_operation;
DEALLOCATE PREPARE coloring_sample_decision_operation;

-- 已有数据补一个幂等值，保证 NOT NULL 与唯一索引都能建立。
SET @coloring_sample_decision_backfill = IF(
    EXISTS (SELECT 1 FROM mes_coloring_sample_decision WHERE operation_id IS NULL),
    'UPDATE mes_coloring_sample_decision SET operation_id = CONCAT(''migrated-'', decision_id) WHERE operation_id IS NULL',
    'DO 0'
);
PREPARE coloring_sample_decision_backfill FROM @coloring_sample_decision_backfill;
EXECUTE coloring_sample_decision_backfill;
DEALLOCATE PREPARE coloring_sample_decision_backfill;

SET @coloring_sample_decision_notnull = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
            WHERE table_schema=DATABASE() AND table_name='mes_coloring_sample_decision'
              AND column_name='operation_id' AND is_nullable='YES'),
    'ALTER TABLE mes_coloring_sample_decision MODIFY COLUMN operation_id VARCHAR(64) NOT NULL COMMENT ''幂等键(操作ID)，重复提交不产生新决策''',
    'DO 0'
);
PREPARE coloring_sample_decision_notnull FROM @coloring_sample_decision_notnull;
EXECUTE coloring_sample_decision_notnull;
DEALLOCATE PREPARE coloring_sample_decision_notnull;

SET @coloring_sample_decision_index = IF(
    EXISTS (SELECT 1 FROM information_schema.statistics
            WHERE table_schema=DATABASE() AND table_name='mes_coloring_sample_decision'
              AND index_name='uk_coloring_sample_decision_operation'),
    'DO 0',
    'ALTER TABLE mes_coloring_sample_decision ADD UNIQUE KEY uk_coloring_sample_decision_operation (operation_id)'
);
PREPARE coloring_sample_decision_index FROM @coloring_sample_decision_index;
EXECUTE coloring_sample_decision_index;
DEALLOCATE PREPARE coloring_sample_decision_index;
