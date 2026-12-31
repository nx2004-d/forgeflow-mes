-- 订单级反馈流：反馈挂在工单(workorder_id)上，供上色模块读写，
-- 表结构与字段预留给后续刻模/冲压/电镀/包装工序复用，实现全流程联通。
CREATE TABLE IF NOT EXISTS mes_coloring_feedback (
    feedback_id BIGINT NOT NULL AUTO_INCREMENT,
    workorder_id BIGINT NOT NULL,
    job_id BIGINT NULL COMMENT '触发反馈的上色任务，可为空(订单级通用反馈)',
    source_record_id VARCHAR(64) NULL COMMENT '幂等键(操作ID)，重复提交不产生新反馈',
    source_stage VARCHAR(64) NOT NULL DEFAULT 'COLORING' COMMENT '发起工序代码',
    source_name VARCHAR(128) NOT NULL COMMENT '发起人姓名',
    direction VARCHAR(16) NOT NULL COMMENT 'TO_PREVIOUS=发给前方工序, TO_NEXT=发给后续工序',
    target_stage VARCHAR(64) NULL COMMENT '目标工序代码，可为空',
    content VARCHAR(2000) NOT NULL,
    created_by BIGINT NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (feedback_id),
    KEY idx_coloring_feedback_order (workorder_id, feedback_id),
    KEY idx_coloring_feedback_direction (workorder_id, direction),
    UNIQUE KEY uk_coloring_feedback_source (source_record_id),
    CONSTRAINT fk_coloring_feedback_workorder FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id),
    CONSTRAINT ck_coloring_feedback_direction CHECK (direction IN ('TO_PREVIOUS','TO_NEXT'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
