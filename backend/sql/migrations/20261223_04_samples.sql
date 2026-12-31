SET NAMES utf8mb4;

-- One comparison per mould set. Number zero records the reuse decision for this attempt.
CREATE TABLE IF NOT EXISTS mes_mould_report (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  workorder_id BIGINT NOT NULL,
  stage_id BIGINT NOT NULL,
  attempt_no INT NOT NULL,
  revision INT NOT NULL,
  artwork_id BIGINT NOT NULL,
  set_no INT NOT NULL,
  action_name VARCHAR(16) NOT NULL,
  source_order_id BIGINT NULL,
  photo_id BIGINT NULL,
  checked_by BIGINT NOT NULL,
  checked_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  reason VARCHAR(500) NULL,
  operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  UNIQUE KEY uk_mould_set(stage_id,attempt_no,set_no),
  UNIQUE KEY uk_mould_photo(photo_id),
  KEY idx_mould_order(workorder_id,revision),
  FOREIGN KEY(workorder_id) REFERENCES pro_workorder(workorder_id),
  FOREIGN KEY(stage_id) REFERENCES badge_order_stage(stage_id),
  FOREIGN KEY(artwork_id) REFERENCES pro_workorder_artwork(artwork_id),
  FOREIGN KEY(source_order_id) REFERENCES pro_workorder(workorder_id),
  FOREIGN KEY(photo_id) REFERENCES badge_order_stage_photo(photo_id),
  CHECK ((set_no=0 AND action_name IN ('APPROVED','DECLINED') AND source_order_id IS NOT NULL AND photo_id IS NULL)
    OR (set_no>0 AND action_name='MADE' AND source_order_id IS NULL AND photo_id IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Decisions and releases remain attached to the exact route attempt, even after a reset.
CREATE TABLE IF NOT EXISTS mes_sample_checkpoint (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  workorder_id BIGINT NOT NULL,
  revision INT NOT NULL,
  sample_round INT NOT NULL,
  sample_quantity INT NOT NULL,
  confirmation VARCHAR(12) NOT NULL,
  artwork_id BIGINT NOT NULL,
  stage_id BIGINT NOT NULL,
  attempt_no INT NOT NULL,
  seq_no INT NOT NULL,
  final_stage TINYINT NOT NULL,
  status VARCHAR(16) NOT NULL,
  feedback VARCHAR(1000) NULL,
  target_stage_id BIGINT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  decided_at DATETIME NULL,
  decided_by BIGINT NULL,
  released_at DATETIME NULL,
  released_by BIGINT NULL,
  UNIQUE KEY uk_sample_stage(stage_id,attempt_no),
  KEY idx_sample_order(workorder_id,revision,sample_round),
  FOREIGN KEY(workorder_id) REFERENCES pro_workorder(workorder_id),
  FOREIGN KEY(stage_id) REFERENCES badge_order_stage(stage_id),
  FOREIGN KEY(target_stage_id) REFERENCES badge_order_stage(stage_id),
  FOREIGN KEY(artwork_id) REFERENCES pro_workorder_artwork(artwork_id),
  CHECK (sample_round>0 AND sample_quantity>0 AND confirmation IN ('FINAL','STAGED')),
  CHECK (status IN ('PENDING','CONFIRMED','RELEASED','REJECTED','SUPERSEDED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_sample_evidence (
  photo_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  checkpoint_id BIGINT NOT NULL,
  source_type VARCHAR(32) CHARACTER SET ascii NOT NULL,
  inspection_id BIGINT NOT NULL,
  inspected_by BIGINT NOT NULL,
  qualified_quantity INT NOT NULL,
  storage_key VARCHAR(120) NOT NULL,
  sha256 CHAR(64) CHARACTER SET ascii NOT NULL,
  UNIQUE KEY uk_sample_proof(source_type,inspection_id),
  KEY idx_sample_evidence(checkpoint_id),
  FOREIGN KEY(checkpoint_id) REFERENCES mes_sample_checkpoint(id),
  CHECK (qualified_quantity>0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
