-- Add reason-level quantities without changing historical inspections.
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS mes_coloring_defect (
 defect_id BIGINT NOT NULL AUTO_INCREMENT,
 inspection_action_id BIGINT NOT NULL,
 line_no INT NOT NULL,
 reason VARCHAR(1000) NOT NULL,
 rejected_qty INT NOT NULL,
 rework_qty INT NOT NULL,
 remark VARCHAR(1000) NULL,
 PRIMARY KEY (defect_id),
 UNIQUE KEY uk_coloring_defect_line (inspection_action_id,line_no),
 CONSTRAINT fk_coloring_defect_inspection FOREIGN KEY (inspection_action_id) REFERENCES mes_coloring_action(action_id),
 CONSTRAINT ck_coloring_defect_qty CHECK (rejected_qty>0 AND rework_qty BETWEEN 0 AND rejected_qty)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_coloring_rework_source (
 reinspection_action_id BIGINT NOT NULL,
 source_defect_id BIGINT NOT NULL,
 PRIMARY KEY (reinspection_action_id),
 KEY idx_coloring_rework_defect (source_defect_id),
 CONSTRAINT fk_coloring_rework_action FOREIGN KEY (reinspection_action_id) REFERENCES mes_coloring_action(action_id),
 CONSTRAINT fk_coloring_rework_defect FOREIGN KEY (source_defect_id) REFERENCES mes_coloring_defect(defect_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
