-- Whole-order rework assignment, instruction and returned round. Preserve existing requests.
SET NAMES utf8mb4;
DROP PROCEDURE IF EXISTS forgeflow_rework_workbench_20261222;
DELIMITER $$
CREATE PROCEDURE forgeflow_rework_workbench_20261222()
BEGIN
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='mes_route_request' AND column_name='receiver_id') THEN
    ALTER TABLE mes_route_request ADD COLUMN receiver_id BIGINT NULL;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='mes_route_request' AND column_name='work_instruction') THEN
    ALTER TABLE mes_route_request ADD COLUMN work_instruction VARCHAR(300) NULL;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='mes_route_request' AND column_name='target_attempt_no') THEN
    ALTER TABLE mes_route_request ADD COLUMN target_attempt_no INT NULL;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='mes_route_request' AND column_name='returned_at') THEN
    ALTER TABLE mes_route_request ADD COLUMN returned_at DATETIME NULL;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='mes_route_request' AND column_name='coloring_job_id') THEN
    ALTER TABLE mes_route_request ADD COLUMN coloring_job_id BIGINT NULL;
  END IF;
END$$
DELIMITER ;
CALL forgeflow_rework_workbench_20261222();
DROP PROCEDURE IF EXISTS forgeflow_rework_workbench_20261222;

-- Only install the scoped role. Administrators decide which existing accounts receive it.
INSERT INTO sys_role(role_name,role_key,role_sort,data_scope,status,del_flag,create_by,create_time)
SELECT '部门返工审批员','route_department_review',99,'5','0','0','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_role WHERE role_key='route_department_review' AND del_flag='0');
