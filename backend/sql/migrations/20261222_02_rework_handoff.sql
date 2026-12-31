-- Record verified whole-order return and receiver reassignment. Existing history remains nullable.
SET NAMES utf8mb4;
DROP PROCEDURE IF EXISTS forgeflow_rework_handoff_20261222;
DELIMITER $$
CREATE PROCEDURE forgeflow_rework_handoff_20261222()
BEGIN
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='mes_route_request' AND column_name='returned_by') THEN
    ALTER TABLE mes_route_request ADD COLUMN returned_by BIGINT NULL;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='mes_route_request' AND column_name='return_quantity') THEN
    ALTER TABLE mes_route_request ADD COLUMN return_quantity INT NULL;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='mes_route_request' AND column_name='return_note') THEN
    ALTER TABLE mes_route_request ADD COLUMN return_note VARCHAR(300) NULL;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='mes_route_request' AND column_name='inspected_quantity') THEN
    ALTER TABLE mes_route_request ADD COLUMN inspected_quantity INT NULL;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='mes_route_request' AND column_name='defect_quantity') THEN
    ALTER TABLE mes_route_request ADD COLUMN defect_quantity INT NULL;
  END IF;
END$$
DELIMITER ;
CALL forgeflow_rework_handoff_20261222();
DROP PROCEDURE IF EXISTS forgeflow_rework_handoff_20261222;

CREATE TABLE IF NOT EXISTS mes_rework_receiver_change (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    request_id BIGINT NOT NULL,
    before_receiver_id BIGINT NULL,
    after_receiver_id BIGINT NOT NULL,
    reason VARCHAR(300) NOT NULL,
    changed_by BIGINT NOT NULL,
    changed_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_rework_receiver_change_request (request_id,id),
    CONSTRAINT fk_rework_receiver_change_request FOREIGN KEY (request_id) REFERENCES mes_route_request(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
