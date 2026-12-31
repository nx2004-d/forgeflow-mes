-- Associate the actual N026 inspection with the route request. Do not manufacture historical inspection evidence.
SET NAMES utf8mb4;
DROP PROCEDURE IF EXISTS forgeflow_quality_rework_20261222;
DELIMITER $$
CREATE PROCEDURE forgeflow_quality_rework_20261222()
BEGIN
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='mes_route_request' AND column_name='quality_check_id') THEN
    ALTER TABLE mes_route_request ADD COLUMN quality_check_id BIGINT NULL;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='mes_route_request' AND index_name='uk_route_quality_check') THEN
    ALTER TABLE mes_route_request ADD UNIQUE KEY uk_route_quality_check(quality_check_id);
  END IF;
END$$
DELIMITER ;
CALL forgeflow_quality_rework_20261222();
DROP PROCEDURE IF EXISTS forgeflow_quality_rework_20261222;
