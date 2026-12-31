-- Internal production batches for partial coloring rework; customer order quantity remains unchanged.
SET NAMES utf8mb4;
DROP PROCEDURE IF EXISTS forgeflow_partial_rework_20261222;
DELIMITER $$
CREATE PROCEDURE forgeflow_partial_rework_20261222()
BEGIN
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='mes_route_request' AND column_name='rework_mode') THEN
    ALTER TABLE mes_route_request ADD COLUMN rework_mode VARCHAR(12) NOT NULL DEFAULT 'WHOLE';
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='mes_route_request' AND column_name='original_order_id') THEN
    ALTER TABLE mes_route_request ADD COLUMN original_order_id BIGINT NULL;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='mes_route_request' AND column_name='inspection_photo_id') THEN
    ALTER TABLE mes_route_request ADD COLUMN inspection_photo_id BIGINT NULL;
  END IF;
END$$
DELIMITER ;
CALL forgeflow_partial_rework_20261222();
DROP PROCEDURE IF EXISTS forgeflow_partial_rework_20261222;
CREATE TABLE IF NOT EXISTS mes_partial_rework_batch (
    workorder_id BIGINT PRIMARY KEY,
    root_order_id BIGINT NOT NULL,
    parent_order_id BIGINT NULL,
    request_id BIGINT NULL,
    batch_code VARCHAR(64) NOT NULL,
    quantity INT NOT NULL,
    state VARCHAR(16) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    merged_at DATETIME NULL,
    KEY idx_partial_rework_root (root_order_id,state),
    KEY idx_partial_rework_parent (parent_order_id),
    CONSTRAINT fk_partial_rework_workorder FOREIGN KEY(workorder_id) REFERENCES pro_workorder(workorder_id),
    CONSTRAINT fk_partial_rework_root FOREIGN KEY(root_order_id) REFERENCES pro_workorder(workorder_id),
    CONSTRAINT fk_partial_rework_parent FOREIGN KEY(parent_order_id) REFERENCES pro_workorder(workorder_id),
    CONSTRAINT fk_partial_rework_request FOREIGN KEY(request_id) REFERENCES mes_route_request(id),
    CONSTRAINT chk_partial_rework_qty CHECK(quantity>0),
    CONSTRAINT chk_partial_rework_state CHECK(state IN ('ACTIVE','SPLIT','MERGED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
